package com.namesminer.app

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** A small read-only IMAP client: sign in, list folders, search, read From/To/Cc/Subject/Date. */
class ImapClient(private val host: String, private val port: Int = 993) : Closeable {
    class ImapException(msg: String, val authFailed: Boolean = false) : IOException(msg)
    class Response(val text: String, val literals: List<ByteArray>)
    class Folder(val name: String, val flags: Set<String>)
    class Header(val uid: Long, val from: List<Pair<String, String>>, val to: List<Pair<String, String>>,
                 val cc: List<Pair<String, String>>, val subject: String, val date: Long, val messageId: String)

    private lateinit var sock: SSLSocket
    private lateinit var input: BufferedInputStream
    private lateinit var out: OutputStream
    private var tagN = 0

    fun connect() {
        sock = SSLSocketFactory.getDefault().createSocket(host, port) as SSLSocket
        sock.soTimeout = 120_000
        sock.startHandshake()
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, sock.session)) {
            sock.close(); throw ImapException("The server's security certificate doesn't match $host.")
        }
        input = BufferedInputStream(sock.inputStream)
        out = sock.outputStream
        readResponse() // greeting
    }

    fun login(user: String, pass: String) {
        try { command(listOf("LOGIN ", arg(user), " ", arg(pass))) }
        catch (e: ImapException) { throw ImapException(e.message ?: "", authFailed = true) }
    }

    fun folders(): List<Folder> {
        val res = command(listOf("LIST \"\" \"*\""))
        val re = Regex("""^\* LIST \(([^)]*)\) (?:NIL|"(?:[^"\\]|\\.)*") (.*)$""", RegexOption.IGNORE_CASE)
        return res.mapNotNull { r ->
            val m = re.find(r.text.trim()) ?: return@mapNotNull null
            val raw = m.groupValues[2].trim()
            val name = when {
                raw.startsWith("\"") -> raw.substring(1, raw.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
                raw.startsWith("{") && r.literals.isNotEmpty() -> String(r.literals.last(), Charsets.UTF_8)
                else -> raw
            }
            Folder(name, m.groupValues[1].split(' ').filter { it.isNotBlank() }.map { it.lowercase() }.toSet())
        }
    }

    fun examine(folder: String) { command(listOf("EXAMINE ", arg(folder))) }

    /** UID SEARCH: any of [fields] contains [keyword] (or everything when keyword is null), optionally SINCE. */
    fun search(keyword: String?, fields: List<String>, since: Long?): List<Long> {
        val parts = mutableListOf<Any>("UID SEARCH ")
        val utf8 = keyword != null && keyword.any { it.code > 126 }
        if (utf8) parts.add("CHARSET UTF-8 ")
        if (since != null) parts.add("SINCE " + SimpleDateFormat("d-MMM-yyyy", Locale.US).format(since) + " ")
        if (keyword == null || fields.isEmpty()) parts.add("ALL")
        else {
            fun crit(i: Int) {
                if (i < fields.size - 1) { parts.add("OR "); parts.add(fields[i].uppercase() + " "); parts.add(arg(keyword)); parts.add(" "); crit(i + 1) }
                else { parts.add(fields[i].uppercase() + " "); parts.add(arg(keyword)) }
            }
            crit(0)
        }
        val res = command(parts)
        return res.filter { it.text.startsWith("* SEARCH", true) }
            .flatMap { it.text.substring(8).trim().split(' ') }.mapNotNull { it.toLongOrNull() }
    }

    fun headers(uids: List<Long>): List<Header> {
        if (uids.isEmpty()) return emptyList()
        val res = command(listOf("UID FETCH " + uids.joinToString(",") + " (UID BODY.PEEK[HEADER.FIELDS (FROM TO CC SUBJECT DATE MESSAGE-ID)])"))
        return res.filter { it.text.contains(" FETCH ", true) && it.literals.isNotEmpty() }.mapNotNull { r ->
            val uid = Regex("""UID (\d+)""", RegexOption.IGNORE_CASE).find(r.text)?.groupValues?.get(1)?.toLongOrNull() ?: return@mapNotNull null
            val h = parseHeaders(String(r.literals.first(), Charsets.UTF_8))
            Header(uid, addresses(h["from"]), addresses(h["to"]), addresses(h["cc"]), decodeWords(h["subject"] ?: ""),
                parseDate(h["date"]), (h["message-id"] ?: "").trim())
        }
    }

    fun logout() { try { command(listOf("LOGOUT")) } catch (e: Exception) { } }
    override fun close() { try { sock.close() } catch (e: Exception) { } }

    // ---------- protocol ----------
    private fun arg(s: String): Any =
        if (s.all { it.code in 32..126 } && s.length < 1000) "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        else s.toByteArray(Charsets.UTF_8)

    private fun command(parts: List<Any>): List<Response> {
        val tag = "A" + (++tagN)
        out.write("$tag ".toByteArray())
        for (p in parts) {
            if (p is ByteArray) {
                out.write("{${p.size}}\r\n".toByteArray()); out.flush()
                while (true) { val r = readResponse(); if (r.text.startsWith("+")) break; if (r.text.startsWith(tag)) throw ImapException(r.text.substringAfter(' ').substringAfter(' ')) }
                out.write(p)
            } else out.write(p.toString().toByteArray(Charsets.UTF_8))
        }
        out.write("\r\n".toByteArray()); out.flush()
        val untagged = mutableListOf<Response>()
        while (true) {
            val r = readResponse()
            if (r.text.startsWith("$tag ")) {
                val status = r.text.substring(tag.length + 1)
                if (status.startsWith("OK", true)) return untagged
                throw ImapException(status.substringAfter(' ').trim().ifBlank { status })
            }
            untagged.add(r)
        }
    }

    private fun readLine(): ByteArray {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) throw ImapException("The mail server closed the connection.")
            if (c == '\n'.code) break
            b.write(c)
        }
        val a = b.toByteArray()
        return if (a.isNotEmpty() && a.last() == '\r'.code.toByte()) a.copyOf(a.size - 1) else a
    }

    private fun readResponse(): Response {
        val text = StringBuilder(); val lits = mutableListOf<ByteArray>()
        while (true) {
            val line = String(readLine(), Charsets.UTF_8)
            text.append(line)
            val m = Regex("""\{(\d+)\+?\}$""").find(line) ?: break
            val n = m.groupValues[1].toInt()
            val buf = ByteArray(n); var got = 0
            while (got < n) { val k = input.read(buf, got, n - got); if (k < 0) throw ImapException("The mail server closed the connection."); got += k }
            lits.add(buf)
        }
        return Response(text.toString(), lits)
    }

    companion object {
        fun parseHeaders(raw: String): Map<String, String> {
            val map = mutableMapOf<String, String>()
            val unfolded = raw.replace(Regex("""\r?\n[ \t]+"""), " ")
            for (line in unfolded.split(Regex("""\r?\n"""))) {
                val i = line.indexOf(':'); if (i <= 0) continue
                val k = line.substring(0, i).trim().lowercase()
                if (k !in map) map[k] = line.substring(i + 1).trim()
            }
            return map
        }

        private val WORD = Regex("""=\?([^?]+)\?([BbQq])\?([^?]*)\?=""")
        fun decodeWords(s: String): String {
            val joined = s.replace(Regex("""(\?=)\s+(=\?)"""), "$1$2")
            return WORD.replace(joined) { m ->
                val cs = try { Charset.forName(m.groupValues[1].substringBefore('*')) } catch (e: Exception) { Charsets.UTF_8 }
                try {
                    val bytes = if (m.groupValues[2].equals("B", true)) Base64.getMimeDecoder().decode(m.groupValues[3])
                    else {
                        val t = m.groupValues[3].replace('_', ' '); val o = ByteArrayOutputStream(); var i = 0
                        while (i < t.length) {
                            if (t[i] == '=' && i + 2 < t.length) { o.write(t.substring(i + 1, i + 3).toInt(16)); i += 3 }
                            else { o.write(t[i].code); i++ }
                        }
                        o.toByteArray()
                    }
                    String(bytes, cs)
                } catch (e: Exception) { m.value }
            }
        }

        /** "Name" <a@b.c>, d@e.f  ->  [(a@b.c, Name), (d@e.f, "")] */
        fun addresses(v: String?): List<Pair<String, String>> {
            if (v.isNullOrBlank()) return emptyList()
            val items = mutableListOf<String>(); val cur = StringBuilder(); var q = false; var angle = false
            for (c in v) {
                when {
                    c == '"' -> { q = !q; cur.append(c) }
                    c == '<' && !q -> { angle = true; cur.append(c) }
                    c == '>' && !q -> { angle = false; cur.append(c) }
                    (c == ',' || c == ';') && !q && !angle -> { items.add(cur.toString()); cur.setLength(0) }
                    else -> cur.append(c)
                }
            }
            items.add(cur.toString())
            return items.mapNotNull { it0 ->
                val colon = it0.indexOf(':')
                val it = (if (colon > 0 && it0.substring(0, colon).none { ch -> ch == '@' || ch == '<' || ch == '"' }) it0.substring(colon + 1) else it0).trim()   // drop "group:" labels
                val m = Regex("""^(.*)<([^>]+)>""").find(it)
                val addr = (m?.groupValues?.get(2) ?: it).trim().lowercase()
                if (!Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""").matches(addr)) return@mapNotNull null
                val name = decodeWords((m?.groupValues?.get(1) ?: "").trim().trim('"', '\'').trim())
                addr to name
            }
        }

        fun parseDate(v: String?): Long {
            if (v.isNullOrBlank()) return 0
            val t = v.replace(Regex("""\s*\(.*\)\s*$"""), "").trim()
            for (p in listOf("EEE, d MMM yyyy HH:mm:ss Z", "d MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm Z", "d MMM yyyy HH:mm Z")) {
                try { return SimpleDateFormat(p, Locale.US).parse(t)?.time ?: continue } catch (e: Exception) { }
            }
            return 0
        }
    }
}
