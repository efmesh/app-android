// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efmesh.app.model.BusyLevel
import com.efmesh.app.model.BusyStage
import com.efmesh.app.model.BusyView
import com.efmesh.app.model.BusyWords
import com.efmesh.app.ui.LocalPalette
import com.efmesh.app.ui.Palette
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/** A level's colour. Always shown with its word: colour is extra, never alone (spec/BUSY.md). */
fun busyColor(level: BusyLevel, p: Palette): Color = when (level) {
    BusyLevel.FEW -> p.secondary
    BusyLevel.QUIET -> p.good
    BusyLevel.NORMAL -> p.you
    BusyLevel.BUSY -> p.warn
    BusyLevel.PACKED -> p.bad
}

/** The level as a pill: a coloured dot and the word. */
@Composable
fun BusyPill(level: BusyLevel) {
    val p = LocalPalette.current
    val c = busyColor(level, p)
    Row(Modifier.clip(RoundedCornerShape(14.dp)).border(1.5.dp, c, RoundedCornerShape(14.dp)).padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(c)); Spacer(Modifier.width(6.dp))
        Text(level.words, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.text, maxLines = 1)
    }
}

/** "How busy are the stages?": the levels the phone worked out, or why there are none. Tap a stage to see it on the map. */
@Composable
fun BusyCard(view: BusyView, onStage: (BusyStage) -> Unit, onClose: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().heightIn(max = 460.dp).shadow(4.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(p.background)
        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(BusyWords.TITLE, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading() })
                Text(BusyWords.SUBTITLE, fontSize = 16.sp, color = p.secondary)
            }
            IconButton(onClose, Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = p.text) }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            when (view) {
                BusyView.NoStages -> Text(BusyWords.NO_STAGES, fontSize = 18.sp, color = p.text)
                BusyView.NotConnected -> Text(BusyWords.NOT_CONNECTED, fontSize = 18.sp, color = p.text)
                is BusyView.NothingHeard -> Text(BusyWords.nothingHeard(view.rule), fontSize = 18.sp, color = p.text)
                is BusyView.Levels -> {
                    view.carriedFrom?.let { Text(BusyWords.carried(it), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.text) }
                    if (view.oldData) Text(BusyWords.OLD_DATA, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.warn)
                    for ((stage, level) in view.report.levels) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { onStage(stage) }
                            .clearAndSetSemantics { contentDescription = BusyWords.row(stage.name, level) + ". Shows it on the map" }
                            .padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stage.name, fontSize = 18.sp, color = p.text, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(8.dp)); BusyPill(level)
                        }
                    }
                    if (view.report.levels.any { it.second == BusyLevel.FEW }) Text("Not sure: " + BusyWords.FEW_DETAIL, fontSize = 15.sp, color = p.secondary)
                    Text(BusyWords.footnote(view.rule), fontSize = 15.sp, color = p.secondary)
                    if (view.placeholder) Text(BusyWords.TUNING, fontSize = 15.sp, color = p.secondary)
                }
            }
        }
    }
}

/** The stage place card's lines: "How busy: Busy" and "About, from radios near you." */
@Composable
fun BusyPlaceLine(level: BusyLevel) {
    val p = LocalPalette.current
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("How busy:", fontSize = 17.sp, color = p.text); Spacer(Modifier.width(8.dp)); BusyPill(level)
        }
        Text(BusyWords.placeDetail(level), fontSize = 15.sp, color = p.secondary)
    }
}

const val BUSY_SOURCE = "busy"
const val BUSY_LAYER = "busy-level"

/** The levels as map labels under each stage (only while the card is open; empty otherwise). */
fun busyGeoJson(levels: List<Pair<BusyStage, BusyLevel>>, p: Palette): String {
    val fs = JSONArray()
    for ((s, l) in levels) fs.put(JSONObject().put("type", "Feature")
        .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(s.labelLon).put(s.labelLat)))
        .put("properties", JSONObject().put("label", l.words).put("color", String.format("#%06X", busyColor(l, p).toArgb() and 0xFFFFFF))))
    return JSONObject().put("type", "FeatureCollection").put("features", fs).toString()
}

/** The app's busy-label layer on top of the package's style: the level word in its colour, under the stage's own label. */
fun addBusyLayer(st: org.maplibre.android.maps.Style, night: Boolean) {
    st.addSource(GeoJsonSource(BUSY_SOURCE, busyGeoJson(emptyList(), Palette(night))))
    st.addLayer(SymbolLayer(BUSY_LAYER, BUSY_SOURCE).withProperties(
        PropertyFactory.textField(Expression.get("label")), PropertyFactory.textFont(arrayOf("NotoSans-Medium")), PropertyFactory.textSize(16f),
        PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP), PropertyFactory.textOffset(arrayOf(0f, 1.8f)), PropertyFactory.textAllowOverlap(true),
        PropertyFactory.textColor(Expression.toColor(Expression.get("color"))),
        PropertyFactory.textHaloColor((if (night) Color(0xFF0A0D0D) else Color.White).toArgb()), PropertyFactory.textHaloWidth(2.5f)))
}
