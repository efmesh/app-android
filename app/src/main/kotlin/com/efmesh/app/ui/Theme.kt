// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Automatic (night after sunset), Day, Night. Same words as the iPhone app. */
enum class ThemeMode(val words: String) { AUTO("Automatic (night after sunset)"), DAY("Day"), NIGHT("Night") }

/**
 * Two looks, the same as the iPhone app: day (readable in direct sun: white, black, deep green) and
 * night (dark, low glare, warm amber accent).
 */
data class Palette(val night: Boolean) {
    val background = if (night) Color(0xFF0A0D0D) else Color.White
    val card = if (night) Color(0xFF1C1F1F) else Color(0xFFF2F5F2)
    val text = if (night) Color(0xFFF2EDE0) else Color.Black
    val secondary = if (night) Color(0xFFB8B3A8) else Color(0xFF404545)
    /** Main action colour. Day: deep forest green (7:1 on white). Night: warm amber. */
    val accent = if (night) Color(0xFFFFB533) else Color(0xFF0D6B33)
    val onAccent = if (night) Color.Black else Color.White
    val good = if (night) Color(0xFF73D98C) else Color(0xFF00732E)
    val warn = if (night) Color(0xFFFFCC59) else Color(0xFF9E6100)
    val bad = if (night) Color(0xFFFF736B) else Color(0xFFB81212)
    /** "You" on the map (the map style's #0072B2). */
    val you = Color(0xFF0072B2)
    /** Decorative dividers only. Component edges (outlined buttons, chips, switches) use [secondary] as the scheme's outline (WCAG 1.4.11, 3:1). */
    val hairline = if (night) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.12f)
    /** The letter in a faded (stale) friend dot: black on the faded colour by day; by night the fade is dark, so light text (4.5:1, docs A11Y-ANDROID). */
    fun staleInitial(stale: Boolean) = if (stale && night) text else Color.Black
}

val LocalPalette = staticCompositionLocalOf { Palette(night = false) }

@Composable
fun EfTheme(night: Boolean, content: @Composable () -> Unit) {
    val p = Palette(night)
    val scheme = if (night) darkColorScheme(primary = p.accent, onPrimary = p.onAccent, background = p.background, surface = p.background,
        onBackground = p.text, onSurface = p.text, surfaceVariant = p.card, onSurfaceVariant = p.secondary, error = p.bad, outline = p.secondary,
        outlineVariant = p.hairline, surfaceContainerHighest = p.card)
    else lightColorScheme(primary = p.accent, onPrimary = p.onAccent, background = p.background, surface = p.background,
        onBackground = p.text, onSurface = p.text, surfaceVariant = p.card, onSurfaceVariant = p.secondary, error = p.bad, outline = p.secondary,
        outlineVariant = p.hairline, surfaceContainerHighest = p.card)
    CompositionLocalProvider(LocalPalette provides p) { MaterialTheme(colorScheme = scheme, content = content) }
}

/** Sunset/sunrise (NOAA approximation), good to a few minutes: enough to pick a theme. Ported from the iPhone app. */
object SunClock {
    fun isNight(now: ZonedDateTime = ZonedDateTime.now(), latitude: Double = 43.52, longitude: Double = -86.37): Boolean {
        val (rise, set) = sunriseSunset(now.withZoneSameInstant(ZoneOffset.UTC).toLocalDate(), latitude, longitude) ?: return false
        val t = now.toInstant().epochSecond
        return t < rise || t > set
    }

    /** Epoch seconds of sunrise and sunset (UTC day). */
    fun sunriseSunset(day: LocalDate, latitude: Double, longitude: Double): Pair<Long, Long>? {
        val g = 2 * Math.PI / 365 * (day.dayOfYear - 1)
        val eqt = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) - 0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
        val decl = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) + 0.000907 * sin(2 * g) -
            0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
        val lat = Math.toRadians(latitude)
        val cosH = cos(Math.toRadians(90.833)) / (cos(lat) * cos(decl)) - tan(lat) * tan(decl)
        if (cosH <= -1 || cosH >= 1) return null
        val ha = Math.toDegrees(acos(cosH))
        val noonMin = 720 - 4 * longitude - eqt
        val start = day.atStartOfDay(ZoneOffset.UTC).toEpochSecond()
        return (start + ((noonMin - 4 * ha) * 60).toLong()) to (start + ((noonMin + 4 * ha) * 60).toLong())
    }
}
