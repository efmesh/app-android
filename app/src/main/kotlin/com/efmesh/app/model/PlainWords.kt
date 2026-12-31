// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import com.efmesh.app.ui.Kind
import com.efmesh.core.radio.Delivery
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.EfPlan
import com.efmesh.core.rules.Finding
import com.efmesh.core.rules.Severity
import com.efmesh.core.rules.Snapshot

/**
 * The app's own plain words for the checker's findings (PRODUCT rule 1), the same copy as the iPhone app.
 * The ids and fixes are the setup page's; only the wording is ours.
 */
object PlainWords {
    /** What never leaves for EF Mesh, in the same words everywhere (Lead decision after UX-4, W4-2). */
    const val NEVER_SENT = "Never your squad messages or direct messages."
    /** The honest other half: forest-chat is public, so the reports carry it too. */
    const val FOREST_PUBLIC = "Forest-chat is public, so it goes too."
    /** The radio's sharing switch, named as on the website and the setup page ("Share with EF Mesh"). */
    const val SHARE_TITLE = "Share with EF Mesh"
    /**
     * What that switch shares, true to the code: public-channel packets with OK to MQTT; efmesh-ingest keeps the
     * latest rough area (19 bits, about 90 x 65 m at Forest), counts telemetry and text without storing them.
     */
    const val SHARE_WHAT = "Mesh-health data: your rough area (about 90 x 65 m, 300 x 215 ft) and battery reports, which the server throws away without storing the numbers. " +
        "No messages, no exact location: never your squad messages or direct messages, and forest-chat text is counted, never kept."
    /**
     * The 4-character code a radio shows on its screen: Meshtastic's default name ends in the last 4 hex
     * digits of the node id ("Meshtastic 9f2a", "T-Echo_51c0"), which are the last 2 bytes of its Bluetooth
     * address. Null when neither gives one.
     */
    fun radioCode(name: String?, address: String? = null): String? {
        Regex("[ _-]([0-9a-fA-F]{4})$").find(name.orEmpty())?.let { return it.groupValues[1].lowercase() }
        val hex = address?.split(':')?.takeLast(2)?.joinToString("")?.lowercase()
        return hex?.takeIf { it.length == 4 && it.all { c -> c in "0123456789abcdef" } }
    }
    /** A radio still on its factory name (no person's name): likely the one in your hand, not a friend's. */
    fun isFactoryName(name: String) = Regex("^[A-Za-z0-9-]+[ _]([0-9a-fA-F]{4})$").matches(name.trim())
    /** "Your radio (9f2a)" instead of the factory name "Meshtastic 9f2a" (no brand words on main screens). */
    fun radioLabel(name: String?): String = radioCode(name)?.let { "Your radio ($it)" } ?: "Your radio"
    private fun chanName(id: String, snap: Snapshot): String {
        val i = id.substringAfterLast('-').toIntOrNull() ?: return "a chat"
        val c = snap.channel(i) ?: return "a chat"
        return when (Checker.classify(c)) {
            "primary" -> "the public chat"; "forest-chat" -> "forest-chat"; "weather" -> "weather alerts"
            "squad", "squad-placeholder" -> "your squad ${c.settings.name}"
            else -> c.settings.name.ifEmpty { "a public chat" }
        }
    }
    private fun String.cap() = replaceFirstChar { it.uppercase() }

    fun text(f: Finding, snap: Snapshot): String {
        val id = f.id
        return when {
            id == "fw-3x" -> "Your radio's software is too new for most radios at Forest."
            id == "fw-old" -> "Your radio's software is too old. Your squad may not see where you are."
            id == "fw-behind" -> "A newer version of your radio's software is ready. It fixes bugs and saves battery."
            id == "preset" || id == "region" -> "Your radio isn't on the Forest settings, so it can't hear anyone there."
            id == "primary" -> "Your radio's first chat isn't the standard one, so it won't connect to others."
            id == "pos-squad-after-forest" -> "Your exact location goes to forest-chat instead of your squad."
            id == "pos-first" -> "Your location goes to a public chat instead of your squad."
            id == "pos-squad-order" -> "Your squad gets only a rough location."
            id.startsWith("pos-public") -> "${chanName(id, snap).cap()} would share your exact location with everyone."
            id.startsWith("uplink") -> "${chanName(id, snap).cap()} is private but set to be shared online."
            id.startsWith("downlink") -> "${chanName(id, snap).cap()} takes messages from the internet. Forest radios don't."
            id == "placeholder" -> "You're on the sample squad, so strangers can read it. Make your own squad."
            id.startsWith("pos-placeholder") -> "The sample squad shares your location with anyone. This turns that off."
            id.startsWith("squad-prec") -> "Turn on exact location for ${chanName(id, snap)} so they can find you."
            id.startsWith("ef-copy") -> "${chanName(id, snap).cap()} also gets your exact location every 30 minutes."
            id == "no-squad" -> "No squad yet. Start one or join your friends'."
            id == "role" -> "Your radio is set to repeat everything, which floods the crowd. Normal mode is better."
            id == "sf" -> "Message storage is on. It floods the festival network."
            id == "telemetry" -> "Battery reports help EF Mesh find dead zones; the server counts them and throws the numbers away. $NEVER_SENT Set up turns this on; you can turn it off in Squad > Who can see where I am."
            id == "mqtt-consent" -> "Sharing network health with EF Mesh is off."
            id == "mqtt-proxy" -> "Your radio sends those reports through your phone while the app is connected (a little phone data). Set up turns this on."
            id == "mqtt-proxy-wifi" -> "Your radio is on Wi-Fi but set to share through your phone."
            id == "mqtt-optout" -> "You chose not to share, but your radio still shares. This turns it off."
            id.startsWith("optout-forest-pos") -> "You chose not to share, but forest-chat still sends your rough area."
            else -> f.text
        }
    }

