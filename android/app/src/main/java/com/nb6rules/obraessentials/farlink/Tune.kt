package com.nb6rules.obraessentials.farlink

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nb6rules.obraessentials.*

private val Warn = Color(0xFFFFB300)
private val Danger = Color(0xFFFF5252)

@Composable
fun TuneView() {
    var editing by remember { mutableStateOf<ParamDef?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val b = FarLinkBle
    val connected by b.connected

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            if (!connected) Text("Connect to a controller to read and change settings.", color = Color.Gray)
            else if (FD.flashReadAddr.any { !b.seen[it] }) Text("Reading settings… ${(0 until 256).count { b.seen[it] }} / 256 registers", color = Color.Gray, fontSize = 13.sp)
            if (connected && !b.motorStopped) Text("Editing is locked until the controller reports the motor stopped.", color = Warn)
        }
        ParamCatalog.all.groupBy { it.group }.forEach { (group, defs) ->
            item { Box(Modifier.padding(top = 16.dp, bottom = 4.dp)) { SectionTitle(group) } }
            defs.forEach { def ->
                item {
                    val has = connected && b.seen[def.address]
                    Row(Modifier.fillMaxWidth().clickable(enabled = has) { editing = def }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(def.name + if (def.risk == Risk.HIGH) "  ⚠" else "", Modifier.weight(1f))
                        Text(if (has) def.format(def.display(b.words[def.address])) else "–", color = Color.Gray)
                        when (b.pending[def.address]?.state) {
                            WriteState.WAITING -> Text("  …", color = Color.Gray)
                            WriteState.VERIFIED -> Text("  ✓", color = Color(0xFF35D07F))
                            WriteState.MISMATCH, WriteState.TIMED_OUT -> Text("  ✕", color = Danger)
                            null -> {}
                        }
                    }
                    HorizontalDivider(color = Theme.stroke)
                }
            }
        }
        item {
            OutlinedButton({ confirmReset = true }, Modifier.fillMaxWidth().padding(top = 16.dp), enabled = connected) { Text("Reset controller to apply changes") }
            Text("Some settings (direction, rated voltage, pole pairs) only take effect after a reset. Afterwards, power-cycle the controller and reconnect to confirm the new values were kept.",
                color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
        }
    }

    editing?.let { def -> EditDialog(def) { editing = null } }
    if (confirmReset) AlertDialog({ confirmReset = false },
        confirmButton = { TextButton({ confirmReset = false; message = b.resetController() }) { Text("Reset now", color = Danger) } },
        dismissButton = { TextButton({ confirmReset = false }) { Text("Cancel") } },
        title = { Text("Reset the controller?") },
        text = { Text("The motor will be disabled for a moment. Only do this with the vehicle stationary and supported.") })
    message?.let { m -> AlertDialog({ message = null }, { TextButton({ message = null }) { Text("OK") } }, title = { Text("Couldn't reset") }, text = { Text(m) }) }
}

@Composable
private fun EditDialog(def: ParamDef, close: () -> Unit) {
    val b = FarLinkBle
    val current = def.display(b.words[def.address])
    var text by remember { mutableStateOf(def.number(current)) }
    var choice by remember { mutableStateOf(current.toInt()) }
    var confirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val typed = if (def.options != null) choice.toDouble() else text.replace(',', '.').toDoubleOrNull()

    fun write() {
        val v = typed ?: return
        confirm = false
        error = b.write(def.address, def.encode(v, b.words[def.address]))
    }

    AlertDialog(close, title = { Text(if (confirm) "Write ${def.format(typed!!.coerceIn(def.min, def.max))} to ${def.name}?" else def.name) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (confirm) {
                Text("Currently ${def.format(current)}. Make sure the vehicle is stationary and the wheel is off the ground for the first test.")
            } else {
                Text(def.help, fontSize = 14.sp)
                if (def.risk == Risk.HIGH) Text("High risk — wrong values can damage the motor, controller or battery.", color = Danger, fontSize = 13.sp)
                if (def.risk == Risk.MEDIUM) Text("Changes how the vehicle drives. Test carefully.", color = Warn, fontSize = 13.sp)
                Text("On controller: ${def.format(current)}", fontWeight = FontWeight.SemiBold)
                if (def.options != null) Row {
                    def.options.forEachIndexed { i, o -> FilterChip(choice == i, { choice = i }, { Text(o) }, Modifier.padding(end = 6.dp)) }
                } else {
                    OutlinedTextField(text, { text = it }, label = { Text("New value ${def.unit}") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    Text("Allowed ${def.number(def.min)} – ${def.number(def.max)} ${def.unit}", color = Color.Gray, fontSize = 12.sp)
                    if (typed != null && (typed < def.min || typed > def.max)) Text("Out of range — will be clamped.", color = Warn, fontSize = 12.sp)
                    if (typed != null && def.risk == Risk.HIGH && current > 0 && typed > current * 1.2) Text("That's more than 20% above the current value.", color = Warn, fontSize = 12.sp)
                }
                b.pending[def.address]?.let { p ->
                    when (p.state) {
                        WriteState.WAITING -> Text("Sent — waiting for the controller to report the new value…")
                        WriteState.VERIFIED -> Text("Controller confirmed the new value.", color = Color(0xFF35D07F))
                        WriteState.MISMATCH -> Text("Controller still reports ${def.format(def.display(p.got))}. It may have rejected the value.", color = Danger)
                        WriteState.TIMED_OUT -> Text("No confirmation within 5 s. Check the value after reconnecting.", color = Warn)
                    }
                }
                error?.let { Text(it, color = Danger) }
                if (!b.motorStopped) Text("Stop the motor to write.", color = Warn, fontSize = 12.sp)
                Text("Register 0x%02X · raw 0x%04X".format(def.address, b.words[def.address]), color = Color.Gray, fontSize = 11.sp)
            }
        }
    }, confirmButton = {
        TextButton({ if (confirm || def.risk == Risk.LOW) write() else confirm = true },
            enabled = typed != null && b.motorStopped && def.encode(typed, b.words[def.address]) != b.words[def.address]) { Text(if (confirm) "Write" else "Write to controller") }
    }, dismissButton = { TextButton({ if (confirm) confirm = false else close() }) { Text(if (confirm) "Back" else "Close") } })
}
