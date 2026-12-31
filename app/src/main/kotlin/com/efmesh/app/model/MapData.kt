// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One place on the venue map: what search lists and what the tap card shows (map/LAYERS.md "Search"). */
data class Place(val id: String, val name: String, val kind: String, val lat: Double, val lon: Double,
                 val group: String = MapLayers.groupOf(kind), val confidence: String = "high") {
    val kindWords: String get() = MapLayers.kindWords(kind)
    /** `confidence: low` = inferred position (INTEGRATION.md: "approximate position"). */
    val approximate: Boolean get() = confidence == "low"
}

/**
 * A layer chip. Festival chips toggle one layer group of the map package: every style layer whose id
 * starts with `efm-<group>-` (map/LAYERS.md; the prefix is the package's stable API). The Squad chip
 * toggles the live `squad-*` layers.
 */
data class LayerChip(val key: String, val label: String) {
    val prefix: String get() = if (key == MapLayers.SQUAD) "squad-" else "efm-$key-"
}

object MapLayers {
    const val SQUAD = "squad"

    /** PRODUCT.md chip order. Keys are the package's group ids. `overlay` (official map art) has no chip: not shipped. */
    val CHIPS = listOf(
        LayerChip("stages", "Stages"), LayerChip("water", "Water"), LayerChip("medical", "Medical"), LayerChip("toilets", "Toilets"),
        LayerChip("food", "Food"), LayerChip("info", "Info"), LayerChip("camping", "Camping"), LayerChip("art", "Art"),
        LayerChip("gates", "Gates"), LayerChip("transport", "Transport"), LayerChip(SQUAD, "Squad"),
    )

    /** Style layer ids a chip switches, from the style's own layer list. */
    fun layersFor(chip: LayerChip, styleLayerIds: List<String>) = styleLayerIds.filter { it.startsWith(chip.prefix) }

    /** category -> group, from the shared table (efmesh-app map/package/place-kinds.json, generated into [SharedTables]). */
    fun groupOf(category: String): String = SharedTables.KIND_GROUPS[category] ?: category

