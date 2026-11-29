package de.phoneipnumber

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.SecureRandom

// ---------------- theme ----------------

object Pal {
    val accent = if (BuildConfig.ADMIN) Color(0xFFA78BFA) else Color(0xFF2DD4BF)
    val bg = Color(0xFF0A0E14)
    val card = Color(0xFF121821)
    val card2 = Color(0xFF1A2230)
    val line = Color(0xFF253041)
    val text = Color(0xFFE6EAF2)
    val muted = Color(0xFF8B95A7)
    val green = Color(0xFF22C55E)
    val red = Color(0xFFEF4444)
    val amber = Color(0xFFF59E0B)
}

val Mono = FontFamily.Monospace

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Pal.accent, onPrimary = Pal.bg,
        secondary = Pal.accent, onSecondary = Pal.bg,
        background = Pal.bg, onBackground = Pal.text,
        surface = Pal.card, onSurface = Pal.text,
        surfaceVariant = Pal.card2, onSurfaceVariant = Pal.muted,
        surfaceContainer = Pal.card, surfaceContainerLow = Pal.card,
        surfaceContainerHigh = Pal.card2, surfaceContainerHighest = Pal.card2,
        outline = Pal.line, outlineVariant = Pal.line,
        error = Pal.red,
    ),
    content = content,
)

// ---------------- shared components ----------------

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String,
    modifier: Modifier = Modifier, password: Boolean = false, placeholder: String = "",
    keyboard: KeyboardType = KeyboardType.Text, mono: Boolean = false, trailing: @Composable (() -> Unit)? = null,
) {
    var show by remember { mutableStateOf(false) }
    val eye: @Composable () -> Unit = {
        IconButton(onClick = { show = !show }) { Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, "Anzeigen") }
    }
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) },
        placeholder = { if (placeholder.isNotEmpty()) Text(placeholder, color = Pal.line) },
        singleLine = true, shape = RoundedCornerShape(14.dp),
        textStyle = LocalTextStyle.current.copy(fontFamily = if (mono) Mono else null),
        visualTransformation = if (password && !show) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard),
        trailingIcon = trailing ?: (if (password) eye else null),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, color: Color = Pal.accent) {
    Button(
        onClick = onClick, enabled = enabled && !busy, shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Pal.bg),
        modifier = modifier.fillMaxWidth().height(52.dp),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = Pal.bg, strokeWidth = 2.5.dp)
        else Text(text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}

@Composable
fun ErrorText(msg: String) {
    if (msg.isNotEmpty()) Text(msg, color = Pal.red, fontSize = 14.sp, modifier = Modifier.padding(vertical = 6.dp))
}

@Composable
fun CardBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Pal.card)
        .border(1.dp, Pal.line, RoundedCornerShape(20.dp)).padding(18.dp),
    content = content,
)

@Composable
fun SectionLabel(text: String) =
    Text(text.uppercase(), color = Pal.muted, fontSize = 12.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold)

@Composable
fun Avatar(name: String, size: Dp, color: Color = Pal.accent) = Box(
    Modifier.size(size).clip(CircleShape).background(color.copy(alpha = 0.18f)).border(1.dp, color.copy(alpha = 0.5f), CircleShape),
    contentAlignment = Alignment.Center,
) { Text(name.take(1).uppercase().ifEmpty { "#" }, color = color, fontSize = (size.value * 0.4f).sp, fontWeight = FontWeight.Bold) }

@Composable
fun Dot(color: Color) = Box(Modifier.size(8.dp).clip(CircleShape).background(color))

@Composable
fun RoundAction(icon: ImageVector, label: String, bg: Color, fg: Color = Color.White, size: Dp = 72.dp, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size).clip(CircleShape).background(bg).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = fg, modifier = Modifier.size(size * 0.42f))
        }
        Spacer(Modifier.height(8.dp))
        Text(label, color = Pal.muted, fontSize = 13.sp)
    }
}

fun copy(ctx: Context, text: String, what: String, sensitive: Boolean = false) {
    val clip = ClipData.newPlainText(what, text)
    // Hides the clipboard preview so passwords/keys do not pop up on screen.
    if (sensitive) clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    Toast.makeText(ctx, "$what kopiert", Toast.LENGTH_SHORT).show()
}

