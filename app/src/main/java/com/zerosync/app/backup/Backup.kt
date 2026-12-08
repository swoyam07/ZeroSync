package com.zerosync.app.backup

import android.content.Context
import android.net.Uri
import com.zerosync.app.alarm.Alarm
import com.zerosync.app.alarm.AlarmStore
import com.zerosync.app.calendar.Event
import com.zerosync.app.calendar.EventStore
import com.zerosync.app.phone.Contact
import com.zerosync.app.phone.ContactNumber
import com.zerosync.app.phone.ContactsStore
import com.zerosync.app.phone.NumberLabel
import com.zerosync.app.phone.SpamList
import com.zerosync.app.phone.localNumber
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Manual, password-protected backup file (user-approved 2026-12-08). Nothing automatic: you tap
 * Backup, pick where to save in Android's own "Save to…" picker, and type a password. Restore =
 * pick the file in Android's "Open…" picker + the password. Offline; built-in Java crypto only
 * (PBKDF2 → AES-256-GCM): without the password the file is unreadable.
 *
 * Inside: contacts (no photos), alarms, calendar events, spam list, favorites, and settings.
 * Restore ADDS to what's on the phone and skips duplicates: nothing on the phone is deleted
 * or overwritten (settings are only filled in where the phone has none yet).
 * Call from a background thread.
 */
object Backup {
    private val MAGIC = "ZSBK1".toByteArray()
    private const val ITERATIONS = 200_000

    /** Settings files copied as they are (only keys the phone doesn't have are restored). */
    private val SETTINGS = listOf("favorites", "ringtones", "gallery_settings", "music_eq", "app_state")

    /** Suggested file name, e.g. "ZeroSync-backup-2026-12-08.zsbak". */
    fun suggestedName(): String =
        "ZeroSync-backup-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) + ".zsbak"

    // ---------------- save ----------------

    fun save(context: Context, uri: Uri, password: String) {
        val json = JSONObject()
            .put("version", 1)
            .put("made", System.currentTimeMillis())
            .put("contacts", JSONArray().apply {
                ContactsStore.all(context).forEach { c ->
                    put(JSONObject().put("name", c.name).put("description", c.description).put("numbers", JSONArray().apply {
                        c.numbers.forEach { n -> put(JSONObject().put("n", n.number).put("l", n.label.name)) }
                    }))
                }
            })
            .put("alarms", JSONArray().apply {
                AlarmStore.all(context).forEach { a ->
                    put(JSONObject().put("h", a.hour).put("m", a.minute).put("days", JSONArray(a.days.sorted())).put("on", a.enabled)
                        .put("uri", a.soundUri ?: "").put("sound", a.soundName).put("phrase", a.stopPhrase))
                }
            })
            .put("events", JSONArray().apply {
                EventStore.all(context).forEach { e ->
                    put(JSONObject().put("t", e.title).put("y", e.year).put("mo", e.month).put("d", e.day)
                        .put("h", e.hour).put("mi", e.minute).put("all", e.allDay).put("n", e.note).put("yr", e.yearly)
                        .put("rd", e.remindDays).put("done", e.doneFor))
                }
            })
            .put("spam", JSONArray(SpamList.all(context)))
            .put("settings", JSONObject().apply {
                SETTINGS.forEach { name -> put(name, prefsToJson(context, name)) }
            })
        val bytes = encrypt(json.toString().toByteArray(), password)
        // "wt" = replace the content if you chose to overwrite an existing file in the picker.
        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
    }

    // ---------------- restore ----------------

    /** What was added, for the message after restoring. */
    data class Result(val contacts: Int, val alarms: Int, val events: Int, val spam: Int)

