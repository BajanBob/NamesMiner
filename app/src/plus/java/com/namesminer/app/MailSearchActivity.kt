package com.namesminer.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.provider.ContactsContract
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Names Miner Plus: find people by keyword in a mail account (Inbox, Sent/Outbox, …) and in the phone's contacts. */
class MailSearchActivity : Activity() {
    private class Provider(val label: String, val host: String, val help: String)
    private val providers = listOf(
        Provider("Microsoft 365 / Outlook (sign in with Microsoft)", "microsoft", "Microsoft 365 company mail (e.g. admin@coopmed.com) and Outlook.com: no password here. Each search opens Microsoft's sign-in page with a one-time code. Needs a one-time app registration by the organisation's admin: tap Microsoft 365 setup."),
        Provider("Gmail / Google Workspace", "imap.gmail.com", "Gmail: turn on 2-Step Verification, then make an app password at myaccount.google.com/apppasswords. Use it below, not your normal password."),
        Provider("Yahoo Mail", "imap.mail.yahoo.com", "Yahoo: Account Info › Account security › Generate app password."),
        Provider("iCloud Mail", "imap.mail.me.com", "iCloud: appleid.apple.com › Sign-In and Security › App-Specific Passwords."),
        Provider("AOL Mail", "imap.aol.com", "AOL: Account security › Generate app password."),
        Provider("Zoho Mail", "imap.zoho.com", "Zoho: enable IMAP in Mail settings and use an app-specific password."),
        Provider("Other (IMAP)", "", "Any provider with IMAP: enter its server name below (SSL, port 993).")
    )

    class Person(var email: String, var name: String) {
        var phone = ""; var texts = 0; var wa = 0
        var count = 0; var from = 0; var to = 0; var cc = 0; var last = 0L
        val keywords = linkedSetOf<String>(); val sources = linkedSetOf<String>(); var selected = true
    }