fun randomPassword(): String {
    val chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    val r = SecureRandom()
    return (1..12).map { chars[r.nextInt(chars.length)] }.joinToString("")
}

// ---------------- root ----------------

@Composable
fun Root() {
    val ctx = LocalContext.current
    var authed by remember { mutableStateOf(Store.token.isNotEmpty()) }
    val invalid by Phone.sessionInvalid.collectAsState()
    val call by Phone.call.collectAsState()
    LaunchedEffect(invalid) {
        if (invalid) { Store.token = ""; PhoneService.stop(ctx); authed = false; Phone.sessionInvalid.value = false }
    }
    Box(Modifier.fillMaxSize().background(Pal.bg)) {
        if (!authed) AuthScreen { authed = true; PhoneService.start(ctx) }
        else Home(onLogout = { PhoneService.stop(ctx); Store.token = ""; authed = false })
        AnimatedVisibility(call.phase != Phase.Idle, enter = fadeIn() + slideInVertically { it / 5 }, exit = fadeOut()) {
            CallScreen(call)
        }
    }
}

// ---------------- auth / setup ----------------

@Composable
fun AuthScreen(onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableStateOf("server") }
    var server by rememberSaveable { mutableStateOf(Store.server) }
    var user by rememberSaveable { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var pass2 by remember { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var fp by rememberSaveable { mutableStateOf("") } // fingerprint waiting for confirmation
    var pending by rememberSaveable { mutableStateOf("") } // host:port waiting for confirmation
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    fun go(block: suspend () -> Unit) {
        error = ""; busy = true
        scope.launch { try { block() } catch (e: Exception) { error = e.german() } finally { busy = false } }
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(64.dp).clip(RoundedCornerShape(20.dp))
                .background(Brush.linearGradient(listOf(Pal.accent, Pal.accent.copy(alpha = 0.45f)))),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Call, null, tint = Pal.bg, modifier = Modifier.size(32.dp)) }
        Spacer(Modifier.height(20.dp))
        Text(if (BuildConfig.ADMIN) "PhoneIPNumber Admin" else "PhoneIPNumber", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text(
            when (step) {
                "setup" -> "Server einrichten"
                "login" -> "Anmelden bei $server"
                else -> "Privat telefonieren über Tailscale"
            },
            color = Pal.muted, modifier = Modifier.padding(top = 4.dp, bottom = 28.dp),
        )

        when (step) {
            "server" -> {
                Field(server, { server = it }, "Server-Adresse", placeholder = "100.x.y.z oder 192.168.1.50", keyboard = KeyboardType.Uri, mono = true)
                Text("Tailscale-IP (100.x / *.ts.net), Heimnetz-IP (z. B. 192.168.1.50) oder öffentliche IP des Servers.",
                    color = Pal.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                ErrorText(error)
                Spacer(Modifier.height(16.dp))
                PrimaryButton("Weiter", busy = busy, enabled = server.isNotBlank(), onClick = {
                    val s = Api.normalizeServer(server)
                    if (s == null) { error = "Bitte eine IP-Adresse oder *.ts.net-Namen eingeben"; return@PrimaryButton }
                    go {
                        Store.token = ""
                        if (s.tailscale) {
                            Store.pin = ""
                            connectInfo(s.hostPort, onSetup = { step = "setup" }, onLogin = { step = "login" }, onError = { error = it })
                            server = s.hostPort
                        } else {
                            fp = Api.probe(s.hostPort); pending = s.hostPort; step = "pin"
                        }
                    }
                })
            }
            "pin" -> {
                CardBox {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Lock, null, tint = Pal.amber, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Server-Schlüssel prüfen", fontWeight = FontWeight.SemiBold)
                    }
                    Text("Ohne Tailscale schützt nur dieser Schlüssel vor Mithören. Vergleiche ihn mit dem Server-Log oder dem Web-Dashboard:",
                        color = Pal.muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
                    Text(fp, fontFamily = Mono, fontSize = 15.sp, lineHeight = 24.sp)
                    Text("journalctl -u phoneipnumber | grep Fingerprint", fontFamily = Mono, fontSize = 11.sp, color = Pal.accent, modifier = Modifier.padding(top = 8.dp))
                }
                ErrorText(error)
                Spacer(Modifier.height(16.dp))
                PrimaryButton("Stimmt überein, verbinden", busy = busy, onClick = {
                    go {
                        Store.pin = fp
                        connectInfo(pending, onSetup = { step = "setup" }, onLogin = { step = "login" }, onError = { error = it; Store.pin = "" })
                        server = pending
                    }
                })
                TextButton(onClick = { step = "server"; fp = ""; error = "" }, modifier = Modifier.fillMaxWidth()) {
                    Text("Stimmt nicht – abbrechen", color = Pal.red)
                }
            }
            "setup" -> {
                CardBox {
                    Text("Erster Start", fontWeight = FontWeight.SemiBold)
                    Text("Der Einrichtungscode steht im Server-Log:", color = Pal.muted, fontSize = 13.sp)
                    Text("journalctl -u phoneipnumber | grep Setup | tail -1", fontFamily = Mono, fontSize = 12.sp, color = Pal.accent, modifier = Modifier.padding(top = 6.dp))
                }
                Spacer(Modifier.height(16.dp))
                Field(code, { code = it.uppercase() }, "Einrichtungscode", placeholder = "XXXXX-XXXXX", mono = true)
                Spacer(Modifier.height(10.dp))
                Field(user, { user = it.lowercase().trim() }, "Admin-Benutzername")
                Spacer(Modifier.height(10.dp))
                Field(pass, { pass = it }, "Passwort (min. 8 Zeichen)", password = true)
                Spacer(Modifier.height(10.dp))
                Field(pass2, { pass2 = it }, "Passwort wiederholen", password = true)
                ErrorText(error)
                Spacer(Modifier.height(16.dp))
                PrimaryButton("Server einrichten", busy = busy, enabled = code.isNotBlank() && user.isNotBlank() && pass.length >= 8, onClick = {
                    if (pass != pass2) { error = "Passwörter stimmen nicht überein"; return@PrimaryButton }
                    go {
                        val r = Api.obj("POST", "/api/setup", JSONObject().put("code", code).put("username", user).put("password", pass))
                        Store.token = r.getString("token"); onDone()
                    }
                })
            }
            else -> {
                Field(user, { user = it.lowercase().trim() }, "Benutzername")
                Spacer(Modifier.height(10.dp))
                Field(pass, { pass = it }, "Passwort", password = true)
                ErrorText(error)
                Spacer(Modifier.height(16.dp))
                PrimaryButton("Anmelden", busy = busy, enabled = user.isNotBlank() && pass.isNotEmpty(), onClick = {
                    go {
                        val r = Api.obj("POST", "/api/login", JSONObject().put("username", user).put("password", pass).put("admin", BuildConfig.ADMIN))
                        Store.token = r.getString("token"); onDone()
                    }
                })
            }
        }
        if (step != "server" && step != "pin") TextButton(onClick = { step = "server"; error = "" }, modifier = Modifier.padding(top = 8.dp)) {
            Text("Anderen Server wählen", color = Pal.muted)
        }
    }
}

/** Saves the server and decides between first-time setup and login. */
private suspend fun connectInfo(hostPort: String, onSetup: () -> Unit, onLogin: () -> Unit, onError: (String) -> Unit) {
    val setup = Api.obj("GET", "/api/info", server = hostPort).optBoolean("setupRequired")
    Store.server = hostPort
    when {
        !setup -> onLogin()
        BuildConfig.ADMIN -> onSetup()
        else -> onError("Server ist noch nicht eingerichtet. Der Admin richtet ihn mit der Admin-App ein.")
    }
}

// ---------------- home ----------------

@Composable
fun Home(onLogout: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = buildList {
        add("Telefon" to Icons.Rounded.Dialpad)
        add("Kontakte" to Icons.Rounded.Contacts)
        if (BuildConfig.ADMIN) add("Konten" to Icons.Rounded.Group)
        add("Profil" to Icons.Rounded.Person)
    }
    PermissionGate()
    LaunchedEffect(Unit) { Updater.check() }
    Scaffold(
        containerColor = Pal.bg,
        bottomBar = {
            NavigationBar(containerColor = Pal.card, tonalElevation = 0.dp) {
                tabs.forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(
                        selected = tab == i, onClick = { tab = i },
                        icon = { Icon(icon, label) }, label = { Text(label) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = Pal.accent.copy(alpha = 0.18f), selectedIconColor = Pal.accent, selectedTextColor = Pal.accent),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tabs[tab].first) {
                "Telefon" -> DialerTab()
                "Kontakte" -> ContactsTab(onCall = { Phone.dial(it) })
                "Konten" -> AccountsTab()
                else -> ProfileTab(onLogout)
            }
        }
    }
}

@SuppressLint("BatteryLife")
private fun askBattery(ctx: Context) {
    if (Store.askedBattery) return
    Store.askedBattery = true
    val pm = ctx.getSystemService(PowerManager::class.java)
    if (!pm.isIgnoringBatteryOptimizations(ctx.packageName)) runCatching {
        ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
    }
}

@Composable
fun PermissionGate() {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        PhoneService.start(ctx); askBattery(ctx)
    }
    LaunchedEffect(Unit) {
        val need = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isEmpty()) askBattery(ctx) else launcher.launch(need.toTypedArray())
    }
}

