package de.phoneipnumber

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class Account(
    val id: Long, val username: String, val number: String, val role: String,
    val disabled: Boolean, val hasKey: Boolean, val online: Boolean,
)

private fun parse(a: JSONArray) = (0 until a.length()).map { i ->
    val o = a.getJSONObject(i)
    val u = o.getJSONObject("user")
    Account(u.getLong("id"), u.getString("username"), u.getString("number"), u.getString("role"),
        u.getBoolean("disabled"), u.getBoolean("hasApiKey"), o.getBoolean("online"))
}

private fun roleColor(role: String) = when (role) {
    "admin" -> Color(0xFFA78BFA)
    "bot" -> Color(0xFF60A5FA)
    else -> Color(0xFF2DD4BF)
}

private fun roleName(role: String) = when (role) {
    "admin" -> "Admin"
    "bot" -> "Bot"
    else -> "Nutzer"
}

@Composable
fun AccountsTab() {
    var list by remember { mutableStateOf<List<Account>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Account?>(null) }
    var creating by remember { mutableStateOf(false) }
    var shownKey by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(reload) {
        loading = true
        try { list = parse(Api.arr("/api/users")); error = "" } catch (e: Exception) { error = e.german() }
        loading = false
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Row(Modifier.padding(top = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Konten", fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Text("${list.size} Konten · ${list.count { it.online }} online", color = Pal.muted, fontSize = 13.sp)
                }
                if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, "Neu laden") }
            }
            ErrorText(error)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 96.dp)) {
                items(list, key = { it.id }) { a -> AccountRow(a) { editing = a } }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { creating = true }, containerColor = Pal.accent, contentColor = Pal.bg,
            icon = { Icon(Icons.Rounded.PersonAdd, null) }, text = { Text("Konto") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
        )
    }

    if (creating) CreateDialog(onDismiss = { creating = false }) { name, key ->
        creating = false; reload++
        if (key.isNotEmpty()) shownKey = name to key
    }
    editing?.let { a ->
        EditSheet(a, onDismiss = { editing = null; reload++ }, onKey = { shownKey = a.username to it })
    }
    shownKey?.let { (name, key) -> KeyDialog(name, key) { shownKey = null } }
}

