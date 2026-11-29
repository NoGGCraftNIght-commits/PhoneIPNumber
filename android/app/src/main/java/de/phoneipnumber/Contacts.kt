package de.phoneipnumber

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMade
import androidx.compose.material.icons.automirrored.rounded.CallMissed
import androidx.compose.material.icons.automirrored.rounded.CallReceived
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Two phone books: "Anrufe" (everyone you talked to) and "Gespeichert" (saved contacts). */
@Composable
fun ContactsTab(onCall: (String) -> Unit) {
    var saved by rememberSaveable { mutableStateOf(false) }
    val history by Book.history.collectAsState()
    val contacts by Book.contacts.collectAsState()
    var editing by remember { mutableStateOf<Book.Contact?>(null) }
    var adding by remember { mutableStateOf<Book.Contact?>(null) } // prefilled new contact
    var confirmClear by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Row(Modifier.padding(top = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Kontakte", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (!saved && history.isNotEmpty()) IconButton(onClick = { confirmClear = true }) {
                    Icon(Icons.Rounded.DeleteSweep, "Verlauf löschen", tint = Pal.muted)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                FilterChip(!saved, { saved = false }, { Text("Anrufe") }, leadingIcon = { Icon(Icons.Rounded.History, null, Modifier.size(18.dp)) })
                FilterChip(saved, { saved = true }, { Text("Gespeichert (${contacts.size})") }, leadingIcon = { Icon(Icons.Rounded.Star, null, Modifier.size(18.dp)) })
            }

            if (saved) {
                if (contacts.isEmpty()) Empty("Noch keine Kontakte. Tippe auf +, oder speichere eine Nummer aus „Anrufe“.")
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 96.dp)) {
                    items(contacts, key = { it.number }) { c ->
                        Row(entryRow().clickable { onCall(c.number) }, verticalAlignment = Alignment.CenterVertically) {
                            Avatar(c.name, 42.dp)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                Text(c.number, fontFamily = Mono, color = Pal.muted, fontSize = 14.sp)
                            }
                            IconButton(onClick = { editing = c }) { Icon(Icons.Rounded.Edit, "Bearbeiten", tint = Pal.muted) }
                            Icon(Icons.Rounded.Call, "Anrufen", tint = Pal.green)
                        }
                    }
                }
            } else {
                if (history.isEmpty()) Empty("Noch keine Anrufe. Hier erscheint jede Nummer, mit der du telefoniert hast.")
                val fmt = remember { SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY) }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(history, key = { it.time.toString() + it.number }) { e ->
                        val known = contacts.any { it.number == e.number }
                        val (icon, color, label) = when (e.kind) {
                            Book.Kind.In -> Triple(Icons.AutoMirrored.Rounded.CallReceived, Pal.green, "Eingehend")
                            Book.Kind.Out -> Triple(Icons.AutoMirrored.Rounded.CallMade, Pal.accent, "Ausgehend")
                            Book.Kind.Missed -> Triple(Icons.AutoMirrored.Rounded.CallMissed, Pal.red, "Verpasst")
                        }
                        Row(entryRow().clickable { onCall(e.number) }, verticalAlignment = Alignment.CenterVertically) {
                            Icon(icon, label, tint = color, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(Book.nameFor(e.number, e.name), fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                                    color = if (e.kind == Book.Kind.Missed) Pal.red else Pal.text)
                                Text("${e.number} · ${fmt.format(Date(e.time))}", fontFamily = Mono, color = Pal.muted, fontSize = 13.sp)
                            }
                            if (!known) IconButton(onClick = { adding = Book.Contact(e.name, e.number) }) {
                                Icon(Icons.Rounded.PersonAdd, "Speichern", tint = Pal.muted)
                            }
                            Icon(Icons.Rounded.Call, "Zurückrufen", tint = Pal.green)
                        }
                    }
                }
            }
        }
        if (saved) FloatingActionButton(
            onClick = { adding = Book.Contact("", "") }, containerColor = Pal.accent, contentColor = Pal.bg,
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
        ) { Icon(Icons.Rounded.Add, "Kontakt hinzufügen") }
    }

    adding?.let { ContactDialog(null, it) { adding = null } }
    editing?.let { ContactDialog(it, it) { editing = null } }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false }, containerColor = Pal.card,
        title = { Text("Anrufliste löschen?") },
        text = { Text("Gespeicherte Kontakte bleiben erhalten.") },
        confirmButton = { TextButton(onClick = { Book.clearHistory(); confirmClear = false }) { Text("Löschen", color = Pal.red) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Abbrechen") } },
    )
}

private fun entryRow() = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Pal.card)
    .border(1.dp, Pal.line, RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 12.dp)

@Composable
private fun Empty(text: String) =
    Text(text, color = Pal.muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 24.dp))

/** Add (existing == null) or edit/delete a saved contact. */
@Composable
private fun ContactDialog(existing: Book.Contact?, start: Book.Contact, onDone: () -> Unit) {
    var name by remember { mutableStateOf(start.name) }
    var number by remember { mutableStateOf(start.number.removePrefix("192.168.")) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDone, containerColor = Pal.card,
        title = { Text(if (existing == null) "Kontakt speichern" else "Kontakt bearbeiten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(name, { name = it }, "Name")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("192.168.", fontFamily = Mono, color = Pal.muted, modifier = Modifier.padding(end = 6.dp))
                    Field(number, { number = it.trim() }, "x.x", Modifier.weight(1f), mono = true)
                }
                ErrorText(error)
                if (existing != null) TextButton(onClick = { Book.deleteContact(existing); onDone() }) {
                    Icon(Icons.Rounded.DeleteOutline, null, tint = Pal.red); Spacer(Modifier.width(6.dp)); Text("Löschen", color = Pal.red)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val full = "192.168.$number"
                when {
                    name.isBlank() -> error = "Name fehlt"
                    !validNumber(full) -> error = "Nummer muss 192.168.x.x sein (0–255)"
                    else -> { Book.saveContact(existing, Book.Contact(name.trim(), full)); onDone() }
                }
            }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Abbrechen") } },
    )
}
