import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.protobuf)
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(libs.protobuf.javalite)
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.json)
}

// Meshtastic protobufs, vendored from meshtastic/protobufs at the commit the EF firmware pins
// (efmesh-firmware branch ef27, submodule protobufs @ 65c3d2893dae5685ac835695d998d217d541bf6d).
protobuf {
    protoc { artifact = libs.protoc.get().toString() }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                named("java") { option("lite") }
            }
        }
    }
}

tasks.test {
    useJUnit()
    maxHeapSize = "512m"
    // Integration tests read these; they skip themselves when the simulator isn't reachable.
    // The sim test writes to the radios (LoRa, name, squad): it runs only when asked, -Pefmesh.sim=true,
    // so it never disturbs a sim someone else started.
    systemProperty("efmesh.sim", (project.findProperty("efmesh.sim") as String?) ?: "false")
    systemProperty("efmesh.sim.host", System.getProperty("efmesh.sim.host") ?: "127.0.0.1")
    systemProperty("efmesh.sim.portA", System.getProperty("efmesh.sim.portA") ?: "4403")
    systemProperty("efmesh.sim.portB", System.getProperty("efmesh.sim.portB") ?: "4404")
    // Phone uplink against the EF sim nodes + a LOCAL broker (efmesh-app sim/ef/apps/uplink.sh): runs only when asked.
    for (k in listOf("efmesh.uplinkSim", "efmesh.uplinkSim.port", "efmesh.uplinkSim.ca", "efmesh.uplinkSim.efgw", "efmesh.uplinkSim.observer", "efmesh.uplinkSim.out"))
        (project.findProperty(k) as String?)?.let { systemProperty(k, it) }
    systemProperty("efmesh.vectors", rootProject.file("../efmesh-app/spec/vectors").absolutePath)
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
