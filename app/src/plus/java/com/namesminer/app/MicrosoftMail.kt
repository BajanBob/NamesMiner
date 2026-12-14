package com.namesminer.app

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject

/**
 * Microsoft 365 / Outlook.com mail and contacts through Microsoft Graph.
 * Microsoft no longer accepts passwords or app passwords from mail apps, so this uses Microsoft's
 * "device code" sign-in: the person signs in on Microsoft's own page (two-step verification works).
 * Tokens are kept in memory only, until the app is closed.
 */
object MicrosoftMail {
    class MsException(msg: String) : IOException(msg)
    class Code(val userCode: String, val uri: String)
    class Msg(val id: String, val date: Long, val subject: String, val from: List<Pair<String, String>>,
              val to: List<Pair<String, String>>, val cc: List<Pair<String, String>>)
    class Contact(val name: String, val emails: List<String>, val phones: List<String>, val text: String)

    private const val SCOPE = "offline_access User.Read Mail.Read Contacts.Read"
    private class Token(val access: String, val refresh: String?, val expires: Long)
    private val tokens = HashMap<String, Token>()

    fun tenantFor(user: String): String {
        val domain = user.substringAfter('@', "").lowercase()
        return if (Regex("""^(outlook|hotmail|live|msn|passport)\.[a-z.]+$""").matches(domain)) "consumers" else domain.ifEmpty { "organizations" }
    }

    private fun friendly(code: String?, desc: String?): String {
        val d = desc ?: ""
        return when {
            Regex("AADSTS7000218|AADSTS700025|public client", RegexOption.IGNORE_CASE).containsMatchIn(d) ->
                "In the app registration, turn on Authentication › Allow public client flows, then Save, and try again."
            Regex("AADSTS700016|not found in the directory", RegexOption.IGNORE_CASE).containsMatchIn(d) ->
                "That App (client) ID wasn't found for this organisation. Copy it again from the app registration."
            Regex("AADSTS65001|AADSTS90094|consent", RegexOption.IGNORE_CASE).containsMatchIn(d) ->
                "The organisation hasn't approved the app yet. In the app registration, open API permissions and press Grant admin consent."
            Regex("AADSTS50194", RegexOption.IGNORE_CASE).containsMatchIn(d) ->
                "The app registration only allows its own organisation. Sign in with an account from that organisation."
            code == "authorization_declined" -> "The Microsoft sign-in was cancelled."
            code == "expired_token" -> "The sign-in code expired before it was used. Tap Search again."
            else -> "Microsoft sign-in failed: " + (d.lineSequence().firstOrNull()?.ifBlank { null } ?: code ?: "unknown error")
        }
    }

