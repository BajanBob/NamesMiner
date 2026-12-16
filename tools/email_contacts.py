#!/usr/bin/env python3
"""
Names Miner: contact harvester (email + WhatsApp exports).

Builds a list of email addresses (and, from WhatsApp, phone numbers) with no duplicates:
  * everyone who emailed, or was emailed by, a mailbox (e.g. admin@coopmed.com), and/or
  * everyone in emails or WhatsApp messages that contain your KEYWORDS in the
    person's name, the subject, or the message text.

Sources (any provider, any country):
  * IMAP: Gmail, Yahoo, Outlook.com, Zoho, hosted/cPanel mail …
  * Exported mailboxes: .mbox (Google Takeout, Thunderbird, Apple Mail) or folders of .eml files
  * WhatsApp "Export chat" files (.txt or .zip, Android or iPhone)

Needs Python 3.8+ and nothing else.

Examples
  python email_contacts.py --imap imap.gmail.com --user me@gmail.com --keyword TriSecure --keyword KYN
  python email_contacts.py --imap imap.mail.yahoo.com --user me@yahoo.com --keyword coopmed --keyword-in subject,body
  python email_contacts.py --imap imap.gmail.com --user admin@coopmed.com --target admin@coopmed.com
  python email_contacts.py --mbox "All mail Including Spam and Trash.mbox" --keyword TriSecure
  python email_contacts.py --whatsapp "WhatsApp Chat with Coopmed Group.zip" --keyword TriSecure
"""
import argparse
import csv
import email
import email.utils
import getpass
import html
import imaplib
import io
import mailbox
import os
import re
import sys
import zipfile
import json
import time
import urllib.parse
import urllib.request
import urllib.error
import webbrowser
from email.message import EmailMessage
from email.header import decode_header, make_header

