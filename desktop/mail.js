// Names Miner Plus: keyword search of a mail account (IMAP) and its address book (CardDAV).
// Runs in Electron's main process. Passwords are used for the one search and never stored.
"use strict";
const { ImapFlow } = require("imapflow");

const PRESETS = {
  gmail:  { imap: "imap.gmail.com",      dav: null },
  yahoo:  { imap: "imap.mail.yahoo.com", dav: "https://carddav.address.yahoo.com" },
  icloud: { imap: "imap.mail.me.com",    dav: "https://contacts.icloud.com" },
  aol:    { imap: "imap.aol.com",        dav: "https://carddav.aol.com" },
  zoho:   { imap: "imap.zoho.com",       dav: null },
  other:  { imap: "",                    dav: null }
};
const FIELDS = ["subject", "body", "from", "to", "cc"];
const AUTO = /^(no-?reply|do-?not-?reply|mailer-daemon|postmaster|notifications?|bounces?|alerts?|newsletters?|news|updates|support-noreply)[@._+-]/i;
const AUTO_DOMAIN = /@([a-z0-9-]+\.)*(mailchimp(app)?|sendgrid|amazonses|mcsv|mandrillapp|bounces\.google|facebookmail|linkedin)\./i;

function friendly(err, cfg) {
  const t = String((err && (err.responseText || err.message)) || err || "");
  if ((err && err.authenticationFailed) || /AUTHENTICATIONFAILED|Invalid credentials|LOGIN failed|authentication failed|Web login required/i.test(t)) {
    if (cfg.provider === "gmail") return "Gmail refused the sign-in. Use a Gmail app password (Google Account › Security › 2-Step Verification › App passwords), not your normal password.";
    if (cfg.provider === "yahoo") return "Yahoo refused the sign-in. Use a Yahoo app password (Account Info › Account security › Generate app password), not your normal password.";
    return "The mail server refused the sign-in. Check the address and use an app password if the provider offers one.";
  }
  if (/ENOTFOUND|EAI_AGAIN/i.test(t)) return "Couldn't reach the mail server. Check the internet connection and the server name.";
  if (/ETIMEDOUT|timeout/i.test(t)) return "The mail server took too long to answer. Try again, or search fewer folders.";
  return "Mail search stopped: " + t.slice(0, 300);
}

function chooseFolders(boxes, want) {
  const out = [];
  const add = (b) => { if (b && !b.flags?.has?.("\\Noselect") && !out.includes(b)) out.push(b); };
  const isAll = (b) => b.specialUse === "\\All" || /^\[(gmail|google mail)\]\/all mail$/i.test(b.path);
  const isTrashJunk = (b) => ["\\Trash", "\\Junk"].includes(b.specialUse) || /^(trash|bin|deleted( items| messages)?|spam|junk( e-?mail)?|bulk( mail)?)$/i.test(b.name);
  for (const b of boxes) {
    const n = b.name || "", p = b.path || "";
    if (want.inbox && (b.specialUse === "\\Inbox" || /^inbox$/i.test(p))) add(b);
    if (want.sent && (b.specialUse === "\\Sent" || /^(sent|sent items|sent mail|sent messages|outbox|outboxes)$/i.test(n) || /\/(sent( mail| items)?|outbox)$/i.test(p))) add(b);
    if (want.drafts && (b.specialUse === "\\Drafts" || /^drafts?$/i.test(n))) add(b);
    if (want.archive && (b.specialUse === "\\Archive" || /^archive$/i.test(n))) add(b);
  }
  if (want.other) for (const b of boxes) if (!isAll(b) && !isTrashJunk(b) && b.specialUse !== "\\Flagged" && b.specialUse !== "\\Important") add(b);
  return out;
}