    /** Throws [WrongPassword] when the password is wrong or the file isn't a ZeroSync backup. */
    fun restore(context: Context, uri: Uri, password: String): Result {
        val raw = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val json = JSONObject(String(decrypt(raw, password)))

        // Contacts: skip one that already exists (same name, or shares a number).
        val have = ContactsStore.all(context)
        var contacts = 0
        json.optJSONArray("contacts")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val nums = o.getJSONArray("numbers").let { n ->
                    List(n.length()) { j ->
                        val x = n.getJSONObject(j)
                        ContactNumber(x.getString("n"), runCatching { NumberLabel.valueOf(x.getString("l")) }.getOrDefault(NumberLabel.Personal))
                    }
                }
                val name = o.getString("name")
                val keys = nums.map { localNumber(it.number) }.filter { it.isNotEmpty() }.toSet()
                val dup = have.any { c -> c.name.equals(name, true) || c.numbers.any { localNumber(it.number) in keys } }
                if (!dup) {
                    ContactsStore.save(context, Contact(name = name, numbers = nums, description = o.optString("description")), null, false)
                    contacts++
                }
            }
        }

        // Alarms: skip same time + same days.
        val alarmsHave = AlarmStore.all(context)
        var alarms = 0
        json.optJSONArray("alarms")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val days = o.optJSONArray("days")?.let { d -> List(d.length()) { d.getInt(it) }.toSet() } ?: emptySet()
                val a = Alarm(0, o.getInt("h"), o.getInt("m"), days, o.optBoolean("on", true),
                    o.optString("uri").ifBlank { null }, o.optString("sound", "Default alarm"), o.optString("phrase"))
                if (alarmsHave.none { it.hour == a.hour && it.minute == a.minute && it.days == a.days }) {
                    AlarmStore.save(context, a); alarms++
                }
            }
        }

        // Events: skip same title + same day and time.
        val eventsHave = EventStore.all(context)
        var events = 0
        json.optJSONArray("events")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val e = Event(0, o.getString("t"), o.getInt("y"), o.getInt("mo"), o.getInt("d"), o.getInt("h"), o.getInt("mi"),
                    o.optBoolean("all"), o.optString("n"), o.optBoolean("yr"), o.optInt("rd", 0), o.optLong("done", 0L))
                if (eventsHave.none { it.title == e.title && it.year == e.year && it.month == e.month && it.day == e.day && it.hour == e.hour && it.minute == e.minute }) {
                    EventStore.save(context, e); events++
                }
            }
        }

        // Spam: add the numbers that aren't on the list yet.
        var spam = 0
        json.optJSONArray("spam")?.let { arr ->
            for (i in 0 until arr.length()) {
                val n = arr.getString(i)
                if (!SpamList.isSpam(context, n)) { SpamList.add(context, n); spam++ }
            }
        }

        // Settings: only fill in what the phone doesn't have yet.
        json.optJSONObject("settings")?.let { s -> SETTINGS.forEach { name -> s.optJSONObject(name)?.let { jsonToPrefs(context, name, it) } } }

        return Result(contacts, alarms, events, spam)
    }

    class WrongPassword : Exception("Wrong password, or not a ZeroSync backup file")

    // ---------------- settings files <-> JSON ----------------

    private fun prefsToJson(context: Context, name: String): JSONObject {
        val out = JSONObject()
        context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
            val typed = when (v) {
                is Boolean -> JSONObject().put("t", "b").put("v", v)
                is Int -> JSONObject().put("t", "i").put("v", v)
                is Long -> JSONObject().put("t", "l").put("v", v)
                is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                is String -> JSONObject().put("t", "s").put("v", v)
                is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(v.map { it.toString() }))
                else -> null
            }
            if (typed != null) out.put(k, typed)
        }
        return out
    }

    private fun jsonToPrefs(context: Context, name: String, data: JSONObject) {
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        data.keys().forEach { k ->
            if (prefs.contains(k)) return@forEach // the phone's own setting wins
            val o = data.getJSONObject(k)
            when (o.getString("t")) {
                "b" -> edit.putBoolean(k, o.getBoolean("v"))
                "i" -> edit.putInt(k, o.getInt("v"))
                "l" -> edit.putLong(k, o.getLong("v"))
                "f" -> edit.putFloat(k, o.getDouble("v").toFloat())
                "s" -> edit.putString(k, o.getString("v"))
                "set" -> edit.putStringSet(k, o.getJSONArray("v").let { a -> List(a.length()) { a.getString(it) }.toSet() })
            }
        }
        edit.apply()
    }

    // ---------------- password encryption ----------------

    private fun key(password: String, salt: ByteArray) = SecretKeySpec(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)).encoded,
        "AES",
    )

    /** File = "ZSBK1" + salt(16) + iv(12) + AES-GCM(data). */
    private fun encrypt(data: ByteArray, password: String): ByteArray {
        val rnd = SecureRandom()
        val salt = ByteArray(16).also(rnd::nextBytes)
        val iv = ByteArray(12).also(rnd::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)) }
        return MAGIC + salt + iv + c.doFinal(data)
    }

    private fun decrypt(file: ByteArray, password: String): ByteArray {
        if (file.size < MAGIC.size + 28 || !file.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) throw WrongPassword()
        val salt = file.copyOfRange(MAGIC.size, MAGIC.size + 16)
        val iv = file.copyOfRange(MAGIC.size + 16, MAGIC.size + 28)
        return runCatching {
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)) }
                .doFinal(file, MAGIC.size + 28, file.size - MAGIC.size - 28)
        }.getOrElse { throw WrongPassword() }
    }
}
