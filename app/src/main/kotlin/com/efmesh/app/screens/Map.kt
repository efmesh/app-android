// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.screens

import android.annotation.SuppressLint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import com.efmesh.app.ui.LiveAnnouncer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.efmesh.app.model.LayerChip
import com.efmesh.app.model.MapLayers
import com.efmesh.app.model.MapPackage
import com.efmesh.app.model.MapShape
import com.efmesh.app.model.Place
import com.efmesh.app.model.PlainWords
import com.efmesh.app.model.searchPlaces
import com.efmesh.app.ui.LocalPalette
import com.efmesh.core.radio.NodeEntry
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.abs

/** What the map shows of people: you (phone GPS) and squad members (exact, from the squad channel). */
/** [accuracyM]: the phone's GPS accuracy, drawn as a faint circle round you when it is wider than the dot (UX F28). */
/** [meet]: the squad's current meeting point ("Meet here"), drawn as a pin. */
data class MapPeople(val you: Pair<Double, Double>?, val squad: List<NodeEntry>, val nowMs: Long, val accuracyM: Double? = null,
                     val meet: com.efmesh.app.model.ActiveMeet? = null,
                     /** A meeting point waiting on the confirm sheet: drawn as the pin with a "?" so you see where it would go. */
                     val pendingMeet: com.efmesh.app.model.MeetPoint? = null,
                     /** Stage busy levels drawn as labels under the stages (only while the How busy card is open). */
                     val busy: List<Pair<com.efmesh.app.model.BusyStage, com.efmesh.app.model.BusyLevel>> = emptyList()) {
    /** The circle is worth drawing (and explaining) only when it is wider than the dot. */
    val showAccuracy: Boolean get() = you != null && (accuracyM ?: 0.0) > ACCURACY_MIN_M
}

/** The radio's state as a dot in the map's search bar: [words] for TalkBack ("Connected to your radio (9f2a)"). */
data class RadioDot(val words: String, val onClick: () -> Unit)

/** Below this the circle hides under the dot. */
const val ACCURACY_MIN_M = 15.0

/** The one caption the map package asks for when the circle is drawn (map/INTEGRATION.md 4). */
const val ACCURACY_CAPTION = "You are somewhere in this circle."
/** The caption with its size, so the circle is explained once, in one place (UX-4 W4-15). */
fun accuracyCaption(meters: Double?) = if (meters == null) ACCURACY_CAPTION else "You are somewhere in this circle (about ${PlainWords.distance(meters)})."

/** Everything the Map tab needs that isn't the radio. */
data class MapInputs(val styleJson: String?, val places: List<Place>, val year: String, val attribution: String,
                     val center: Pair<Double, Double>, val zoom: Double, val boundsWsen: List<Double>,
                     val shapes: List<MapShape> = emptyList(), val minZoom: Double = 12.0, val maxZoom: Double = 19.0, val demo: Boolean = false,
                     val busy: com.efmesh.app.model.BusyAreas? = null) {
    companion object {
        fun of(pkg: MapPackage?, night: Boolean, demo: Boolean = false) = if (pkg == null)
            MapInputs(null, emptyList(), "", "", 43.5205 to -86.3665, 14.6, listOf(-86.395, 43.508, -86.34, 43.556), demo = demo)
        else MapInputs(if (night) pkg.styleNight else pkg.styleDay, pkg.places, pkg.year, pkg.attribution, pkg.center, pkg.zoom, pkg.boundsWsen,
            pkg.shapes, pkg.minZoom, pkg.maxZoom, demo, pkg.busy)
    }
}

const val STALE_MS = 15 * 60_000L

fun squadColor(num: Int) = Math.floorMod(num, 5)

/**
 * What TalkBack says for the map itself (a picture it can't explore): which map, where you are, who of the squad is
 * on it and how old their spot is, and where the same things can be reached without the map.
 */
fun mapSummary(inputs: MapInputs, people: MapPeople, hidden: Set<String>): String {
    val parts = mutableListOf(if (inputs.year.isNotEmpty()) "Festival map, ${inputs.year} layout." else "Festival map.")
    parts += if (people.you != null) "You are on the map." else "Your location isn't on the map."
    val placed = people.squad.filter { it.latitude != null && it.longitude != null }
    val noSpot = people.squad.filter { it.latitude == null || it.longitude == null }
    when {
        people.squad.isEmpty() -> Unit
        MapLayers.SQUAD in hidden -> parts += "Your squad is hidden on the map."
        placed.isNotEmpty() -> parts += (if (placed.size == 1) "1 friend on the map: " else "${placed.size} friends on the map: ") +
            placed.joinToString(", ") { n -> "${n.name}, ${PlainWords.ago(n.positionTimeMs ?: n.lastHeardMs, people.nowMs)}" + if (isStale(n, people.nowMs)) ", may have moved" else "" } + "."
    }
    if (noSpot.isNotEmpty()) parts += "No location yet from ${noSpot.joinToString(", ") { it.name }}."
    people.meet?.let { parts += "Meeting point: ${it.words}, from ${it.fromName}, ${PlainWords.ago(it.message.timeMs, people.nowMs)}." }
    parts += "Find places with the search box or Nearest below; your squad is also on the Squad tab."
    return parts.joinToString(" ")
}

/** GeoJSON for the style's live "squad" source (map/INTEGRATION.md). */
fun squadGeoJson(people: MapPeople): String {
    val fs = JSONArray()
    for (n in people.squad) {
        val lat = n.latitude ?: continue; val lon = n.longitude ?: continue
        fs.put(JSONObject().put("type", "Feature").put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(lon).put(lat)))
            .put("properties", JSONObject().put("name", n.name).put("initial", n.name.take(1).uppercase()).put("color", squadColor(n.num))
                .put("age_text", PlainWords.ago(n.positionTimeMs ?: n.lastHeardMs, people.nowMs))
                .put("stale", isStale(n, people.nowMs))))
    }
    return JSONObject().put("type", "FeatureCollection").put("features", fs).toString()
}

fun youGeoJson(you: Pair<Double, Double>?, accuracyM: Double? = null): String {
    val fs = JSONArray()
    // The accuracy circle first (role "accuracy", the style tints it), as a 48-point polygon in metres.
    if (you != null && accuracyM != null && accuracyM > ACCURACY_MIN_M) {
        val ring = JSONArray()
        val dLat = accuracyM / 111_320.0; val dLon = dLat / Math.cos(Math.toRadians(you.first))
        for (i in 0..48) { val a = 2 * Math.PI * (i % 48) / 48; ring.put(JSONArray().put(you.second + dLon * Math.sin(a)).put(you.first + dLat * Math.cos(a))) }
        fs.put(JSONObject().put("type", "Feature").put("geometry", JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(ring)))
            .put("properties", JSONObject().put("role", "accuracy")))
    }
    if (you != null) fs.put(JSONObject().put("type", "Feature").put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(you.second).put(you.first)))
        .put("properties", JSONObject().put("role", "position")))
    return JSONObject().put("type", "FeatureCollection").put("features", fs).toString()
}

