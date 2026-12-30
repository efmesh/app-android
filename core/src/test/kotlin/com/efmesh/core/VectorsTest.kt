// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.radio.applying
import com.efmesh.core.rules.B64
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.EfMqtt
import com.efmesh.core.rules.Fix
import com.efmesh.core.rules.Profile
import com.efmesh.core.rules.Snapshot
import com.efmesh.core.rules.Squad
import com.efmesh.core.rules.SquadRules
import com.efmesh.core.rules.Writes
import com.google.protobuf.ByteString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.AdminProtos.AdminMessage
import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.ChannelProtos.ChannelSettings
import org.meshtastic.proto.ChannelProtos.ModuleSettings
import org.meshtastic.proto.ConfigProtos.Config
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig

/**
 * The shared EF rule vectors (efmesh-app spec/vectors, generated from efmesh-setup itself), copied
 * byte-identical into src/test/resources/vectors. Every case must pass: then this port behaves like the setup page.
 */
class VectorsTest {
    private fun load(name: String) = JSONObject(javaClass.getResource("/vectors/$name")!!.readText())

    // ---- JSON -> protobuf, for the fields the vectors use (unknown fields fail loudly)
    private val empty = Snapshot()

    private fun snapshot(j: JSONObject): Snapshot {
        var s = Snapshot(
            firmwareVersion = j.optString("firmwareVersion").takeIf { j.has("firmwareVersion") && !j.isNull("firmwareVersion") },
            hwModel = j.optInt("hwModel", 0),
            hasWifi = if (j.has("hasWifi") && !j.isNull("hasWifi")) j.getBoolean("hasWifi") else null,
        )
        for (sec in Writes.CONFIG_SECTIONS) if (j.has(sec)) s = s.applying(AdminMessage.newBuilder().setSetConfig(Writes.patchConfig(empty, sec, null, j.getJSONObject(sec).toMap())).build())
        for (sec in Writes.MODULE_SECTIONS) if (j.has(sec)) s = s.applying(AdminMessage.newBuilder().setSetModuleConfig(Writes.patchModule(empty, sec, null, j.getJSONObject(sec).toMap())).build())
        if (j.has("network")) {
            val n = j.getJSONObject("network"); val b = Config.NetworkConfig.newBuilder()
            for (k in n.keys()) when (k) { "wifiEnabled" -> b.wifiEnabled = n.getBoolean(k); "wifiSsid" -> b.wifiSsid = n.getString(k); else -> error("network.$k") }
            s = s.copy(network = b.build())
        }
        if (j.has("channels")) s = s.copy(channels = j.getJSONArray("channels").let { a -> (0 until a.length()).map { if (a.isNull(it)) null else channel(a.getJSONObject(it)) } })
        val known = setOf("firmwareVersion", "hwModel", "hasWifi", "network", "channels", "myNodeNum") + Writes.CONFIG_SECTIONS + Writes.MODULE_SECTIONS
        for (k in j.keys()) check(k in known) { "snapshot.$k not handled" }
        return s
    }

    private fun channel(j: JSONObject): Channel {
        val b = Channel.newBuilder().setIndex(j.optInt("index")).setRoleValue(j.optInt("role"))
        j.optJSONObject("settings")?.let { st ->
            val s = ChannelSettings.newBuilder()
            for (k in st.keys()) when (k) {
                "name" -> s.name = st.getString(k); "psk" -> s.psk = ByteString.copyFrom(B64.decode(st.getString(k)))
                "uplinkEnabled" -> s.uplinkEnabled = st.getBoolean(k); "downlinkEnabled" -> s.downlinkEnabled = st.getBoolean(k)
                "moduleSettings" -> s.setModuleSettings(ModuleSettings.newBuilder().setPositionPrecision(st.getJSONObject(k).optInt("positionPrecision")))
                else -> error("settings.$k")
            }
            b.setSettings(s)
        }
        return b.build()
    }

    /** JS fix object -> our Fix (the inverse of Fix.toJs). */
    private fun fix(v: Any): Fix = when (v) {
        is String -> Fix.Action(v)
        is JSONObject -> when {
            v.has("swapChannels") -> v.getJSONArray("swapChannels").let { Fix.Swap(it.getInt(0), it.getInt(1)) }
            v.has("channel") -> Fix.ChannelPatch(v.getInt("channel"), v.toMap().filterKeys { it != "channel" })
            else -> Fix.Settings(v.keys().asSequence().associateWith { v.getJSONObject(it).toMap() })
        }
        else -> error("fix $v")
    }

    private fun norm(f: Fix?): Any? = when (f) { // compare numbers as Int whatever JSON gave
        is Fix.Settings -> f.sections.mapValues { (_, m) -> m.mapValues { (_, x) -> if (x is Number) x.toInt() else x } }
        is Fix.ChannelPatch -> f.copy(values = f.values.mapValues { (_, x) -> if (x is Number) x.toInt() else x })
        else -> f
    }

