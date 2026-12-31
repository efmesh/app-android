import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFileProperty
import com.android.build.api.artifact.SingleArtifact
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.paparazzi)
}

android {
    namespace = "com.efmesh.app"
    compileSdk = 36
    defaultConfig {
        // Placeholder id: the store name and application id are the owner's decision.
        applicationId = "com.efmesh.app"
        // 26 (Android 8.0): java.util.Base64 and java.time, adaptive icons, a stable BLE stack; ~97% of phones in use.
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes {
        // Phone uplink ("Share network health through my phone", MQTT client proxy). Owner decision: on, opt-out.
        // Any uplink means the store privacy forms must list Location (docs/STORE-READINESS.md D2); a store build
        // that wants "Data Not Collected" builds with -Pefmesh.uplink=false, which removes the feature and its toggle.
        val uplink = (project.findProperty("efmesh.uplink") as String?)?.toBooleanStrictOrNull() ?: true
        // The real EF MQTT login is never in the repo: a release build reads it from the Gradle property
        // efmesh.mqttPassword (e.g. ~/.gradle/gradle.properties or -P on the command line). Debug builds
        // leave it empty, so the app uses the test placeholder.
        debug {
            buildConfigField("String", "EF_MQTT_PASSWORD", "\"\"")
            buildConfigField("boolean", "UPLINK_AVAILABLE", uplink.toString())
        }
        release {
            buildConfigField("boolean", "UPLINK_AVAILABLE", uplink.toString())
            isMinifyEnabled = false
            val pw = (project.findProperty("efmesh.mqttPassword") as String?).orEmpty()
            // A radio holds at most 31 bytes (MQTTConfig.password max_size:32 incl. NUL) and rejects the whole MQTT write otherwise.
            require(pw.toByteArray(Charsets.UTF_8).size <= 31) { "efmesh.mqttPassword is longer than 31 bytes: radios reject it" }
            buildConfigField("String", "EF_MQTT_PASSWORD", "\"" + pw.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.all { it.maxHeapSize = "1g" } }
    packaging { resources.excludes += setOf("META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*") }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(project(":ble"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)
    implementation(libs.maplibre)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
}

/*
 * The venue map package is bundled from the shared map in the sibling efmesh-app checkout
 * (../efmesh-app/map/package), copied at build time so the app always carries the current package.
 * Override the location with -Pefmesh.mapDir=/path/to/map/package.
 * Left out: the warped official map image (festival artwork, local opt-in only until the owner decides)
 * and the old OSM landmark list the styles no longer draw.
 */
val mapPackageDir: File = (findProperty("efmesh.mapDir") as String?)?.let { file(it) } ?: rootProject.file("../efmesh-app/map/package")
val mapExcludes = listOf("years/*/official-overlay.*", "landmarks.geojson", "landmarks-placeholder.json")

abstract class SyncMapPackage : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val packageFiles: ConfigurableFileCollection
    @get:Internal abstract val packageDir: DirectoryProperty
    @get:Input abstract val excludes: ListProperty<String>
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val licence: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val notice: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val fs: FileSystemOperations

    @TaskAction fun sync() {
        val src = packageDir.get().asFile
        if (!src.resolve("manifest.json").isFile) throw GradleException("No map package at $src: check out efmesh-app next to this repo or pass -Pefmesh.mapDir")
        for (st in listOf("style-day.json", "style-night.json"))
            if (src.resolve(st).readText().contains("official-overlay")) throw GradleException("$st was built with EFMAP_OVERLAY=1 (official map artwork): rebuild the styles without it")
        val ex = excludes.get(); val lic = licence.get().asFile; val note = notice.get().asFile
        fs.sync {
            into(outputDir.get().asFile)
            from(src) { exclude(ex); into("map/package") }
            // Advanced > Source code and licence shows the notice (copyright, third-party parts) and the
            // GPL text from the app itself.
            from(lic) { rename { _: String -> "LICENSE.txt" }; into("licence") }
            from(note) { rename { _: String -> "NOTICE.txt" }; into("licence") }
        }
    }
}

val syncMapPackage = tasks.register<SyncMapPackage>("syncMapPackage") {
    packageDir.set(mapPackageDir)
    packageFiles.from(fileTree(mapPackageDir) { exclude(mapExcludes) })
    excludes.set(mapExcludes)
    licence.set(rootProject.layout.projectDirectory.file("LICENSE"))
    notice.set(rootProject.layout.projectDirectory.file("NOTICE"))
    outputDir.set(layout.buildDirectory.dir("generated/efmap"))
}

/*
 * Shared tables (Lead decision after efmesh-app docs/PARITY-REVIEW.md S34, S11): the place-kind words from the map
 * package (map/package/place-kinds.json) and the name-step suggestions (spec/name-suggestions.json), both in the sibling
 * efmesh-app checkout, turned into one Java class at build time so the app never keeps its own copy of the words.
 * Override with -Pefmesh.specDir=/path/to/efmesh-app/spec.
 */
val specDir: File = (findProperty("efmesh.specDir") as String?)?.let { file(it) } ?: rootProject.file("../efmesh-app/spec")

abstract class GenerateSharedTables : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val placeKinds: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val nameSuggestions: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    private fun lit(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\""); c == '\\' -> append("\\\\")
            c.code < 0x20 || c.code > 0x7e -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    @TaskAction fun generate() {
        val slurp = groovy.json.JsonSlurper()
        @Suppress("UNCHECKED_CAST") val kinds = (slurp.parse(placeKinds.get().asFile) as Map<String, Any?>)["kinds"] as Map<String, Map<String, String>>
        @Suppress("UNCHECKED_CAST") val names = slurp.parse(nameSuggestions.get().asFile) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST") val first = names["first"] as List<String>
        @Suppress("UNCHECKED_CAST") val second = names["second"] as List<String>
        if (kinds.isEmpty() || first.isEmpty() || second.isEmpty()) throw GradleException("shared tables are empty")
        val out = outputDir.get().asFile.resolve("com/efmesh/app/model/SharedTables.java")
        out.parentFile.mkdirs()
        out.writeText(buildString {
            appendLine("// Generated by app/build.gradle.kts (generateSharedTables) from efmesh-app map/package/place-kinds.json")
            appendLine("// and spec/name-suggestions.json. Do not edit: change the JSON in efmesh-app instead.")
            appendLine("package com.efmesh.app.model;")
            appendLine("import java.util.*;")
            appendLine("public final class SharedTables {")
            appendLine("    private SharedTables() {}")
            appendLine("    public static final Map<String, String> KIND_WORDS;")
            appendLine("    public static final Map<String, String> KIND_GROUPS;")
            appendLine("    public static final List<String> NAME_FIRST = Collections.unmodifiableList(Arrays.asList(" + first.joinToString(", ") { lit(it) } + "));")
            appendLine("    public static final List<String> NAME_SECOND = Collections.unmodifiableList(Arrays.asList(" + second.joinToString(", ") { lit(it) } + "));")
            appendLine("    static {")
            appendLine("        Map<String, String> w = new LinkedHashMap<>(); Map<String, String> g = new LinkedHashMap<>();")
            for ((k, v) in kinds) appendLine("        w.put(${lit(k)}, ${lit(v.getValue("words"))}); g.put(${lit(k)}, ${lit(v.getValue("group"))});")
            appendLine("        KIND_WORDS = Collections.unmodifiableMap(w); KIND_GROUPS = Collections.unmodifiableMap(g);")
            appendLine("    }")
            appendLine("}")
        })
    }
}

val generateSharedTables = tasks.register<GenerateSharedTables>("generateSharedTables") {
    placeKinds.set(mapPackageDir.resolve("place-kinds.json"))
    nameSuggestions.set(specDir.resolve("name-suggestions.json"))
    outputDir.set(layout.buildDirectory.dir("generated/efshared/java"))
}

/**
 * Store rule (PRODUCT): precise location must work on Android 12+. :ble caps ACCESS_FINE_LOCATION at
 * maxSdkVersion 30 (it only needs it for scanning on 8-11); the app manifest removes that cap. This
 * check reads the merged manifest of every build and fails if the cap comes back.
 */
abstract class CheckMergedManifest : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val manifest: RegularFileProperty
    @get:OutputFile abstract val report: RegularFileProperty
    @TaskAction fun check() {
        val text = manifest.get().asFile.readText()
        val perm = Regex("<uses-permission[^>]*ACCESS_FINE_LOCATION[^>]*>").findAll(text).map { it.value }.toList()
        if (perm.size != 1) throw GradleException("merged manifest: expected one ACCESS_FINE_LOCATION, found ${perm.size}")
        if ("maxSdkVersion" in perm[0]) throw GradleException("merged manifest caps ACCESS_FINE_LOCATION (${perm[0]}): Android 12+ would get no precise location")
        report.get().asFile.writeText("ok: ${perm[0]}\n")
    }
}

androidComponents {
    onVariants { v ->
        v.sources.assets?.addGeneratedSourceDirectory(syncMapPackage, SyncMapPackage::outputDir)
        v.sources.java?.addGeneratedSourceDirectory(generateSharedTables, GenerateSharedTables::outputDir)
        val cap = v.name.replaceFirstChar { it.uppercase() }
        val check = tasks.register<CheckMergedManifest>("check${cap}MergedManifest") {
            manifest.set(v.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            report.set(layout.buildDirectory.file("reports/merged-manifest-${v.name}.txt"))
        }
        // Runs with every assemble and with the unit tests.
        tasks.matching { it.name == "assemble$cap" || it.name == "test${cap}UnitTest" }.configureEach { dependsOn(check) }
    }
}

// JVM tests (logic + Paparazzi) read the same package straight from disk.
tasks.withType<Test>().configureEach { systemProperty("efmesh.mapDir", mapPackageDir.absolutePath); systemProperty("efmesh.specDir", specDir.absolutePath) }