/**
 * Map tab: offline venue map, you + squad, layer chips, search by name, tap a place for a card,
 * and which year the map is for. Works with no radio connected.
 */
@Composable
fun MapTab(inputs: MapInputs, people: MapPeople, hidden: Set<String>, onToggle: (String) -> Unit, onFriend: (NodeEntry) -> Unit,
           initialQuery: String = "", initialLayersOpen: Boolean = false, initialSelected: Place? = null, initialFriend: NodeEntry? = null, findFriend: NodeEntry? = null,
           heading: Double? = null, locationAllowed: Boolean = true, onAskLocation: () -> Unit = {}, initialNoFix: Boolean = false,
           locationDeniedForGood: Boolean = false, onOpenSettings: () -> Unit = {},
           /** "Meet here": the squad's name (null = no squad, so no Meet here), whether a text can go out now, and what to do. */
           squadName: String? = null, canSendMeet: Boolean = false, onSendMeet: (com.efmesh.app.model.MeetPoint) -> Unit = {}, onMeetDone: (String) -> Unit = {},
           /** Bumped by "Find" on a meet bubble: open the meeting point's card and move the map there. */
           findMeet: Int = 0,
           initialMeetAsk: MeetAsk? = null, initialMeetNote: String = "", initialMeetOpen: Boolean = false, initialYouOpen: Boolean = false,
           /** The radio pill, as on the other tabs (PARITY-REVIEW X6: the map is the home tab, so the connection state belongs here). */
           pill: (@Composable () -> Unit)? = null,
           /**
            * Radio connected and all well: a green dot in the search bar instead of the pill (tap = the same radio sheet), so the
            * full pill shows only when something is wrong (UX-4 W4-3, "map controls less busy").
            */
           radioDot: RadioDot? = null,
           /**
            * "How busy are the stages?" (efmesh-app spec/BUSY.md): works the levels out from the radios the phone already
            * hears. Called only while the card or a stage's place card is open, and again each minute; null = no button.
            */
           busyOf: (() -> com.efmesh.app.model.BusyView)? = null, initialBusyOpen: Boolean = false) {
    val p = LocalPalette.current
    var query by remember { mutableStateOf(initialQuery) }
    var layersOpen by remember { mutableStateOf(initialLayersOpen) }
    var selected by remember { mutableStateOf(initialSelected) }
    var focus by remember { mutableStateOf<Place?>(null) }
    var friend by remember { mutableStateOf(initialFriend) }
    // Nearest tapped with no location fix: say so instead of measuring from the map centre (UX-2 N04).
    var noFix by remember { mutableStateOf(initialNoFix) }
    // Which Nearest button it was, for "Show them on the map" when there is no location (UX-3 NEW-8).
    var noFixCats by remember { mutableStateOf(com.efmesh.app.model.NEAREST.first().second) }
    var fitAll by remember { mutableStateOf<List<Place>?>(null) }
    // F28: the circle round you is explained once, until closed.
    var captionClosed by remember { mutableStateOf(false) }
    var infoOpen by remember { mutableStateOf(false) }
    // Large text (font 130% and up): keep the map visible (UX-2 N16): Nearest on one line, the squad strip folded.
    val bigText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f
    var stripOpen by remember { mutableStateOf(false) }
    // Meet here: the confirm sheet (where + note), the meeting point's card, your own dot's card.
    var ask by remember { mutableStateOf(initialMeetAsk) }
    var note by remember { mutableStateOf(initialMeetNote) }
    var meetOpen by remember { mutableStateOf(initialMeetOpen) }
    var youOpen by remember { mutableStateOf(initialYouOpen) }
    var busyOpen by remember { mutableStateOf(initialBusyOpen) }
    fun closeCards() { selected = null; friend = null; ask = null; meetOpen = false; youOpen = false; noFix = false; busyOpen = false }
    // On demand only: worked out while the card (or a stage's card) is open, again every minute. Nothing is sent.
    val stageSelected = selected?.kind == "stage" || selected?.kind == "stage_small"
    var busyTick by remember { mutableStateOf(0) }
    LaunchedEffect(busyOpen || stageSelected) { while (busyOpen || stageSelected) { kotlinx.coroutines.delay(60_000); busyTick++ } }
    val busyView = busyTick.let { if (busyOf != null && (busyOpen || stageSelected)) busyOf() else null }
    // On the map only the levels it could tell: a "Not sure" under every quiet corner would bury the stage names (the list has them all).
    val busyLabels = (busyView as? com.efmesh.app.model.BusyView.Levels)?.takeIf { busyOpen }?.report?.levels?.filter { it.second != com.efmesh.app.model.BusyLevel.FEW } ?: emptyList()
    fun askMeet(a: MeetAsk) { if (squadName == null) return; closeCards(); note = ""; ask = a }
    val meet = people.meet
    val drawn = people.copy(pendingMeet = ask?.let { com.efmesh.app.model.MeetPoint(it.lat, it.lon, it.place) }, busy = busyLabels)
    LaunchedEffect(findMeet) { if (findMeet > 0) meet?.let { m -> closeCards(); meetOpen = true; focus = Place("meet", m.words, "meet", m.point.lat, m.point.lon) } }
    LaunchedEffect(people.you != null) { if (people.you != null) noFix = false }
    // "Find" from the Squad tab: open that friend's card and move the map to them.
    LaunchedEffect(findFriend) { findFriend?.let { f -> friend = f; selected = null
        val la = f.latitude; val lo = f.longitude; if (la != null && lo != null) focus = Place(NodeEntry.idString(f.num), f.name, "squad", la, lo) } }
    Box(Modifier.fillMaxSize().background(p.background)) {
        // The map is one summary for TalkBack (and the tab's heading); places and friends are reached through search,
        // Nearest and the squad strip below, which come after it in reading order.
        val summary = mapSummary(inputs, people, hidden)
        val you = people.you
        Box(Modifier.fillMaxSize().clearAndSetSemantics { contentDescription = summary; heading()
            // Long-press and tapping your dot can't be done with TalkBack: the same as an action on the map.
            if (squadName != null && you != null) customActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction("Meet here: send your squad where you are") {
                askMeet(MeetAsk(you.first, you.second, com.efmesh.app.model.Meet.nearestName(inputs.places, you.first, you.second))); true })
        }) {
            if (LocalInspectionMode.current || inputs.styleJson == null) MapPreview(inputs, drawn, hidden)
            else VenueMap(inputs, drawn, hidden, focus, onTapPlace = { closeCards(); selected = it }, fitAll = fitAll,
                onLongPress = { la, lo -> askMeet(MeetAsk(la, lo, com.efmesh.app.model.Meet.nearestName(inputs.places, la, lo))) },
                onTapMeet = { closeCards(); meetOpen = true }, onTapYou = { closeCards(); youOpen = true })
        }

        val cardOpen = selected != null || friend != null || ask != null || (meetOpen && meet != null) || youOpen || busyOpen
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("Stage, camping, water…", fontSize = 18.sp) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = p.secondary) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }, Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "Clear search", tint = p.text) }
                        else if (radioDot != null) IconButton(radioDot.onClick, Modifier.size(48.dp).semantics { contentDescription = "${radioDot.words}. Opens your radio" }) {
                            Box(Modifier.size(14.dp).clip(CircleShape).background(p.good)) } },
                    colors = fieldColors(), shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).shadow(3.dp, RoundedCornerShape(28.dp)).background(p.background, RoundedCornerShape(28.dp)))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.heightIn(min = 56.dp).widthIn(min = 56.dp).shadow(3.dp, RoundedCornerShape(28.dp)).clip(RoundedCornerShape(28.dp))
                    .background(if (layersOpen) p.accent else p.background)
                    .clickable(role = Role.Button) { layersOpen = !layersOpen }.semantics { contentDescription = if (layersOpen) "Hide the list of kinds of places" else "Show or hide kinds of places" }
                    .padding(horizontal = 8.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(Icons.AutoMirrored.Filled.List, contentDescription = null, tint = if (layersOpen) p.onAccent else p.text)
                    Text("Show", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (layersOpen) p.onAccent else p.text)
                }
            }
            if (pill != null && radioDot == null && query.isBlank() && !layersOpen) Box(Modifier.shadow(3.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp))) { pill() }
            val results = searchPlaces(inputs.places, query, people.you)
            // Scrolls when the rows don't fit (large text): never squeezed to nothing.
            if (query.isNotBlank()) Box(Modifier.weight(1f, fill = false)) {
                val rows = com.efmesh.app.model.groupResults(results).take(6)
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.background).verticalScroll(rememberScrollState())) {
                if (results.isEmpty()) Text("No place called \"$query\" on the map.", fontSize = 17.sp, color = p.secondary,
                    modifier = Modifier.padding(16.dp).semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
                rows.forEach { row -> val r = row.place
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { selected = r; focus = r; query = "" }.padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Place, contentDescription = null, tint = p.accent); Spacer(Modifier.width(12.dp))
                        Column { Text(r.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = p.text); Text(searchLine(row, people.you), fontSize = 15.sp, color = p.secondary) }
                    }
                }
                }
                // Said as the list changes while typing ("3 places found"); the empty line is said by itself.
                LiveAnnouncer(if (rows.isEmpty()) null else if (rows.size == 1) "1 place found" else "${rows.size} places found")
            }
            if (layersOpen) LayerChips(hidden, onToggle)
            // At large text an open card needs the room; Nearest comes back when it closes (UX-4 W4-3).
            else if (query.isBlank() && !(bigText && (cardOpen || noFix))) NearestRow(oneLine = bigText,
                onBusy = if (busyOf != null) ({ closeCards(); busyOpen = true
                    // Bring the stages into view behind the card.
                    inputs.busy?.stages?.takeIf { it.isNotEmpty() }?.let { st -> fitAll = st.map { Place(it.id, it.name, it.kind, it.labelLat, it.labelLon) } } }) else null) { cats ->
                val from = people.you
                if (from == null) { noFix = true; noFixCats = cats; selected = null; friend = null }
                else com.efmesh.app.model.nearestPlace(inputs.places, cats, from)?.let { selected = it; focus = it; noFix = false }
            }
        }

        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().imePadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Year and credits behind one (i) button, as on the iPhone (UX F27, Y18): nothing sits on friends' labels.
            // While searching, neither it nor the squad strip covers the results (large text fills the screen with them).
            // Hidden while a card is open: at large text the card pushed them up onto the Nearest chips (UX-4 W4-3).
            if (query.isBlank() && !cardOpen && !noFix) Row(verticalAlignment = Alignment.Bottom) {
                if (infoOpen) Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(p.background.copy(alpha = 0.95f)).padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(if (inputs.demo) "Demo · map: ${inputs.year} layout" else "Map: ${inputs.year} layout", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                    Text("© OpenStreetMap contributors", fontSize = 14.sp, color = p.secondary)
                } else Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                // Center on me (PARITY-REVIEW X5, as iOS); with no fix yet it says why, as Nearest does.
                Box(Modifier.size(48.dp).shadow(2.dp, CircleShape).clip(CircleShape).background(p.background).clickable(role = Role.Button) {
                        val y = people.you
                        if (y == null) { closeCards(); noFix = true } else { closeCards(); focus = Place("you", "You", "you", y.first, y.second) }
                    }.semantics { contentDescription = "Center on me" }, contentAlignment = Alignment.Center) { CenterOnMeIcon(p.you) }
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(48.dp).shadow(2.dp, CircleShape).clip(CircleShape).background(if (infoOpen) p.accent else p.background).clickable(role = Role.Button) { infoOpen = !infoOpen }
                    .semantics { contentDescription = if (infoOpen) "Hide map year and credits" else "Map year and credits" }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Info, contentDescription = null, tint = if (infoOpen) p.onAccent else p.text)
                }
            }
            if (people.showAccuracy && !captionClosed && !noFix && !cardOpen) Row(Modifier.clip(RoundedCornerShape(12.dp))
                .background(p.background.copy(alpha = 0.95f)).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(p.you.copy(alpha = 0.35f)))
                Spacer(Modifier.width(8.dp))
                Text(accuracyCaption(people.accuracyM), fontSize = 15.sp, color = p.text, modifier = Modifier.weight(1f, fill = false))
                IconButton({ captionClosed = true }, Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = p.text) }
            }
            if (noFix && !cardOpen) NoFixCard(locationAllowed, onAskLocation, deniedForGood = locationDeniedForGood, onOpenSettings = onOpenSettings,
                onShowAll = {
                    val all = inputs.places.filter { it.kind in noFixCats }
                    all.map { it.group }.toSet().filter { it in hidden }.forEach(onToggle)
                    fitAll = all; noFix = false
                }) { noFix = false }
            val a = ask
            if (a != null && squadName != null) MeetSheet(squadName, a, note, { note = it }, canSendMeet,
                onSend = { onSendMeet(com.efmesh.app.model.MeetPoint(a.lat, a.lon, a.place, note)); closeCards(); meetOpen = true }, onClose = { ask = null })
            else if (meetOpen && meet != null) MeetCard(meet, people.you, people.nowMs, heading, onDone = { onMeetDone(meet.key); meetOpen = false }, onClose = { meetOpen = false })
            else if (youOpen && you != null) YouCard(people.accuracyM, onMeet = if (squadName != null) ({
                askMeet(MeetAsk(you.first, you.second, com.efmesh.app.model.Meet.nearestName(inputs.places, you.first, you.second))) }) else null) { youOpen = false }
            if (busyOpen && busyView != null) BusyCard(busyView, onStage = { st ->
                val pl = inputs.places.find { it.id == st.id } ?: Place(st.id, st.name, st.kind, st.labelLat, st.labelLon)
                busyOpen = false; selected = pl; focus = pl
            }) { busyOpen = false }
            selected?.takeIf { ask == null }?.let { s -> PlaceCard(s, onClose = { selected = null }, you = people.you, heading = heading,
                busy = (busyView as? com.efmesh.app.model.BusyView.Levels)?.report?.levelOf(s.id),
                onMeet = if (squadName != null) ({ askMeet(MeetAsk(s.lat, s.lon, s.name)) }) else null) }
            friend?.takeIf { selected == null && ask == null }?.let { f ->
                FriendCard(f, people, heading = heading, onMessage = { onFriend(f) }, onFind = {
                    val la = f.latitude; val lo = f.longitude
                    if (la != null && lo != null) focus = Place(NodeEntry.idString(f.num), f.name, "squad", la, lo)
                }, onClose = { friend = null })
            }
            if (!cardOpen && !noFix && people.squad.isNotEmpty() && query.isBlank()) {
                if (!bigText || stripOpen) SquadStrip(people) { friend = it; stripOpen = false }
                else Box(Modifier.heightIn(min = 48.dp).shadow(3.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)).background(p.background)
                    .clickable(role = Role.Button) { stripOpen = true }.semantics { contentDescription = "Squad, ${people.squad.size}. Shows your friends" }
                    .padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    Text("Squad (${people.squad.size})", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
/** A crosshair round a dot (the "my location" sign; the core icon set has none). */
@Composable
fun CenterOnMeIcon(color: androidx.compose.ui.graphics.Color) {
    androidx.compose.foundation.Canvas(Modifier.size(24.dp)) {
        val c = center; val r = size.minDimension / 2
        drawCircle(color, radius = r * 0.55f, center = c, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
        drawCircle(color, radius = r * 0.22f, center = c)
        val t = 2.dp.toPx()
        drawLine(color, Offset(c.x, 0f), Offset(c.x, r * 0.4f), t); drawLine(color, Offset(c.x, size.height), Offset(c.x, size.height - r * 0.4f), t)
        drawLine(color, Offset(0f, c.y), Offset(r * 0.4f, c.y), t); drawLine(color, Offset(size.width, c.y), Offset(size.width - r * 0.4f, c.y), t)
    }
}

@Composable
fun LayerChips(hidden: Set<String>, onToggle: (String) -> Unit) {
    val p = LocalPalette.current
    // Wraps onto more lines instead of scrolling off the edge; on/off shown by a check and a filled chip, not colour alone (UX F24, F25).
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.background.copy(alpha = 0.92f)).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (c in MapLayers.CHIPS) {
            val on = c.key !in hidden
            FilterChip(on, { onToggle(c.key) }, { Text(c.label, fontSize = 17.sp) }, Modifier.heightIn(min = 48.dp).semantics { stateDescription = if (on) "shown" else "hidden" },
                leadingIcon = if (on) ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
                shape = RoundedCornerShape(24.dp),
                colors = FilterChipDefaults.filterChipColors(containerColor = p.background, labelColor = p.text, selectedContainerColor = p.accent, selectedLabelColor = p.onAccent,
                    selectedLeadingIconColor = p.onAccent))
        }
    }
}

/** "Nearest: Water · Toilets · Medical": one tap opens the closest one with distance and an arrow (UX F24). */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun NearestRow(oneLine: Boolean = false, onBusy: (() -> Unit)? = null, onPick: (Set<String>) -> Unit) {
    val p = LocalPalette.current
    val items: @Composable () -> Unit = {
        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text("Nearest:", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = p.text,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(p.background.copy(alpha = 0.85f)).padding(horizontal = 6.dp, vertical = 2.dp))
        }
        for ((label, cats) in com.efmesh.app.model.NEAREST)
            Box(Modifier.heightIn(min = 48.dp).widthIn(min = 64.dp).shadow(2.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)).background(p.background)
                .clickable(role = Role.Button) { onPick(cats) }.semantics { contentDescription = "Nearest ${label.lowercase()}" }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.text, maxLines = 1)
            }
        // Not a Nearest kind: the stages' busy levels, worked out on the phone (spec/BUSY.md).
        if (onBusy != null) Box(Modifier.heightIn(min = 48.dp).widthIn(min = 64.dp).shadow(2.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)).background(p.background)
            .clickable(role = Role.Button) { onBusy() }.semantics { contentDescription = com.efmesh.app.model.BusyWords.BUTTON_SPOKEN }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(com.efmesh.app.model.BusyWords.BUTTON, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.accent, maxLines = 1)
        }
    }
    // Wraps instead of cutting words off (UX F41); at large text one line that scrolls sideways, so the map stays visible (UX-2 N16).
    if (oneLine) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { items() }
    else androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { items() }
}