@Composable
private fun AccountRow(a: Account, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Pal.card)
            .border(1.dp, Pal.line, RoundedCornerShape(18.dp)).clickable(onClick = onClick)
            .padding(14.dp).alpha(if (a.disabled) 0.5f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Avatar(a.username, 44.dp, roleColor(a.role))
            if (a.online) Box(Modifier.align(Alignment.BottomEnd).size(12.dp).clip(RoundedCornerShape(50)).background(Pal.card).padding(2.dp)) { Dot(Pal.green) }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(a.username, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                if (a.disabled) { Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.Block, "gesperrt", tint = Pal.red, modifier = Modifier.size(15.dp)) }
            }
            Text(a.number, fontFamily = Mono, color = Pal.muted, fontSize = 14.sp)
        }
        val c = roleColor(a.role)
        Text(roleName(a.role), color = c, fontSize = 12.sp,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@Composable
private fun CreateDialog(onDismiss: () -> Unit, onCreated: (String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var name by remember { mutableStateOf("") }
    var bot by remember { mutableStateOf(false) }
    var pass by remember { mutableStateOf(randomPassword()) }
    var number by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Pal.card,
        title = { Text("Neues Konto") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!bot, { bot = false }, { Text("Person") }, leadingIcon = { Icon(Icons.Rounded.Person, null, Modifier.size(18.dp)) })
                    FilterChip(bot, { bot = true }, { Text("Bot") }, leadingIcon = { Icon(Icons.Rounded.SmartToy, null, Modifier.size(18.dp)) })
                }
                Field(name, { name = it.lowercase().trim() }, "Benutzername")
                if (!bot) Field(pass, { pass = it }, "Passwort", mono = true, trailing = {
                    Row {
                        IconButton(onClick = { pass = randomPassword() }) { Icon(Icons.Rounded.Casino, "Generieren") }
                        IconButton(onClick = { copy(ctx, pass, "Passwort", sensitive = true) }) { Icon(Icons.Rounded.ContentCopy, "Kopieren") }
                    }
                })
                Field(number, { number = it.trim() }, "Nummer (optional)", placeholder = "automatisch", mono = true)
                if (bot) Text("Bots melden sich mit einem API-Key an statt mit Passwort. Der Key wird nach dem Erstellen einmal angezeigt.", color = Pal.muted, fontSize = 13.sp)
                ErrorText(error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && name.length >= 3, onClick = {
                busy = true; error = ""
                scope.launch {
                    try {
                        val body = JSONObject().put("username", name).put("role", if (bot) "bot" else "user")
                        if (!bot) body.put("password", pass)
                        if (number.isNotEmpty()) body.put("number", number)
                        val r = Api.obj("POST", "/api/users", body)
                        onCreated(name, r.optString("apiKey"))
                    } catch (e: Exception) { error = e.german() } finally { busy = false }
                }
            }) { Text("Erstellen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen", color = Pal.muted) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditSheet(start: Account, onDismiss: () -> Unit, onKey: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var a by remember { mutableStateOf(start) }
    var number by remember { mutableStateOf(start.number) }
    var pass by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    val isAdmin = a.role == "admin"
    val me by Phone.me.collectAsState()

    fun act(ok: String, block: suspend () -> Unit) {
        msg = ""; error = ""
        scope.launch { try { block(); msg = ok } catch (e: Exception) { error = e.german() } }
    }
    fun patch(body: JSONObject, ok: String) = act(ok) {
        val u = Api.obj("PATCH", "/api/users/${a.id}", body)
        a = a.copy(number = u.getString("number"), disabled = u.getBoolean("disabled"))
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Pal.card) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(a.username, 56.dp, roleColor(a.role))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.username, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("${a.number} · ${roleName(a.role)}" + if (a.online) " · online" else "", fontFamily = Mono, color = Pal.muted, fontSize = 13.sp)
                }
            }
            if (a.number != me?.first) PrimaryButton("Anrufen", color = Pal.green, enabled = !a.disabled, onClick = { Phone.dial(a.number); onDismiss() })

            SectionLabel("Nummer")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Field(number, { number = it.trim() }, "192.168.x.x", Modifier.weight(1f), mono = true)
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(enabled = number != a.number, onClick = { patch(JSONObject().put("number", number), "Nummer geändert") }) { Text("OK") }
            }

            if (a.role != "bot") {
                SectionLabel("Passwort zurücksetzen")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Field(pass, { pass = it }, "Neues Passwort", Modifier.weight(1f), mono = true, trailing = {
                        IconButton(onClick = { pass = randomPassword() }) { Icon(Icons.Rounded.Casino, "Generieren") }
                    })
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(enabled = pass.length >= 8, onClick = {
                        copy(ctx, pass, "Passwort", sensitive = true)
                        patch(JSONObject().put("password", pass), "Passwort gesetzt und kopiert. Alte Sitzungen sind abgemeldet.")
                    }) { Text("OK") }
                }
            }

            SectionLabel("API-Key")
            Text(if (a.hasKey) "Aktiv. Damit kann sich ein Bot oder Programm als ${a.number} verbinden." else "Kein Key.", color = Pal.muted, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    act("Neuer Key erstellt") {
                        val k = Api.obj("POST", "/api/users/${a.id}/apikey").getString("apiKey")
                        a = a.copy(hasKey = true); onKey(k)
                    }
                }) { Icon(Icons.Rounded.Key, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(if (a.hasKey) "Neu erzeugen" else "Erzeugen") }
                if (a.hasKey) OutlinedButton(onClick = {
                    act("Key widerrufen") { Api.call("DELETE", "/api/users/${a.id}/apikey"); a = a.copy(hasKey = false) }
                }) { Text("Widerrufen", color = Pal.red) }
            }

            if (!isAdmin) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Gesperrt", fontWeight = FontWeight.SemiBold)
                        Text("Kann sich nicht anmelden und nicht angerufen werden", color = Pal.muted, fontSize = 13.sp)
                    }
                    Switch(a.disabled, { patch(JSONObject().put("disabled", it), if (it) "Gesperrt" else "Entsperrt") },
                        colors = SwitchDefaults.colors(checkedTrackColor = Pal.red))
                }
                OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, null, tint = Pal.red); Spacer(Modifier.width(8.dp)); Text("Konto löschen", color = Pal.red)
                }
            }
            if (msg.isNotEmpty()) Text(msg, color = Pal.green, fontSize = 14.sp)
            ErrorText(error)
        }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false }, containerColor = Pal.card,
        title = { Text("${a.username} löschen?") },
        text = { Text("Das Konto und die Nummer ${a.number} werden endgültig entfernt.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                act("Gelöscht") { Api.call("DELETE", "/api/users/${a.id}"); onDismiss() }
            }) { Text("Löschen", color = Pal.red) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
    )
}

@Composable
private fun KeyDialog(name: String, key: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = {}, containerColor = Pal.card,
        icon = { Icon(Icons.Rounded.Key, null, tint = Pal.accent) },
        title = { Text("API-Key für $name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SelectionContainer {
                    Text(key, fontFamily = Mono, fontSize = 14.sp,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Pal.card2).padding(12.dp))
                }
                Text("Wird nur jetzt angezeigt. Der Server speichert nur einen Hash.", color = Pal.amber, fontSize = 13.sp)
                Text("Nutzung: Header  Authorization: Bearer <key>", fontFamily = Mono, color = Pal.muted, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = { copy(ctx, key, "API-Key", sensitive = true) }) { Text("Kopieren") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fertig") } },
    )
}
