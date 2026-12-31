// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.Busy
import com.efmesh.app.model.BusyAreas
import com.efmesh.app.model.BusyLevel
import com.efmesh.app.model.BusyRadio
import com.efmesh.app.model.BusyView
import com.efmesh.app.model.BusyWords
import com.efmesh.core.radio.NodeEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.MeshProtos
import java.io.File

/** "How busy are the stages?" against the shared vectors (efmesh-app spec/vectors/busy.json) and the real map package. */
class BusyTest {
    private val specDir = File(System.getProperty("efmesh.specDir") ?: "../../efmesh-app/spec")
    private val mapDir = File(System.getProperty("efmesh.mapDir") ?: "../../efmesh-app/map/package")
    private val v = JSONObject(File(specDir, "vectors/busy.json").readText())
    private val areas = BusyAreas.parse(v.getJSONObject("busy"))

    @Test fun everySharedCaseGivesTheSameLevels() {
        val cs = v.getJSONArray("cases")
        assertTrue(cs.length() >= 25)
        for (i in 0 until cs.length()) {
            val c = cs.getJSONObject(i); val ns = c.getJSONArray("nodes")
            val radios = (0 until ns.length()).map { j -> val n = ns.getJSONObject(j)
                BusyRadio(if (n.isNull("lat")) null else n.getDouble("lat"), if (n.isNull("lon")) null else n.getDouble("lon"),
                    n.optInt("precisionBits"), if (n.isNull("heardMs")) null else n.getLong("heardMs"),
                    if (!n.has("positionMs") || n.isNull("positionMs")) null else n.getLong("positionMs"), n.optInt("role")) }
            val got = Busy.estimate(areas, radios, c.getLong("nowMs"))
            val want = c.getJSONObject("expect"); val ws = want.getJSONArray("stages")
            assertEquals(c.getString("name"), want.getBoolean("anyHeard"), got.anyHeard)
            assertEquals(c.getString("name"), (0 until ws.length()).map { ws.getJSONObject(it).let { s -> s.getString("id") to s.getString("level") } },
                got.levels.map { it.first.id to it.second.key })
        }
    }

    @Test fun marginsMatchTheSharedTable() {
        val ms = v.getJSONArray("margins")
        for (i in 0 until ms.length()) {
            val m = ms.getJSONObject(i)
            val got = Busy.marginM(m.getInt("precisionBits"), m.getDouble("lat"), areas.rule)
            if (m.isNull("marginM")) assertNull(m.toString(), got) else assertEquals(m.toString(), m.getDouble("marginM"), got!!, 0.01)
        }
    }

    @Test fun thePackageHasEveryStageOf2026And2027CarriesThemMarked() {
        val y26 = BusyAreas.parse(JSONObject(File(mapDir, "years/2026/busy.json").readText()))
        assertEquals(11, y26.stages.size)
        assertTrue(y26.placeholder)
        val placeIds = Samples.mapPackage.places.filter { it.kind == "stage" || it.kind == "stage_small" }.map { it.id }.toSet()
        assertEquals(placeIds, y26.stages.map { it.id }.toSet())
        assertEquals(y26, Samples.mapPackage.busy)
        assertTrue(!y26.carried)
        val y27 = BusyAreas.parse(JSONObject(File(mapDir, "years/2027/busy.json").readText()))
        assertEquals(y26.stages, y27.stages)
        assertEquals(2026, y27.stagesFrom); assertTrue(y27.carried)
        val crowd = busyCrowd(y27, mapOf("2026-tripolee" to 30), Samples.NOW)
        assertEquals(2026, (BusyView.of(y27, crowd, true, Samples.NOW) as BusyView.Levels).carriedFrom)
        assertEquals(null, (BusyView.of(y26, crowd, true, Samples.NOW) as BusyView.Levels).carriedFrom)
    }

