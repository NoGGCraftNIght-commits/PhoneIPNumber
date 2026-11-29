package de.phoneipnumber

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Saved contacts and call history. Stored only on this phone, never on the server. */
object Book {
    data class Contact(val name: String, val number: String)
    enum class Kind { In, Out, Missed }
    data class Entry(val number: String, val name: String, val time: Long, val kind: Kind)

    val contacts = MutableStateFlow<List<Contact>>(emptyList())
    val history = MutableStateFlow<List<Entry>>(emptyList())
    private var loaded = false
    private const val MAX_HISTORY = 200

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        contacts.value = parse(Store.prefs.getString("contacts", "[]")) { Contact(it.getString("name"), it.getString("number")) }
        history.value = parse(Store.prefs.getString("history", "[]")) {
            Entry(it.getString("number"), it.optString("name"), it.getLong("time"), Kind.valueOf(it.getString("kind")))
        }
    }

    private fun <T> parse(json: String?, f: (JSONObject) -> T): List<T> =
        runCatching { JSONArray(json).let { a -> (0 until a.length()).map { f(a.getJSONObject(it)) } } }.getOrDefault(emptyList())

    /** Contact name if saved, else the name the server reported, else the number. */
    fun nameFor(number: String, fallback: String = ""): String =
        contacts.value.firstOrNull { it.number == number }?.name ?: fallback.ifEmpty { number }

    @Synchronized
    fun saveContact(old: Contact?, new: Contact) {
        load()
        contacts.value = (contacts.value.filter { it != old && it.number != new.number } + new).sortedBy { it.name.lowercase() }
        persistContacts()
    }

    @Synchronized
    fun deleteContact(c: Contact) {
        contacts.value = contacts.value - c
        persistContacts()
    }

    private fun persistContacts() = Store.prefs.edit().putString("contacts", JSONArray(contacts.value.map {
        JSONObject().put("name", it.name).put("number", it.number)
    }).toString()).apply()

    @Synchronized
    fun addHistory(number: String, name: String, kind: Kind) {
        load()
        history.value = (listOf(Entry(number, name, System.currentTimeMillis(), kind)) + history.value).take(MAX_HISTORY)
        persistHistory()
    }

    @Synchronized
    fun clearHistory() {
        history.value = emptyList()
        persistHistory()
    }

    private fun persistHistory() = Store.prefs.edit().putString("history", JSONArray(history.value.map {
        JSONObject().put("number", it.number).put("name", it.name).put("time", it.time).put("kind", it.kind.name)
    }).toString()).apply()
}

/** 192.168.x.x with x in 0..255, no leading zeros (same rule as the server). */
fun validNumber(n: String): Boolean {
    val m = Regex("""^192\.168\.(\d{1,3})\.(\d{1,3})$""").matchEntire(n) ?: return false
    return m.groupValues.drop(1).all { it.toInt() <= 255 && (it.length == 1 || it[0] != '0') }
}
