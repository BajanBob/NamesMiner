package com.namesminer.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Contact history: everyone ever messaged, with what was sent, delivery, replies and opt-outs. */
class HistoryActivity : Activity() {
    private var all = listOf<ContactLog.Person>()
    private var shown = listOf<ContactLog.Person>()
    private lateinit var summary: TextView
    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(p: Int): Any = shown[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val box = (convertView as? LinearLayout) ?: LinearLayout(this@HistoryActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(8), dp(4), dp(8))
                addView(TextView(this@HistoryActivity).apply { setTypeface(typeface, Typeface.BOLD) })
                addView(TextView(this@HistoryActivity).apply { textSize = 12f })
            }
            val p = shown[pos]
            (box.getChildAt(0) as TextView).text = p.name.ifBlank { p.contact } + if (p.name.isNotBlank()) "  ·  " + p.contact else ""
            (box.getChildAt(1) as TextView).text = buildString {
                append("Contacted ${p.times}× (texts ${p.sms}, emails ${p.email}, WhatsApp ${p.whatsapp})")
                if (p.last > 0) append(" · last ").append(fmt(p.last))
                append("\nDelivered ${p.delivered} · Failed ${p.failed} · Replies ${p.replies}")
                if (p.confirmedAt > 0) append(" · Confirmed ").append(fmt(p.confirmedAt))
                if (p.optedOutAt > 0) append(" · OPTED OUT ").append(fmt(p.optedOutAt))
                if (p.lastReply.isNotBlank()) append("\nLast reply: ").append(p.lastReply)
                if (p.lastMessage.isNotBlank()) append("\nLast message: ").append(p.lastMessage.take(90))
            }
            return box
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun fmt(t: Long) = SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault()).format(Date(t))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Contact history"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        summary = TextView(this).apply { textSize = 13f }
        root.addView(summary)
        root.addView(TextView(this).apply {
            textSize = 12f
            text = "Texts can't report when they were opened; \"Delivered\" comes from the network and \"Replies\" from the person answering. " +
                "WhatsApp ticks marked on the computer version are kept there."
        })
        val filter = EditText(this).apply { hint = "Search name, number, email or message"; isSingleLine = true }
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { apply(s.toString()) }
        })
        root.addView(filter)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } }
        row.addView(btn("Share summary (CSV)") { share("Names Miner contact history", ContactLog.csv(this)) }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(btn("Share every event (CSV)") { share("Names Miner contact events", ContactLog.eventsCsv(this)) }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(row)
        val list = ListView(this)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ -> showEvents(shown[pos]) }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        all = ContactLog.all(this)
        apply("")
    }

    private fun apply(q: String) {
        val l = q.trim().lowercase()
        shown = if (l.isEmpty()) all else all.filter { (it.name + " " + it.contact + " " + it.lastMessage + " " + it.lastReply + " " + it.code).lowercase().contains(l) }
        val people = all.size
        val replied = all.count { it.replies > 0 }
        val opted = all.count { it.optedOutAt > 0 }
        summary.text = "$people people contacted · ${all.sumOf { it.times }} messages · $replied replied · $opted opted out" +
            if (l.isNotEmpty()) " · showing ${shown.size}" else ""
        adapter.notifyDataSetChanged()
    }

    private fun showEvents(p: ContactLog.Person) {
        val text = p.events.asReversed().joinToString("\n\n") { e ->
            fmt(e.t) + " · " + e.type + " · " + e.channel + if (e.text.isNotBlank()) "\n" + e.text else ""
        }.ifBlank { "No events." }
        AlertDialog.Builder(this).setTitle(p.name.ifBlank { p.contact }).setMessage(text).setPositiveButton("OK", null).show()
    }

    private fun share(subject: String, csv: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, csv), subject))
    }
}
