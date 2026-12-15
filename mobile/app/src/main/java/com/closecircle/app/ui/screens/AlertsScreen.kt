package com.closecircle.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.closecircle.app.data.AlertItem
import com.closecircle.app.data.AlertKind
import com.closecircle.app.domain.dayText
import com.closecircle.app.domain.leftText
import com.closecircle.app.ui.AppViewModel
import com.closecircle.app.ui.Cap
import com.closecircle.app.ui.CcCard
import com.closecircle.app.ui.GearButton
import com.closecircle.app.ui.PillButton
import com.closecircle.app.ui.UiState
import com.closecircle.app.ui.theme.Cc

// Invitations and zone arrivals/departures both come from the backend.
@Composable
fun AlertsScreen(ui: UiState, vm: AppViewModel, onSettings: () -> Unit) {
    val c = Cc.colors
    // Alerts that were unread when they reached this screen keep a "NOU" mark while the user stays here.
    var fresh by remember { mutableStateOf(emptySet<String>()) }
    val unread = ui.alerts.filter { it.unread }.map { it.id }
    LaunchedEffect(unread) {
        if (unread.isNotEmpty()) {
            fresh = fresh + unread
            vm.markAlertsRead()
        }
    }
    LazyColumn(Modifier.fillMaxSize().background(c.bg), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 24.dp)) {
        item {
            Row(Modifier.statusBarsPadding().fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Alerte", color = c.text, fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 38.sp)
                GearButton(onSettings)
            }
        }
        items(ui.invites, key = { it.id }) { inv ->
            Column(
                Modifier.padding(top = 20.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.darkCard).padding(16.dp),
            ) {
                Text("INVITAȚIE NOUĂ", color = c.onDarkAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                Text("${inv.by} te-a invitat în grupul „${inv.group}”", Modifier.padding(top = 6.dp), color = c.onDark, fontSize = 17.sp, fontWeight = FontWeight.Bold, lineHeight = 22.sp)
                Text("Expiră în ${leftText(inv.expiresAt - ui.now)}. Partajarea ta va fi oprită până o activezi.", Modifier.padding(top = 4.dp), color = c.onDarkMuted, fontSize = 13.sp, lineHeight = 18.sp)
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("Acceptă", { vm.answerInvite(inv, accept = true) }, Modifier.weight(1f), container = Color.White, content = Color(0xFF16211F))
                    PillButton("Refuză", { vm.answerInvite(inv, accept = false) }, Modifier.weight(1f), container = Color.Transparent, content = c.onDark, border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)))
                }
            }
        }
        item {
            // For an invitation email: the code (or the link, which fills it in) joins the group.
            Row(Modifier.padding(top = 20.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    ui.inviteCode, vm::setInviteCode, Modifier.weight(1f), singleLine = true,
                    label = { Text("Am un cod de invitație") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
                PillButton("Intră", vm::redeemInvite, enabled = ui.inviteCode.isNotBlank())
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
        if (ui.alerts.isEmpty()) item {
            Text(
                "Nicio alertă. Când un membru ajunge într-o zonă a grupului sau pleacă din ea, apare aici.",
                Modifier.padding(top = 12.dp), color = c.muted, fontSize = 15.sp, lineHeight = 21.sp,
            )
        }
        ui.alerts.forEachIndexed { i, a ->
            val day = dayText(a.at, ui.now)
            if (i == 0 || dayText(ui.alerts[i - 1].at, ui.now) != day) item(key = "day-$day-$i") {
                Cap(day, Modifier.padding(top = 12.dp, bottom = 8.dp))
            }
            item(key = a.id) {
                AlertRow(a, isNew = a.id in fresh)
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun AlertRow(a: AlertItem, isNew: Boolean) {
    val c = Cc.colors
    val (bg, fg, icon) = when (a.kind) {
        AlertKind.ARRIVE -> Triple(c.accentSoft, c.accentFg, Icons.AutoMirrored.Outlined.ArrowForward)
        AlertKind.LEAVE -> Triple(c.amberBg, c.amberFg, Icons.AutoMirrored.Outlined.ArrowBack)
        AlertKind.STOP -> Triple(c.soft, c.muted, Icons.Outlined.Lock)
        AlertKind.EXPIRED -> Triple(c.soft, c.muted, Icons.Outlined.Notifications)
    }
    CcCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
                Icon(icon as ImageVector, null, tint = fg, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(a.who) }
                        append(a.verb)
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(a.what) }
                        append(a.tail)
                    },
                    color = c.text, fontSize = 15.sp, lineHeight = 20.sp,
                )
                Text(a.meta, color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                if (isNew) {
                    Text(
                        "NOU",
                        Modifier.padding(top = 6.dp).clip(CircleShape).background(c.accentSoft).padding(horizontal = 10.dp, vertical = 4.dp),
                        color = c.accentFg, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold,
                    )
                }
                if (a.delayed) {
                    Text(
                        "ÎNTÂRZIAT ${a.delayMin} MIN",
                        Modifier.padding(top = 6.dp).clip(CircleShape).background(c.amberBg).padding(horizontal = 10.dp, vertical = 4.dp),
                        color = c.amberFg, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold,
                    )
                }
            }
        }
    }
}