@Composable
fun PlaceCard(place: Place, onClose: () -> Unit, you: Pair<Double, Double>? = null, heading: Double? = null, busy: com.efmesh.app.model.BusyLevel? = null,
              onMeet: (() -> Unit)? = null) {
    val p = LocalPalette.current
    val db = you?.let { distanceAndBearing(it, place.lat to place.lon) }
    val words = listOfNotNull(place.name, place.kindWords, db?.let { wayWords(it.first, it.second, heading).replace(" · ", ", ") },
        if (place.approximate) "Approximate spot" else null).joinToString(". ")
    Column(Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(p.background).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // The words and the arrow are one TalkBack stop; Close stays its own.
        Row(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = words }, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Place, contentDescription = null, tint = p.accent, modifier = Modifier.size(32.dp)); Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(place.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = p.text)
            Text(place.kindWords, fontSize = 17.sp, color = p.secondary)
            if (db != null) Text(wayWords(db.first, db.second, heading), fontSize = 17.sp, color = p.text)
            if (place.approximate) Text("Approximate spot", fontSize = 15.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, color = p.secondary)
        }
        if (db != null) WayArrow(db.second, heading)
        }
        IconButton(onClose, Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = p.text) }
    }
    if (busy != null) BusyPlaceLine(busy)
    if (onMeet != null) com.efmesh.app.ui.BigButton("Meet here", style = com.efmesh.app.ui.ButtonStyle.SECONDARY,
        description = "Meet here: send your squad ${place.name}", onClick = onMeet)
    }
}