    /**
     * What a place is, in plain words (the tap card's second line), from the same shared table as the iPhone app
     * (PARITY-REVIEW S34). A kind missing from it: its id with spaces and a capital.
     */
    fun kindWords(category: String): String = if (category == "squad") "Squad member"
        else SharedTables.KIND_WORDS[category] ?: category.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

/** A drawable feature for the no-GPU stand-in map (screenshots): points, lines and polygon rings, lon/lat. */
data class MapShape(val category: String, val group: String, val name: String, val minzoom: Double, val rings: List<List<Pair<Double, Double>>>, val kind: String)

/**
 * The bundled map package (assets/map/package, synced from efmesh-app/map/package at build time; see
 * app/build.gradle.kts). [read] returns a package file's text by its package-relative path.
 */
class MapPackage(val styleDay: String, val styleNight: String, val places: List<Place>, val year: String, val years: List<String>,
                 val attribution: String, val center: Pair<Double, Double>, val zoom: Double, val minZoom: Double, val maxZoom: Double,
                 val boundsWsen: List<Double>, val defaultHidden: Set<String>, val shapes: List<MapShape>,
                 /** The year's stage areas and levels for "How busy?" (years/<year>/busy.json); null when the package has none. */
                 val busy: BusyAreas? = null) {
    companion object {
        const val ASSET_DIR = "map/package"
        const val ASSET_URL = "asset://map/package/"

        fun load(ctx: Context): MapPackage = parse(ASSET_URL) { n -> ctx.assets.open("$ASSET_DIR/$n").bufferedReader().use { it.readText() } }

        /** [baseUrl] replaces the package's `efmap://` token (it ends in `/`). */
        fun parse(baseUrl: String, read: (String) -> String): MapPackage {
            val m = JSONObject(read("manifest.json"))
            val token = m.optString("url_token", "efmap://")
            val c = m.getJSONArray("center"); val b = m.getJSONArray("bounds_wsen"); val z = m.getJSONObject("zoom")
            val dayText = read(m.getJSONObject("styles").getString("day"))
            val meta = JSONObject(dayText).optJSONObject("metadata") ?: JSONObject()
            val year = meta.optString("efmap:year").ifEmpty { m.optString("osm_date").take(4) }
            val years = meta.optJSONArray("efmap:years")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: listOf(year)
            // Groups the style starts hidden (none today); the user's own choices are kept on top of these.
            val groups = meta.optJSONObject("efmap:groups")
            val defaultHidden = groups?.keys()?.asSequence()?.filter { !groups.getJSONObject(it).optBoolean("visible", true) }?.toSet() ?: emptySet()
            val features = JSONObject(read("years/$year/features.geojson"))
            val attribution = listOf(features.optString("attribution"), m.optString("attribution").substringAfter("). ", ""))
                .filter { it.isNotBlank() }.joinToString(" ").ifEmpty { m.optString("attribution") }
            return MapPackage(dayText.replace(token, baseUrl), read(m.getJSONObject("styles").getString("night")).replace(token, baseUrl),
                places(JSONObject(read("years/$year/search-index.json"))), year, years, attribution,
                c.getDouble(1) to c.getDouble(0), z.optDouble("default", 14.6), z.optDouble("min", 12.0), z.optDouble("max", 19.0),
                (0 until 4).map { b.getDouble(it) }, defaultHidden, shapes(features),
                runCatching { BusyAreas.parse(JSONObject(read("years/$year/busy.json"))) }.getOrNull())
        }

        /** The year's search index: `entries: [{id, name, category, group, lonlat, confidence}]`. */
        fun places(idx: JSONObject): List<Place> {
            val es = idx.getJSONArray("entries")
            return (0 until es.length()).map { i ->
                val e = es.getJSONObject(i); val ll = e.getJSONArray("lonlat"); val cat = e.optString("category")
                Place(e.getString("id"), cleanName(e.getString("name")), cat, ll.getDouble(1), ll.getDouble(0), e.optString("group").ifEmpty { MapLayers.groupOf(cat) },
                    e.optString("confidence", "high"))
            }
        }

        /** A place from a tapped map feature's properties, for features the search index leaves out (outlines). */
        fun placeFromFeature(props: JSONObject, lat: Double, lon: Double): Place? {
            val name = props.optString("name").takeIf { it.isNotEmpty() && it != "null" }?.let(::cleanName) ?: return null
            val cat = props.optString("category")
            return Place(props.optString("id", name), name, cat, lat, lon, props.optString("group").ifEmpty { MapLayers.groupOf(cat) }, props.optString("confidence", "high"))
        }

        fun shapes(g: JSONObject): List<MapShape> {
            val out = mutableListOf<MapShape>(); val fs = g.getJSONArray("features")
            fun pts(a: JSONArray) = (0 until a.length()).map { a.getJSONArray(it).let { p -> p.getDouble(0) to p.getDouble(1) } }
            for (i in 0 until fs.length()) {
                val f = fs.getJSONObject(i); val pr = f.getJSONObject("properties"); val geo = f.getJSONObject("geometry"); val co = geo.getJSONArray("coordinates")
                val rings = when (geo.getString("type")) {
                    "Point" -> listOf(listOf(co.getDouble(0) to co.getDouble(1))); "LineString" -> listOf(pts(co)); "Polygon" -> listOf(pts(co.getJSONArray(0)))
                    else -> continue
                }
                out += MapShape(pr.optString("category"), pr.optString("group"), pr.optString("name"), pr.optDouble("minzoom", 12.0), rings, geo.getString("type"))
            }
            return out
        }
    }
}

/**
 * Search by place name: starts-with first, then contains (also the kind words); case and accents ignored.
 * Names like "Restrooms" repeat, so with [near] (you) the same-rank matches come nearest first.
 */
fun searchPlaces(places: List<Place>, q: String, near: Pair<Double, Double>? = null): List<Place> {
    fun norm(t: String) = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase()
    val n = norm(q.trim())
    if (n.isEmpty()) return emptyList()
    val byDistance: Comparator<Place> = if (near == null) compareBy { 0 } else compareBy { (it.lat - near.first).let { d -> d * d } + ((it.lon - near.second) * 0.73).let { d -> d * d } }
    // What a place is beats what it is called: "water" lists drinking water before "Waterpark Shuttle stop" (UX-4 W4-12).
    val kinds = places.filter { p -> norm(p.kindWords).split(Regex("[^a-z0-9]+")).any { it.startsWith(n) } }
    val starts = places.filter { it !in kinds && norm(it.name).startsWith(n) }
    val words = places.filter { p -> p !in kinds && p !in starts && norm(p.name).split(Regex("[^a-z0-9]+")).any { it.startsWith(n) } }
    val rest = places.filter { p -> p !in kinds && p !in starts && p !in words && (norm(p.name).contains(n) || norm(p.kindWords).contains(n)) }
    return kinds.sortedWith(byDistance) + starts.sortedWith(byDistance) + words.sortedWith(byDistance) + rest.sortedWith(byDistance)
}

/** A place name without the source map's legend number ("9. Bell's Brewery" -> "Bell's Brewery", UX-3 NEW-7). */
fun cleanName(name: String): String = name.replace(Regex("^\\s*\\d{1,3}\\.\\s+"), "").ifEmpty { name }

/** One search row: the nearest place of a name and how many more share it ("Water Station · nearest 210 ft (6 more)", UX-3 NEW-7). */
data class SearchRow(val place: Place, val more: Int)

/** Same name and kind collapse into one row (the first, which is the nearest when [searchPlaces] had a location). */
fun groupResults(results: List<Place>): List<SearchRow> {
    val key = { p: Place -> p.name.trim().lowercase() + "\u0000" + p.kind }
    val counts = results.groupingBy(key).eachCount()
    val seen = HashSet<String>()
    return results.filter { seen.add(key(it)) }.map { SearchRow(it, counts.getValue(key(it)) - 1) }
}

/** "Nearest" quick buttons (UX F24): which categories each one looks for. Same table as the iPhone app (UX-2 N19: PODs have water too). */
val NEAREST = listOf("Water" to setOf("water", "pod"), "Toilets" to setOf("restroom", "pod"), "Medical" to setOf("medical", "harm_reduction"))

/** The closest place of these categories to [from]. */
fun nearestPlace(places: List<Place>, categories: Set<String>, from: Pair<Double, Double>): Place? =
    places.filter { it.kind in categories }.minByOrNull { (it.lat - from.first).let { d -> d * d } + ((it.lon - from.second) * 0.73).let { d -> d * d } }
