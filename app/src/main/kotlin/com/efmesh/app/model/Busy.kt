// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import com.efmesh.core.radio.NodeEntry
import org.json.JSONArray
import org.json.JSONObject

/**
 * "How busy are the stages?": worked out on the phone from the radios it already hears, counted against the
 * stage areas of the map year (map/package/years/<year>/busy.json). Nothing is sent or uploaded. The rule,
 * words and limits are efmesh-app spec/BUSY.md; spec/vectors/busy.json is the shared test (same on iPhone).
 */
enum class BusyLevel(val key: String, val words: String) {
    FEW("few", "Not sure"), QUIET("quiet", "Quiet"), NORMAL("normal", "Normal"), BUSY("busy", "Busy"), PACKED("packed", "Packed");
    companion object { fun of(key: String) = entries.first { it.key == key } }
}

data class BusyRule(val heardWithinMin: Int, val positionWithinMin: Int, val minRadios: Int, val exactMarginM: Double, val coarsestPrecisionBits: Int)

data class BusyStage(val id: String, val name: String, val kind: String, val labelLat: Double, val labelLon: Double,
                     /** Closed ring, (lon, lat). */
                     val area: List<Pair<Double, Double>>, val normalAt: Int, val busyAt: Int, val packedAt: Int)

/** One radio as the estimate sees it. [heardMs]: its last packet of any kind (the later of last heard and [positionMs]); [positionMs]: when its position arrived. */
data class BusyRadio(val lat: Double?, val lon: Double?, val precisionBits: Int, val heardMs: Long?, val positionMs: Long?, val role: Int)

/** [stagesFrom]: the layout year of the areas; not [year] when this year's venue map isn't out and an earlier one stands in. */
data class BusyAreas(val year: Int, val placeholder: Boolean, val rule: BusyRule, val stages: List<BusyStage>, val stagesFrom: Int = year) {
    val carried: Boolean get() = stagesFrom != year
    companion object {
        fun parse(j: JSONObject): BusyAreas {
            val r = j.getJSONObject("rule")
            val ss = j.getJSONArray("stages")
            fun pair(a: JSONArray) = a.getDouble(0) to a.getDouble(1)
            return BusyAreas(j.optInt("year"), j.optBoolean("placeholder"),
                BusyRule(r.getInt("heardWithinMin"), r.getInt("positionWithinMin"), r.getInt("minRadios"), r.getDouble("exactMarginM"), r.getInt("coarsestPrecisionBits")),
                (0 until ss.length()).map { i ->
                    val s = ss.getJSONObject(i); val l = s.getJSONArray("label"); val a = s.getJSONArray("area")
                    BusyStage(s.getString("id"), s.getString("name"), s.optString("kind"), l.getDouble(1), l.getDouble(0),
                        (0 until a.length()).map { pair(a.getJSONArray(it)) }, s.getInt("normalAt"), s.getInt("busyAt"), s.getInt("packedAt"))
                }, j.optInt("stagesFrom", j.optInt("year")))
        }
    }
}

/** The answer: one level per stage, in the file's order. Counts are never kept, so they can't be shown. */
data class BusyReport(val anyHeard: Boolean, val levels: List<Pair<BusyStage, BusyLevel>>) {
    fun levelOf(stageId: String): BusyLevel? = levels.firstOrNull { it.first.id == stageId }?.second
}

object Busy {
    const val M_PER_DEG = 111_320.0
    /** ROUTER, ROUTER_CLIENT, REPEATER, ROUTER_LATE, CLIENT_BASE: they sit still on purpose, not people. */
    val INFRA_ROLES = setOf(2, 3, 4, 11, 12)

    /** How far outside an area a position may be and still count there, in metres; null = too rough to place. */
    fun marginM(precisionBits: Int, lat: Double, rule: BusyRule): Double? {
        if (precisionBits <= 0 || precisionBits >= 32) return rule.exactMarginM
        if (precisionBits < rule.coarsestPrecisionBits) return null
        val h = Math.pow(2.0, (32 - precisionBits).toDouble()) * 1e-7 * M_PER_DEG
        val w = h * Math.cos(Math.toRadians(lat))
        return maxOf(rule.exactMarginM, 0.5 * Math.hypot(h, w))
    }