    /** Requests to share (reports) read as information, not as problems (UX F07). */
    fun kind(f: Finding): Kind = if (f.id in setOf("telemetry", "mqtt-proxy", "mqtt-consent")) Kind.INFO
        else when (f.sev) { Severity.RED -> Kind.BAD; Severity.YELLOW -> Kind.WARN; Severity.INFO -> Kind.INFO }
    fun isFirmware(f: Finding) = f.id.startsWith("fw-")

    /** "What will change", in plain words, from the plan: grouped by who sees what, no slot numbers (UX F08); sharing first (F09). */
    fun changes(plan: EfPlan, sharing: Boolean): List<String> = buildList {
        add(if (sharing) "$SHARE_TITLE: on. Your rough area (about 90 x 65 m) and battery reports; the server throws the battery numbers away. $NEVER_SENT $FOREST_PUBLIC Change it in Squad > Who can see where I am."
            else "$SHARE_TITLE: off.")
        // The squad second, right under reports, so it is on screen without scrolling (UX-3 section 4, same order as iOS).
        val rows = plan.layout.sortedBy { if (it.label == "Your squad") 0 else 1 }
        for (row in rows) add(when {
            row.label == "Your squad" -> "Your squad ${row.name}: messages and your exact spot."
            row.name == "forest-chat" -> if (row.position == "off") "Everyone at Forest (forest-chat): messages, no location."
                else "Everyone at Forest (forest-chat): messages and roughly where you are, about 300 feet."
            row.name == "Weather" -> "Weather alerts: no location."
            row.name.isEmpty() -> "The radio's default public chat: no location."
            row.label == "Your other private channel" -> "Your other private chat ${row.name}: kept, " + (if (row.position == "exact") "with your exact spot." else if (row.position == "off") "no location." else "with your rough area.")
            else -> "Other public chat ${row.name}: kept, no location."
        })
        add("Forest network settings, the same as every radio at Forest.")
        add("Battery savers: screen sleeps after 30 seconds, no beeps.")
        add("Your radio restarts once, about 10 seconds.")
    }

    /**
     * The status a person sees: at most five phrases (Lead decision after UX-4): sending…, sent, heard by another radio,
     * delivered (DMs), not sent / not delivered (with the reason under it). A squad text no radio repeated is "sent": it
     * went out, and friends close by may have it; the detail is [quietNote], small text, not a status.
     */
    fun delivery(d: Delivery?): String = when (d) {
        Delivery.SENDING -> "sending\u2026"; Delivery.SENT, Delivery.NOT_REPEATED -> "sent"; Delivery.DELIVERED -> "delivered"
        Delivery.NOT_DELIVERED -> "not delivered"
        // Squad and forest-chat texts (spec/PROTOCOL.md "Delivery states"): never "not delivered".
        Delivery.HEARD -> "heard by another radio"; Delivery.NOT_SENT -> "not sent"
        null -> ""
    }

    /** The quiet line under a "sent" squad text that no other radio repeated, with "Why?" beside it. */
    fun quietNote(d: Delivery?): String? = if (d == Delivery.NOT_REPEATED) "no radio nearby repeated this" else null

    /** Every status phrase there is: the five of the Lead decision (not sent and not delivered count as one). */
    val STATUS_PHRASES = listOf("sending\u2026", "sent", "heard by another radio", "delivered", "not sent", "not delivered")

    /** The bubble's red line and Send again: a DM not delivered, or a squad/forest-chat text the radio refused. */
    fun failed(d: Delivery?) = d == Delivery.NOT_DELIVERED || d == Delivery.NOT_SENT

    /** The small link beside a quiet "no radio nearby repeated this". */
    const val WHY_LINK = "Why?"

    fun signal(rssi: Int) = when { rssi > -60 -> "Very close"; rssi > -75 -> "Close"; rssi > -90 -> "A bit far"; else -> "Far away" }

    /** "just now", "2 min ago", "1 h ago". */
    fun ago(thenMs: Long?, nowMs: Long): String {
        if (thenMs == null) return "not heard yet"
        val s = (nowMs - thenMs) / 1000
        return when { s < 60 -> "just now"; s < 3600 -> "${s / 60} min ago"; s < 86_400 -> "${s / 3600} h ago"; else -> "${s / 86_400} days ago" }
    }

    /** How old something is: "37 min", "2 h", "3 days" (for "This spot is 37 min old"). */
    fun age(thenMs: Long, nowMs: Long): String {
        val s = ((nowMs - thenMs) / 1000).coerceAtLeast(0)
        return when { s < 60 -> "under a minute"; s < 3600 -> "${s / 60} min"; s < 86_400 -> "${s / 3600} h"; else -> "${s / 86_400} days" }
    }

    /**
     * Under a bubble that wasn't delivered (PARITY-REVIEW S31): the radio's reason when it gave one, and the range hint
     * when the cause is distance (or unknown).
     */
    fun notDelivered(reason: String?): String {
        val range = "Try again from higher up or closer to a stage."
        if (reason.isNullOrBlank()) return range
        val r = reason.replaceFirstChar { it.uppercase() } + "."
        return if (reason in setOf("no answer yet", "no radio answered", "no answer", "no way to reach them right now")) "$r $range" else r
    }

    /** Distance in feet / miles (EF is in the US; the radios are set to imperial too). */
    fun distance(meters: Double): String = when {
        meters < 160 -> "${(meters * 3.28084 / 10).toInt() * 10 + 10} ft"
        else -> "%.1f mi".format(meters / 1609.344)
    }
}