/** Nearest with no location: nothing to measure from, so ask for location instead of guessing (UX-2 N04). */
@Composable
fun NoFixCard(locationAllowed: Boolean, onAskLocation: () -> Unit, deniedForGood: Boolean = false, onOpenSettings: () -> Unit = {}, onShowAll: (() -> Unit)? = null,
              onClose: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(p.background).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.LocationOn, contentDescription = null, tint = p.you, modifier = Modifier.size(32.dp)); Spacer(Modifier.width(12.dp))
            Text(when {
                    locationAllowed -> "Finding where you are… Step into the open if it takes long."
                    deniedForGood -> "Location is off for EF Mesh. Turn it on in Settings to find the nearest."
                    else -> "Turn on location to find the nearest."
                },
                fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.weight(1f).semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
            IconButton(onClose, Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = p.text) }
        }
        // Denied for good: the phone won't ask again, so go to Settings; and show all of them instead (UX-3 NEW-8).
        if (!locationAllowed) com.efmesh.app.ui.BigButton(if (deniedForGood) "Open Settings" else "Turn on location", Icons.Filled.LocationOn,
            onClick = if (deniedForGood) onOpenSettings else onAskLocation)
        if (onShowAll != null) com.efmesh.app.ui.BigButton("Show them on the map", style = com.efmesh.app.ui.ButtonStyle.SECONDARY, onClick = onShowAll)
    }
}