    private lateinit var srcEmail: CheckBox
    private lateinit var srcSms: CheckBox
    private lateinit var srcWa: CheckBox
    private lateinit var waFiles: TextView
    private lateinit var emailSection: LinearLayout
    private val waUris = mutableListOf<android.net.Uri>()
    private val canReadSms by lazy {
        try { packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS).requestedPermissions?.contains(Manifest.permission.READ_SMS) == true }
        catch (e: Exception) { false }
    }
    private lateinit var provider: Spinner
    private lateinit var host: EditText
    private lateinit var user: EditText
    private lateinit var pass: EditText
    private lateinit var clientId: EditText
    private lateinit var msSetup: Button
    private lateinit var acctContacts: CheckBox
    private lateinit var help: TextView
    private lateinit var keywords: EditText
    private lateinit var fSubject: CheckBox; private lateinit var fBody: CheckBox; private lateinit var fFrom: CheckBox
    private lateinit var fTo: CheckBox; private lateinit var fCc: CheckBox
    private lateinit var bInbox: CheckBox; private lateinit var bSent: CheckBox; private lateinit var bDrafts: CheckBox
    private lateinit var bArchive: CheckBox; private lateinit var bOther: CheckBox
    private lateinit var phoneContacts: CheckBox
    private lateinit var days: EditText
    private lateinit var maxPer: EditText
    private lateinit var skipAuto: CheckBox
    private lateinit var form: ScrollView
    private lateinit var formToggle: Button
    private lateinit var goBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var status: TextView
    private lateinit var filter: EditText
    private lateinit var results: LinearLayout
    private val adapter = PeopleAdapter()

    private var standalone = false
    private val MAX_KEYWORDS = 6
    @Volatile private var cancelled = false
    @Volatile private var running = false
    private var people = listOf<Person>()
    private var shown = listOf<Person>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
    private fun check(t: String, on: Boolean = true) = CheckBox(this).apply { text = t; isChecked = on }
    private fun small(t: String) = TextView(this).apply { text = t; textSize = 12f; setPadding(0, dp(4), 0, dp(4)) }
    private fun field(hint: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply { this.hint = hint; isSingleLine = true; inputType = type }
    private fun button(t: String, onClick: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { onClick() } }
    private fun hrow(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
    }
    private fun wrapRow(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        views.toList().chunked(3).forEach { addView(hrow(*it.toTypedArray())) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        standalone = callingActivity == null
        title = if (standalone) getString(R.string.app_name) else "Search messages · Names Miner Plus"
        setContentView(buildUi())
        loadSettings()
    }

    override fun onStop() { saveSettings(); super.onStop() }
    override fun onDestroy() { cancelled = true; super.onDestroy() }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(4), dp(12), dp(4)) }
        formToggle = button("Search settings ▴") { setFormOpen(form.visibility != View.VISIBLE) }
        root.addView(formToggle)

        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        f.addView(small("Find everyone who emailed, texted or WhatsApped with you about your keywords, then message them. Passwords are used for one search only and never saved."))
        f.addView(small("Search in:"))
        srcEmail = check("Emails")
        srcSms = check("Text messages on this phone").apply { if (!canReadSms) { isChecked = false; visibility = View.GONE } }
        srcWa = check("WhatsApp chats", false)
        f.addView(wrapRow(srcEmail, srcSms, srcWa))
        waFiles = small("")
        val waRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(small("WhatsApp doesn't let other apps read its chats. In WhatsApp open a chat › ⋮ › More › Export chat › Without media, save it, then choose the files here (.txt or .zip; several at once is fine)."))
            addView(button("Choose WhatsApp chat exports") { pickWhatsApp() })
            addView(waFiles)
        }
        f.addView(waRow)
        srcWa.setOnCheckedChangeListener { _, on -> waRow.visibility = if (on) View.VISIBLE else View.GONE }
        emailSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        srcEmail.setOnCheckedChangeListener { _, on -> emailSection.visibility = if (on) View.VISIBLE else View.GONE }
        provider = Spinner(this).apply { adapter = ArrayAdapter(this@MailSearchActivity, android.R.layout.simple_spinner_dropdown_item, providers.map { it.label }) }
        provider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                help.text = providers[pos].help
                host.visibility = if (providers[pos].host.isEmpty()) View.VISIBLE else View.GONE
                val ms = providers[pos].host == "microsoft"
                pass.visibility = if (ms) View.GONE else View.VISIBLE
                clientId.visibility = if (ms) View.VISIBLE else View.GONE
                msSetup.visibility = if (ms) View.VISIBLE else View.GONE
                acctContacts.visibility = if (ms) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        emailSection.addView(provider)
        help = small("")
        emailSection.addView(help)
        host = field("IMAP server, e.g. imap.example.com").apply { visibility = View.GONE }
        emailSection.addView(host)
        user = field("Email address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        emailSection.addView(user)
        pass = field("App password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        emailSection.addView(pass)
        clientId = field("App (client) ID from the Microsoft app registration").apply { visibility = View.GONE }
        emailSection.addView(clientId)
        msSetup = button("Microsoft 365 setup (once, by the admin)") { showMsSetup() }.apply { visibility = View.GONE }
        emailSection.addView(msSetup)
        f.addView(emailSection)
        keywords = field("Up to $MAX_KEYWORDS search terms, comma separated (blank = everything)")
        f.addView(keywords)
        f.addView(small("Look for the keywords in:"))
        fSubject = check("Subject"); fBody = check("Body"); fFrom = check("From"); fTo = check("To"); fCc = check("Cc")
        f.addView(wrapRow(fSubject, fBody, fFrom, fTo, fCc))
        f.addView(small("For texts and WhatsApp, Body means the message text, and From/To/Cc mean the person's name or number."))
        bInbox = check("Inbox"); bSent = check("Sent / Outbox"); bDrafts = check("Drafts", false); bArchive = check("Archive", false); bOther = check("All others", false)
        emailSection.addView(small("Email folders:"))
        emailSection.addView(wrapRow(bInbox, bSent, bDrafts, bArchive, bOther))
        acctContacts = check("Search the Microsoft 365 / Outlook contacts").apply { visibility = View.GONE }
        emailSection.addView(acctContacts)
        phoneContacts = check("Also search contacts on this phone (includes synced Gmail, Yahoo and other accounts)")
        f.addView(phoneContacts)
        days = field("Only the last … days (blank = all)", InputType.TYPE_CLASS_NUMBER)
        maxPer = field("Most messages per folder", InputType.TYPE_CLASS_NUMBER).apply { setText("3000") }
        f.addView(hrow(days, maxPer))
        skipAuto = check("Leave out no-reply and newsletter senders")
        f.addView(skipAuto)
        form = ScrollView(this).apply { addView(f) }
        root.addView(form, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        goBtn = button("Search") { startSearch() }
        stopBtn = button("Stop") { cancelled = true; status.text = "Stopping after the current step…" }.apply { isEnabled = false }
        root.addView(hrow(goBtn, stopBtn))
        status = small("Enter the account and keywords, then tap Search.")
        root.addView(status)

        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        filter = field("Filter results…")
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { applyFilter() }
        })
        results.addView(filter)
        results.addView(hrow(
            button("Select shown") { shown.forEach { it.selected = true }; adapter.notifyDataSetChanged() },
            button("Clear shown") { shown.forEach { it.selected = false }; adapter.notifyDataSetChanged() }
        ))
        results.addView(if (standalone) hrow(
            button("Share selected (CSV)") { shareCsv(true) },
            button("Copy emails") { copyEmails() },
            button("Copy numbers") { copyNumbers() }
        ) else hrow(
            button("Use as email list") { useSelected() },
            button("Use as text list") { usePhones() },
            button("Share CSV") { shareCsv(false) }
        ))
        val list = ListView(this)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ -> shown.getOrNull(pos)?.let { it.selected = !it.selected; adapter.notifyDataSetChanged() } }
        results.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(results, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.4f))
        return root
    }

    private fun setFormOpen(open: Boolean) {
        form.visibility = if (open) View.VISIBLE else View.GONE
        formToggle.text = if (open) "Search settings ▴" else "Search settings ▾"
    }

    private fun applyFilter() {
        val q = filter.text.toString().trim().lowercase()
        shown = if (q.isEmpty()) people else people.filter { (it.name + " " + it.email + " " + it.keywords.joinToString(" ")).lowercase().contains(q) }
        adapter.notifyDataSetChanged()
    }

    // ---------- search ----------
    private fun startSearch() {
        if (running) return
        val kws = keywords.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        if (kws.size > MAX_KEYWORDS) { toast("Up to $MAX_KEYWORDS search terms at a time; you have ${kws.size}. Remove some and search again."); return }
        val fields = listOf(fSubject to "SUBJECT", fBody to "BODY", fFrom to "FROM", fTo to "TO", fCc to "CC").filter { it.first.isChecked }.map { it.second }
        val wantMail = srcEmail.isChecked && listOf(bInbox, bSent, bDrafts, bArchive, bOther).any { it.isChecked }
        val wantPhone = phoneContacts.isChecked
        val wantSms = srcSms.isChecked && canReadSms
        val wantWa = srcWa.isChecked
        val p = providers[provider.selectedItemPosition]
        val server = p.host.ifEmpty { host.text.toString().trim() }
        val acct = user.text.toString().trim()
        val pw = pass.text.toString()
        val ms = p.host == "microsoft"
        val cid = clientId.text.toString().trim()
        val wantAcct = srcEmail.isChecked && ms && acctContacts.isChecked
        if (!wantMail && !wantPhone && !wantAcct && !wantSms && !wantWa) { toast("Tick at least one place to search: emails, text messages, WhatsApp or contacts."); return }
        if (wantWa && waUris.isEmpty()) { toast("Choose the WhatsApp chat exports first, or untick WhatsApp."); pickWhatsApp(); return }
        if (ms && (wantMail || wantAcct)) {
            if (acct.isEmpty()) { toast("Enter the Microsoft 365 email address, e.g. admin@coopmed.com."); return }
            if (!Regex("^[0-9a-fA-F-]{36}$").matches(cid)) { toast("Enter the App (client) ID. Tap Microsoft 365 setup for the steps."); return }
        } else {
            if (wantMail && (acct.isEmpty() || pw.isEmpty())) { toast("Enter the email address and its app password."); return }
            if (wantMail && server.isEmpty()) { toast("Enter the IMAP server name."); return }
        }
        if (kws.isNotEmpty() && fields.isEmpty()) { toast("Tick at least one place to look: subject, body, from, to or cc."); return }
        val need = mutableListOf<String>()
        if ((wantPhone || wantSms || wantWa) && checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.READ_CONTACTS)
        if (wantSms && checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.READ_SMS)
        if (need.isNotEmpty()) { requestPermissions(need.toTypedArray(), 7); return }
        val since = days.text.toString().toIntOrNull()?.takeIf { it > 0 }?.let { System.currentTimeMillis() - it * 86_400_000L }
        val max = (maxPer.text.toString().toIntOrNull() ?: 3000).coerceIn(1, 50000)
        val skip = skipAuto.isChecked
        val folderWant = mapOf("inbox" to bInbox.isChecked, "sent" to bSent.isChecked, "drafts" to bDrafts.isChecked, "archive" to bArchive.isChecked, "other" to bOther.isChecked)
        saveSettings()
        running = true; cancelled = false
        goBtn.isEnabled = false; stopBtn.isEnabled = true
        setFormOpen(false)
        Thread {
            val found = linkedMapOf<String, Person>()
            val notes = mutableListOf<String>()
            fun say(t: String) = runOnUiThread { status.text = t }
            if (ms && (wantMail || wantAcct)) {
                try { notes.add(searchMicrosoft(acct, cid, kws, fields, folderWant, since, max, skip, wantMail, wantAcct, found, ::say)) }
                catch (e: MicrosoftMail.MsException) { notes.add(e.message ?: "Microsoft sign-in failed.") }
                catch (e: java.net.UnknownHostException) { notes.add("Couldn't reach Microsoft. Check the internet connection.") }
                catch (e: Exception) { notes.add("Microsoft search stopped: ${e.message ?: e.javaClass.simpleName}") }
            } else if (wantMail) {
                try { notes.add(searchMail(server, acct, pw, kws, fields, folderWant, since, max, skip, found, ::say)) }
                catch (e: ImapClient.ImapException) { notes.add(if (e.authFailed) signInHelp(p) else "Mail search stopped: ${e.message}") }
                catch (e: java.net.UnknownHostException) { notes.add("Couldn't reach $server. Check the internet connection.") }
                catch (e: Exception) { notes.add("Mail search stopped: ${e.message ?: e.javaClass.simpleName}") }
            }
            val textFields = Pair(fBody.isChecked, fFrom.isChecked || fTo.isChecked || fCc.isChecked)
            if (wantSms && !cancelled) {
                say("Searching text messages…")
                try { notes.add(searchSms(kws, textFields, since, found)) } catch (e: Exception) { notes.add("Text messages: ${e.message ?: e.javaClass.simpleName}") }
            }
            if (wantWa && !cancelled) {
                say("Searching WhatsApp chats…")
                try { notes.add(searchWhatsApp(kws, textFields, found)) } catch (e: Exception) { notes.add("WhatsApp: ${e.message ?: e.javaClass.simpleName}") }
            }
            if (wantPhone && !cancelled) {
                say("Searching contacts on this phone…")
                try { notes.add(searchPhone(kws, found)) } catch (e: Exception) { notes.add("Phone contacts: ${e.message}") }
            }
            val list = found.values.sortedWith(compareByDescending<Person> { it.count + it.texts + it.wa }.thenBy { it.name.ifBlank { it.email } })
            runOnUiThread {
                running = false
                goBtn.isEnabled = true; stopBtn.isEnabled = false
                pass.setText("")
                people = list
                results.visibility = View.VISIBLE
                applyFilter()
                status.text = notes.joinToString(" ") + (if (cancelled) " Stopped early." else "") +
                    when { !wantMail && !wantAcct -> ""; ms -> " Microsoft sign-in stays active until the app is closed."; else -> " The password was cleared." }
                if (list.isEmpty()) setFormOpen(true)
            }
        }.start()
    }

    private fun showMsSetup() {
        android.app.AlertDialog.Builder(this).setTitle("Microsoft 365 setup (once per organisation)").setMessage(
            "Done once by the organisation's Microsoft 365 admin (e.g. admin@coopmed.com), on a computer is easiest:\n\n" +
            "1. Go to entra.microsoft.com and sign in as the admin.\n" +
            "2. App registrations › New registration. Name: Names Miner Plus. Supported account types: this organizational directory only. Leave Redirect URI empty. Register.\n" +
            "3. Copy the Application (client) ID into this app.\n" +
            "4. Authentication › Allow public client flows: Yes › Save.\n" +
            "5. API permissions › Add a permission › Microsoft Graph › Delegated › Mail.Read and Contacts.Read › Add, then Grant admin consent.\n\n" +
            "Each search then shows a one-time code and opens Microsoft's sign-in page. Two-step verification works and no password is stored.\n\n" +
            "Personal Outlook.com/Hotmail: in step 2 choose any organizational directory and personal Microsoft accounts.")
            .setPositiveButton("OK", null).show()
    }

    private fun showCode(code: MicrosoftMail.Code) = runOnUiThread {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Microsoft code", code.userCode))
        android.app.AlertDialog.Builder(this).setTitle("Sign in with Microsoft")
            .setMessage("Code: ${code.userCode}\n\nIt's copied. Tap Open sign-in page, paste the code, and sign in as ${user.text}. Then come back here; the search starts by itself.")
            .setCancelable(false)
            .setPositiveButton("Open sign-in page") { _, _ ->
                try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(code.uri))) } catch (e: Exception) { toast("Open ${code.uri} in a browser.") }
            }
            .setNegativeButton("Cancel") { _, _ -> cancelled = true }
            .show()
    }

    private fun searchMicrosoft(acct: String, cid: String, kws: List<String>, fields: List<String>, want: Map<String, Boolean>, since: Long?, max: Int,
                                skip: Boolean, wantMail: Boolean, wantAcct: Boolean, found: MutableMap<String, Person>, say: (String) -> Unit): String {
        say("Starting Microsoft sign-in…")
        val token = MicrosoftMail.token(acct, cid, ::showCode, say) { cancelled }
        val mine = MicrosoftMail.me(token) + acct.lowercase()
        val notes = mutableListOf<String>()
        if (wantMail) {
            val folders = MicrosoftMail.folders(token, want)
            if (folders.isEmpty()) notes.add("None of the chosen folders exist in this mailbox.")
            val seen = HashMap<String, MutableSet<String>>()
            var messages = 0; var truncated = false
            for ((fid, fname) in folders) {
                if (cancelled) break
                say("Searching $fname…")
                val runs: List<String?> = if (kws.isEmpty()) listOf(null) else kws
                for (kw in runs) {
                    if (cancelled) break
                    val (msgs, cut) = MicrosoftMail.search(token, fid, kw, fields, since, max) { cancelled }
                    if (cut) truncated = true
                    say("$fname: ${msgs.size} matching${if (kw != null) " “$kw”" else ""}…")
                    for (m in msgs) {
                        val kwsSeen = seen[m.id]
                        if (kwsSeen != null) {   // same message again (another keyword or folder): only add the keyword
                            if (kw != null && kwsSeen.add(kw)) for ((a, _) in m.from + m.to + m.cc) found[a]?.keywords?.add(kw)
                            continue
                        }
                        seen[m.id] = if (kw != null) mutableSetOf(kw) else mutableSetOf()
                        messages++
                        for ((role, list) in listOf("from" to m.from, "to" to m.to, "cc" to m.cc)) for ((addr, name) in list) {
                            if (!Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""").matches(addr) || addr in mine) continue
                            if (skip && (auto.containsMatchIn(addr) || autoDomain.containsMatchIn(addr))) continue
                            val p = found.getOrPut(addr) { Person(addr, "") }
                            if (name.isNotBlank() && !name.equals(addr, true) && (p.name.isBlank() || p.name.contains('@'))) p.name = name
                            p.count++
                            when (role) { "from" -> p.from++; "to" -> p.to++; else -> p.cc++ }
                            p.last = maxOf(p.last, m.date)
                            if (kw != null) p.keywords.add(kw)
                            p.sources.add(fname)
                        }
                    }
                }
            }
            notes.add("$messages matching message${if (messages == 1) "" else "s"} in ${folders.joinToString(", ") { it.second }}; ${found.size} people." +
                if (truncated) " Some folders had more matches than the limit; the newest were kept." else "")
        }
        if (wantAcct && !cancelled) {
            val lower = kws.map { it.lowercase() }
            var matched = 0
            for (c in MicrosoftMail.contacts(token, say)) {
                val t = c.text.lowercase()
                val hit = kws.filter { t.contains(it.lowercase()) }
                if ((lower.isNotEmpty() && hit.isEmpty()) || c.emails.isEmpty()) continue
                matched++
                for (e in c.emails) {
                    val p = found.getOrPut(e) { Person(e, c.name) }
                    if (p.name.isBlank()) p.name = c.name
                    p.keywords.addAll(hit); p.sources.add("Microsoft contacts")
                }
            }
            notes.add("$matched Microsoft contact${if (matched == 1) "" else "s"} matched.")
        }
        return notes.joinToString(" ")
    }

    private fun signInHelp(p: Provider) = when {
        p.host.contains("gmail") -> "Gmail refused the sign-in. Use a Gmail app password (myaccount.google.com/apppasswords), not your normal password."
        p.host.contains("yahoo") -> "Yahoo refused the sign-in. Use a Yahoo app password (Account security › Generate app password)."
        else -> "The mail server refused the sign-in. Check the address and use an app password."
    }

    private val auto = Regex("""^(no-?reply|do-?not-?reply|mailer-daemon|postmaster|notifications?|bounces?|alerts?|newsletters?|news|updates)[@._+-]""", RegexOption.IGNORE_CASE)
    private val autoDomain = Regex("""@([a-z0-9-]+\.)*(mailchimp(app)?|sendgrid|amazonses|mcsv|mandrillapp|facebookmail|linkedin)\.""", RegexOption.IGNORE_CASE)

    private fun chooseFolders(all: List<ImapClient.Folder>, want: Map<String, Boolean>): List<String> {
        val out = linkedSetOf<String>()
        fun leaf(n: String) = n.substringAfterLast('/').substringAfterLast('.')
        for (f in all) {
            if ("\\noselect" in f.flags) continue
            val leaf = leaf(f.name)
            if (want["inbox"] == true && f.name.equals("INBOX", true)) out.add(f.name)
            if (want["sent"] == true && ("\\sent" in f.flags || Regex("^(sent|sent items|sent mail|sent messages|outbox|outboxes)$", RegexOption.IGNORE_CASE).matches(leaf))) out.add(f.name)
            if (want["drafts"] == true && ("\\drafts" in f.flags || Regex("^drafts?$", RegexOption.IGNORE_CASE).matches(leaf))) out.add(f.name)
            if (want["archive"] == true && ("\\archive" in f.flags || leaf.equals("archive", true))) out.add(f.name)
        }
        if (want["other"] == true) for (f in all) {
            val skip = "\\noselect" in f.flags || "\\all" in f.flags || "\\trash" in f.flags || "\\junk" in f.flags || "\\flagged" in f.flags || "\\important" in f.flags ||
                Regex("^(trash|bin|deleted( items| messages)?|spam|junk( e-?mail)?|bulk( mail)?|all mail)$", RegexOption.IGNORE_CASE).matches(leaf(f.name))
            if (!skip) out.add(f.name)
        }
        return out.toList()
    }

    private fun searchMail(server: String, acct: String, pw: String, kws: List<String>, fields: List<String>, want: Map<String, Boolean>,
                           since: Long?, max: Int, skip: Boolean, found: MutableMap<String, Person>, say: (String) -> Unit): String {
        val me = acct.lowercase()
        val seenIds = HashSet<String>()
        var messages = 0
        var truncated = false
        ImapClient(server).use { c ->
            say("Signing in to $server…")
            c.connect()
            c.login(acct, pw)
            val folders = chooseFolders(c.folders(), want)
            if (folders.isEmpty()) return "None of the chosen folders exist in this account."
            for (folder in folders) {
                if (cancelled) break
                say("Searching $folder…")
                try { c.examine(folder) } catch (e: ImapClient.ImapException) { continue }
                val hits = linkedMapOf<Long, MutableSet<String>>()
                if (kws.isEmpty()) c.search(null, fields, since).forEach { hits[it] = mutableSetOf() }
                else for (kw in kws) {
                    if (cancelled) break
                    c.search(kw, fields, since).forEach { hits.getOrPut(it) { mutableSetOf() }.add(kw) }
                }
                var uids = hits.keys.sortedDescending()
                if (uids.size > max) { uids = uids.take(max); truncated = true }
                for ((i, chunk) in uids.chunked(200).withIndex()) {
                    if (cancelled) break
                    say("$folder: reading ${minOf((i + 1) * 200, uids.size)} of ${uids.size}…")
                    for (h in c.headers(chunk)) {
                        if (h.messageId.isNotEmpty() && !seenIds.add(h.messageId)) continue
                        messages++
                        val kw = hits[h.uid] ?: emptySet<String>()
                        for ((role, list) in listOf("from" to h.from, "to" to h.to, "cc" to h.cc)) for ((addr, name) in list) {
                            if (addr == me) continue
                            if (skip && (auto.containsMatchIn(addr) || autoDomain.containsMatchIn(addr))) continue
                            val p = found.getOrPut(addr) { Person(addr, "") }
                            if (name.isNotBlank() && (p.name.isBlank() || p.name.contains('@'))) p.name = name
                            p.count++
                            when (role) { "from" -> p.from++; "to" -> p.to++; else -> p.cc++ }
                            p.last = maxOf(p.last, h.date)
                            p.keywords.addAll(kw); p.sources.add(folder)
                        }
                    }
                }
            }
            c.logout()
            return "$messages matching message${if (messages == 1) "" else "s"} in ${folders.joinToString(", ")}; ${found.size} people." +
                if (truncated) " Some folders had more matches than the limit; the newest were kept." else ""
        }
    }

    private fun searchPhone(kws: List<String>, found: MutableMap<String, Person>): String {
        class C { var name = ""; val text = StringBuilder(); val emails = linkedSetOf<String>(); val phones = linkedSetOf<String>(); val accounts = linkedSetOf<String>() }
        val byId = HashMap<Long, C>()
        val mimes = arrayOf(
            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
        val sel = ContactsContract.Data.MIMETYPE + " IN (" + mimes.joinToString(",") { "?" } + ")"
        fun read(withAccount: Boolean) {
            val cols = arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1,
                ContactsContract.Data.DISPLAY_NAME) + (if (withAccount) arrayOf(ContactsContract.RawContacts.ACCOUNT_TYPE) else emptyArray())
            contentResolver.query(ContactsContract.Data.CONTENT_URI, cols, sel, mimes, null)?.use { cur ->
                while (cur.moveToNext()) {
                    val c = byId.getOrPut(cur.getLong(0)) { C() }
                    val data = cur.getString(2) ?: ""
                    c.name = cur.getString(3) ?: c.name
                    c.text.append(' ').append(data)
                    if (cur.getString(1) == ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE && data.contains('@')) c.emails.add(data.trim().lowercase())
                    if (cur.getString(1) == ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE && data.count { it.isDigit() } >= 6) c.phones.add(data.trim())
                    val at = if (withAccount) (cur.getString(4) ?: "").lowercase() else ""
                    c.accounts.add(when {
                        "google" in at -> "Google contacts"; "yahoo" in at -> "Yahoo contacts"
                        "exchange" in at || "outlook" in at || "office" in at -> "Outlook contacts"
                        "samsung" in at -> "Samsung contacts"; else -> "Phone contacts"
                    })
                }
            }
        }
        try { read(true) } catch (e: IllegalArgumentException) { byId.clear(); read(false) }
        val lower = kws.map { it.lowercase() }
        var matched = 0
        for (c in byId.values) {
            val t = (c.name + " " + c.text).lowercase()
            val hit = lower.filter { t.contains(it) }
            if (lower.isNotEmpty() && hit.isEmpty()) continue
            if (c.emails.isEmpty() && c.phones.isEmpty()) continue
            matched++
            val targets = c.emails.map { found.getOrPut(it) { Person(it, c.name) } }.ifEmpty {
                listOf(found.getOrPut(Store.numberKey(c.phones.first())) { Person("", c.name) })
            }
            for (p in targets) {
                if (p.name.isBlank()) p.name = c.name
                if (p.phone.isBlank()) c.phones.firstOrNull()?.let { p.phone = it }
                p.keywords.addAll(kws.filter { it.lowercase() in hit })
                p.sources.addAll(c.accounts)
            }
        }
        return "$matched phone contact${if (matched == 1) "" else "s"} matched."
    }

    private fun startSearchAllowingNoContacts() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) { startSearch(); return }
        // Contacts refused: carry on without name lookups.
        skipContactLookup = true
        startSearch()
    }
    private var skipContactLookup = false

    // ---------- text messages (SMS on this phone) ----------
    private val nameCache = HashMap<String, String>()
    private fun nameFor(number: String): String {
        if (skipContactLookup || checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return ""
        return nameCache.getOrPut(number) {
            try {
                contentResolver.query(android.net.Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, android.net.Uri.encode(number)),
                    arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) ?: "" else "" } ?: ""
            } catch (e: Exception) { "" }
        }
    }

    private fun addMessageHit(found: MutableMap<String, Person>, name: String, number: String, kwHits: Collection<String>, date: Long, role: String, source: String, isWa: Boolean) {
        val key = if (number.isNotBlank()) Store.numberKey(number) else "wa:" + name.lowercase()
        // Someone already found by email who has this number: count it on that person.
        val p = found[key] ?: found.values.firstOrNull { it.phone.isNotBlank() && number.isNotBlank() && Store.numberKey(it.phone) == key }
            ?: Person("", name).also { found[key] = it }
        if (p.name.isBlank() || p.name == p.phone) p.name = name.ifBlank { number }
        if (p.phone.isBlank() && number.isNotBlank()) p.phone = number
        if (isWa) p.wa++ else p.texts++
        if (role == "from") p.from++ else p.to++
        p.last = maxOf(p.last, date)
        p.keywords.addAll(kwHits); p.sources.add(source)
    }

    private fun matchMessage(kws: List<String>, fields: Pair<Boolean, Boolean>, body: String, who: String): List<String>? {
        if (kws.isEmpty()) return emptyList()
        val b = body.lowercase(); val w = who.lowercase()
        val hits = kws.filter { k -> val l = k.lowercase(); (fields.first && b.contains(l)) || (fields.second && w.contains(l)) }
        return hits.ifEmpty { null }
    }

    private fun searchSms(kws: List<String>, fields: Pair<Boolean, Boolean>, since: Long?, found: MutableMap<String, Person>): String {
        var matched = 0; var checked = 0
        val sel = if (since != null) "${android.provider.Telephony.Sms.DATE} >= ?" else null
        val args = if (since != null) arrayOf(since.toString()) else null
        contentResolver.query(android.provider.Telephony.Sms.CONTENT_URI,
            arrayOf(android.provider.Telephony.Sms.ADDRESS, android.provider.Telephony.Sms.BODY, android.provider.Telephony.Sms.DATE, android.provider.Telephony.Sms.TYPE),
            sel, args, android.provider.Telephony.Sms.DATE + " DESC")?.use { cur ->
            while (cur.moveToNext() && !cancelled) {
                checked++
                val address = cur.getString(0) ?: continue
                if (address.count { it.isDigit() } < 6) continue        // short codes and alphanumeric senders (banks, alerts)
                val body = cur.getString(1) ?: ""
                val name = nameFor(address)
                val hits = matchMessage(kws, fields, body, "$name $address") ?: continue
                val type = cur.getInt(3)
                addMessageHit(found, name, address, hits, cur.getLong(2),
                    if (type == android.provider.Telephony.Sms.MESSAGE_TYPE_INBOX) "from" else "to", "Text messages", false)
                matched++
            }
        }
        return "$matched of $checked text message${if (checked == 1) "" else "s"} matched."
    }

    // ---------- WhatsApp chat exports ----------
    private fun pickWhatsApp() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "application/zip", "application/x-zip-compressed", "application/octet-stream"))
        try { startActivityForResult(i, 9) } catch (e: Exception) { toast("No file picker available.") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 9 || resultCode != RESULT_OK || data == null) return
        val got = mutableListOf<android.net.Uri>()
        data.clipData?.let { c -> for (i in 0 until c.itemCount) got.add(c.getItemAt(i).uri) }
        data.data?.let { if (it !in got) got.add(it) }
        waUris.clear(); waUris.addAll(got)
        waFiles.text = if (got.isEmpty()) "" else "${got.size} chat file${if (got.size == 1) "" else "s"}: " + got.joinToString(", ") { displayName(it) }
    }

    private fun displayName(uri: android.net.Uri): String = try {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) { null } ?: (uri.lastPathSegment ?: "chat")

    /** The text of a WhatsApp export: a .txt, or the .txt files inside a .zip. */
    private fun chatTexts(uri: android.net.Uri): List<String> {
        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return emptyList()
        if (bytes.size > 3 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            val out = mutableListOf<String>()
            java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (!e.isDirectory && e.name.lowercase().endsWith(".txt")) out.add(String(z.readBytes(), Charsets.UTF_8))
                }
            }
            return out
        }
        return listOf(String(bytes, Charsets.UTF_8))
    }

    private val waLine = Regex("""^\[?(\d{1,4}[./-]\d{1,2}[./-]\d{1,4}),?\s+(\d{1,2}[:.]\d{2}(?:[:.]\d{2})?\s?(?:[AaPp]\.?\s?[Mm]\.?)?)\]?\s*(?:[-–]\s*)?([^:]{1,80}?):\s(.*)$""")
    private val phoneLike = Regex("""^\+?[\d\s().-]{7,}$""")

    private fun contactNumbersByName(): Map<String, String> {
        val map = HashMap<String, String>()
        if (skipContactLookup || checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return map
        contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.TYPE),
            null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val n = (c.getString(0) ?: continue).trim().lowercase()
                val num = c.getString(1) ?: continue
                if (n !in map || c.getInt(2) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE) map[n] = num
            }
        }
        return map
    }

    private fun searchWhatsApp(kws: List<String>, fields: Pair<Boolean, Boolean>, found: MutableMap<String, Person>): String {
        val byName = contactNumbersByName()
        class Hit(val sender: String, val partner: String?, val body: String, val file: Int)
        val messages = mutableListOf<Hit>()
        val filesPerSender = HashMap<String, MutableSet<Int>>()
        var chats = 0
        for ((fi, uri) in waUris.withIndex()) {
            if (cancelled) break
            val fname = displayName(uri)
            val partner = Regex("""WhatsApp Chat (?:with|-|–)\s*(.+?)(?:\.txt|\.zip)?$""", RegexOption.IGNORE_CASE).find(fname)?.groupValues?.get(1)?.trim()
            for (text in chatTexts(uri)) {
                chats++
                var cur: Triple<String, StringBuilder, Int>? = null
                fun flush() { cur?.let { messages.add(Hit(it.first, partner, it.second.toString(), it.third)) }; cur = null }
                for (raw in text.lines()) {
                    val line = raw.replace("‎", "").replace("‏", "").replace(' ', ' ').replace(' ', ' ')
                    val m = waLine.find(line)
                    if (m != null) {
                        flush()
                        val sender = m.groupValues[3].trim()
                        cur = Triple(sender, StringBuilder(m.groupValues[4]), fi)
                        filesPerSender.getOrPut(sender) { mutableSetOf() }.add(fi)
                    } else cur?.second?.append('\n')?.append(line)
                }
                flush()
            }
        }
        // The phone's owner appears in every chat exported from it.
        val owner = if (waUris.size >= 2) filesPerSender.filter { it.value.size == waUris.size }.keys else emptySet()
        var matched = 0
        fun numberOf(who: String) = if (phoneLike.matches(who)) who else byName[who.lowercase()] ?: ""
        for (h in messages) {
            if (h.body.contains("<Media omitted>") && kws.isEmpty()) continue
            val num = numberOf(h.sender)
            val hits = matchMessage(kws, fields, h.body, "${h.sender} $num") ?: continue
            matched++
            if (h.sender !in owner) addMessageHit(found, if (phoneLike.matches(h.sender)) "" else h.sender, num, hits, 0, "from", "WhatsApp", true)
            val p = h.partner
            if (p != null && !p.equals(h.sender, true) && p !in owner)
                addMessageHit(found, if (phoneLike.matches(p)) "" else p, numberOf(p), hits, 0, "to", "WhatsApp", true)
        }
        val noNumber = found.values.count { it.wa > 0 && it.phone.isBlank() }
        return "$matched of ${messages.size} WhatsApp message${if (messages.size == 1) "" else "s"} in $chats chat${if (chats == 1) "" else "s"} matched." +
            (if (noNumber > 0) " $noNumber WhatsApp name${if (noNumber == 1) "" else "s"} not in your contacts, so no number." else "")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7) {
            val denied = permissions.filterIndexed { i, _ -> grantResults.getOrNull(i) != PackageManager.PERMISSION_GRANTED }
            if (Manifest.permission.READ_SMS in denied) { srcSms.isChecked = false; toast("Without permission to read texts, text messages are left out.") }
            if (Manifest.permission.READ_CONTACTS in denied) { phoneContacts.isChecked = false; toast("Without contacts permission, names for numbers can't be looked up.") }
            if (denied.isEmpty() || srcEmail.isChecked || srcWa.isChecked) startSearchAllowingNoContacts()
        }
    }

    // ---------- results ----------
    private fun useSelected() {
        val sel = people.filter { it.selected && it.email.isNotBlank() }
        if (sel.isEmpty()) { toast("None of the ticked people has an email address."); return }
        setResult(RESULT_OK, Intent()
            .putExtra("emails", sel.map { it.email }.toTypedArray())
            .putExtra("names", sel.map { it.name }.toTypedArray()))
        finish()
    }

    private fun usePhones() {
        val sel = people.filter { it.selected && it.phone.isNotBlank() }
        if (sel.isEmpty()) { toast("None of the ticked people has a phone number."); return }
        setResult(RESULT_OK, Intent()
            .putExtra("phones", sel.map { it.phone }.toTypedArray())
            .putExtra("phoneNames", sel.map { it.name }.toTypedArray()))
        finish()
    }

    private fun copyNumbers() {
        val sel = people.filter { it.selected && it.phone.isNotBlank() }
        if (sel.isEmpty()) { toast("None of the ticked people has a phone number."); return }
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Numbers", sel.joinToString("\n") { it.phone }))
        toast("${sel.size} numbers copied.")
    }

    private fun copyEmails() {
        val sel = people.filter { it.selected && it.email.isNotBlank() }
        if (sel.isEmpty()) { toast("None of the ticked people has an email address."); return }
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Emails", sel.joinToString(", ") { it.email }))
        toast("${sel.size} email addresses copied. Paste them into the Bcc of an email.")
    }

    private fun shareCsv(selectedOnly: Boolean) {
        val list = if (selectedOnly) people.filter { it.selected } else people
        if (list.isEmpty()) { toast("Nothing to share yet."); return }
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val csv = buildString {
            append("Email,Phone,Name,Emails,Texts,WhatsApp messages,As sender,As recipient,As cc,Keywords,Found in,Last message\n")
            for (p in list) append(listOf(p.email, p.phone, p.name, p.count.toString(), p.texts.toString(), p.wa.toString(), p.from.toString(), p.to.toString(), p.cc.toString(),
                p.keywords.joinToString("; "), p.sources.joinToString("; "), if (p.last > 0) df.format(Date(p.last)) else "")
                .joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }).append('\n')
        }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Names Miner Plus: people found")
            .putExtra(Intent.EXTRA_TEXT, csv), "Share people found"))
    }

    private inner class PeopleAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@MailSearchActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6))
                addView(CheckBox(this@MailSearchActivity).apply { isFocusable = false; isClickable = false })
                addView(LinearLayout(this@MailSearchActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@MailSearchActivity).apply { setTypeface(typeface, Typeface.BOLD) })
                    addView(TextView(this@MailSearchActivity).apply { textSize = 12f })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            val p = shown[position]
            (row.getChildAt(0) as CheckBox).isChecked = p.selected
            val texts = row.getChildAt(1) as LinearLayout
            (texts.getChildAt(0) as TextView).text = p.name.ifBlank { p.email.ifBlank { p.phone } }
            val roles = listOfNotNull(
                if (p.count > 0) "${p.count} email${if (p.count == 1) "" else "s"}" else null,
                if (p.texts > 0) "${p.texts} text${if (p.texts == 1) "" else "s"}" else null,
                if (p.wa > 0) "${p.wa} WhatsApp" else null
            ).joinToString(", ").ifBlank { "contact" } + if (p.count + p.texts + p.wa > 0) " (from ${p.from}, to ${p.to}${if (p.cc > 0) ", cc ${p.cc}" else ""})" else ""
            val phoneText = if (p.phone.isNotBlank()) p.phone else if (p.wa > 0 && p.email.isBlank()) "no number (not in contacts)" else ""
            (texts.getChildAt(1) as TextView).text = listOf(p.email, phoneText, roles, p.keywords.joinToString(", "), p.sources.joinToString(", "))
                .filter { it.isNotBlank() }.joinToString(" · ")
            return row
        }
    }

    // ---------- settings (never the password) ----------
    private fun prefs() = getSharedPreferences("plus", MODE_PRIVATE)
    private fun loadSettings() {
        val p = prefs()
        val key = p.getString("providerKey", null)
        val idx = if (key != null) providers.indexOfFirst { it.host == key } else p.getInt("provider", 0) + 1   // 1.6 saved an index without Microsoft
        provider.setSelection(idx.coerceIn(0, providers.size - 1))
        clientId.setText(p.getString("clientId", ""))
        host.setText(p.getString("host", "")); user.setText(p.getString("user", "")); keywords.setText(p.getString("keywords", ""))
        days.setText(p.getString("days", "")); maxPer.setText(p.getString("max", "3000"))
        listOf("fSubject" to fSubject, "fBody" to fBody, "fFrom" to fFrom, "fTo" to fTo, "fCc" to fCc, "bInbox" to bInbox, "bSent" to bSent,
            "bDrafts" to bDrafts, "bArchive" to bArchive, "bOther" to bOther, "phone" to phoneContacts, "acct" to acctContacts, "skip" to skipAuto,
            "srcEmail" to srcEmail, "srcSms" to srcSms, "srcWa" to srcWa)
            .forEach { (k, cb) -> if (p.contains(k)) cb.isChecked = p.getBoolean(k, cb.isChecked) }
    }
    private fun saveSettings() {
        val e = prefs().edit()
            .putString("providerKey", providers[provider.selectedItemPosition].host).putString("clientId", clientId.text.toString()).putString("host", host.text.toString()).putString("user", user.text.toString())
            .putString("keywords", keywords.text.toString()).putString("days", days.text.toString()).putString("max", maxPer.text.toString())
        listOf("fSubject" to fSubject, "fBody" to fBody, "fFrom" to fFrom, "fTo" to fTo, "fCc" to fCc, "bInbox" to bInbox, "bSent" to bSent,
            "bDrafts" to bDrafts, "bArchive" to bArchive, "bOther" to bOther, "phone" to phoneContacts, "acct" to acctContacts, "skip" to skipAuto,
            "srcEmail" to srcEmail, "srcSms" to srcSms, "srcWa" to srcWa)
            .forEach { (k, cb) -> e.putBoolean(k, cb.isChecked) }
        e.apply()
    }
}