HEADER_FIELDS = ["FROM", "TO", "CC", "BCC", "REPLY-TO", "DATE", "MESSAGE-ID", "SUBJECT"]
AUTOMATED = re.compile(r"(^|[._-])(no-?reply|do-?not-?reply|mailer-daemon|postmaster|bounce[s]?|notifications?)([._+-]|@)", re.I)
EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")
EMAIL_IN_TEXT = re.compile(r"[A-Za-z0-9._%+'-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
PHONE_IN_TEXT = re.compile(r"(?<![\w+])(\+?\d[\d \-().]{6,}\d)(?!\w)")
ALL_FIELDS = ("name", "subject", "body")


def decode(value):
    if value is None:
        return ""
    try:
        return str(make_header(decode_header(str(value))))
    except Exception:
        return str(value)


def body_text(msg, limit=200_000):
    """Plain text of a message (text/plain preferred, HTML stripped otherwise). Attachments are skipped."""
    plain, htmls = [], []
    for part in (msg.walk() if msg.is_multipart() else [msg]):
        if part.get_content_maintype() == "multipart" or part.get_filename():
            continue
        ctype = part.get_content_type()
        if ctype not in ("text/plain", "text/html"):
            continue
        try:
            raw = part.get_payload(decode=True) or b""
            txt = raw.decode(part.get_content_charset() or "utf-8", "replace")
        except Exception:
            continue
        (plain if ctype == "text/plain" else htmls).append(txt)
    if plain:
        return "\n".join(plain)[:limit]
    if htmls:
        t = re.sub(r"(?is)<(script|style).*?</\1>", " ", "\n".join(htmls))
        return html.unescape(re.sub(r"<[^>]+>", " ", t))[:limit]
    return ""


def norm_phone(p):
    p = p.strip()
    digits = re.sub(r"\D", "", p)
    if len(digits) < 7 or len(digits) > 15:
        return ""
    return ("+" if p.startswith("+") else "") + digits


class Collector:
    def __init__(self, targets, own, keywords, fields, skip_automated, exclude_domains, text_addresses):
        self.targets = {t.lower() for t in targets}
        self.own = {o.lower() for o in own} | self.targets
        self.keywords = [k.lower() for k in keywords if k.strip()]
        self.fields = set(fields)
        self.skip_automated = skip_automated
        self.exclude_domains = {d.lower().lstrip("@") for d in exclude_domains}
        self.text_addresses = text_addresses
        self.people = {}          # email -> record
        self.phones = {}          # phone -> record (WhatsApp)
        self.seen_ids = set()     # Message-IDs already counted (same mail in several folders)
        self.messages_checked = 0
        self.messages_matched = 0

    # ----- helpers -----
    def _keep(self, addr):
        if not EMAIL_RE.match(addr) or addr in self.own:
            return False
        if addr.split("@", 1)[1] in self.exclude_domains:
            return False
        if self.skip_automated and AUTOMATED.search(addr):
            return False
        return True

    def hits(self, names, subject, body):
        """Keywords found in the chosen fields (empty list = no match)."""
        found = []
        hay = {"name": " ".join(names).lower(), "subject": (subject or "").lower(), "body": (body or "").lower()}
        for k in self.keywords:
            if any(k in hay[f] for f in self.fields):
                found.append(k)
        return found

    def _add(self, name, addr, direction, when, kws, source):
        rec = self.people.setdefault(addr, {"email": addr, "name": "", "sent_to": 0, "received_from": 0, "in_text": 0,
                                            "first_seen": None, "last_seen": None, "keywords": set(), "sources": set()})
        if name and not rec["name"] and "@" not in name:
            rec["name"] = name
        rec[direction] += 1
        rec["keywords"].update(kws)
        rec["sources"].add(source)
        if when:
            if rec["first_seen"] is None or when < rec["first_seen"]:
                rec["first_seen"] = when
            if rec["last_seen"] is None or when > rec["last_seen"]:
                rec["last_seen"] = when

    def add_phone(self, name, phone, kws, source):
        p = norm_phone(phone)
        if not p:
            return
        rec = self.phones.setdefault(p, {"phone": p, "name": "", "count": 0, "keywords": set(), "sources": set()})
        if name and not rec["name"] and not re.fullmatch(r"[\d+ \-()]+", name):
            rec["name"] = name
        rec["count"] += 1
        rec["keywords"].update(kws)
        rec["sources"].add(source)

    # ----- email -----
    def add_message(self, msg, source="email", prefound=None):
        """prefound: keywords the mail server already matched (IMAP), so the body need not be downloaded."""
        self.messages_checked += 1
        mid = (msg.get("Message-ID") or "").strip()
        if mid:
            if mid in self.seen_ids:
                return
            self.seen_ids.add(mid)

        def addrs(*fields):
            vals = [decode(v) for f in fields for v in (msg.get_all(f) or [])]
            out = []
            for name, addr in email.utils.getaddresses(vals):
                addr = addr.strip().strip("<>").lower()
                if addr:
                    out.append((decode(name).strip().strip('"'), addr))
            return out

        senders = addrs("From")
        recipients = addrs("To", "Cc", "Bcc")
        reply_to = addrs("Reply-To")
        from_target = any(a in self.targets for _, a in senders)
        to_target = any(a in self.targets for _, a in recipients)
        if self.targets and not (from_target or to_target):
            return

        kws = []
        body = None
        if self.keywords:
            subject = decode(msg.get("Subject"))
            names = [n for n, _ in senders + recipients + reply_to] + [a for _, a in senders + recipients]
            if "body" in self.fields and (prefound is None or self.text_addresses):
                body = body_text(msg)
            kws = self.hits(names, subject, body)
            if prefound:
                kws = sorted(set(kws) | set(prefound))
            if not kws:
                return
        self.messages_matched += 1

        when = None
        try:
            d = email.utils.parsedate_to_datetime(msg.get("Date"))
            when = d.replace(tzinfo=None) if d else None
        except Exception:
            pass

        if self.targets:
            if from_target:
                for name, addr in recipients:
                    if self._keep(addr):
                        self._add(name, addr, "sent_to", when, kws, source)
            if to_target:
                for name, addr in senders + reply_to:
                    if self._keep(addr):
                        self._add(name, addr, "received_from", when, kws, source)
        else:
            for name, addr in senders + reply_to:
                if self._keep(addr):
                    self._add(name, addr, "received_from", when, kws, source)
            for name, addr in recipients:
                if self._keep(addr):
                    self._add(name, addr, "sent_to", when, kws, source)

        if self.text_addresses:
            if body is None:
                body = body_text(msg)
            for a in set(x.lower() for x in EMAIL_IN_TEXT.findall(body or "")):
                if self._keep(a):
                    self._add("", a, "in_text", when, kws, source)

    # ----- output -----
    def write(self, out_csv):
        rows = sorted(self.people.values(), key=lambda r: (-(r["sent_to"] + r["received_from"] + r["in_text"]), r["email"]))
        with open(out_csv, "w", newline="", encoding="utf-8-sig") as f:
            w = csv.writer(f)
            w.writerow(["Email", "Name", "Emails sent to them", "Emails received from them", "Mentioned in text",
                        "Total", "Keywords found", "Source", "First seen", "Last seen"])
            for r in rows:
                w.writerow([r["email"], r["name"], r["sent_to"], r["received_from"], r["in_text"],
                            r["sent_to"] + r["received_from"] + r["in_text"], "; ".join(sorted(r["keywords"])),
                            "; ".join(sorted(r["sources"])),
                            r["first_seen"].strftime("%Y-%m-%d") if r["first_seen"] else "",
                            r["last_seen"].strftime("%Y-%m-%d") if r["last_seen"] else ""])
        txt = os.path.splitext(out_csv)[0] + ".txt"
        with open(txt, "w", encoding="utf-8") as f:
            f.write("\n".join(r["email"] for r in rows) + ("\n" if rows else ""))
        phones_csv = None
        if self.phones:
            phones_csv = os.path.splitext(out_csv)[0] + "-phones.csv"
            with open(phones_csv, "w", newline="", encoding="utf-8-sig") as f:
                w = csv.writer(f)
                w.writerow(["Name", "Phone", "Times seen", "Keywords found", "Source"])
                for r in sorted(self.phones.values(), key=lambda r: (-r["count"], r["phone"])):
                    w.writerow([r["name"], r["phone"], r["count"], "; ".join(sorted(r["keywords"])), "; ".join(sorted(r["sources"]))])
        return rows, txt, phones_csv


# ---------------- email sources ----------------

def scan_mbox(path, col):
    print(f"Reading {path} …")
    for i, msg in enumerate(mailbox.mbox(path, create=False)):
        col.add_message(msg, source=os.path.basename(path))
        if i and i % 5000 == 0:
            print(f"  {i} messages…")


def scan_eml_dir(folder, col):
    print(f"Reading .eml files in {folder} …")
    for root, _, files in os.walk(folder):
        for fn in files:
            if fn.lower().endswith(".eml"):
                with open(os.path.join(root, fn), "rb") as fh:
                    col.add_message(email.message_from_binary_file(fh), source="eml")


LIST_RE = re.compile(r'\((?P<flags>[^)]*)\)\s+(?P<delim>"[^"]*"|NIL)\s+(?P<name>.+)')
SKIP_FOLDERS = re.compile(r"\\(junk|trash|drafts)\b|\[gmail\]/(spam|trash|bin|drafts)", re.I)


def imap_search(conn, *criteria):
    """UID SEARCH; non-ASCII text is sent as a UTF-8 literal."""
    crit = list(criteria)
    text = crit[-1]
    try:
        if text.isascii():
            crit[-1] = '"' + text.replace("\\", "\\\\").replace('"', '\\"') + '"'
            typ, data = conn.uid("SEARCH", None, *crit)
        else:
            conn.literal = text.encode("utf-8")
            typ, data = conn.uid("SEARCH", "CHARSET", "UTF-8", *crit[:-1])
        if typ == "OK" and data and data[0]:
            return set(data[0].split())
    except imaplib.IMAP4.error:
        pass
    return set()


def scan_imap(host, port, user, password, col, folders=None, use_ssl=True):
    print(f"Connecting to {host} as {user} …")
    conn = imaplib.IMAP4_SSL(host, port) if use_ssl else imaplib.IMAP4(host, port)
    conn.login(user, password)
    try:
        if not folders:
            typ, data = conn.list()
            folders = []
            for raw in data or []:
                line = raw.decode("utf-8", "replace") if isinstance(raw, bytes) else str(raw)
                m = LIST_RE.match(line)
                if not m or "\\noselect" in m.group("flags").lower():
                    continue
                if SKIP_FOLDERS.search(m.group("flags")) or SKIP_FOLDERS.search(m.group("name")):
                    continue
                if "\\all" in m.group("flags").lower():
                    folders = [m.group("name").strip()]   # Gmail: All Mail holds everything
                    break
                folders.append(m.group("name").strip())
        for folder in folders:
            quoted = folder if folder.startswith('"') else '"' + folder.replace('"', '\\"') + '"'
            typ, _ = conn.select(quoted, readonly=True)
            if typ != "OK":
                print(f"  skipped {folder}")
                continue
            target_uids = None
            if col.targets:
                target_uids = set()
                for t in col.targets:
                    for key in ("FROM", "TO", "CC", "BCC"):
                        target_uids |= imap_search(conn, key, t)
            kw_hits = {}   # uid -> set(keywords)
            if col.keywords:
                keys = []
                if "name" in col.fields:
                    keys += ["FROM", "TO", "CC"]
                if "subject" in col.fields:
                    keys.append("SUBJECT")
                if "body" in col.fields:
                    keys.append("BODY")
                for k in col.keywords:
                    for key in keys:
                        for u in imap_search(conn, key, k):
                            kw_hits.setdefault(u, set()).add(k)
                uids = set(kw_hits)
                if target_uids is not None:
                    uids &= target_uids
            else:
                uids = target_uids or set()
            uids = sorted(uids, key=int)
            print(f"  {folder}: {len(uids)} matching messages")
            fields = " ".join(HEADER_FIELDS)
            what = "(UID BODY.PEEK[])" if col.text_addresses else f"(UID BODY.PEEK[HEADER.FIELDS ({fields})])"
            for i in range(0, len(uids), 300):
                spec = b",".join(uids[i:i + 300]).decode()
                typ, data = conn.uid("FETCH", spec, what)
                if typ != "OK":
                    continue
                for part in data:
                    if isinstance(part, tuple) and len(part) > 1:
                        m = re.search(rb"UID (\d+)", part[0])
                        uid = m.group(1) if m else None
                        msg = email.message_from_bytes(part[1])
                        col.add_message(msg, source=host, prefound=sorted(kw_hits.get(uid, ())) if col.keywords else None)
    finally:
        try:
            conn.logout()
        except Exception:
            pass


# ---------------- WhatsApp chat exports ----------------

WA_LINE = re.compile(
    r"^[\u200e\u200f]?\[?(?P<date>\d{1,4}[./-]\d{1,2}[./-]\d{1,4}),?\s+(?P<time>\d{1,2}[:.]\d{2}(?:[:.]\d{2})?(?:[\s\u202f]?[APap]\.?[Mm]\.?)?)\]?"
    r"\s*(?:-|–)?\s*(?P<who>[^:]{1,80}?):\s(?P<text>.*)$")


# ---------- Microsoft 365 / Outlook.com (Microsoft sign-in + Microsoft Graph) ----------
# Microsoft no longer accepts passwords or app passwords over IMAP, so this signs in on Microsoft's own page
# with a one-time code (two-step verification works). Nothing is saved.
MS_SCOPE = "offline_access User.Read Mail.Read Contacts.Read"


class MsError(Exception):
    pass


def _ms_tenant(user):
    d = user.split("@")[-1].lower() if "@" in user else ""
    return "consumers" if re.fullmatch(r"(outlook|hotmail|live|msn|passport)\.[a-z.]+", d) else (d or "organizations")


def _ms_friendly(code, desc):
    d = desc or ""
    if re.search(r"AADSTS7000218|AADSTS700025|public client", d, re.I):
        return "In the app registration, turn on Authentication > Allow public client flows, then Save, and try again."
    if re.search(r"AADSTS700016|not found in the directory", d, re.I):
        return "That App (client) ID wasn't found for this organisation. Copy it again from the app registration."
    if re.search(r"AADSTS65001|AADSTS90094|consent", d, re.I):
        return "The organisation hasn't approved the app yet. In the app registration open API permissions and press Grant admin consent."
    if code == "authorization_declined":
        return "The Microsoft sign-in was cancelled."
    if code == "expired_token":
        return "The sign-in code expired before it was used. Run the tool again."
    return "Microsoft sign-in failed: " + ((d.splitlines() or [code or "unknown error"])[0])


def _post(url, form):
    req = urllib.request.Request(url, data=urllib.parse.urlencode(form).encode(), headers={"Content-Type": "application/x-www-form-urlencoded"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.status, json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read() or b"{}")
        except Exception:
            return e.code, {}


def ms_sign_in(user, client_id):
    if not re.fullmatch(r"[0-9a-fA-F-]{36}", client_id or ""):
        raise MsError("Give the App (client) ID from your Microsoft app registration (--client-id). See the README for the 5-minute setup.")
    base = f"https://login.microsoftonline.com/{urllib.parse.quote(_ms_tenant(user))}/oauth2/v2.0"
    st, dc = _post(base + "/devicecode", {"client_id": client_id, "scope": MS_SCOPE})
    if st != 200 or "device_code" not in dc:
        raise MsError(_ms_friendly(dc.get("error"), dc.get("error_description")))
    uri = dc.get("verification_uri", "https://microsoft.com/devicelogin")
    print(f"\nSign in with Microsoft:\n  1. Open {uri}  (opening it for you now)\n  2. Enter the code  {dc['user_code']}\n  3. Sign in as {user}\nWaiting…")
    try:
        webbrowser.open(uri)
    except Exception:
        pass
    wait = int(dc.get("interval", 5))
    until = time.time() + int(dc.get("expires_in", 900))
    while time.time() < until:
        time.sleep(wait)
        st, tok = _post(base + "/token", {"grant_type": "urn:ietf:params:oauth:grant-type:device_code", "client_id": client_id, "device_code": dc["device_code"]})
        if st == 200 and "access_token" in tok:
            print("Signed in with Microsoft.")
            return tok["access_token"]
        err = tok.get("error")
        if err == "authorization_pending":
            continue
        if err == "slow_down":
            wait += 5
            continue
        raise MsError(_ms_friendly(err, tok.get("error_description")))
    raise MsError(_ms_friendly("expired_token", None))


def graph_get(token, path):
    url = path if path.startswith("http") else "https://graph.microsoft.com/v1.0" + path
    for attempt in range(6):
        req = urllib.request.Request(url, headers={"Authorization": "Bearer " + token})
        try:
            with urllib.request.urlopen(req, timeout=90) as r:
                return json.loads(r.read() or b"{}")
        except urllib.error.HTTPError as e:
            if e.code in (429, 503, 504) and attempt < 5:
                time.sleep(int(e.headers.get("Retry-After") or 5))
                continue
            try:
                msg = json.loads(e.read() or b"{}").get("error", {}).get("message", "")
            except Exception:
                msg = ""
            if e.code == 401:
                raise MsError("Microsoft refused access to the mailbox. Check Mail.Read and Contacts.Read are granted (API permissions > Grant admin consent).")
            raise MsError(msg or f"Microsoft answered {e.code}")
    raise MsError("Microsoft is busy (too many requests). Try again in a few minutes.")


def _kql(k):
    v = re.sub(r'["\\]', " ", k).strip()
    return f'\\"{v}\\"' if re.search(r"\s", v) else v


def scan_microsoft(user, client_id, col, folders=None, fields=("name", "subject", "body"), include_contacts=True, max_per_folder=20000):
    token = ms_sign_in(user, client_id)
    me = graph_get(token, "/me?$select=mail,userPrincipalName")
    col.own |= {x.lower() for x in (me.get("mail"), me.get("userPrincipalName")) if x}
    # Folders: well-known names (inbox, sentitems, outbox, drafts, archive) or display names; default Inbox + Sent Items + Outbox.
    wanted = folders or ["inbox", "sentitems", "outbox"]
    found = []
    allf = None
    for name in wanted:
        try:
            f = graph_get(token, f"/me/mailFolders/{urllib.parse.quote(name)}?$select=id,displayName")
            found.append((f["id"], f.get("displayName", name)))
            continue
        except MsError:
            pass
        if allf is None:
            allf, nxt = [], "/me/mailFolders?$top=100&$select=id,displayName"
            while nxt:
                page = graph_get(token, nxt)
                allf += page.get("value", [])
                nxt = page.get("@odata.nextLink")
        hit = [f for f in allf if f.get("displayName", "").lower() == name.lower()]
        if hit:
            found.append((hit[0]["id"], hit[0]["displayName"]))
        else:
            print(f"  (no folder called {name}; skipped)")
    props = []
    if "subject" in fields:
        props.append("subject")
    if "body" in fields:
        props.append("body")
    if "name" in fields:
        props += ["from", "to", "cc"]
    sel = "$select=subject,from,toRecipients,ccRecipients,bccRecipients,replyTo,receivedDateTime,sentDateTime,internetMessageId"
    runs = col.keywords or [None]
    seen = {}   # message id -> addresses, so a message found by a second keyword only adds that keyword
    for fid, fname in found:
        for kw in runs:
            if kw is None:
                nxt = f"/me/mailFolders/{fid}/messages?$top=250&{sel}"
            else:
                q = " OR ".join(f"{p}:{_kql(kw)}" for p in props)
                nxt = f"/me/mailFolders/{fid}/messages?$search=" + urllib.parse.quote(f'"{q}"') + f"&$top=250&{sel}"
            n = 0
            while nxt and n < max_per_folder:
                page = graph_get(token, nxt)
                for m in page.get("value", []):
                    mid = m.get("internetMessageId") or m.get("id")
                    n += 1
                    if mid in seen:
                        if kw:
                            for addr in seen[mid]:
                                if addr in col.people:
                                    col.people[addr]["keywords"].add(kw.lower())
                        continue
                    seen[mid] = [((i or {}).get("emailAddress") or {}).get("address", "").lower()
                                 for i in [m.get("from")] + (m.get("toRecipients") or []) + (m.get("ccRecipients") or []) + (m.get("bccRecipients") or [])]
                    msg = EmailMessage()

                    def put(header, items):
                        vals = [email.utils.formataddr((i["emailAddress"].get("name") or "", i["emailAddress"].get("address") or ""))
                                for i in items if i and i.get("emailAddress", {}).get("address")]
                        if vals:
                            msg[header] = ", ".join(vals)
                    put("From", [m.get("from")])
                    put("To", m.get("toRecipients") or [])
                    put("Cc", m.get("ccRecipients") or [])
                    put("Bcc", m.get("bccRecipients") or [])
                    put("Reply-To", m.get("replyTo") or [])
                    msg["Subject"] = (m.get("subject") or "").replace("\r", " ").replace("\n", " ")
                    if m.get("internetMessageId"):
                        msg["Message-ID"] = m["internetMessageId"]
                    when = m.get("receivedDateTime") or m.get("sentDateTime")
                    if when:
                        try:
                            from datetime import datetime
                            msg["Date"] = email.utils.format_datetime(datetime.fromisoformat(when.replace("Z", "+00:00")))
                        except Exception:
                            pass
                    col.add_message(msg, source=f"Microsoft 365: {fname}", prefound=[kw.lower()] if kw else [])
                nxt = page.get("@odata.nextLink")
            print(f"  {fname}: {n} message(s){' matching ' + kw if kw else ''}")
    if include_contacts:
        nxt, matched = "/me/contacts?$top=500&$select=displayName,emailAddresses,companyName,personalNotes,mobilePhone,businessPhones,homePhones", 0
        while nxt:
            page = graph_get(token, nxt)
            for c in page.get("value", []):
                emails = [e.get("address", "").strip().lower() for e in c.get("emailAddresses", []) if e.get("address")]
                text = " ".join([c.get("displayName") or "", c.get("companyName") or "", c.get("personalNotes") or ""] + emails).lower()
                kws = [k for k in col.keywords if k in text]
                if col.keywords and not kws:
                    continue
                matched += 1
                for e in emails:
                    if col._keep(e):
                        col._add(c.get("displayName") or "", e, "in_text", None, kws, "Microsoft 365 contacts")
                for ph in [c.get("mobilePhone")] + (c.get("businessPhones") or []) + (c.get("homePhones") or []):
                    if ph:
                        col.add_phone(c.get("displayName") or "", ph, kws, "Microsoft 365 contacts")
            nxt = page.get("@odata.nextLink")
        print(f"  Contacts: {matched} matched")


def _wa_lines(path):
    if path.lower().endswith(".zip"):
        with zipfile.ZipFile(path) as z:
            for n in z.namelist():
                if n.lower().endswith(".txt"):
                    yield io.TextIOWrapper(z.open(n), encoding="utf-8", errors="replace").read().splitlines()
    else:
        with open(path, encoding="utf-8", errors="replace") as f:
            yield f.read().splitlines()


def scan_whatsapp(path, col):
    print(f"Reading WhatsApp export {path} …")
    src = "WhatsApp: " + os.path.basename(path)
    for lines in _wa_lines(path):
        msgs = []          # [sender, text]
        for line in lines:
            m = WA_LINE.match(line)
            if m:
                msgs.append([m.group("who").strip().strip("\u202a\u202c~\u200e ").strip(), m.group("text")])
            elif msgs:
                msgs[-1][1] += "\n" + line
        for who, text in msgs:
            col.messages_checked += 1
            kws = col.hits([who], "", text) if col.keywords else []
            if col.keywords and not kws:
                continue
            col.messages_matched += 1
            # A sender saved only as a number appears as that number.
            if re.fullmatch(r"[\d+ \-()]+", who) and norm_phone(who):
                col.add_phone("", who, kws, src)
            for p in PHONE_IN_TEXT.findall(text):
                col.add_phone("", p, kws, src)
            for a in set(x.lower() for x in EMAIL_IN_TEXT.findall(text)):
                if col._keep(a):
                    col._add("" if norm_phone(who) else who, a, "in_text", None, kws, src)


# ---------------- command line ----------------

def fail(message, interactive):
    print("\n" + message)
    if interactive:
        input("\nPress Enter to close.")
    sys.exit(1)


def interactive_args():
    """Ask simple questions when started by double-click (no arguments)."""
    print("Names Miner: contact harvester\n")
    print("Where should I look?\n  1) An email account with an app password (Gmail, Yahoo, iCloud, AOL, other IMAP)\n"
          "  2) An exported .mbox file\n  3) A folder of .eml files\n  4) A WhatsApp chat export (.txt or .zip)\n"
          "  5) Microsoft 365 / Outlook (e.g. admin@coopmed.com; sign in with Microsoft)")
    choice = input("Choose 1-5 [1]: ").strip() or "1"
    args = []
    if choice == "5":
        args += ["--microsoft", input("Microsoft 365 email address: ").strip(),
                 "--client-id", input("App (client) ID from the app registration: ").strip()]
    elif choice == "2":
        args += ["--mbox", input("Path to the .mbox file: ").strip().strip('"')]
    elif choice == "3":
        args += ["--eml-dir", input("Path to the folder: ").strip().strip('"')]
    elif choice == "4":
        args += ["--whatsapp", input("Path to the exported chat (.txt or .zip): ").strip().strip('"')]
    else:
        print("\nServers: Gmail imap.gmail.com · Yahoo imap.mail.yahoo.com · Outlook outlook.office365.com · company mail.<yourdomain>")
        args += ["--imap", input("Email server: ").strip(), "--user", input("Your email address: ").strip()]
    kw = input("\nKeywords to look for, separated by commas (blank = everyone): ").strip()
    for k in [x.strip() for x in kw.split(",") if x.strip()]:
        args += ["--keyword", k]
    if kw and choice != "4":
        where = input("Look in: 1) name, subject and text  2) subject only  3) subject and text  [1]: ").strip() or "1"
        args += ["--keyword-in", {"2": "subject", "3": "subject,body"}.get(where, "name,subject,body")]
    if choice != "4":
        mb = input("Only mail sent to or from one address? Enter it, or leave blank: ").strip()
        if mb:
            args += ["--target", mb]
        if (input("Leave out no-reply and automated senders? [Y/n]: ").strip().lower() or "y").startswith("y"):
            args.append("--skip-automated")
    return args


def main():
    interactive = len(sys.argv) == 1
    if interactive:
        sys.argv += interactive_args()
    ap = argparse.ArgumentParser(description="Collect email addresses (and WhatsApp numbers) by mailbox and/or keywords. No duplicates.")
    ap.add_argument("--keyword", action="append", default=[], help="Keyword to look for (repeatable). Case doesn't matter.")
    ap.add_argument("--keyword-in", default="name,subject,body", help="Where to look: any of name,subject,body (default: all three)")
    ap.add_argument("--target", action="append", default=[], help="Only mail sent to or from this address (repeatable)")
    ap.add_argument("--imap", metavar="HOST", help="IMAP server, e.g. imap.gmail.com, imap.mail.yahoo.com, outlook.office365.com")
    ap.add_argument("--port", type=int, default=993)
    ap.add_argument("--no-ssl", action="store_true", help="Plain IMAP on port 143 (not recommended)")
    ap.add_argument("--user", help="IMAP login (usually the full email address); your own address is never listed")
    ap.add_argument("--folder", action="append", help="Only these IMAP folders (repeatable). Default: all mail (Gmail: All Mail)")
    ap.add_argument("--microsoft", metavar="ADDRESS", help="Microsoft 365 / Outlook.com mailbox to search, e.g. admin@coopmed.com (signs in on Microsoft's page)")
    ap.add_argument("--client-id", default=os.environ.get("NM_MS_CLIENT_ID", ""), help="App (client) ID of your Microsoft app registration (see README)")
    ap.add_argument("--ms-folder", action="append", help="Microsoft folders (repeatable): inbox, sentitems, outbox, drafts, archive or a folder name. Default: inbox, sentitems, outbox")
    ap.add_argument("--no-contacts", action="store_true", help="Microsoft: don't search the mailbox's contacts")
    ap.add_argument("--mbox", action="append", default=[], help="Exported .mbox file (repeatable)")
    ap.add_argument("--eml-dir", action="append", default=[], help="Folder of .eml files (repeatable)")
    ap.add_argument("--whatsapp", action="append", default=[], help="WhatsApp Export chat file, .txt or .zip (repeatable)")
    ap.add_argument("--addresses-in-text", action="store_true", help="Also collect addresses written inside matching emails (slower over IMAP)")
    ap.add_argument("--skip-automated", action="store_true", help="Leave out no-reply, mailer-daemon, bounce and notification addresses")
    ap.add_argument("--exclude-domain", action="append", default=[], help="Leave out a domain, e.g. coopmed.com for external contacts only")
    ap.add_argument("--out", default="harvested-contacts.csv", help="Output CSV (a .txt list, and a -phones.csv for WhatsApp, are written beside it)")
    a = ap.parse_args()

    if not (a.imap or a.microsoft or a.mbox or a.eml_dir or a.whatsapp):
        ap.error("give at least one source: --imap HOST, --microsoft ADDRESS, --mbox FILE, --eml-dir FOLDER or --whatsapp FILE")
    fields = [f.strip().lower() for f in a.keyword_in.split(",") if f.strip().lower() in ALL_FIELDS] or list(ALL_FIELDS)
    if not a.keyword and not a.target and not a.whatsapp:
        a.target = [a.user or a.microsoft or "admin@coopmed.com"]
        print(f"No keywords given: listing everyone who emailed, or was emailed by, {a.target[0]}.")
    own = [x for x in (a.user, a.microsoft) if x]
    if a.keyword:
        a.keyword = list(dict.fromkeys(k.strip() for k in a.keyword if k.strip()))
        if len(a.keyword) > 6:
            fail(f"Up to 6 search terms at a time; you gave {len(a.keyword)}. Run it again with fewer.", interactive)
    col = Collector(a.target, own, a.keyword, fields, a.skip_automated, a.exclude_domain, a.addresses_in_text)

    if a.imap:
        user = a.user or (a.target[0] if a.target else "")
        if not user:
            fail("Give --user (your email address) to sign in.", interactive)
        password = os.environ.get("NM_IMAP_PASSWORD") or getpass.getpass(f"App password for {user}: ")
        try:
            scan_imap(a.imap, 143 if a.no_ssl and a.port == 993 else a.port, user, password, col, a.folder, not a.no_ssl)
        except imaplib.IMAP4.error as e:
            fail(f"Sign-in or search failed: {e}\nGmail and Yahoo need an APP PASSWORD (account security settings, with "
                 "2-step verification on). Microsoft 365 may need IMAP turned on by the admin.", interactive)
        except OSError as e:
            fail(f"Couldn't reach {a.imap}: {e}", interactive)
    if a.microsoft:
        try:
            scan_microsoft(a.microsoft, a.client_id.strip(), col, a.ms_folder, fields, not a.no_contacts)
        except MsError as e:
            fail(str(e), interactive)
        except OSError as e:
            fail(f"Couldn't reach Microsoft: {e}", interactive)
    for p in a.mbox:
        if not os.path.isfile(p):
            fail(f"Can't find the mailbox file: {p}", interactive)
        scan_mbox(p, col)
    for d in a.eml_dir:
        if not os.path.isdir(d):
            fail(f"Can't find the folder: {d}", interactive)
        scan_eml_dir(d, col)
    for w in a.whatsapp:
        if not os.path.isfile(w):
            fail(f"Can't find the WhatsApp export: {w}", interactive)
        scan_whatsapp(w, col)

    rows, txt, phones_csv = col.write(a.out)
    what = ("matched " + ", ".join(a.keyword)) if a.keyword else "matched"
    print(f"\nChecked {col.messages_checked} messages, {col.messages_matched} {what}.")
    print(f"{len(rows)} unique email addresses written to:\n  {os.path.abspath(a.out)}\n  {os.path.abspath(txt)}")
    if phones_csv:
        print(f"{len(col.phones)} unique phone numbers (WhatsApp) written to:\n  {os.path.abspath(phones_csv)}")
    print("In Names Miner: load the .csv with “Load harvested email list”; drop -phones.csv in as a contacts file.")
    if interactive:
        input("\nPress Enter to close.")


if __name__ == "__main__":
    main()