    @Test fun checkerVectors() {
        val cases = load("checker.json").getJSONArray("cases")
        var n = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val optIn = c.optJSONObject("options")?.optBoolean("sharingOptIn", true) ?: true
            val got = Checker.check(snapshot(c.getJSONObject("snapshot")), optIn)
            val exp = c.getJSONObject("expect").getJSONArray("findings")
            val want = (0 until exp.length()).map { exp.getJSONObject(it).let { f -> Triple(f.getString("sev"), f.getString("id"), norm(fix(f.get("fix")))) } }
            assertEquals(c.getString("name"), want, got.map { Triple(it.sev.js, it.id, norm(it.fix)) })
            // our planWrites must accept every fix the checker emits
            Writes.planWrites(snapshot(c.getJSONObject("snapshot")), got.map { it.fix })
            n++
        }
        assertTrue(n >= 60)
    }

    @Test fun profileVectors() {
        val p = load("profile.json")
        val table = p.getJSONArray("profileTable")
        assertEquals(table.length(), Profile.EF_PROFILE.size)
        for (i in 0 until table.length()) {
            val r = table.getJSONObject(i); val mine = Profile.EF_PROFILE[i]
            assertEquals(r.getString("id"), mine.id); assertEquals(r.getString("section"), mine.section)
            assertEquals(r.getJSONObject("values").toMap().mapValues { (_, v) -> if (v is Number) v.toInt() else v }, mine.values)
        }
        val cases = p.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i); val name = c.getString("name")
            val o = c.optJSONObject("options") ?: JSONObject()
            val squad = o.optJSONObject("squad")?.let { Squad(it.getString("name"), B64.decode(it.getString("keyBytes"))) }
            val snap = snapshot(c.getJSONObject("snapshot"))
            val sharing = o.optBoolean("sharing", true)
            val plan = Profile.planEfSetup(snap, squad, sharing)
            val e = c.getJSONObject("expect")
            val ew = e.getJSONArray("writes")
            val want = (0 until ew.length()).map { AdminMessage.parseFrom(B64.decode(ew.getJSONObject(it).getString("adminB64"))) }
            // The vectors carry the setup page's test placeholder; compare MQTT password against this build's own value.
            assertEquals(EfMqtt.TEST_PLACEHOLDER, EfMqtt.password)
            assertEquals("$name: write count", want.size, plan.writes.size)
            for (k in want.indices) assertEquals("$name: write $k", want[k], plan.writes[k])
            val layout = e.getJSONArray("layout")
            assertEquals(name, (0 until layout.length()).map { layout.getJSONObject(it).let { l -> Triple(l.getString("name"), l.getString("label"), l.getString("position")) } },
                plan.layout.map { Triple(it.name, it.label, it.position) })
            assertEquals(name, e.getJSONArray("kept").strings(), plan.kept)
            assertEquals(name, e.getJSONArray("dropped").strings(), plan.dropped)
            assertEquals(name, e.getBoolean("gateway"), plan.gateway)
            val after = plan.writes.fold(snap) { s, w -> s.applying(w) }.let { s -> s.copy(channels = s.channels.map { ch -> ch?.takeIf { it.roleValue != 0 } }) }
            assertEquals("$name: findingsAfter", e.getJSONArray("findingsAfter").strings(), Checker.check(after, sharing).map { it.id })
        }
    }

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    @Test fun squadVectors() {
        val s = load("squad.json")
        s.getJSONArray("names").forEachObj { c ->
            val r = SquadRules.checkName(c.getString("name"), c.optJSONObject("options")?.optString("previouslyTyped")?.takeIf { c.getJSONObject("options").has("previouslyTyped") })
            val e = c.getJSONObject("expect")
            assertEquals(c.toString(), Triple(e.getBoolean("ok"), e.getJSONArray("errors").length(), e.getJSONArray("warnings").length()), Triple(r.ok, r.errors.size, r.warnings.size))
        }
        s.getJSONArray("keys").forEachObj { c ->
            val r = SquadRules.checkKey(c.getString("text")); val e = c.getJSONObject("expect")
            assertEquals(c.toString(), Triple(e.getBoolean("ok"), e.getJSONArray("errors").length(), e.getJSONArray("warnings").length()), Triple(r.ok, r.errors.size, r.warnings.size))
            if (!e.isNull("bytes")) assertEquals(c.toString(), e.getString("bytes"), B64.encode(r.bytes!!))
        }
        s.getJSONArray("inviteUrls").forEachObj { c ->
            assertEquals(c.getJSONObject("expect").getString("url"), SquadRules.buildInviteUrl(Squad(c.getString("name"), B64.decode(c.getString("keyBytes")))))
        }
        s.getJSONArray("setupUrls").forEachObj { c ->
            val inp = c.getJSONObject("input")
            val squad = if (inp.has("squadKey") && !inp.isNull("squadKey")) Squad(inp.optString("squadName", SquadRules.PLACEHOLDER_NAME), B64.decode(inp.getString("squadKey"))) else null
            assertEquals(c.toString(), c.getJSONObject("expect").getString("url"), SquadRules.buildEfSetupUrl(squad))
        }
        s.getJSONArray("links").forEachObj { c ->
            val r = SquadRules.squadsFromLink(c.getString("text")); val e = c.getJSONObject("expect")
            assertEquals(c.toString(), e.getBoolean("ok"), r.ok)
            assertEquals(c.toString(), e.getJSONArray("errors").length(), r.errors.size)
            if (e.has("add") && !e.isNull("add")) assertEquals(c.toString(), e.getBoolean("add"), r.add)
            val sq = e.getJSONArray("squads")
            assertEquals(c.toString(), (0 until sq.length()).map { sq.getJSONObject(it).let { x -> x.getString("name") to x.getString("keyBytes") } }, r.squads.map { it.name to B64.encode(it.keyBytes) })
        }
        s.getJSONArray("slots").forEachObj { c ->
            val snap = snapshot(c.getJSONObject("snapshot")); val e = c.getJSONObject("expect")
            assertEquals(c.getString("name"), if (e.isNull("slot")) null else e.getInt("slot"), Writes.pickSquadSlot(snap))
            val sc = e.getJSONArray("shareCandidates")
            assertEquals(c.getString("name"), (0 until sc.length()).map { sc.getInt(it) }, Writes.shareCandidates(snap).map { it.index })
        }
        s.getJSONArray("squadWrites").forEachObj { c ->
            assertEquals(AdminMessage.parseFrom(B64.decode(c.getJSONObject("expect").getString("adminB64"))),
                Writes.squadWrite(c.getInt("index"), Squad(c.getString("name"), B64.decode(c.getString("keyBytes")))))
        }
    }

    @Test fun rulesVectors() {
        val r = load("rules.json")
        val k = r.getJSONObject("constants"); val ef = k.getJSONObject("EF")
        assertEquals(ef.getString("buildVersion"), Checker.BUILD_VERSION); assertEquals(ef.getString("floor"), Checker.FLOOR)
        assertEquals(ef.getInt("preset"), Checker.PRESET.number); assertEquals(ef.getInt("region"), Checker.REGION.number)
        assertEquals(ef.getString("forestChatKeyB64"), Checker.FOREST_CHAT_KEY_B64); assertEquals(ef.getJSONArray("publicNames").strings(), Checker.PUBLIC_NAMES)
        assertEquals(ef.getInt("publicPrecisionMax"), Checker.PUBLIC_PRECISION_MAX)
        assertEquals(k.getJSONArray("PUBLIC_NAMES").strings(), SquadRules.PUBLIC_NAMES); assertEquals(k.getInt("NAME_MAX_BYTES"), SquadRules.NAME_MAX_BYTES)
        assertEquals(k.getString("PLACEHOLDER_NAME"), SquadRules.PLACEHOLDER_NAME); assertEquals(k.getString("PLACEHOLDER_KEY_B64"), SquadRules.PLACEHOLDER_KEY_B64)
        assertEquals(k.getString("FOREST_CHAT_KEY_B64"), SquadRules.FOREST_CHAT_KEY_B64); assertEquals(k.getInt("FOREST_CHAT_PRECISION"), SquadRules.FOREST_CHAT_PRECISION)
        assertEquals(k.getString("URL_PREFIX"), SquadRules.URL_PREFIX)
        r.getJSONArray("classify").forEachObj { c -> assertEquals(c.toString(), c.getString("expect"), Checker.classify(channel(c.getJSONObject("channel")))) }
        r.getJSONArray("versions").forEachObj { c ->
            val v = if (c.isNull("version")) null else c.getString("version"); val e = c.getJSONObject("expect")
            val parsed = if (e.isNull("parsed")) null else e.getJSONArray("parsed").let { a -> (0 until a.length()).map { a.getInt(it) } }
            assertEquals(c.toString(), parsed, Checker.parseVersion(v))
            fun sign(b: String) = Checker.cmpVersion(v, b)?.let { Integer.signum(it) }
            fun want(key: String) = if (e.isNull(key)) null else e.getInt(key)
            assertEquals(c.toString(), listOf(want("vsBuild"), want("vsFloor"), want("vs3")), listOf(sign(Checker.BUILD_VERSION), sign(Checker.FLOOR), sign("3.0.0")))
            assertEquals(c.toString(), e.getBoolean("isEfBuild"), Checker.isEfBuild(v))
        }
        r.getJSONArray("wifi").forEachObj { c ->
            val s = snapshot(c.getJSONObject("snapshot")); val e = c.getJSONObject("expect")
            assertEquals(c.toString(), e.getBoolean("wifiSet") to e.getBoolean("noWifi"), Checker.wifiSet(s) to Checker.noWifi(s))
        }
    }

    private fun JSONArray.forEachObj(f: (JSONObject) -> Unit) { for (i in 0 until length()) f(getJSONObject(i)) }

    @Suppress("unused") private val keepImports = listOf(Config.getDefaultInstance(), ModuleConfig.getDefaultInstance())
}
