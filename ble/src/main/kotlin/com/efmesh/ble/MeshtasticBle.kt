// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.ble

import java.util.UUID

/** The Meshtastic BLE service (firmware src/mesh/NodeDB / BluetoothCommon.h; same on nRF52 and ESP32). */
object MeshtasticBle {
    val SERVICE: UUID = UUID.fromString("6ba1b218-15a8-461f-9fa8-5dcae273eafd")
    /** Write one ToRadio protobuf. */
    val TO_RADIO: UUID = UUID.fromString("f75c76d2-129e-4dad-a1dd-7866124401e7")
    /** Read one FromRadio protobuf per read; an empty read means the queue is drained. */
    val FROM_RADIO: UUID = UUID.fromString("2c55e69e-4993-11ed-b878-0242ac120002")
    /** Notifies (a counter) when new FromRadio data is waiting. */
    val FROM_NUM: UUID = UUID.fromString("ed9da18c-a800-4f66-a670-aa7547e34453")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    /** What we ask for; radios answer 517 (ESP32) or 247 (nRF52). FromRadio fits in 512. */
    const val WANTED_MTU = 512
}