/** How to read the arrow: it follows the phone when there is a compass, else it is drawn from map north. */
fun arrowWords(heading: Double?) = if (heading != null) "arrow points the way to go" else "top of the map is north"

/**
 * Distance and way in words: "0.3 mi · arrow points the way to go" with a compass; without one the direction is in the
 * text, "0.3 mi north-east · top of the map is north" (UX-4 W4-6: nobody knows which way map north is at 1 a.m.).
 */
fun wayWords(meters: Double, bearing: Double, heading: Double?) =
    if (heading != null) "${PlainWords.distance(meters)} · ${arrowWords(heading)}" else "${PlainWords.distance(meters)} ${compassWord(bearing)} · ${arrowWords(null)}"

/** Which way to turn the arrow on screen: the bearing seen from the phone's heading, or from map north. */
fun arrowAngle(bearing: Double, heading: Double?) = ((bearing - (heading ?: 0.0)) % 360 + 360) % 360

/** An arrow towards a place or friend (UX-2 N05): turns with the phone when it has a compass. */
@Composable
fun WayArrow(bearing: Double, heading: Double?) {
    val p = LocalPalette.current
    val angle = arrowAngle(bearing, heading)
    Canvas(Modifier.size(48.dp).semantics { contentDescription = if (heading != null) "Arrow points the way to go" else "Arrow points ${compassWord(bearing)}, top of the map is north" }) {
        val c = Offset(size.width / 2, size.height / 2); val r = size.minDimension / 2 * 0.9f
        val a = Math.toRadians(angle)
        fun at(rad: Double, len: Float) = Offset(c.x + (len * Math.sin(rad)).toFloat(), c.y - (len * Math.cos(rad)).toFloat())
        drawCircle(p.hairline, r, c, style = Stroke(3f))
        val tip = at(a, r * 0.85f); val tail = at(a + Math.PI, r * 0.6f)
        drawLine(p.accent, tail, tip, strokeWidth = 8f)
        val head = androidx.compose.ui.graphics.Path().apply {
            moveTo(tip.x, tip.y); at(a + Math.toRadians(150.0), r * 0.45f).let { val o = Offset(tip.x + it.x - c.x, tip.y + it.y - c.y); lineTo(o.x, o.y) }
            at(a - Math.toRadians(150.0), r * 0.45f).let { val o = Offset(tip.x + it.x - c.x, tip.y + it.y - c.y); lineTo(o.x, o.y) }; close()
        }
        drawPath(head, p.accent)
    }
}

/** "Water station · 210 ft": names repeat, so distance tells same-name places apart (the card adds the arrow). */
fun placeLine(pl: Place, you: Pair<Double, Double>?): String {
    if (you == null) return pl.kindWords
    val (d, _) = distanceAndBearing(you, pl.lat to pl.lon)
    return "${pl.kindWords} · ${PlainWords.distance(d)}"
}

/** A search row's second line: "Water · nearest 210 ft (6 more)" when the name repeats, else [placeLine]. */
fun searchLine(row: com.efmesh.app.model.SearchRow, you: Pair<Double, Double>?): String {
    if (row.more == 0) return placeLine(row.place, you)
    val pl = row.place
    if (you == null) return "${pl.kindWords} · ${row.more + 1} on the map"
    val (d, _) = distanceAndBearing(you, pl.lat to pl.lon)
    return "${pl.kindWords} · nearest ${PlainWords.distance(d)} (${row.more} more)"
}

/** Straight-line distance in metres and compass bearing in degrees (good enough inside a festival). */
fun distanceAndBearing(from: Pair<Double, Double>, to: Pair<Double, Double>): Pair<Double, Double> {
    val r = 6_371_000.0
    val la1 = Math.toRadians(from.first); val la2 = Math.toRadians(to.first)
    val dLa = la2 - la1; val dLo = Math.toRadians(to.second - from.second)
    val a = Math.sin(dLa / 2).let { it * it } + Math.cos(la1) * Math.cos(la2) * Math.sin(dLo / 2).let { it * it }
    val d = 2 * r * Math.asin(Math.sqrt(a))
    val y = Math.sin(dLo) * Math.cos(la2); val x = Math.cos(la1) * Math.sin(la2) - Math.sin(la1) * Math.cos(la2) * Math.cos(dLo)
    return d to ((Math.toDegrees(Math.atan2(y, x)) + 360) % 360)
}

fun compassWord(deg: Double) = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")[((deg + 22.5) / 45).toInt() % 8]

