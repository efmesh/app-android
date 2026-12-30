// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode

/**
 * Reduce motion: Android has no separate switch, people turn animations off with "Remove animations"
 * (Accessibility), which sets the animator duration scale to 0. Compose's own animations already follow
 * that scale; this is for the rest (MapLibre camera moves, explicit scrolls), which then jump instead of glide.
 */
object Motion {
    /** True when the system animator duration scale is 0 ("Remove animations" / animations off). */
    fun reduced(animatorDurationScale: Float): Boolean = animatorDurationScale == 0f

    fun reduced(ctx: Context): Boolean = reduced(
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f))
}

/** [Motion.reduced] for the current context, read once per composition (screenshots: never reduced). */
@Composable
fun rememberReducedMotion(): Boolean {
    val inspection = LocalInspectionMode.current
    val ctx = LocalContext.current
    return remember(ctx, inspection) { !inspection && Motion.reduced(ctx) }
}