async function searchMail(cfg, progress, isCancelled) {
  const preset = PRESETS[cfg.provider] || PRESETS.other;
  const host = (cfg.host || preset.imap || "").trim();
  if (!host) throw new Error("Enter the mail server (IMAP) name, e.g. imap.example.com.");
  if (!cfg.user || !cfg.pass) throw new Error("Enter the email address and its app password.");
  const keywords = [...new Set((cfg.keywords || []).map(k => String(k).trim()).filter(Boolean))];
  const fields = (cfg.fields || FIELDS).filter(f => FIELDS.includes(f));
  if (keywords.length && !fields.length) throw new Error("Tick at least one place to look: subject, body, from, to or cc.");
  const max = Math.max(1, Math.min(50000, parseInt(cfg.max, 10) || 5000));
  const since = cfg.since ? new Date(cfg.since) : null;
  const me = String(cfg.user).toLowerCase();

  const port = parseInt(cfg.port, 10) || 993;
  const client = new ImapFlow({ host, port, secure: port !== 143, auth: { user: cfg.user, pass: cfg.pass },
    logger: false, disableAutoIdle: true, connectionTimeout: 30000, greetingTimeout: 20000, socketTimeout: 120000 });
  client.on("error", () => {});
  try {
    progress("Signing in to " + host + "…");
    await client.connect();
    const boxes = await client.list();
    const folders = chooseFolders(boxes, cfg.folders || { inbox: true, sent: true });
    if (!folders.length) throw new Error("None of the chosen folders exist in this account.");

    const messages = new Map();
    let truncated = false;
    for (const box of folders) {
      if (isCancelled()) break;
      progress(`Searching ${box.path}…`);
      let lock;
      try { lock = await client.getMailboxLock(box.path, { readOnly: true }); }
      catch (e) { progress(`Skipped ${box.path} (couldn't open it).`); continue; }
      try {
        const hits = new Map();
        const base = since && !isNaN(since) ? { since } : {};
        if (!keywords.length) {
          const uids = await client.search(Object.keys(base).length ? base : { all: true }, { uid: true }) || [];
          uids.forEach(u => hits.set(u, new Set()));
        } else {
          for (const kw of keywords) {
            if (isCancelled()) break;
            const q = fields.length === 1 ? { ...base, [fields[0]]: kw } : { ...base, or: fields.map(f => ({ [f]: kw })) };
            const uids = await client.search(q, { uid: true }) || [];
            for (const u of uids) { if (!hits.has(u)) hits.set(u, new Set()); hits.get(u).add(kw); }
          }
        }
        let uids = [...hits.keys()].sort((a, b) => b - a);
        if (uids.length > max) { uids = uids.slice(0, max); truncated = true; }
        progress(`${box.path}: ${hits.size} matching message${hits.size === 1 ? "" : "s"}. Reading senders and recipients…`);
        for (let i = 0; i < uids.length && !isCancelled(); i += 500) {
          const chunk = uids.slice(i, i + 500);
          for await (const m of client.fetch(chunk, { uid: true, envelope: true }, { uid: true })) {
            const env = m.envelope || {};
            const key = env.messageId || box.path + "#" + m.uid;
            const prev = messages.get(key);
            if (prev) { prev.folders.add(box.path); hits.get(m.uid)?.forEach(k => prev.keywords.add(k)); continue; }
            messages.set(key, {
              date: env.date ? new Date(env.date).getTime() : 0, folders: new Set([box.path]), subject: env.subject || "",
              from: env.from || [], to: env.to || [], cc: env.cc || [], keywords: new Set(hits.get(m.uid) || [])
            });
          }
          progress(`${box.path}: read ${Math.min(i + 500, uids.length)} of ${uids.length}…`);
        }
      } finally { lock.release(); }
    }

    // People: everyone who sent, received or was copied on a matching message.
    const people = new Map();
    for (const m of messages.values()) {
      for (const role of ["from", "to", "cc"]) for (const a of m[role]) {
        const addr = String(a.address || "").trim().toLowerCase();
        if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(addr)) continue;
        if (cfg.skipMe !== false && addr === me) continue;
        if (cfg.skipAutomated !== false && (AUTO.test(addr) || AUTO_DOMAIN.test(addr))) continue;
        let p = people.get(addr);
        if (!p) people.set(addr, p = { email: addr, name: "", count: 0, from: 0, to: 0, cc: 0, last: 0, folders: new Set(), keywords: new Set() });
        if (a.name && (!p.name || p.name.includes("@"))) p.name = String(a.name).replace(/^["']|["']$/g, "").trim();
        p.count++; p[role]++; p.last = Math.max(p.last, m.date);
        m.folders.forEach(f => p.folders.add(f)); m.keywords.forEach(k => p.keywords.add(k));
      }
    }
    const list = [...people.values()].sort((a, b) => b.count - a.count || a.email.localeCompare(b.email))
      .map(p => ({ ...p, folders: [...p.folders], keywords: [...p.keywords] }));
    const msgs = [...messages.values()].sort((a, b) => b.date - a.date).map(m => ({
      date: m.date, folders: [...m.folders], subject: m.subject, keywords: [...m.keywords],
      from: m.from.map(fmt).join(", "), to: m.to.map(fmt).join(", "), cc: m.cc.map(fmt).join(", ")
    }));
    return { ok: true, people: list, messages: msgs, folders: folders.map(f => f.path), truncated, cancelled: isCancelled() };
  } catch (e) {
    return { ok: false, error: friendly(e, cfg) };
  } finally {
    try { await client.logout(); } catch (e) { try { client.close(); } catch (_) {} }
  }
}
function fmt(a) { return a.name ? `${a.name} <${a.address}>` : String(a.address || ""); }

// ---------- CardDAV address book ----------
const unxml = (s) => s.replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, "$1").replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&#13;/g, "\r").replace(/&#10;/g, "\n").replace(/&#x([0-9a-f]+);/gi, (_, h) => String.fromCodePoint(parseInt(h, 16))).replace(/&#(\d+);/g, (_, d) => String.fromCodePoint(+d)).replace(/&amp;/g, "&");
const tagRe = (name) => new RegExp(`<(?:[\\w-]+:)?${name}\\b[^>]*>([\\s\\S]*?)</(?:[\\w-]+:)?${name}>`, "i");
const allRe = (name) => new RegExp(`<(?:[\\w-]+:)?${name}\\b[^>]*>([\\s\\S]*?)</(?:[\\w-]+:)?${name}>`, "gi");