    private fun post(url: String, form: Map<String, String>): Pair<Int, JSONObject> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 30_000; c.readTimeout = 60_000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write(form.entries.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }.toByteArray()) }
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "{}"
        return code to (try { JSONObject(body) } catch (e: Exception) { JSONObject() })
    }

    /** Returns an access token, asking the person to sign in (via [showCode]) when needed. */
    fun token(user: String, clientId: String, showCode: (Code) -> Unit, say: (String) -> Unit, cancelled: () -> Boolean): String {
        if (!Regex("^[0-9a-fA-F-]{36}$").matches(clientId)) throw MsException("Enter the App (client) ID from your Microsoft app registration (see Microsoft 365 setup).")
        val key = user.lowercase() + "|" + clientId
        val base = "https://login.microsoftonline.com/" + URLEncoder.encode(tenantFor(user), "UTF-8") + "/oauth2/v2.0"
        synchronized(tokens) { tokens[key] }?.let { t ->
            if (t.expires > System.currentTimeMillis() + 120_000) return t.access
            if (t.refresh != null) {
                val (s, j) = post("$base/token", mapOf("grant_type" to "refresh_token", "client_id" to clientId, "refresh_token" to t.refresh, "scope" to SCOPE))
                if (s == 200 && j.has("access_token")) return save(key, j, t.refresh)
            }
        }
        val (ds, dc) = post("$base/devicecode", mapOf("client_id" to clientId, "scope" to SCOPE))
        if (ds != 200 || !dc.has("device_code")) throw MsException(friendly(dc.optString("error"), dc.optString("error_description")))
        var wait = dc.optLong("interval", 5) * 1000
        val until = System.currentTimeMillis() + dc.optLong("expires_in", 900) * 1000
        showCode(Code(dc.getString("user_code"), dc.optString("verification_uri", "https://microsoft.com/devicelogin")))
        say("Waiting for the Microsoft sign-in… Enter the code ${dc.getString("user_code")} on Microsoft's page and sign in as $user.")
        while (System.currentTimeMillis() < until) {
            if (cancelled()) throw MsException("The Microsoft sign-in was cancelled.")
            Thread.sleep(wait)
            val (s, j) = post("$base/token", mapOf("grant_type" to "urn:ietf:params:oauth:grant-type:device_code", "client_id" to clientId, "device_code" to dc.getString("device_code")))
            if (s == 200 && j.has("access_token")) { say("Signed in with Microsoft."); return save(key, j, null) }
            when (j.optString("error")) {
                "authorization_pending" -> continue
                "slow_down" -> { wait += 5000; continue }
                else -> throw MsException(friendly(j.optString("error"), j.optString("error_description")))
            }
        }
        throw MsException(friendly("expired_token", null))
    }

    private fun save(key: String, j: JSONObject, oldRefresh: String?): String {
        val t = Token(j.getString("access_token"), j.optString("refresh_token").ifEmpty { oldRefresh }, System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
        synchronized(tokens) { tokens[key] = t }
        return t.access
    }

    fun get(token: String, path: String): JSONObject {
        var attempt = 0
        while (true) {
            val c = URL(if (path.startsWith("http")) path else "https://graph.microsoft.com/v1.0$path").openConnection() as HttpURLConnection
            c.connectTimeout = 30_000; c.readTimeout = 90_000
            c.setRequestProperty("Authorization", "Bearer $token")
            val code = c.responseCode
            if ((code == 429 || code == 503 || code == 504) && attempt++ < 5) {
                Thread.sleep((c.getHeaderField("Retry-After")?.toLongOrNull() ?: 5) * 1000); continue
            }
            val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "{}"
            val j = try { JSONObject(body) } catch (e: Exception) { JSONObject() }
            if (code == 401) throw MsException("Microsoft refused access to the mailbox. Check Mail.Read and Contacts.Read are granted (API permissions › Grant admin consent).")
            if (code >= 400) throw MsException(j.optJSONObject("error")?.optString("message")?.ifBlank { null } ?: "Microsoft answered $code")
            return j
        }
    }

    fun me(token: String): Set<String> {
        val j = get(token, "/me?\$select=mail,userPrincipalName")
        return setOf(j.optString("mail"), j.optString("userPrincipalName")).filter { it.isNotBlank() }.map { it.lowercase() }.toSet()
    }

    /** Folder ids and names for the chosen kinds: inbox, sent (Sent Items + Outbox), drafts, archive, other. */
    fun folders(token: String, want: Map<String, Boolean>): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val wk = listOf(Triple("inbox", "inbox", "Inbox"), Triple("sent", "sentitems", "Sent Items"), Triple("sent", "outbox", "Outbox"),
            Triple("drafts", "drafts", "Drafts"), Triple("archive", "archive", "Archive"))
        for ((w, id, label) in wk) if (want[w] == true) {
            try { val f = get(token, "/me/mailFolders/$id?\$select=id,displayName"); out.add(f.getString("id") to f.optString("displayName", label)) } catch (e: MsException) { }
        }
        if (want["other"] == true) {
            val skip = Regex("^(deleted items|junk e-?mail|conversation history|sync issues|outbox|sent items|drafts|inbox|archive)$", RegexOption.IGNORE_CASE)
            fun walk(first: String, prefix: String) {
                var next: String? = first
                while (next != null) {
                    val page = get(token, next)
                    val arr = page.optJSONArray("value")
                    for (i in 0 until (arr?.length() ?: 0)) {
                        val f = arr!!.getJSONObject(i)
                        val name = if (prefix.isEmpty()) f.optString("displayName") else prefix + "/" + f.optString("displayName")
                        val id = f.getString("id")
                        if (out.none { it.first == id } && !(prefix.isEmpty() && skip.matches(f.optString("displayName")))) out.add(id to name)
                        if (f.optInt("childFolderCount") > 0) walk("/me/mailFolders/$id/childFolders?\$top=100&\$select=id,displayName,childFolderCount", name)
                    }
                    next = page.optString("@odata.nextLink").ifEmpty { null }
                }
            }
            walk("/me/mailFolders?\$top=100&\$select=id,displayName,childFolderCount", "")
        }
        return out
    }

    private fun kql(k: String): String { val v = k.replace(Regex("[\"\\\\]"), " ").trim(); return if (v.contains(Regex("\\s"))) "\\\"$v\\\"" else v }
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private const val SEL = "\$select=subject,from,toRecipients,ccRecipients,receivedDateTime,sentDateTime,internetMessageId"

    /** Messages in a folder matching [keyword] in any of [fields] (subject, body, from, to, cc); null keyword = all. */
    fun search(token: String, folderId: String, keyword: String?, fields: List<String>, since: Long?, max: Int, cancelled: () -> Boolean): Pair<List<Msg>, Boolean> {
        val day = since?.let { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(it) }
        var next: String? = if (keyword != null) {
            var q = fields.joinToString(" OR ") { "${it.lowercase()}:${kql(keyword)}" }
            if (day != null) q = "($q) AND received>=$day"
            "/me/mailFolders/$folderId/messages?\$search=" + enc("\"$q\"") + "&\$top=250&$SEL"
        } else "/me/mailFolders/$folderId/messages?\$top=250&\$orderby=" + enc("receivedDateTime desc") + "&$SEL" +
            (if (day != null) "&\$filter=" + enc("receivedDateTime ge ${day}T00:00:00Z") else "")
        val out = mutableListOf<Msg>()
        var truncated = false
        while (next != null && !cancelled()) {
            val page = get(token, next)
            val arr = page.optJSONArray("value")
            for (i in 0 until (arr?.length() ?: 0)) {
                val m = arr!!.getJSONObject(i)
                fun addr(o: JSONObject?) = o?.optJSONObject("emailAddress")?.let { it.optString("address").trim().lowercase() to it.optString("name").trim() }
                fun list(key: String) = m.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { addr(a.optJSONObject(it)) } } ?: emptyList()
                val when_ = m.optString("receivedDateTime").ifEmpty { m.optString("sentDateTime") }
                out.add(Msg(m.optString("internetMessageId").ifEmpty { m.optString("id") }, parseIso(when_), m.optString("subject"),
                    listOfNotNull(addr(m.optJSONObject("from"))), list("toRecipients"), list("ccRecipients")))
            }
            next = page.optString("@odata.nextLink").ifEmpty { null }
            if (out.size >= max) { truncated = next != null; break }
        }
        return out to truncated
    }

    fun contacts(token: String, say: (String) -> Unit): List<Contact> {
        val out = mutableListOf<Contact>()
        var next: String? = "/me/contacts?\$top=500&\$select=displayName,givenName,surname,emailAddresses,mobilePhone,businessPhones,homePhones,companyName,personalNotes"
        while (next != null) {
            val page = get(token, next)
            val arr = page.optJSONArray("value")
            for (i in 0 until (arr?.length() ?: 0)) {
                val c = arr!!.getJSONObject(i)
                val emails = c.optJSONArray("emailAddresses")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("address")?.trim()?.lowercase()?.ifBlank { null } } } ?: emptyList()
                val phones = listOfNotNull(c.optString("mobilePhone").ifBlank { null }) +
                    listOf("businessPhones", "homePhones").flatMap { k -> c.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList() }
                val name = c.optString("displayName").ifBlank { listOf(c.optString("givenName"), c.optString("surname")).filter { it.isNotBlank() }.joinToString(" ") }
                out.add(Contact(name, emails, phones, listOf(name, c.optString("companyName"), c.optString("personalNotes"), emails.joinToString(" ")).joinToString(" ")))
            }
            say("Reading Microsoft contacts (${out.size})…")
            next = page.optString("@odata.nextLink").ifEmpty { null }
        }
        return out
    }

    private fun parseIso(s: String): Long = try {
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(s.take(19))?.time ?: 0
    } catch (e: Exception) { 0 }
}
