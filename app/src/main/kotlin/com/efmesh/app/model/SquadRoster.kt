// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import android.content.SharedPreferences
import com.efmesh.core.radio.ChannelFix
import com.efmesh.core.radio.NodeEntry
import com.efmesh.core.rules.Squad
import org.json.JSONArray
import org.json.JSONObject
import org.meshtastic.proto.MeshProtos
import java.security.MessageDigest

/**
 * A squad friend as the phone remembers them: when the radio last heard them on the squad channel, and the last
 * exact position that came on it. Kept across app restarts (TROUBLESHOOT-AUDIT G3).
 */
data class SquadSighting(val num: Int, val heardMs: Long, val name: String? = null, val shortName: String? = null,
                         val latitudeI: Int? = null, val longitudeI: Int? = null, val positionMs: Long? = null)

/**
 * Who is in my squad (TROUBLESHOOT-AUDIT P1 / G3): a radio counts once it was heard on the squad channel within
 * [WINDOW_MS], whatever channel its latest packet came on (name broadcasts and health reports go to the default
 * chat, the rough copy to forest-chat). The map dot is the last position that came on the squad channel; a later
 * forest-chat copy (19 bits, about 90 m) never replaces it. Its age shows instead.
 */
object SquadRoster {
    /** The festival window: Electric Forest is a long weekend plus camping days. Older sightings are dropped. */
    const val WINDOW_MS = 7L * 24 * 3600_000

    /**
     * One saved roster per squad. Keyed by the squad's name and a hash of its key, so joining a different squad
     * (even one with the same name or in the same slot) starts empty. The key itself is never stored.
     */
    fun squadId(sq: Squad): String = sq.name + ":" + MessageDigest.getInstance("SHA-256").digest(sq.keyBytes).take(6).joinToString("") { "%02x".format(it) }

    /** When [n] was last heard on the squad channel, live or remembered. */
    private fun heardOnSquad(n: NodeEntry?, s: SquadSighting?, idx: Int): Long? =
        listOfNotNull(n?.heardOnChannelMs?.get(idx), n?.positionsByChannel?.get(idx)?.timeMs, s?.heardMs).maxOrNull()

    private fun squadFix(n: NodeEntry?, s: SquadSighting?, idx: Int): ChannelFix? {
        val live = n?.positionsByChannel?.get(idx)?.takeIf { it.position.latitudeI != 0 }
        val saved = s?.takeIf { it.latitudeI != null && it.longitudeI != null && it.positionMs != null }?.let {
            ChannelFix(MeshProtos.Position.newBuilder().setLatitudeI(it.latitudeI!!).setLongitudeI(it.longitudeI!!).build(), it.positionMs!!)
        }
        return listOfNotNull(live, saved).maxByOrNull { it.timeMs }
    }

    /**
     * Fold the live node list into the saved roster: every radio heard on the squad channel gets its newest
     * time, name and squad position; sightings older than the window are dropped.
     */
    fun update(saved: Map<Int, SquadSighting>, nodes: Map<Int, NodeEntry>, squadIndex: Int, me: Int?, nowMs: Long): Map<Int, SquadSighting> {
        val out = saved.filterValues { nowMs - it.heardMs <= WINDOW_MS }.toMutableMap()
        for (n in nodes.values) {
            if (n.num == me) continue
            val old = out[n.num]
            val heard = heardOnSquad(n, old, squadIndex) ?: continue
            if (nowMs - heard > WINDOW_MS) continue
            val fix = squadFix(n, old, squadIndex)
            out[n.num] = SquadSighting(n.num, heard, n.user?.longName?.ifEmpty { null } ?: old?.name, n.user?.shortName?.ifEmpty { null } ?: old?.shortName,
                fix?.position?.latitudeI, fix?.position?.longitudeI, fix?.timeMs)
        }
        return out
    }

    /**
     * The squad, most recently heard first (Lead decision after PARITY-REVIEW B31: it answers "who's around"), then by
     * name: live radios and remembered ones heard on the squad channel within the window. Each
     * entry carries the squad position (if one came) as its position, and its squad-heard time in heardOnChannelMs.
     */
    fun members(nodes: Map<Int, NodeEntry>, squadIndex: Int, me: Int?, saved: Map<Int, SquadSighting>, nowMs: Long): List<NodeEntry> =
        (nodes.keys + saved.keys).filter { it != me }.mapNotNull { num ->
            val n = nodes[num]; val s = saved[num]
            val heard = heardOnSquad(n, s, squadIndex)?.takeIf { nowMs - it <= WINDOW_MS } ?: return@mapNotNull null
            val base = n ?: NodeEntry(num, user = s?.name?.let { MeshProtos.User.newBuilder().setLongName(it).setShortName(s.shortName ?: "").build() },
                lastHeardMs = s?.heardMs)
            val fix = squadFix(n, s, squadIndex)
            base.copy(
                position = fix?.position ?: base.position,
                positionChannel = if (fix != null) squadIndex else base.positionChannel,
                positionTimeMs = fix?.timeMs ?: base.positionTimeMs,
                lastHeardMs = listOfNotNull(base.lastHeardMs, heard).maxOrNull(),
                heardOnChannelMs = base.heardOnChannelMs + (squadIndex to heard),
            )
        }.sortedWith(compareByDescending<NodeEntry> { it.lastHeardMs ?: 0L }.thenBy { it.name.lowercase() })

    // ---------------------------------------------------------------- saving

    fun toJson(m: Map<Int, SquadSighting>): String = JSONArray().apply {
        for (s in m.values) put(JSONObject().put("num", s.num).put("heard", s.heardMs).apply {
            s.name?.let { put("name", it) }; s.shortName?.let { put("short", it) }
            if (s.latitudeI != null && s.longitudeI != null && s.positionMs != null) put("lat", s.latitudeI).put("lon", s.longitudeI).put("pos", s.positionMs)
        })
    }.toString()

    fun fromJson(text: String?): Map<Int, SquadSighting> = runCatching {
        val a = JSONArray(text ?: return emptyMap())
        (0 until a.length()).map { a.getJSONObject(it) }.associate { o ->
            o.getInt("num") to SquadSighting(o.getInt("num"), o.getLong("heard"), o.optString("name").ifEmpty { null }, o.optString("short").ifEmpty { null },
                if (o.has("lat")) o.getInt("lat") else null, if (o.has("lon")) o.getInt("lon") else null, if (o.has("pos")) o.getLong("pos") else null)
        }
    }.getOrDefault(emptyMap())
}

/** The saved rosters, one per squad id, in the app's preferences (in memory in tests). */
class RosterStore(private val prefs: SharedPreferences?) {
    private val mem = mutableMapOf<String, String>()
    fun load(squadId: String): Map<Int, SquadSighting> = SquadRoster.fromJson(prefs?.getString("roster:$squadId", null) ?: mem[squadId])
    fun save(squadId: String, m: Map<Int, SquadSighting>) {
        val t = SquadRoster.toJson(m); mem[squadId] = t
        prefs?.edit()?.putString("roster:$squadId", t)?.apply()
    }
}