async function dav(url, method, auth, body, depth) {
  const r = await fetch(url, { method, redirect: "follow", headers: { Authorization: auth, "Content-Type": "application/xml; charset=utf-8", Depth: String(depth) }, body });
  if (r.status === 401 || r.status === 403) { const e = new Error("auth"); e.authenticationFailed = true; throw e; }
  if (r.status >= 400) throw new Error(`${method} ${new URL(url).pathname} answered ${r.status}`);
  return { text: await r.text(), url: r.url };
}

async function searchContacts(cfg, progress) {
  if (cfg.provider === "gmail") return { ok: false, error: "Google only lets other apps read Gmail contacts through Google's own sign-in, not an app password. Export them at contacts.google.com › Export › vCard and drop the file in step 1 (Names Miner Plus on Android reads them directly from the phone)." };
  const preset = PRESETS[cfg.provider] || PRESETS.other;
  const base = (cfg.davUrl || preset.dav || "").trim().replace(/\/+$/, "");
  if (!base) return { ok: false, error: "This provider has no address-book server set. Export the contacts as vCard or CSV and drop the file in step 1." };
  const auth = "Basic " + Buffer.from(`${cfg.user}:${cfg.pass}`).toString("base64");
  const abs = (href, from) => new URL(unxml(href.trim()), from).toString();
  try {
    progress("Opening the address book…");
    const pBody = '<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:current-user-principal/></d:prop></d:propfind>';
    let r;
    try { r = await dav(base + "/.well-known/carddav", "PROPFIND", auth, pBody, 0); }
    catch (e) { if (e.authenticationFailed) throw e; r = await dav(base + "/", "PROPFIND", auth, pBody, 0); }
    const pm = tagRe("current-user-principal").exec(r.text), ph = pm && tagRe("href").exec(pm[1]);
    if (!ph) throw new Error("the server didn't say where your contacts are");
    const principal = abs(ph[1], r.url);
    const h = await dav(principal, "PROPFIND", auth, '<?xml version="1.0"?><d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:carddav"><d:prop><c:addressbook-home-set/></d:prop></d:propfind>', 0);
    const hm = tagRe("addressbook-home-set").exec(h.text), hh = hm && tagRe("href").exec(hm[1]);
    if (!hh) throw new Error("no address book found");
    const home = abs(hh[1], h.url);
    const l = await dav(home, "PROPFIND", auth, '<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:displayname/></d:prop></d:propfind>', 1);
    const books = [];
    for (const resp of l.text.match(allRe("response")) || []) {
      const rt = tagRe("resourcetype").exec(resp), href = tagRe("href").exec(resp);
      if (rt && href && /addressbook/i.test(rt[1])) books.push(abs(href[1], l.url));
    }
    if (!books.length) books.push(home);
    const cards = [];
    for (const b of books) {
      progress(`Reading contacts (${cards.length} so far)…`);
      const q = await dav(b, "REPORT", auth, '<?xml version="1.0"?><c:addressbook-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:carddav"><d:prop><d:getetag/><c:address-data/></d:prop><c:filter/></c:addressbook-query>', 1);
      for (const m of q.text.matchAll(allRe("address-data"))) cards.push(unxml(m[1]).trim());
    }
    return { ok: true, cards };
  } catch (e) {
    if (e.authenticationFailed) return { ok: false, error: friendly(e, cfg) };
    return { ok: false, error: `Couldn't read the address book (${e.message}). Export the contacts as vCard or CSV and drop the file in step 1 instead.` };
  }
}

module.exports = { searchMail, searchContacts, chooseFolders, PRESETS };