/** Tap a friend: how far, an arrow the way to go, when we last heard; Message or Find. */
/**
 * The friend card's lines (PARITY-REVIEW S39, S40): distance and arrow (only with the phone's own fix), "Last heard 2 min
 * ago" as on the Squad tab, and once their spot is older than [STALE_MS], "This spot is 37 min old. They may have moved."
 * Without a fix on the phone only the distance goes; their spot's age still shows.
 */
fun friendCardLines(n: NodeEntry, people: MapPeople, heading: Double?): List<String> {
    val there = n.latitude?.let { la -> n.longitude?.let { lo -> la to lo } }
    val db = if (there != null && people.you != null) distanceAndBearing(people.you, there) else null
    val heard = "Last heard ${PlainWords.ago(n.lastHeardMs ?: n.positionTimeMs, people.nowMs)}"
    val spotAt = n.positionTimeMs ?: n.lastHeardMs
    val stale = there != null && spotAt != null && people.nowMs - spotAt > STALE_MS
    return listOfNotNull(
        if (there == null) "No location from them yet." else if (db != null) wayWords(db.first, db.second, heading) else null,
        heard,
        if (stale) "This spot is ${PlainWords.age(spotAt!!, people.nowMs)} old. They may have moved." else null,
    )
}

@Composable
fun FriendCard(n: NodeEntry, people: MapPeople, heading: Double? = null, onMessage: () -> Unit, onFind: () -> Unit, onClose: () -> Unit) {
    val p = LocalPalette.current
    val there = n.latitude?.let { la -> n.longitude?.let { lo -> la to lo } }
    val db = if (there != null && people.you != null) distanceAndBearing(people.you, there) else null
    val lines = friendCardLines(n, people, heading)
    Column(Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(p.background).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MemberDot(n, 40); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(n.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = p.text)
                Text(lines.first(), fontSize = 17.sp, color = if (db != null) p.text else p.secondary)
                lines.drop(1).forEach { Text(it, fontSize = 15.sp, color = p.secondary) }
            }
            if (db != null) WayArrow(db.second, heading)
            IconButton(onClose, Modifier.size(48.dp)) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = p.text) }
        }
        // Side by side, or stacked at large text so "Message" never breaks mid-word (UX-3 NEW-6).
        if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            com.efmesh.app.ui.BigButton("Message", onClick = onMessage)
            com.efmesh.app.ui.BigButton("Find", style = com.efmesh.app.ui.ButtonStyle.SECONDARY, enabled = there != null, onClick = onFind)
        } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) { com.efmesh.app.ui.BigButton("Message", onClick = onMessage) }
            Box(Modifier.weight(1f)) { com.efmesh.app.ui.BigButton("Find", style = com.efmesh.app.ui.ButtonStyle.SECONDARY, enabled = there != null, onClick = onFind) }
        }
    }
}

@Composable
private fun SquadStrip(people: MapPeople, onFriend: (NodeEntry) -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        people.squad.forEach { n ->
            val stale = isStale(n, people.nowMs)
            val age = PlainWords.ago(n.positionTimeMs ?: n.lastHeardMs, people.nowMs) + if (stale) ", may have moved" else ""
            Row(Modifier.heightIn(min = 48.dp).shadow(3.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)).background(p.background)
                .clickable(role = Role.Button) { onFriend(n) }.semantics(mergeDescendants = true) { contentDescription = "${n.name}, $age. Message or find" }.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(SQUAD_COLORS[squadColor(n.num)].copy(alpha = if (stale) 0.4f else 1f)), contentAlignment = Alignment.Center) {
                    Text(n.name.take(1).uppercase(), color = p.staleInitial(stale), fontWeight = FontWeight.Bold,
                        fontSize = (15 / androidx.compose.ui.platform.LocalDensity.current.fontScale).sp)
                }
                Spacer(Modifier.width(8.dp))
                Column { Text(n.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.text); Text(age, fontSize = 13.sp, color = p.secondary) }
            }
        }
    }
}

/** Colour-blind-safe squad palette (Okabe-Ito, as in the style's efmap:squad_colors; never blue = you). */
val SQUAD_COLORS = listOf(Color(0xFFE69F00), Color(0xFF009E73), Color(0xFFCC79A7), Color(0xFFF0E442), Color(0xFFD55E00))

/**
 * Screenshot / no-GPU stand-in: the package's own festival shapes (areas, streets, places up to the default
 * zoom tier), you and squad, drawn flat. Layoutlib can't run MapLibre's OpenGL view; the app uses MapLibre.
 */