    /** Metres from the point to the ring: 0 inside (even-odd), else to the nearest edge. Flat earth round the point. */
    fun distanceM(lat: Double, lon: Double, ring: List<Pair<Double, Double>>): Double {
        val k = Math.cos(Math.toRadians(lat)) * M_PER_DEG
        val xs = DoubleArray(ring.size) { (ring[it].first - lon) * k }
        val ys = DoubleArray(ring.size) { (ring[it].second - lat) * M_PER_DEG }
        var inside = false; var best = Double.POSITIVE_INFINITY
        var j = ring.size - 1
        for (i in ring.indices) {
            val xi = xs[i]; val yi = ys[i]; val xj = xs[j]; val yj = ys[j]
            if ((yi > 0) != (yj > 0) && 0 < (xj - xi) * (0 - yi) / (yj - yi) + xi) inside = !inside
            val dx = xj - xi; val dy = yj - yi; val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(xi * dx + yi * dy) / len2).coerceIn(0.0, 1.0)
            best = minOf(best, Math.hypot(xi + t * dx, yi + t * dy))
            j = i
        }
        return if (inside) 0.0 else best
    }

    fun levelFor(n: Int, s: BusyStage, rule: BusyRule) = when {
        n < rule.minRadios -> BusyLevel.FEW
        n < s.normalAt -> BusyLevel.QUIET
        n < s.busyAt -> BusyLevel.NORMAL
        n < s.packedAt -> BusyLevel.BUSY
        else -> BusyLevel.PACKED
    }

    fun estimate(areas: BusyAreas, radios: Collection<BusyRadio>, nowMs: Long): BusyReport {
        val rule = areas.rule
        val counts = IntArray(areas.stages.size)
        var anyHeard = false
        for (r in radios) {
            val lat = r.lat ?: continue; val lon = r.lon ?: continue
            if (lat == 0.0 && lon == 0.0) continue
            if (r.role in INFRA_ROLES) continue
            val heard = r.heardMs ?: continue
            if (nowMs - heard > rule.heardWithinMin * 60_000L) continue
            val fix = r.positionMs ?: continue
            if (nowMs - fix > rule.positionWithinMin * 60_000L) continue
            anyHeard = true
            val m = marginM(r.precisionBits, lat, rule) ?: continue
            var at = -1; var best = Double.POSITIVE_INFINITY
            areas.stages.forEachIndexed { i, s -> val d = distanceM(lat, lon, s.area); if (d <= m && d < best) { best = d; at = i } }
            if (at >= 0) counts[at]++
        }
        return BusyReport(anyHeard, areas.stages.mapIndexed { i, s -> s to levelFor(counts[i], s, rule) })
    }

    /** A radio from the node list: its last position (any channel) and when we last heard from it. */
    fun radioOf(n: NodeEntry) = BusyRadio(n.latitude, n.longitude, n.position?.precisionBits ?: 0,
        listOfNotNull(n.lastHeardMs, n.positionTimeMs).maxOrNull(), n.positionTimeMs, n.user?.roleValue ?: 0)

    fun estimateNodes(areas: BusyAreas, nodes: Collection<NodeEntry>, nowMs: Long): BusyReport = estimate(areas, nodes.map(::radioOf), nowMs)
}

/** The card's words (spec/BUSY.md "Words", identical on the iPhone). */
object BusyWords {
    const val BUTTON = "How busy?"
    const val BUTTON_SPOKEN = "How busy are the stages?"
    const val TITLE = "How busy are the stages?"
    const val SUBTITLE = "About how busy, from radios near you."
    fun footnote(rule: BusyRule) = "A guess made on your phone from the radios it hears: only radios that share their location, heard in the last ${rule.heardWithinMin} minutes. Nothing is sent."
    const val TUNING = "The levels are still being tuned."
    const val NO_STAGES = "This year's map has no stages yet."
    fun carried(fromYear: Int) = "Stage areas: $fromYear layout, may change."
    const val NOT_CONNECTED = "Connect your radio to see how busy the stages are."
    fun nothingHeard(rule: BusyRule) = "Your radio hasn't heard anyone's location in the last ${rule.heardWithinMin} minutes. Try again in a few minutes, or nearer the stages."
    const val OLD_DATA = "Your radio isn't connected, so this is from what it heard before."
    const val FEW_DETAIL = "Too few radios here to tell."
    const val PLACE_ABOUT = "About, from radios near you."
    fun placeLine(level: BusyLevel) = "How busy: ${level.words}"
    fun placeDetail(level: BusyLevel) = if (level == BusyLevel.FEW) FEW_DETAIL else PLACE_ABOUT
    fun row(stage: String, level: BusyLevel) = "$stage: ${level.words}"
}

/** What the card shows: one message, or the list (with a note when the radio isn't connected). */
sealed interface BusyView {
    data object NoStages : BusyView
    data object NotConnected : BusyView
    data class NothingHeard(val rule: BusyRule) : BusyView
    /** [carriedFrom]: the layout year of the stage areas when it isn't the map's year (caveat on the card), else null. */
    data class Levels(val report: BusyReport, val rule: BusyRule, val placeholder: Boolean, val oldData: Boolean, val carriedFrom: Int? = null) : BusyView

    companion object {
        fun of(areas: BusyAreas?, nodes: Collection<NodeEntry>, connected: Boolean, nowMs: Long): BusyView {
            if (areas == null || areas.stages.isEmpty()) return NoStages
            val r = Busy.estimateNodes(areas, nodes, nowMs)
            return when {
                !r.anyHeard && !connected -> NotConnected
                !r.anyHeard -> NothingHeard(areas.rule)
                else -> Levels(r, areas.rule, areas.placeholder, oldData = !connected, carriedFrom = areas.stagesFrom.takeIf { areas.carried })
            }
        }
    }
}
