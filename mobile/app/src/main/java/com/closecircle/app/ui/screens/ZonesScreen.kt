package com.closecircle.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.closecircle.app.data.Zone
import com.closecircle.app.domain.ZoneForm
import com.closecircle.app.domain.radiusText
import com.closecircle.app.ui.AppViewModel
import com.closecircle.app.ui.Cap
import com.closecircle.app.ui.CcCard
import com.closecircle.app.ui.CcSwitch
import com.closecircle.app.ui.GearButton
import com.closecircle.app.ui.MapCanvas
import com.closecircle.app.ui.PillButton
import com.closecircle.app.ui.UiState
import com.closecircle.app.ui.ZoneCircle
import com.closecircle.app.ui.ZoneEditor
import com.closecircle.app.ui.outlined
import com.closecircle.app.ui.theme.Cc
import java.util.Locale

/** Which dialog is open: a new zone, editing one, or confirming a delete. */
private sealed interface ZoneDialogState {
    data object New : ZoneDialogState
    data class Edit(val zone: Zone) : ZoneDialogState
    data class Delete(val zone: Zone) : ZoneDialogState
}

// Zones come from the backend for the selected group. Every member sees them; the owner and admins can change them.
@Composable
fun ZonesScreen(ui: UiState, vm: AppViewModel, onSettings: () -> Unit) {
    val c = Cc.colors
    val elder = Cc.elder
    val group = ui.group
    val canManage = group?.canManageZones == true && !elder
    var open by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<ZoneDialogState?>(null) }

    LazyColumn(Modifier.fillMaxSize().background(c.bg), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 24.dp)) {
        item {
            Row(Modifier.statusBarsPadding().fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("Zone", color = c.text, fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 38.sp)
                    Text("${group?.name ?: "Grupul tău"} · ${zoneCount(ui.zones.size)}", color = c.muted, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (canManage) PillButton("+ Zonă nouă", { dialog = ZoneDialogState.New }, Modifier.widthIn(min = 0.dp))
                    GearButton(onSettings)
                }
            }
            Spacer(Modifier.height(20.dp))
        }
        if (ui.zones.isEmpty()) item {
            val text = when {
                group == null -> "Creează mai întâi un grup pe ecranul Hartă."
                canManage -> "Nicio zonă încă. Adaugă una cu „+ Zonă nouă”: un nume, un centru și o rază."
                else -> "Grupul nu are încă zone. Le pot adăuga proprietarul sau administratorii grupului."
            }
            Text(text, color = c.muted, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(vertical = 8.dp))
        }
        items(ui.zones, key = { it.id }) { z ->
            ZoneCard(
                z, open == z.id && !elder, ui, vm, canManage,
                onToggle = { open = if (open == z.id) null else z.id },
                onEdit = { dialog = ZoneDialogState.Edit(z) },
                onDelete = { dialog = ZoneDialogState.Delete(z) },
            )
            Spacer(Modifier.height(12.dp))
        }
        if (!elder && ui.zones.isNotEmpty()) item {
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Outlined.Info, null, tint = c.muted, modifier = Modifier.size(18.dp))
                Text("Alertele de sosire și plecare din zone vor fi trimise într-o versiune viitoare; alegerile de mai sus sunt păstrate pe telefon.", color = c.muted, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
    }

    if (group != null) when (val d = dialog) {
        null -> Unit
        ZoneDialogState.New -> {
            // Start the center on a member who shares a position, which is usually near where zones are wanted.
            val near = ui.members.firstOrNull { it.latitude != null && it.longitude != null }
            ZoneEditor("Zonă nouă", "Creează", ZoneForm.new(near?.latitude, near?.longitude), { dialog = null }) { vm.createZone(group, it) }
        }
        is ZoneDialogState.Edit -> ZoneEditor("Editează zona", "Salvează", ZoneForm.of(d.zone), { dialog = null }) { vm.updateZone(group, d.zone, it) }
        is ZoneDialogState.Delete -> DeleteZoneDialog(d.zone, { dialog = null }) { vm.deleteZone(group, d.zone) }
    }
}

private fun zoneCount(n: Int) = when (n) {
    0 -> "nicio zonă"
    1 -> "o zonă"
    in 2..19 -> "$n zone"
    else -> "$n de zone"
}

@Composable
private fun ZoneCard(
    z: Zone,
    open: Boolean,
    ui: UiState,
    vm: AppViewModel,
    canManage: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = Cc.colors
    val radius = "rază ${radiusText(z.radiusM)}"
    CcCard(Modifier.fillMaxWidth()) {
        Column {
            AnimatedVisibility(open) {
                Box(Modifier.fillMaxWidth().height(112.dp), contentAlignment = Alignment.Center) {
                    MapCanvas()
                    ZoneCircle(84.dp, center = true)
                }
            }
            Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!open) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(if (z.enabled) c.accentSoft else c.amberBg),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.LocationOn, null, tint = if (z.enabled) c.accentFg else c.amberFg) }
                }
                Column(Modifier.weight(1f)) {
                    Text(z.name, color = c.text, fontWeight = FontWeight.Bold, fontSize = if (open) 18.sp else 16.sp)
                    if (!open) Text(if (z.enabled) radius else "$radius · dezactivată", color = c.muted, fontSize = 12.sp)
                }
                if (open) Text(radius, color = c.muted, fontSize = 14.sp)
                else Icon(Icons.Outlined.KeyboardArrowRight, null, tint = c.muted)
            }
            AnimatedVisibility(open) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    Text("Centru: ${coordinate(z.latitude)}, ${coordinate(z.longitude)}", color = c.muted, fontSize = 13.sp)
                    if (canManage) {
                        val group = ui.group
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(if (z.enabled) "Zonă activă" else "Zonă dezactivată", color = c.text, fontWeight = FontWeight.SemiBold)
                            CcSwitch(z.enabled, { on -> if (group != null) vm.setZoneEnabled(group, z, on) }, "Zonă activă")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onEdit) { Text("Editează", color = c.accentFg, fontWeight = FontWeight.Bold) }
                            TextButton(onDelete) { Text("Șterge", color = c.red, fontWeight = FontWeight.Bold) }
                        }
                    }
                    if (ui.members.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Cap("MĂ ANUNȚĂ CÂND")
                        Spacer(Modifier.height(6.dp))
                        ui.members.forEach { m ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(m.name, Modifier.weight(1f), color = c.text, fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf("in" to "Sosește", "out" to "Pleacă").forEach { (k, label) ->
                                        val key = "${z.id}-${m.id}-$k"
                                        val on = key in ui.zoneNotify
                                        Text(
                                            label,
                                            Modifier.widthIn(min = 84.dp).outlined(on).clickable { vm.toggleZoneNotify(key) }.padding(horizontal = 16.dp, vertical = 8.dp),
                                            color = if (on) c.accentFg else c.text, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Five decimals is about one metre: enough to recognise the place without long numbers. */
private fun coordinate(degrees: Double) = String.format(Locale.ROOT, "%.5f", degrees)

@Composable
private fun DeleteZoneDialog(zone: Zone, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val c = Cc.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text("Ștergi zona ${zone.name}?", color = c.text, fontWeight = FontWeight.ExtraBold) },
        text = { Text("Zona dispare pentru toți membrii grupului.", color = c.muted) },
        confirmButton = { TextButton({ onDismiss(); onConfirm() }) { Text("Șterge", color = c.red, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onDismiss) { Text("Anulează", color = c.text) } },
    )
}
