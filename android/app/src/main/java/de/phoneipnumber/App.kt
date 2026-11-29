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
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.prefs = getSharedPreferences("pip", Context.MODE_PRIVATE)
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
    var askedBattery: Boolean
        get() = prefs.getBoolean("askedBattery", false)
        set(v) = prefs.edit().putBoolean("askedBattery", v).apply()
}

class ApiError(val code: Int, msg: String) : Exception(msg)

object Api {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()

    /**
     * Accepts only Tailscale addresses (100.64.0.0/10 or *.ts.net) so the password is never sent
     * in plain HTTP outside the WireGuard tunnel. Returns host:port or null.
     */
    fun normalizeServer(input: String): String? {
        val s = input.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        val host = s.substringBefore(":").lowercase()
        val port = s.substringAfter(":", "8080").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val ok = host.endsWith(".ts.net") || host.split(".").let { p ->
            p.size == 4 && p.all { it.toIntOrNull() in 0..255 } && p[0] == "100" && p[1].toInt() in 64..127
        }
        return if (ok) "$host:$port" else null
    }

    suspend fun call(method: String, path: String, body: JSONObject? = null, server: String = Store.server): String =
        withContext(Dispatchers.IO) {
            val rb = body?.toString()?.toRequestBody(json)
                ?: if (method == "POST" || method == "PATCH") "{}".toRequestBody(json) else null
            val req = Request.Builder().url("http://$server$path").method(method, rb)
            if (Store.token.isNotEmpty()) req.header("Authorization", "Bearer ${Store.token}")
            http.newCall(req.build()).execute().use { r ->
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
        this !is ApiError -> "Server nicht erreichbar. Ist Tailscale an?"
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
