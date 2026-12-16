package com.namesminer.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A lasting record of every client contact: what was sent, when, how (text, email, WhatsApp),
 * and what happened after (delivered, failed, replied, confirmed, opted out).
 * It is kept separately from the working list, so it survives new scans, resets and new lists.
 * Stored in the app's private storage as contact-log.json.
 */
object ContactLog {
    const val SENT = "Sent"; const val DELIVERED = "Delivered"; const val FAILED = "Failed"
    const val REPLIED = "Replied"; const val CONFIRMED = "Confirmed"; const val OPTED_OUT = "Opted out"; const val EMAILED = "Emailed"

    class Event(val t: Long, val type: String, val channel: String, val text: String)
    class Person(val key: String) {
        var name = ""; var contact = ""; var code = ""
        var first = 0L; var last = 0L; var times = 0
        var sms = 0; var email = 0; var whatsapp = 0
        var delivered = 0; var failed = 0; var replies = 0
        var lastStatus = ""; var lastStatusAt = 0L
        var lastMessage = ""; var lastReply = ""; var lastReplyAt = 0L
        var confirmedAt = 0L; var optedOutAt = 0L
        val events = ArrayList<Event>()
    }

    private const val MAX_EVENTS = 50
    private val people = LinkedHashMap<String, Person>()
    private var loaded = false

