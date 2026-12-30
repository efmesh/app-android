// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.rules

import java.util.Base64

/** Base64 as squad.js does it: standard alphabet out; in, accepts url-safe and missing padding. */
object B64 {
    fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun decode(str: String): ByteArray {
        val norm = str.trim().replace('-', '+').replace('_', '/')
        val padded = norm + "=".repeat((4 - norm.length % 4) % 4)
        return Base64.getDecoder().decode(padded)
    }

    fun url(bytes: ByteArray): String = encode(bytes).replace('+', '-').replace('/', '_').trimEnd('=')
}
