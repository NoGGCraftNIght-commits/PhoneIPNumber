package de.phoneipnumber

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.prefs = getSharedPreferences("pip", Context.MODE_PRIVATE)
        Book.load()
    }
}

/** App-private storage (Android sandbox). Only server address and session token, never the password. */
object Store {
    lateinit var prefs: SharedPreferences
    var server: String
        get() = prefs.getString("server", "") ?: ""
        set(v) = prefs.edit().putString("server", v).apply()
    var token: String
        get() = prefs.getString("token", "") ?: ""
        set(v) = prefs.edit().putString("token", v).apply()
    /** Pinned TLS fingerprint for LAN/public servers; empty = Tailscale (plain HTTP inside WireGuard). */
    var pin: String
        get() = prefs.getString("pin", "") ?: ""
        set(v) = prefs.edit().putString("pin", v).apply()
    var askedBattery: Boolean
        get() = prefs.getBoolean("askedBattery", false)
        set(v) = prefs.edit().putBoolean("askedBattery", v).apply()
}

class ApiError(val code: Int, msg: String) : Exception(msg)

/** SHA-256 of the server's public key, "AB12 CD34 ..." (same format as the server log/dashboard). */
fun fingerprint(spki: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(spki).joinToString("") { "%02X".format(it) }.chunked(4).joinToString(" ")

/** Trusts exactly one server key (pinning), no CA. [seen] reports the key before the check. */
class PinTrust(private val pin: String, private val seen: (String) -> Unit = {}) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val fp = fingerprint(chain[0].publicKey.encoded)
        seen(fp)
        if (fp != pin) throw CertificateException("server fingerprint mismatch")
    }
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
}

data class Server(val hostPort: String, val tailscale: Boolean)

object Api {
    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()
    @Volatile private var pinned: Pair<String, OkHttpClient>? = null

    private fun pinnedClient(tm: X509TrustManager): OkHttpClient {
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        // Hostname check is replaced by the key pin (self-signed cert, reached by IP).
        return base.newBuilder().sslSocketFactory(ssl.socketFactory, tm).hostnameVerifier { _, _ -> true }.build()
    }

    /** Tailscale: plain client. LAN/public: client that only accepts the pinned server key. */
    fun client(pin: String = Store.pin): OkHttpClient {
        if (pin.isEmpty()) return base
        pinned?.let { if (it.first == pin) return it.second }
        return pinnedClient(PinTrust(pin)).also { pinned = pin to it }
    }

    fun http(pin: String = Store.pin) = if (pin.isEmpty()) "http" else "https"
    fun ws(pin: String = Store.pin) = if (pin.isEmpty()) "ws" else "wss"

    /**
     * Tailscale (100.64.0.0/10, *.ts.net) -> plain HTTP :8080 inside WireGuard.
     * Any other IPv4 (LAN 192.168.x.x, public IP) -> HTTPS :8443 with a pinned key.
     */
    fun normalizeServer(input: String): Server? {
        val s = input.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        val host = s.substringBefore(":").lowercase()
        val p = host.split(".")
        val ipv4 = p.size == 4 && p.all { it.toIntOrNull() in 0..255 && it.isNotEmpty() }
        val ts = host.endsWith(".ts.net") || (ipv4 && p[0] == "100" && p[1].toInt() in 64..127)
        if (!ts && !ipv4) return null
        val port = s.substringAfter(":", if (ts) "8080" else "8443").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return Server("$host:$port", ts)
    }

    /** Reads the server's key fingerprint without trusting it: the handshake is aborted, nothing is sent. */
    suspend fun probe(hostPort: String): String = withContext(Dispatchers.IO) {
        var fp = ""
        val c = pinnedClient(PinTrust("-") { fp = it })
        val err = runCatching { c.newCall(Request.Builder().url("https://$hostPort/api/info").build()).execute().close() }.exceptionOrNull()
        if (fp.isEmpty()) throw err ?: IllegalStateException("no certificate")
        fp
    }

    suspend fun call(method: String, path: String, body: JSONObject? = null, server: String = Store.server): String =
        withContext(Dispatchers.IO) {
            val rb = body?.toString()?.toRequestBody(json)
                ?: if (method == "POST" || method == "PATCH") "{}".toRequestBody(json) else null
            val req = Request.Builder().url("${http()}://$server$path").method(method, rb)
            if (Store.token.isNotEmpty()) req.header("Authorization", "Bearer ${Store.token}")
            client().newCall(req.build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    val msg = runCatching { JSONObject(text).getString("error") }.getOrDefault("HTTP ${r.code}")
                    throw ApiError(r.code, msg)
                }
                text
            }
        }

    suspend fun obj(method: String, path: String, body: JSONObject? = null, server: String = Store.server) =
        JSONObject(call(method, path, body, server))

    suspend fun arr(path: String) = JSONArray(call("GET", path))
}

/** Server messages are English (API for bots); show German in the app. */
fun Throwable.german(): String {
    val m = message.orEmpty()
    return when {
        generateSequence(this) { it.cause }.any { it is CertificateException } ->
            "Server-Schlüssel stimmt nicht mehr! Möglicher Angriff. Nur neu verbinden, wenn du den Server neu aufgesetzt hast."
        this !is ApiError -> if (Store.pin.isEmpty()) "Server nicht erreichbar. Ist Tailscale an?" else "Server nicht erreichbar. Bist du im richtigen Netz?"
        "wrong username or password" in m -> "Benutzername oder Passwort falsch"
        "too many attempts" in m -> "Zu viele Versuche. Warte 15 Minuten."
        "only for the server admin" in m -> "Diese App ist nur für den Server-Admin. Nutze die normale PhoneIPNumber-App."
        "disabled" in m && "cannot" !in m -> "Konto gesperrt"
        "wrong setup code" in m -> "Einrichtungscode falsch"
        "already set up" in m -> "Server ist schon eingerichtet"
        "username taken" in m -> "Benutzername vergeben"
        "number taken" in m -> "Nummer vergeben (" + m.substringAfter("by ") + ")"
        "number must be" in m -> "Nummer muss 192.168.x.x sein (0–255)"
        "username:" in m -> "Benutzername: 3–32 Zeichen, a–z 0–9 _ . -"
        "password:" in m -> "Passwort: mindestens 8 Zeichen"
        "old password wrong" in m -> "Altes Passwort falsch"
        "password required" in m -> "Passwort fehlt"
        "not logged in" in m -> "Sitzung abgelaufen. Bitte neu anmelden."
        else -> m
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Store.token.isNotEmpty()) PhoneService.start(context)
    }
}
