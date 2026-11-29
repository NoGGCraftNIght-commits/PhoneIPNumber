package de.phoneipnumber

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * Checks GitHub releases and installs a newer APK. Android itself refuses an APK that is not
 * signed with the same key as the installed app, so a tampered download cannot be installed.
 */
object Updater {
    private const val REPO = "NoGGCraftNIght-commits/PhoneIPNumber"
    private val http = OkHttpClient() // normal CA trust for github.com, not the server pin

    data class Release(val code: Int, val tag: String, val url: String)

    val available = MutableStateFlow<Release?>(null)
    val status = MutableStateFlow("")
    private var checked = false

    suspend fun check(force: Boolean = false) {
        if (checked && !force) return
        checked = true
        status.value = "Suche Update…"
        status.value = try {
            val r = latest()
            available.value = r
            if (r == null) "Aktuell (Version ${BuildConfig.VERSION_NAME})" else "Version ${r.tag.removePrefix("v")} verfügbar"
        } catch (e: Exception) {
            "GitHub nicht erreichbar"
        }
    }

    private suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json").build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
            val j = JSONObject(res.body!!.string())
            val tag = j.getString("tag_name")
            val code = tag.substringAfterLast('.').toIntOrNull() ?: return@use null
            if (code <= BuildConfig.VERSION_CODE) return@use null
            val want = if (BuildConfig.ADMIN) "PhoneIPNumber-Admin.apk" else "PhoneIPNumber.apk"
            val assets = j.getJSONArray("assets")
            val url = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name") == want }?.getString("browser_download_url")
                ?.takeIf { it.startsWith("https://github.com/$REPO/") } ?: return@use null
            Release(code, tag, url)
        }
    }

    suspend fun install(ctx: Context, r: Release) {
        status.value = "Lade ${r.tag} herunter…"
        val file = try {
            withContext(Dispatchers.IO) {
                val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
                val f = File(dir, "update.apk")
                http.newCall(Request.Builder().url(r.url).build()).execute().use { res ->
                    if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
                    f.outputStream().use { out -> res.body!!.byteStream().copyTo(out) }
                }
                f
            }
        } catch (e: Exception) {
            status.value = "Download fehlgeschlagen"
            return
        }
        status.value = "Installiere… Lehnt Android ab, die alte App einmal deinstallieren."
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
