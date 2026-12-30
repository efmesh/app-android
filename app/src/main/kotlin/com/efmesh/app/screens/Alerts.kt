// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.screens

import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.efmesh.app.model.MessageAlerts
import com.efmesh.app.ui.BigButton
import com.efmesh.app.ui.ButtonStyle
import com.efmesh.app.ui.InfoCard
import com.efmesh.app.ui.LocalPalette

/**
 * The notification ask, in context: shown once, the first time someone comes back to EF Mesh after squad or
 * direct messages came in while it was in the background and the phone couldn't show them. [forGood]: the phone
 * won't ask (notifications turned off in Settings), so the button goes there.
 */
@Composable
fun NotificationAskCard(missed: Int, forGood: Boolean, onAllow: () -> Unit, onNotNow: () -> Unit) {
    val p = LocalPalette.current
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        InfoCard {
            Text(MessageAlerts.ASK_TITLE, fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading() })
            Text(MessageAlerts.askText(missed), fontSize = 17.sp, color = p.text)
            if (forGood) Text(MessageAlerts.ASK_FOR_GOOD, fontSize = 16.sp, color = p.secondary)
            BigButton(if (forGood) MessageAlerts.ASK_SETTINGS else MessageAlerts.ASK_ALLOW, onClick = onAllow)
            BigButton(MessageAlerts.ASK_NOT_NOW, style = ButtonStyle.SECONDARY, onClick = onNotNow)
        }
    }
}