@Composable
private fun MapPreview(inputs: MapInputs, people: MapPeople, hidden: Set<String>) {
    val p = LocalPalette.current
    val (w, s, e, n) = inputs.boundsWsen.let { listOf(it[0], it[1], it[2], it[3]) }
    val dens = androidx.compose.ui.platform.LocalDensity.current.density
    val label = remember(p.night, dens) { android.graphics.Paint().apply { isAntiAlias = true; textSize = 13f * dens; color = (if (p.night) Color(0xFFF2EDE0) else Color(0xFF1A1A1A)).toArgb()
        setShadowLayer(2f * dens, 0f, 0f, (if (p.night) Color.Black else Color.White).toArgb()); typeface = android.graphics.Typeface.DEFAULT_BOLD } }
    val area = mapOf("camping" to Color(0xFFB98A4E), "transport" to Color(0xFF8C8C8C), "gates" to Color(0xFF6B8E9E), "stages" to Color(0xFF3F8F4F))
    val dot = mapOf("stages" to Color(0xFF7A3DB8), "medical" to Color(0xFFC62828), "water" to Color(0xFF2A9D8F), "toilets" to Color(0xFF6D4C41),
        "food" to Color(0xFFE76F51), "info" to Color(0xFF455A64), "art" to Color(0xFFD81B60), "gates" to Color(0xFF00897B), "transport" to Color(0xFF5D4037))
    Canvas(Modifier.fillMaxSize().clipToBounds().background(if (p.night) Color(0xFF101414) else Color(0xFFF1EFE6))) {
        // The default camera: zoom z shows 360 dp * 2^-z of 512 px tiles; approximate with a lon/lat span.
        val cx = inputs.center.second; val cy = inputs.center.first
        val spanX = size.width / dens / 512.0 * 360.0 / Math.pow(2.0, inputs.zoom)
        val spanY = spanX * size.height / size.width * Math.cos(Math.toRadians(cy))
        fun nc0() = drawContext.canvas.nativeCanvas
        fun xy(lon: Double, lat: Double) = Offset(((lon - (cx - spanX / 2)) / spanX * size.width).toFloat(), ((cy + spanY / 2 - lat) / spanY * size.height).toFloat())
        if (w > cx || e < cx || s > cy || n < cy) return@Canvas
        val shown = inputs.shapes.filter { it.group !in hidden && it.minzoom <= inputs.zoom }
        for (sh in shown.filter { it.kind == "Polygon" }) {
            val path = androidx.compose.ui.graphics.Path()
            sh.rings[0].forEachIndexed { i, (lo, la) -> val o = xy(lo, la); if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
            path.close()
            val c = area[sh.group] ?: Color.Gray
            drawPath(path, c.copy(alpha = if (sh.category == "venue") 0.18f else 0.32f)); drawPath(path, c, style = Stroke(1.2.dp.toPx()))
        }
        for (sh in shown.filter { it.kind == "LineString" }) sh.rings[0].zipWithNext { a, b -> drawLine(Color(0xFF8D6E63), xy(a.first, a.second), xy(b.first, b.second), 1.5.dp.toPx()) }
        // A place label under the meeting pin would collide with the pin's "Meet: ..." label: the pin wins (as in MapLibre).
        val pinsAt = meetPins(people).map { xy(it.first.lon, it.first.lat) }
        fun underPin(o: Offset) = pinsAt.any { kotlin.math.abs(it.x - o.x) < 110.dp.toPx() && o.y - it.y in -50.dp.toPx()..40.dp.toPx() }
        for (sh in shown.filter { it.kind == "Point" }) {
            val o = xy(sh.rings[0][0].first, sh.rings[0][0].second)
            drawCircle(dot[sh.group] ?: Color(0xFF5B6B5B), radius = 7.dp.toPx(), center = o); drawCircle(Color.White, radius = 7.dp.toPx(), center = o, style = Stroke(1.5.dp.toPx()))
            if ((sh.category == "stage" || sh.category == "entrance") && !underPin(o)) drawContext.canvas.nativeCanvas.drawText(sh.name, o.x + 10.dp.toPx(), o.y + 5.dp.toPx(), label)
        }
        // Busy levels under the stages, the word in its colour (as the app's busy layer draws them).
        for ((st, lv) in people.busy) {
            val o = xy(st.labelLon, st.labelLat)
            nc0().drawText(lv.words, o.x + 10.dp.toPx(), o.y + 22.dp.toPx(), android.graphics.Paint(label).apply { color = busyColor(lv, p).toArgb() })
        }
        // Friends as the style draws them: initial in a coloured dot, name and age below, faded when stale (UX F26).
        if (MapLayers.SQUAD !in hidden) for (m in people.squad) {
            val la = m.latitude ?: continue; val lo = m.longitude ?: continue
            val o = xy(lo, la); val stale = isStale(m, people.nowMs); val a = if (stale) 0.45f else 1f
            drawCircle(SQUAD_COLORS[squadColor(m.num)].copy(alpha = a), radius = 13.dp.toPx(), center = o)
            drawCircle(Color.Black.copy(alpha = a), radius = 13.dp.toPx(), center = o, style = Stroke(1.5.dp.toPx()))
            val nc = drawContext.canvas.nativeCanvas
            val ini = android.graphics.Paint(label).apply { setShadowLayer(0f, 0f, 0f, 0); color = p.staleInitial(stale).toArgb(); textAlign = android.graphics.Paint.Align.CENTER; textSize = 14f * dens }
            nc.drawText(m.name.take(1).uppercase(), o.x, o.y + 5f * dens, ini)
            val nm = android.graphics.Paint(label).apply { textAlign = android.graphics.Paint.Align.CENTER; alpha = (a * 255).toInt() }
            nc.drawText(m.name, o.x, o.y + 30f * dens, nm)
            nc.drawText(PlainWords.ago(m.positionTimeMs ?: m.lastHeardMs, people.nowMs), o.x, o.y + 45f * dens, android.graphics.Paint(nm).apply { textSize = 11f * dens; typeface = android.graphics.Typeface.DEFAULT })
        }
        // The meeting point: a pin with its tip on the spot, the label under it.
        for ((pt, text) in meetPins(people)) {
            val o = xy(pt.lon, pt.lat)
            drawMeetPin(o, 40.dp.toPx(), p.night)
            nc0().drawText(text, o.x, o.y + 18f * dens, android.graphics.Paint(label).apply { textAlign = android.graphics.Paint.Align.CENTER })
        }
        people.you?.let { (la, lo) ->
            if (people.showAccuracy) { val c = xy(lo, la); val edge = xy(lo, la + people.accuracyM!! / 111_320.0)
                drawCircle(p.you.copy(alpha = 0.18f), radius = Math.hypot((edge.x - c.x).toDouble(), (edge.y - c.y).toDouble()).toFloat().coerceAtLeast(12.dp.toPx()), center = c) }
            drawCircle(Color.White, radius = 9.dp.toPx(), center = xy(lo, la)); drawCircle(p.you, radius = 6.5.dp.toPx(), center = xy(lo, la))
        }
    }
}

/** The real map (MapLibre Native, offline style from the bundled package; no network sources). */
@SuppressLint("MissingPermission")
@Composable
private fun VenueMap(inputs: MapInputs, people: MapPeople, hidden: Set<String>, focus: Place?, onTapPlace: (Place) -> Unit, fitAll: List<Place>? = null,
                     onLongPress: (Double, Double) -> Unit = { _, _ -> }, onTapMeet: () -> Unit = {}, onTapYou: () -> Unit = {}) {
    val ctx = LocalContext.current
    val longPress by androidx.compose.runtime.rememberUpdatedState(onLongPress)
    val tapMeet by androidx.compose.runtime.rememberUpdatedState(onTapMeet)
    val tapYou by androidx.compose.runtime.rememberUpdatedState(onTapYou)
    val tapPlace by androidx.compose.runtime.rememberUpdatedState(onTapPlace)
    val owner = LocalLifecycleOwner.current
    val view = remember { MapLibre.getInstance(ctx); MapView(ctx).also { it.onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, ev ->
            when (ev) {
                Lifecycle.Event.ON_START -> view.onStart(); Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause(); Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs); view.onDestroy() }
    }
    LaunchedEffect(Unit) {
        view.getMapAsync { m ->
            map = m
            val b = inputs.boundsWsen
            m.setLatLngBoundsForCameraTarget(LatLngBounds.from(b[3], b[2], b[1], b[0]))
            m.setMinZoomPreference(inputs.minZoom); m.setMaxZoomPreference(inputs.maxZoom)
            // Centre and zoom together (INTEGRATION.md 6).
            m.cameraPosition = CameraPosition.Builder().target(LatLng(inputs.center.first, inputs.center.second)).zoom(inputs.zoom).build()
            m.uiSettings.isAttributionEnabled = false; m.uiSettings.isLogoEnabled = false // attribution is shown on the map ourselves
            m.addOnMapLongClickListener { ll ->
                view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                longPress(ll.latitude, ll.longitude); true
            }
            m.addOnMapClickListener { ll ->
                val st = style ?: return@addOnMapClickListener false
                val at = m.projection.toScreenLocation(ll)
                // The meeting point first, then your own dot, then the festival's places.
                if (m.queryRenderedFeatures(at, MEET_LAYER).isNotEmpty()) { tapMeet(); return@addOnMapClickListener true }
                if (m.queryRenderedFeatures(at, "you-dot", "you-halo").isNotEmpty()) { tapYou(); return@addOnMapClickListener true }
                val ids = st.layers.map { it.id }.filter { it.startsWith("efm-") }.toTypedArray()
                val hit = m.queryRenderedFeatures(at, *ids).firstOrNull() ?: return@addOnMapClickListener false
                val id = hit.getStringProperty("id")
                val place = inputs.places.find { it.id == id }
                    ?: runCatching { MapPackage.placeFromFeature(JSONObject(hit.properties().toString()), ll.latitude, ll.longitude) }.getOrNull()
                if (place != null) tapPlace(place)
                place != null
            }
        }
    }
    // Day/night: both styles have the same ids, so live data and chips are set again after the switch.
    LaunchedEffect(map, inputs.styleJson) {
        val m = map ?: return@LaunchedEffect
        style = null
        m.setStyle(Style.Builder().fromJson(inputs.styleJson!!)) { st -> addBusyLayer(st, isNightStyle(inputs.styleJson)); addMeetLayer(st, ctx.resources.displayMetrics.density, isNightStyle(inputs.styleJson)); style = st }
    }
    LaunchedEffect(style, people) {
        val st = style ?: return@LaunchedEffect
        (st.getSource("you") as? GeoJsonSource)?.setGeoJson(youGeoJson(people.you, people.accuracyM))
        (st.getSource("squad") as? GeoJsonSource)?.setGeoJson(squadGeoJson(people))
        (st.getSource(MEET_SOURCE) as? GeoJsonSource)?.setGeoJson(meetGeoJson(meetPins(people)))
        (st.getSource(BUSY_SOURCE) as? GeoJsonSource)?.setGeoJson(busyGeoJson(people.busy, com.efmesh.app.ui.Palette(isNightStyle(inputs.styleJson ?: ""))))
    }
    LaunchedEffect(style, hidden) { style?.let { applyChips(it, hidden) } }
    // Animations off on the phone ("Remove animations"): the camera jumps instead of flying.
    val still = com.efmesh.app.ui.rememberReducedMotion()
    fun go(u: org.maplibre.android.camera.CameraUpdate) { map?.let { if (still) it.moveCamera(u) else it.animateCamera(u) } }
    LaunchedEffect(focus) { focus?.let { f -> go(CameraUpdateFactory.newLatLngZoom(LatLng(f.lat, f.lon), 16.5)) } }
    // A point waiting on the confirm sheet: if it is low on the screen (under the sheet), move the map so it sits in the top third.
    LaunchedEffect(people.pendingMeet) {
        val pt = people.pendingMeet ?: return@LaunchedEffect; val m = map ?: return@LaunchedEffect
        val h = view.height.toFloat(); if (h <= 0f) return@LaunchedEffect
        val y = m.projection.toScreenLocation(LatLng(pt.lat, pt.lon)).y
        if (y > h * 0.4f) go(CameraUpdateFactory.newLatLng(m.projection.fromScreenLocation(android.graphics.PointF(view.width / 2f, h / 2f + (y - h * 0.3f)))))
    }
    // "Show them on the map": every place of that kind in view.
    LaunchedEffect(fitAll) {
        val all = fitAll ?: return@LaunchedEffect
        if (all.size == 1) go(CameraUpdateFactory.newLatLngZoom(LatLng(all[0].lat, all[0].lon), 16.5))
        else if (all.size > 1) go(CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(all.map { LatLng(it.lat, it.lon) }).build(), 80))
    }
    // The GL view has nothing TalkBack can read: the summary on the box round it stands in for it.
    AndroidView({ view.also { it.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS } }, Modifier.fillMaxSize())
}