    /** One key per person however the number was written: "tel:" + last 10 digits, or "mailto:" + email. */
    fun keyFor(contact: String): String =
        if (contact.contains('@')) "mailto:" + contact.removePrefix("mailto:").trim().lowercase() else Store.numberKey(contact)

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "contact-log.json")

    @Synchronized fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = file(ctx)
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val p = Person(o.getString("key"))
                p.name = o.optString("name"); p.contact = o.optString("contact"); p.code = o.optString("code")
                p.first = o.optLong("first"); p.last = o.optLong("last"); p.times = o.optInt("times")
                p.sms = o.optInt("sms"); p.email = o.optInt("email"); p.whatsapp = o.optInt("whatsapp")
                p.delivered = o.optInt("delivered"); p.failed = o.optInt("failed"); p.replies = o.optInt("replies")
                p.lastStatus = o.optString("lastStatus"); p.lastStatusAt = o.optLong("lastStatusAt")
                p.lastMessage = o.optString("lastMessage"); p.lastReply = o.optString("lastReply"); p.lastReplyAt = o.optLong("lastReplyAt")
                p.confirmedAt = o.optLong("confirmedAt"); p.optedOutAt = o.optLong("optedOutAt")
                val ev = o.optJSONArray("events") ?: JSONArray()
                for (j in 0 until ev.length()) ev.getJSONObject(j).let { e ->
                    p.events.add(Event(e.optLong("t"), e.optString("type"), e.optString("channel"), e.optString("text")))
                }
                people[p.key] = p
            }
        } catch (e: Exception) { }
    }

    @Synchronized private fun save(ctx: Context) {
        val arr = JSONArray()
        for (p in people.values) {
            val ev = JSONArray()
            p.events.forEach { ev.put(JSONObject().put("t", it.t).put("type", it.type).put("channel", it.channel).put("text", it.text)) }
            arr.put(JSONObject().put("key", p.key).put("name", p.name).put("contact", p.contact).put("code", p.code)
                .put("first", p.first).put("last", p.last).put("times", p.times)
                .put("sms", p.sms).put("email", p.email).put("whatsapp", p.whatsapp)
                .put("delivered", p.delivered).put("failed", p.failed).put("replies", p.replies)
                .put("lastStatus", p.lastStatus).put("lastStatusAt", p.lastStatusAt)
                .put("lastMessage", p.lastMessage).put("lastReply", p.lastReply).put("lastReplyAt", p.lastReplyAt)
                .put("confirmedAt", p.confirmedAt).put("optedOutAt", p.optedOutAt).put("events", ev))
        }
        try {
            val f = file(ctx); val tmp = File(f.path + ".tmp")
            tmp.writeText(arr.toString()); tmp.renameTo(f)
        } catch (e: Exception) { }
    }

    /** Record something that happened with a client. [channel]: "SMS", "Email" or "WhatsApp". */
    @Synchronized fun record(ctx: Context, contact: String, name: String, type: String, channel: String, text: String = "", code: String = "") {
        if (contact.isBlank()) return
        ensureLoaded(ctx)
        val now = System.currentTimeMillis()
        val p = people.getOrPut(keyFor(contact)) { Person(keyFor(contact)) }
        if (name.isNotBlank() && name != contact) p.name = name
        if (p.contact.isBlank()) p.contact = contact.removePrefix("mailto:")
        if (code.isNotBlank()) p.code = code
        val short = text.replace(Regex("\\s+"), " ").trim().take(160)
        when (type) {
            SENT, EMAILED -> {
                p.times++; if (p.first == 0L) p.first = now; p.last = now; p.lastMessage = short
                when (channel) { "Email" -> p.email++; "WhatsApp" -> p.whatsapp++; else -> p.sms++ }
            }
            DELIVERED -> p.delivered++
            FAILED -> p.failed++
            REPLIED -> { p.replies++; p.lastReply = short; p.lastReplyAt = now }
            CONFIRMED -> { p.replies++; p.lastReply = short; p.lastReplyAt = now; p.confirmedAt = now }
            OPTED_OUT -> { p.optedOutAt = now; if (short.isNotBlank()) { p.lastReply = short; p.lastReplyAt = now } }
        }
        p.lastStatus = type; p.lastStatusAt = now
        p.events.add(Event(now, type, channel, short))
        while (p.events.size > MAX_EVENTS) p.events.removeAt(0)
        save(ctx)
    }

    @Synchronized fun get(ctx: Context, contact: String): Person? { ensureLoaded(ctx); return people[keyFor(contact)] }

    @Synchronized fun all(ctx: Context): List<Person> { ensureLoaded(ctx); return people.values.sortedByDescending { maxOf(it.last, it.lastStatusAt) } }

    @Synchronized fun clear(ctx: Context) { ensureLoaded(ctx); people.clear(); save(ctx) }

    private fun day(t: Long) = if (t > 0) java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(t)) else ""

    /** One row per person, for spreadsheets. */
    fun csv(ctx: Context): String = buildString {
        append("Name,Number or email,Times contacted,First contacted,Last contacted,Texts,Emails,WhatsApp,Delivered,Failed,Replies,Last reply,Last reply at,Confirmed at,Opted out at,Last status,Last message,Code\n")
        for (p in all(ctx)) append(listOf(p.name, p.contact, p.times.toString(), day(p.first), day(p.last), p.sms.toString(), p.email.toString(),
            p.whatsapp.toString(), p.delivered.toString(), p.failed.toString(), p.replies.toString(), p.lastReply, day(p.lastReplyAt),
            day(p.confirmedAt), day(p.optedOutAt), p.lastStatus, p.lastMessage, p.code)
            .joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }).append('\n')
    }

    /** Every event, one row each. */
    fun eventsCsv(ctx: Context): String = buildString {
        append("When,Name,Number or email,What happened,Channel,Message or reply\n")
        val rows = all(ctx).flatMap { p -> p.events.map { p to it } }.sortedByDescending { it.second.t }
        for ((p, e) in rows) append(listOf(day(e.t), p.name, p.contact, e.type, e.channel, e.text)
            .joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }).append('\n')
    }

    /** "Last contacted 3 days ago · 4 times · replied" for list rows. */
    fun summary(ctx: Context, contact: String): String {
        val p = get(ctx, contact) ?: return ""
        if (p.times == 0 && p.replies == 0) return ""
        val ago = (System.currentTimeMillis() - p.last) / 86_400_000L
        val whenTxt = if (p.last == 0L) "" else when (ago) { 0L -> "today"; 1L -> "yesterday"; else -> "$ago days ago" }
        return listOfNotNull(
            if (whenTxt.isNotEmpty()) "Last contacted $whenTxt" else null,
            "${p.times} time${if (p.times == 1) "" else "s"}",
            if (p.delivered > 0) "delivered ${p.delivered}" else null,
            if (p.confirmedAt > 0) "confirmed" else if (p.replies > 0) "replied" else null,
            if (p.optedOutAt > 0) "opted out" else null
        ).joinToString(" · ")
    }
}
