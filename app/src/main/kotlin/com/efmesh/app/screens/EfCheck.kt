// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.screens

import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.efmesh.app.ui.SettingUpScreen
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efmesh.app.model.PlainWords
import com.efmesh.app.model.RadioView
import com.efmesh.app.ui.BigButton
import com.efmesh.app.ui.ButtonStyle
import com.efmesh.app.ui.Hero
import com.efmesh.app.ui.InfoCard
import com.efmesh.app.ui.Kind
import com.efmesh.app.ui.LocalPalette
import com.efmesh.app.ui.QuietButton
import com.efmesh.app.ui.StatusLine
import com.efmesh.app.ui.StepScreen
import com.efmesh.core.rules.Devices
import com.efmesh.core.rules.EfPlan
import com.efmesh.core.rules.Finding
import com.efmesh.core.rules.Severity

/** Right after connecting: the setup page's checker, in plain words; one button to fix it all. */
@Composable
fun EfCheckScreen(radio: RadioView, sharing: Boolean, onSetUp: () -> Unit, onContinue: () -> Unit, onOpenLink: (String) -> Unit, onScanCode: (() -> Unit)? = null) {
    val p = LocalPalette.current
    val f = radio.findings(sharing)
    val ready = radio.isEfReady(sharing)
    val loading = !radio.state.configComplete
    StepScreen(if (ready) "Ready for Electric Forest" else if (loading) "Reading your radio…" else "Your radio needs a few changes",
        if (ready) "Your radio is on the Forest settings." else if (loading) "This takes a few seconds." else "One tap sets it up the way every radio at Forest is set up.",
        liveTitle = true, actions = {
            // While reading: no greyed-out Continue to wonder about (UX F39).
            if (ready) BigButton("Continue", Icons.AutoMirrored.Filled.ArrowForward, onClick = onContinue)
            else if (loading) Unit
            else if (onScanCode != null) {
                // A friend's "New radio" code holds the Forest setup and the squad: one change, one restart (UX F05).
                BigButton("Scan a friend's code", Icons.Filled.Search, onClick = onScanCode)
                BigButton("No code: set up my radio", Icons.Filled.Build, style = ButtonStyle.SECONDARY, onClick = onSetUp)
                QuietButton("Not now", onContinue)
            } else { BigButton("Set up for Electric Forest", Icons.Filled.Build, onClick = onSetUp); QuietButton("Not now", onContinue) }
        }) {
        if (loading) Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
            CircularProgressIndicator(color = p.accent, modifier = Modifier.size(48.dp))
        } else if (ready) Hero(Icons.Filled.CheckCircle, p.good)
        if (!ready && !loading && onScanCode != null) InfoCard {
            StatusLine(Kind.INFO, "Did a friend give you a code? Scanning it sets up your radio and joins their squad in one go.")
        }
        val shown = f.filter { (it.sev != Severity.INFO || it.id == "no-squad" || it.id == "placeholder") && !PlainWords.isFirmware(it) }
        if (shown.isNotEmpty()) InfoCard { shown.forEach { StatusLine(PlainWords.kind(it), PlainWords.text(it, radio.snapshot)) } }
        f.firstOrNull(PlainWords::isFirmware)?.let { FirmwareNote(it, PlainWords.text(it, radio.snapshot), radio.snapshot.hwModel, onOpenLink) }
    }
}

@Composable
fun FirmwareNote(finding: Finding, words: String, hwModel: Int, onOpenLink: (String) -> Unit) {
    val p = LocalPalette.current
    val link = Devices.flasherLink(hwModel)
    InfoCard {
        // Optional update on the Ready screen: information, not a warning triangle under the green check (UX-4 W4-9).
        val optional = finding.sev == Severity.YELLOW
        Text(if (optional) "Optional: newer radio software" else "Radio software", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading() })
        StatusLine(if (optional) Kind.INFO else PlainWords.kind(finding), words)
        Text(if (finding.sev == Severity.YELLOW) "Updating is optional. It takes about 5 minutes on a computer with a USB cable."
             else "Update it on a computer with a USB cable, about 5 minutes. Then connect again.", fontSize = 17.sp, color = p.text)
        QuietButton(link.device?.let { "Update my ${it.name}" } ?: "Open the update page") { onOpenLink(Devices.SITE + link.url) }
    }
}

/** "What will change" (or "Join Glowworms?") + Replace warning + Set up. Used for the EF setup and for adding a squad. */
@Composable
fun ChangesScreen(plan: EfPlan?, sharing: Boolean, working: Boolean, error: String?, onApply: () -> Unit, joining: String? = null, setupStep: Int = 0, onCancel: () -> Unit) {
    val p = LocalPalette.current
    if (working) return SettingUpScreen(step = setupStep)
    // Joining from a friend's code or link: name the squad before anything is written (UX F15, same words as iOS).
    StepScreen(if (joining != null) "Join $joining?" else "What will change",
        if (joining != null) "This is what will change. Check it, then tap Set up." else "Check it, then tap Set up.",
        actions = {
            BigButton(if (plan?.dropped?.isNotEmpty() == true) "Replace and set up" else "Set up", Icons.Filled.Check, enabled = plan != null && !working, onClick = onApply)
            QuietButton("Cancel", onCancel)
        }) {
        if (plan == null) StatusLine(Kind.BAD, "Connect your radio first.")
        else {
            InfoCard { PlainWords.changes(plan, sharing).forEach { StatusLine(Kind.GOOD, it) } }
            if (plan.dropped.isNotEmpty()) InfoCard { StatusLine(Kind.WARN, "These will be replaced and removed from your radio: ${plan.dropped.joinToString(", ")}.") }
        }
        if (error != null) InfoCard { StatusLine(Kind.BAD, saveFailedWords(error), live = true) }
    }
}