const val MEET_SOURCE = "meet"
const val MEET_LAYER = "meet-pin"
private const val MEET_IMAGE = "efm-meet-pin"

/** The package marks its night style (`metadata["efmap:theme"] = "night"`): a light pin there, a dark one by day. */
fun isNightStyle(styleJson: String): Boolean = runCatching { JSONObject(styleJson).optJSONObject("metadata")?.optString("efmap:theme") == "night" }.getOrDefault(false)

/**
 * The app's own meeting-point layer on top of the package's style (the package has no meet layer): a pin image, a GeoJSON
 * source and a symbol with the label under the tip. Not part of a chip: it stays on even with the squad hidden.
 */
fun addMeetLayer(st: Style, density: Float, night: Boolean) {
    st.addImage(MEET_IMAGE, meetPinBitmap(density, night))
    st.addSource(GeoJsonSource(MEET_SOURCE, meetGeoJson(emptyList())))
    val (fill, edge) = meetPinColors(night)
    st.addLayer(SymbolLayer(MEET_LAYER, MEET_SOURCE).withProperties(
        PropertyFactory.iconImage(MEET_IMAGE), PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
        // Placed first (top layer) and not ignored by placement: the package's place labels under the pin give way to it.
        PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(false),
        PropertyFactory.textField(Expression.get("label")), PropertyFactory.textFont(arrayOf("NotoSans-Medium")), PropertyFactory.textSize(15f),
        PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP), PropertyFactory.textOffset(arrayOf(0f, 0.2f)), PropertyFactory.textAllowOverlap(true),
        PropertyFactory.textColor(fill.toArgb()), PropertyFactory.textHaloColor(edge.toArgb()), PropertyFactory.textHaloWidth(2f)))
}

/** Chips -> style: every layer of a hidden group (`efm-<group>-*`, or `squad-*`) gets visibility none. */
fun applyChips(st: Style, hidden: Set<String>) {
    val ids = st.layers.map { it.id }
    for (c: LayerChip in MapLayers.CHIPS) for (id in MapLayers.layersFor(c, ids))
        st.getLayer(id)?.setProperties(PropertyFactory.visibility(if (c.key in hidden) Property.NONE else Property.VISIBLE))
}
