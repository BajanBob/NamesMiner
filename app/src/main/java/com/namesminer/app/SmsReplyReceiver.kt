package com.namesminer.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.PhoneNumberUtils

/**
 * Marks a client as Confirmed when they text back after being messaged.
 * Your normal Messages app still receives the reply as usual.
 */
class SmsReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        Store.ensureLoaded(context)
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val waiting = setOf(Status.QUEUED, Status.SENT, Status.DELIVERED, Status.FAILED, Status.SKIPPED)
        val stopWords = setOf("STOP", "STOPALL", "STOP ALL", "UNSUBSCRIBE", "CANCEL", "END", "QUIT", "OPT OUT", "OPTOUT", "REMOVE")
        var changed = false

        messages.groupBy { it.originatingAddress ?: "" }.forEach { (from, parts) ->
            if (from.isBlank()) return@forEach
            val body = parts.joinToString("") { it.messageBody ?: "" }.trim()
            val cleaned = body.uppercase().replace(Regex("[^A-Z ]"), "").trim()
            if (cleaned in stopWords) {
                val who = Store.recipients.firstOrNull { PhoneNumberUtils.compare(it.number, from) }
                if (who != null || ContactLog.get(context, from) != null)
                    ContactLog.record(context, from, who?.name ?: "", ContactLog.OPTED_OUT, "SMS", body)
                Store.recipients.filter { PhoneNumberUtils.compare(it.number, from) }.forEach {
                    Store.optOuts.add(it.id)
                    it.status = Status.OPTED_OUT
                    it.selected = false
                    it.note = "Replied: " + body.take(40)
                    it.updatedAt = System.currentTimeMillis()
                    changed = true
                }
                return@forEach
            }
            val r = Store.recipients.firstOrNull {
                it.status in waiting && PhoneNumberUtils.compare(it.number, from)
            }
            if (r == null) {
                // A reply from someone contacted earlier (not in the current list): still goes in their history.
                if (ContactLog.get(context, from) != null) ContactLog.record(context, from, "", ContactLog.REPLIED, "SMS", body)
                return@forEach
            }
            ContactLog.record(context, r.number, r.name, ContactLog.CONFIRMED, "SMS", body)
            r.status = Status.CONFIRMED
            r.note = "Replied: " + body.take(80)
            r.updatedAt = System.currentTimeMillis()
            changed = true
        }
        if (changed) {
            Store.save(context)
            Store.changed()
        }
    }
}
