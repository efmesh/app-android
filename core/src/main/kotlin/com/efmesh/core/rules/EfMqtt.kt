// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.rules

/**
 * The EF MQTT gateway preset (efmesh-setup src/mqtt.js). The password is never in source: a release
 * build injects it (BuildConfig / build-time property); tests and local builds get the placeholder.
 */
object EfMqtt {
    const val TEST_PLACEHOLDER = "EF-TEST-NOT-REAL"
    const val ADDRESS = "mqtt.efmesh.com"
    const val USERNAME = "efgw"
    const val ROOT = "msh/EF"

    /**
     * The radio keeps these strings in fixed buffers (pinned Meshtastic protobufs, meshtastic/module_config.options:
     * `*MQTTConfig.address max_size:64`, `username max_size:64`, `password max_size:32`, `root max_size:32`, NUL
     * included). One byte over and the radio rejects the WHOLE MQTT write (efmesh-setup src/mqtt.js MQTT_MAX_BYTES).
     */
    const val MAX_ADDRESS_BYTES = 63
    const val MAX_USERNAME_BYTES = 63
    const val MAX_PASSWORD_BYTES = 31
    const val MAX_ROOT_BYTES = 31

    fun utf8Bytes(s: String): Int = s.toByteArray(Charsets.UTF_8).size
    fun fitsRadio(password: String): Boolean = utf8Bytes(password) <= MAX_PASSWORD_BYTES

    /** Set once at app start by a release build; null means a test build. A password a radio can't hold is refused. */
    @Volatile var releasePassword: String? = null
        set(v) {
            require(v == null || fitsRadio(v)) { "the EF MQTT password is longer than $MAX_PASSWORD_BYTES bytes: radios reject it" }
            field = v
        }

    val password: String get() = releasePassword ?: TEST_PLACEHOLDER
    val isTestBuild: Boolean get() = releasePassword == null

    /** The preset as a section patch (field names follow the protobuf camelCase names). */
    fun values(): Map<String, Any> = linkedMapOf(
        "address" to ADDRESS, "username" to USERNAME, "password" to password, "root" to ROOT,
        "enabled" to true, "tlsEnabled" to true, "encryptionEnabled" to true, "jsonEnabled" to false, "mapReportingEnabled" to false,
    )
}