// ---------------- dialer ----------------

private fun typed(cur: String, k: Char): String {
    if (k == '.' && (cur.isEmpty() || cur.endsWith("."))) return cur
    val next = cur + k
    val parts = next.split(".")
    if (parts.size > 2 || parts.any { it.length > 3 || (it.isNotEmpty() && it.toInt() > 255) }) return cur
    return next
}

@Composable
fun DialerTab() {
    val ctx = LocalContext.current
    val me by Phone.me.collectAsState()
    val conn by Phone.conn.collectAsState()
    val call by Phone.call.collectAsState()
    val notice by Phone.notice.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    val parts = input.split(".")
    val valid = parts.size == 2 && parts.all { it.isNotEmpty() }

    LaunchedEffect(call.info, call.phase) {
        if (call.phase == Phase.Idle && call.info.isNotEmpty()) { delay(3500); Phone.clearInfo() }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // own number
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(Brush.linearGradient(listOf(Pal.accent.copy(alpha = 0.20f), Pal.card)))
                .border(1.dp, Pal.line, RoundedCornerShape(24.dp))
                .clickable(enabled = me != null) { me?.let { copy(ctx, it.first, "Nummer") } }
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Deine Nummer")
                Spacer(Modifier.weight(1f))
                val (c, t) = when (conn) {
                    Conn.Online -> Pal.green to "Online"
                    Conn.Connecting -> Pal.amber to "Verbinde…"
                    Conn.Offline -> Pal.red to "Offline"
                }
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.12f)).padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) { Dot(c); Spacer(Modifier.width(6.dp)); Text(t, color = c, fontSize = 12.sp) }
            }
            Spacer(Modifier.height(8.dp))
            Text(me?.first ?: "—", fontFamily = Mono, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            Text(me?.second?.let { "@$it · tippen zum Kopieren" } ?: "Warte auf Server…", color = Pal.muted, fontSize = 13.sp)
        }

        if (notice.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Pal.amber.copy(alpha = 0.12f)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(notice, color = Pal.amber, fontSize = 14.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { Phone.start(ctx) }) { Text("Hier verbinden", color = Pal.amber) }
            }
        }
        val update by Updater.available.collectAsState()
        val scope = rememberCoroutineScope()
        update?.let { u ->
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Pal.accent.copy(alpha = 0.12f)).padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.SystemUpdate, null, tint = Pal.accent, modifier = Modifier.size(18.dp))
                Text("Update ${u.tag.removePrefix("v")} verfügbar", color = Pal.text, fontSize = 14.sp, modifier = Modifier.weight(1f).padding(start = 10.dp))
                TextButton(onClick = { scope.launch { Updater.install(ctx, u) } }) { Text("Installieren", color = Pal.accent) }
            }
        }
        if (call.phase == Phase.Idle && call.info.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(call.info, color = Pal.text, modifier = Modifier.clip(RoundedCornerShape(50)).background(Pal.card2).padding(horizontal = 16.dp, vertical = 8.dp))
        }

        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.Bottom) {
            Text("192.168.", fontFamily = Mono, fontSize = 30.sp, color = Pal.muted)
            Text(input.ifEmpty { "x.x" }, fontFamily = Mono, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = if (input.isEmpty()) Pal.line else Pal.text)
        }
        Spacer(Modifier.height(22.dp))

        val rows = listOf("123", "456", "789", ".0<")
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp), modifier = Modifier.padding(vertical = 7.dp)) {
                row.forEach { k ->
                    val mod = Modifier.size(72.dp).clip(CircleShape).background(if (k == '<') Color.Transparent else Pal.card2)
                    if (k == '<') {
                        Box(
                            mod.pointerInput(Unit) { detectTapGestures(onTap = { input = input.dropLast(1) }, onLongPress = { input = "" }) },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.AutoMirrored.Rounded.Backspace, "Löschen", tint = Pal.muted) }
                    } else {
                        Box(mod.clickable { input = typed(input, k) }, contentAlignment = Alignment.Center) {
                            Text(k.toString(), fontSize = 28.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Box(
            Modifier.size(76.dp).clip(CircleShape).background(if (valid) Pal.green else Pal.card2)
                .clickable(enabled = valid) { Phone.dial("192.168." + parts.joinToString(".") { it.toInt().toString() }) },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Call, "Anrufen", tint = if (valid) Color.White else Pal.muted, modifier = Modifier.size(34.dp)) }
        Spacer(Modifier.height(8.dp))
    }
}

// ---------------- call screen ----------------

@Composable
fun CallScreen(call: CallState) {
    val name = Book.nameFor(call.peer, call.peerName)
    val ringing = call.phase == Phase.Incoming || call.phase == Phase.Outgoing
    val pulse = rememberInfiniteTransition(label = "pulse")
    val scale by pulse.animateFloat(1f, if (ringing) 1.18f else 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "s")
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(call.since) { while (call.since > 0) { now = System.currentTimeMillis(); delay(1000) } }

    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Pal.accent.copy(alpha = 0.16f), Pal.bg, Pal.bg)))
            .pointerInput(Unit) { detectTapGestures { } } // swallow touches to the screen below
            .systemBarsPadding().padding(24.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(top = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.Center) {
                Box(Modifier.size(132.dp).scale(scale).clip(CircleShape).background(Pal.accent.copy(alpha = if (ringing) 0.12f else 0f)))
                Avatar(name, 112.dp)
            }
            Spacer(Modifier.height(22.dp))
            Text(name, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(call.peer, fontFamily = Mono, color = Pal.muted, fontSize = 16.sp)
            Spacer(Modifier.height(10.dp))
            val status = when (call.phase) {
                Phase.Incoming -> "Eingehender Anruf"
                Phase.Active -> (now - call.since).coerceAtLeast(0).let { "%02d:%02d".format(it / 60000, it / 1000 % 60) }
                else -> call.info.ifEmpty { "…" }
            }
            Text(status, color = if (call.phase == Phase.Active) Pal.green else Pal.muted, fontSize = 17.sp, fontFamily = if (call.phase == Phase.Active) Mono else null)

            if (call.phase == Phase.Active && call.code.isNotEmpty()) {
                Spacer(Modifier.height(28.dp))
                CardBox(Modifier.widthIn(max = 320.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Lock, null, tint = Pal.green, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        SectionLabel("Ende-zu-Ende verschlüsselt")
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(call.code, fontFamily = Mono, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
                    Text("Sicherheitscode. Muss bei euch beiden gleich sein, sonst auflegen.", color = Pal.muted, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                }
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (call.phase == Phase.Incoming) {
                Row(horizontalArrangement = Arrangement.spacedBy(72.dp)) {
                    RoundAction(Icons.Rounded.CallEnd, "Ablehnen", Pal.red) { Phone.decline() }
                    val ctx = LocalContext.current
                    RoundAction(Icons.Rounded.Call, "Annehmen", Pal.green) { PhoneService.micMode(ctx); Phone.accept() }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                    RoundAction(if (call.muted) Icons.Rounded.MicOff else Icons.Rounded.Mic, if (call.muted) "Stumm" else "Mikro",
                        if (call.muted) Pal.text else Pal.card2, if (call.muted) Pal.bg else Pal.text, 64.dp) { Phone.toggleMute() }
                    RoundAction(Icons.AutoMirrored.Rounded.VolumeUp, "Lautsprecher",
                        if (call.speaker) Pal.text else Pal.card2, if (call.speaker) Pal.bg else Pal.text, 64.dp) { Phone.toggleSpeaker() }
                }
                Spacer(Modifier.height(36.dp))
                RoundAction(Icons.Rounded.CallEnd, "Auflegen", Pal.red, size = 76.dp) { Phone.hangup() }
            }
        }
    }
}

// ---------------- profile ----------------

@Composable
fun ProfileTab(onLogout: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val me by Phone.me.collectAsState()
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Profil", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        CardBox {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(me?.second ?: "?", 52.dp)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("@" + (me?.second ?: "…"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(me?.first ?: "—", fontFamily = Mono, color = Pal.muted)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("Server: ${Store.server}", fontFamily = Mono, fontSize = 13.sp, color = Pal.muted)
            Text(if (Store.pin.isEmpty()) "Verbindung: Tailscale (WireGuard)" else "Verbindung: HTTPS, Schlüssel ${Store.pin.take(19)}…",
                fontSize = 13.sp, color = Pal.muted)
        }

        val upd by Updater.available.collectAsState()
        val updStatus by Updater.status.collectAsState()
        CardBox {
            SectionLabel("App-Updates")
            Spacer(Modifier.height(6.dp))
            Text("Installiert: ${BuildConfig.VERSION_NAME}", fontSize = 14.sp)
            if (updStatus.isNotEmpty()) Text(updStatus, color = Pal.muted, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { scope.launch { Updater.check(force = true) } }) { Text("Nach Updates suchen") }
                upd?.let { u -> Button(onClick = { scope.launch { Updater.install(ctx, u) } }) { Text("Installieren") } }
            }
        }

        CardBox {
            SectionLabel("Passwort ändern")
            Spacer(Modifier.height(10.dp))
            Field(old, { old = it }, "Aktuelles Passwort", password = true)
            Spacer(Modifier.height(8.dp))
            Field(new, { new = it }, "Neues Passwort (min. 8)", password = true)
            ErrorText(err)
            if (msg.isNotEmpty()) Text(msg, color = Pal.green, modifier = Modifier.padding(vertical = 6.dp))
            Spacer(Modifier.height(8.dp))
            PrimaryButton("Speichern", busy = busy, enabled = old.isNotEmpty() && new.length >= 8, onClick = {
                err = ""; msg = ""; busy = true
                scope.launch {
                    try {
                        val r = Api.obj("POST", "/api/me/password", JSONObject().put("old", old).put("new", new))
                        Store.token = r.getString("token"); old = ""; new = ""; msg = "Passwort geändert. Andere Geräte sind abgemeldet."
                    } catch (e: Exception) { err = e.german() } finally { busy = false }
                }
            })
        }

        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent()) {
            CardBox {
                Text("Anrufe auf dem Sperrbildschirm", fontWeight = FontWeight.SemiBold)
                Text("Erlaube Vollbild-Benachrichtigungen, damit eingehende Anrufe sofort erscheinen.", color = Pal.muted, fontSize = 13.sp)
                TextButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${ctx.packageName}"))) }
                }) { Text("Erlauben") }
            }
        }

        CardBox {
            SectionLabel("Sicherheit")
            Spacer(Modifier.height(8.dp))
            Text("• Verbindung zum Server: WireGuard (Tailscale)", color = Pal.muted, fontSize = 13.sp)
            Text("• Gespräche: DTLS-SRTP, Ende-zu-Ende. Der Server hört nichts.", color = Pal.muted, fontSize = 13.sp)
            Text("• Sicherheitscode im Anruf vergleichen.", color = Pal.muted, fontSize = 13.sp)
        }

        OutlinedButton(
            onClick = onLogout, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Pal.red),
        ) { Icon(Icons.AutoMirrored.Rounded.Logout, null); Spacer(Modifier.width(8.dp)); Text("Abmelden") }
        Text("Version ${BuildConfig.VERSION_NAME}", color = Pal.line, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}