    @Test fun nodeListEntriesUseTheirLatestHeardTimeRoleAndPrecision() {
        val pos = MeshProtos.Position.newBuilder().setLatitudeI(435200000).setLongitudeI(-863700000).setPrecisionBits(19).build()
        val user = MeshProtos.User.newBuilder().setRoleValue(2).build()
        val r = Busy.radioOf(NodeEntry(1, user, pos, null, positionTimeMs = 5_000, lastHeardMs = 3_000))
        assertEquals(BusyRadio(43.52, -86.37, 19, 5_000, 5_000, 2), r)
        // Heard since (telemetry): the later time is heard, the position keeps its own age.
        assertEquals(BusyRadio(43.52, -86.37, 19, 9_000, 5_000, 2), Busy.radioOf(NodeEntry(1, user, pos, null, positionTimeMs = 5_000, lastHeardMs = 9_000)))
        assertEquals(null, Busy.radioOf(NodeEntry(2)).heardMs)
    }

    @Test fun theCardSaysWhyWhenThereAreNoLevels() {
        assertEquals(BusyView.NoStages, BusyView.of(null, emptyList(), true, 0))
        assertEquals(BusyView.NoStages, BusyView.of(areas.copy(stages = emptyList()), emptyList(), true, 0))
        assertEquals(BusyView.NotConnected, BusyView.of(areas, emptyList(), false, 0))
        assertEquals(BusyView.NothingHeard(areas.rule), BusyView.of(areas, emptyList(), true, 0))
        val crowd = busyCrowd(areas, mapOf("t-square" to 30), Samples.NOW)
        val lv = BusyView.of(areas, crowd, false, Samples.NOW) as BusyView.Levels
        assertTrue(lv.oldData)
        assertEquals(BusyLevel.BUSY, lv.report.levelOf("t-square"))
        assertEquals(BusyLevel.FEW, lv.report.levelOf("t-little"))
    }

    @Test fun wordsAreTheSharedOnes() {
        val md = File(specDir, "BUSY.md").readText()
        val words = listOf(BusyWords.BUTTON, BusyWords.BUTTON_SPOKEN, BusyWords.TITLE, BusyWords.SUBTITLE, BusyWords.footnote(areas.rule), BusyWords.TUNING,
            BusyWords.NO_STAGES, BusyWords.carried(2026), BusyWords.NOT_CONNECTED, BusyWords.nothingHeard(areas.rule), BusyWords.OLD_DATA, BusyWords.FEW_DETAIL, BusyWords.PLACE_ABOUT) +
            BusyLevel.entries.map { it.words }
        for (w in words) assertTrue("not in spec/BUSY.md: $w", md.contains(w))
    }

    @Test fun theReportHoldsLevelsOnlyNeverWhoOrHowMany() {
        val crowd = busyCrowd(areas, mapOf("t-square" to 12), Samples.NOW)
        val r = Busy.estimateNodes(areas, crowd, Samples.NOW)
        assertEquals(listOf("anyHeard", "levels"), com.efmesh.app.model.BusyReport::class.java.declaredFields.map { it.name }.filter { !it.startsWith("$") }.sorted())
        val text = r.toString()
        assertTrue(text, crowd.none { text.contains(it.name) || text.contains(NodeEntry.idString(it.num)) })
    }

    companion object {
        /** [count] radios at the middle of each stage's area (exact positions, heard a minute ago): fixtures for tests and screenshots. */
        fun busyCrowd(areas: BusyAreas, count: Map<String, Int>, now: Long): List<NodeEntry> {
            var num = 0x50000001
            return areas.stages.flatMap { s ->
                val lat = s.area.dropLast(1).map { it.second }.average(); val lon = s.area.dropLast(1).map { it.first }.average()
                List(count[s.id] ?: 0) { i -> NodeEntry(num++, Samples.user(num, "Radio $i", "R$i"),
                    MeshProtos.Position.newBuilder().setLatitudeI(((lat + i * 1e-6) * 1e7).toInt()).setLongitudeI((lon * 1e7).toInt()).setPrecisionBits(32).build(),
                    null, now - 60_000, now - 60_000) }
            }
        }
    }
}
