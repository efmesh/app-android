// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.rules

/**
 * The EF device list (efmesh-setup src/devices.js): which boards the EF flasher offers and the
 * HardwareModel number each one reports. target = the flasher's ?device= value.
 */
data class EfDevice(val target: String, val name: String, val hwModel: Int, val arch: String, val kind: String, val pick: Boolean = false)

object Devices {
    const val FLASH_URL = "/flash/"
    const val OFFICIAL_FLASHER_URL = "https://flasher.meshtastic.org/"
    const val HARDWARE_PAGE = "/docs/recommended-hardware.html"
    const val SITE = "https://efmesh.com"

    val EF_DEVICES = listOf(
        EfDevice("seeed_mesh_tracker_X1", "Seeed SenseCAP MeshTracker X1", 128, "nrf52", "Pocket tracker, no screen", pick = true),
        EfDevice("tracker-t1000-e", "Seeed SenseCAP T1000-E", 71, "nrf52", "Card-size tracker, no screen"),
        EfDevice("rak_wismeshtag", "RAK WisMesh Tag", 105, "nrf52", "Card-size tracker, no screen"),
        EfDevice("rak_wismesh_pocket", "RAK WisMesh Pocket", 9, "nrf52", "Pocket node with screen"),
        EfDevice("rak4631", "RAK WisBlock 4631 (WisMesh starter kit)", 9, "nrf52", "Build-it-yourself kit"),
        EfDevice("t-echo", "LILYGO T-Echo", 7, "nrf52", "Pocket node with e-paper screen"),
        EfDevice("heltec-mesh-node-t114", "Heltec Mesh Node T114", 69, "nrf52", "Small board with screen"),
        EfDevice("seeed_xiao_nrf52840_kit", "Seeed XIAO nRF52840 kit", 88, "nrf52", "Tiny kit"),
        EfDevice("t-deck", "LILYGO T-Deck", 50, "esp32", "Handheld with keyboard"),
        EfDevice("heltec-wireless-tracker", "Heltec Wireless Tracker (V1.1)", 48, "esp32", "Board with GPS and screen"),
        EfDevice("heltec-v3", "Heltec V3", 43, "esp32", "Small board with screen"),
        EfDevice("heltec-v4", "Heltec V4", 110, "esp32", "Small board with screen"),
        EfDevice("tbeam", "LILYGO T-Beam", 4, "esp32", "Board with GPS"),
        EfDevice("tbeam-s3-core", "LILYGO T-Beam Supreme", 12, "esp32", "Board with GPS and screen"),
        EfDevice("station-g2", "B&Q Station G2", 31, "esp32", "Camp node"),
        EfDevice("station-g3", "B&Q Station G3", 134, "esp32", "Camp node with Wi-Fi"),
        EfDevice("rak3401-1watt", "PeakMesh solar camp node, RAK High Power Kit (RAK3401 1W)", 117, "nrf52", "Solar camp node"),
    )

    /** EF devices that report this HardwareModel. Several boards can share one number (RAK 4631 and Pocket). */
    fun forHwModel(hwModel: Int): List<EfDevice> = EF_DEVICES.filter { it.hwModel == hwModel }

    data class FlasherLink(val url: String, val device: EfDevice?, val candidates: List<EfDevice>)

    /** Where "Update firmware first" goes; relative to [SITE]. Only a public board name goes in the URL. */
    fun flasherLink(hwModel: Int): FlasherLink {
        val m = forHwModel(hwModel)
        return if (m.size == 1) FlasherLink("$FLASH_URL?device=${java.net.URLEncoder.encode(m[0].target, "UTF-8")}", m[0], m)
        else FlasherLink(FLASH_URL, null, m)
    }
}
