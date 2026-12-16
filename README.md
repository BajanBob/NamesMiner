# Names Miner

Android app that finds every client in your phone's contacts tagged **CL** or **Coopmed** (any case, as a separate word in the first name or surname), lists their numbers, and texts them by SMS from your own SIM, either in **blocks** (5 every 60 s by default) or as a **one-time broadcast** to everyone.

Works with any country's numbers. Nothing is uploaded anywhere; the list stays on the phone.

## Install on your phone
1. Open this repo's **Releases** page on your phone and download `NamesMiner.apk` from **latest**.
2. Open it. If asked, allow your browser or My Files to "install unknown apps".
3. Open Names Miner and allow Contacts and SMS when prompted.

Each push to `main` rebuilds the APK automatically (Actions tab → Build APK).

## Using it
1. **Find clients**: the tags box holds `CL, Coopmed` (add more, separated by commas). Tap **Scan contacts**, then untick anyone who shouldn't get the message.
   - Matches a tag as its own word, in any case: `CL John`, `Mary cl`, `cL Smith`, `Smith-CL`, `C.L. Brown`, `Coopmed Ann`.
   - Ignores names that just contain the letters: `Clarke`, `Michael`, `Clyde`, `Coopmedic`.
2. **Message**: type your text; `{name}` becomes the client's first name.
3. **Send**: choose *In blocks* (size and pause adjustable) or *One-time broadcast*, then **Start sending**. It keeps going with the screen off; stop it from the notification or the Stop button.
4. **Export list** shares the list (name, number, status) as CSV to email, WhatsApp, Drive and so on.

## What the statuses mean
| Status | Meaning |
|---|---|
| Sent | Left your phone |
| Delivered | Network confirmed it reached the client's phone (carrier delivery report) |
| Confirmed | Client texted back (with "Please reply YES to confirm" switched on) |
| Failed | Not sent or rejected; press Start again to retry only the failed ones |

**About read receipts:** standard SMS has no "read" receipt that any app can request. RCS/WhatsApp read ticks aren't open to other apps. Names Miner uses the two confirmations SMS does support: carrier **delivery reports**, plus **reply-to-confirm**.

## Notes
- Android asks for permission once an app sends about 30 SMS within 30 minutes. Choose **Always allow**.
- Dual-SIM phones: messages go from your default SMS SIM (Settings › Connections › SIM manager).
- Messages also show in your normal Messages app; replies arrive there as usual.
- Some carriers don't return delivery reports. Those messages stay at *Sent* even when they arrive.

## Desktop and web versions (Windows, Linux, any browser)
Computers can't send SMS from your phone's SIM, so the desktop version works from a contacts export and sends through **WhatsApp**:
1. Export contacts from the phone (Contacts › ☰ › Manage contacts › Import or export › Export to a .vcf) or from contacts.google.com (vCard or Google CSV), and copy the file to the computer.
2. Open Names Miner and drop the file in. Tags work as on Android (CL, Coopmed, any case, whole words).
3. Set the country calling code for numbers saved without a "+", type the message, and press **Open next chat**. Each chat opens in WhatsApp Desktop or WhatsApp Web with the message typed; press Send, then come back for the next one. A pause follows each block (default 5, 60 s).

Downloads (Releases › latest): `NamesMiner-Windows-Setup.exe`, `NamesMiner-Windows-Portable.exe`, `NamesMiner-Windows.zip`, `NamesMiner-Linux.AppImage`, `.deb`, `.tar.gz`, and `NamesMiner-Web.html` (open in any browser).

Windows may show "Windows protected your PC" because the app isn't code-signed: click **More info › Run anyway**.

## Good-neighbour protocol (v1.2)
- **Small blocks, long gaps:** default 5 messages, then a 20-minute pause, until everyone selected has been sent. Applies on Android (automatic) and desktop (the button locks, and a notification says when the next block is ready).
- **Good-neighbour hours:** nothing is sent outside 08:00–20:00 local time (adjustable). A run that reaches the evening resumes the next morning.
- **No duplicates:** every number gets each message once. Rescanning, resetting statuses or restarting can't resend the same text to the same number. A changed message counts as a new message.
- **Opt-outs:** on Android, a reply of STOP, UNSUBSCRIBE, CANCEL, END, QUIT, OPT OUT or REMOVE excludes that number from all future sends. On desktop, set the client's status to "Opted out".
- **Report:** shows who didn't get it (failed or not on WhatsApp), who hasn't opened or seen it yet, who replied, opt-outs, blocked duplicates and who's still waiting, with plain-language next steps. You can share or export it.

What can be known: SMS gives *delivered* and *replied*, never *read*. On personal WhatsApp, the app can't see ticks, so you set each status from what WhatsApp shows. Automatic read tracking needs the WhatsApp Business Platform.

On Android, allow background running (the app asks) and set Settings › Apps › Names Miner › Battery to **Unrestricted**, so multi-hour runs aren't paused.

## Importing contacts from other sources (desktop/web version)
Drop one or more files into Names Miner. Numbers found in several sources are merged, so each client appears once.
| Source | How to export |
|---|---|
| Google | contacts.google.com › Export › **vCard** (or Google CSV) |
| Yahoo | Yahoo Mail › Contacts › ⋯ › **Export** (CSV or vCard) |
| Outlook / Microsoft 365 | outlook.com › People › Manage contacts › **Export contacts** (CSV) |
| Windows Outlook desktop | File › Open & Export › Import/Export › Export to a file › CSV |
| iPhone / Mac | iCloud.com Contacts or Mac Contacts › select all › **Export vCard** |
| Samsung / Android phone | Contacts › ☰ › Manage contacts › Import or export › **Export** (.vcf) |
| Thunderbird | Address Book › Tools › Export › vCard or CSV |

On the **phone app**, contacts from any account synced to the phone (Google, Samsung, Outlook/Exchange) are already included. To add Yahoo or computer contacts to the phone, open the exported .vcf on the phone and import it into Contacts.

## Email contacts tool (tools/email_contacts.py)
Lists every email address that sent mail to, or received mail from, a mailbox (default admin@coopmed.com). Each address appears once, case-insensitive, and copies of the same email in several folders are counted once. Only headers are read.

- **Windows:** download `EmailContacts-Tool.zip` from Releases, unzip, and double-click `CoopmedEmailContacts.exe`. It asks a few questions. Windows may show "protected your PC": choose More info › Run anyway.
- **Any OS with Python 3.8+:** `python email_contacts.py --imap imap.gmail.com --user admin@coopmed.com`, or `--mbox file.mbox`, or `--eml-dir folder`.

The output is `coopmed-email-contacts.csv` (email, name, emails sent to them, emails received from them, first and last seen) plus a plain `.txt` list. Options: `--skip-automated` leaves out no-reply and bounce addresses; `--exclude-domain coopmed.com` gives external contacts only.

Sign-in notes: Gmail and Yahoo need an **app password** (account security settings, with 2-step verification on). Microsoft 365 needs IMAP enabled for the mailbox; otherwise export from Outlook (or Google Takeout for Gmail) and use `--mbox` or `--eml-dir`.

## v1.3: choose anyone, by name or number code; texts or emails
- **Who:** *Clients with tags* (CL, Coopmed…) or *All contacts*. With all contacts nothing is pre-ticked: search by name and tick who to message.
- **3-digit codes:** up to three, e.g. 823, 826, 829. For +1 numbers the code is the 3 digits after the area code (+1 246 **823** 4567); elsewhere it's the start of the national number (+234 **803** …). Only contacts with a matching number are included.
- **Texts or emails:** choose *Cell numbers* (SMS on the phone, WhatsApp on the computer) or *Emails*. Email mode shows a ready-to-edit template (subject and message, {name} = first name) and lets you add attachments.
- **Harvested list:** in email mode, *Load harvested email list* reads the CSV/TXT from the email contacts tool. Those addresses are ticked, everyone else is unticked, and harvested addresses missing from contacts are added.
- **Phone, email:** each block opens your email app with up to 5 clients in BCC (with attachments). **Computer, email:** each block becomes one draft email per client (.eml, attachment included, personal greeting). Open each in Outlook and press Send (in Thunderbird: Edit as New Message). Or open the block in your email app as BCC, without attachments.
- **Good neighbour, per person:** at most **2 messages in any 24 hours, at least 6 hours apart**, on every channel. Anyone held back shows as *Held* with the time they can next be messaged, and is picked up automatically next time.

## v1.4: KYN Health Passport invitations
Names Miner sends KYN Passport codes made by the KYN registry tool (`server/tools/make-invitations.js` in BajanBob/Kyn-Doris).
1. The registry tool cross-references TriSecure applications with the registry by National Registration Number and writes `NamesMiner-send.csv` (name, phone, email, code, link). The file contains **no NRNs**, and Names Miner refuses any file that does.
2. In Names Miner, choose **Load invitation list (KYN Passport codes)**. Pick *Cell numbers* or *Emails* first. A ready-made message appears; `{name}`, `{code}` and `{link}` are filled in for each person.
3. Send as usual. The good-neighbour rules apply. Emails with a code go one person at a time (phone) or as one draft per person (computer), never as a group BCC.
4. The person taps the link and enters their NRN. The code only activates with the NRN it was issued for.
5. **1.4.1:** *Load invitation list* also takes the KYN Passport Registry dashboard's own CSV export (Export & backup › Download registry CSV). Its *Issued* codes named to a client with a phone number or email are loaded, with links to `www.kynpharmacy.com/join`. These codes are not locked to an NRN; use the registry tool's NamesMiner-send.csv when you want that.
6. After sending, **Export KYN codes sent** (computer) or **Share KYN codes sent** (phone), and load the file in the registry dashboard: *Registry › Record codes sent by Names Miner*. The codes show as Sent, with name, contact and date.

## v1.5: keyword harvesting, email blasts, clickable links
- **Keyword harvesting** (`tools/email_contacts.py`, or the Windows `.exe` in `EmailContacts-Tool.zip`): collects addresses from a Gmail, Yahoo, Outlook or any IMAP account, a mailbox export, or WhatsApp chat exports, wherever your keywords appear in the person's **name**, the **subject** or the **message text**. Example: `--imap imap.gmail.com --user me@gmail.com --keyword TriSecure --keyword KYN`. Gmail and Yahoo need an app password. WhatsApp: in the chat, ⋮ › More › Export chat (without media), then `--whatsapp file.zip`; emails go into the CSV and phone numbers into `-phones.csv`. Double-click the .exe to be asked step by step.
- **Email blast** (computer): *Create blast draft* makes one email with the next **75** (adjustable, up to 100) recipients in BCC, then waits the good-neighbour gap before the next 75. On the phone, *Emails per blast* (default 75) sets the BCC size.
- **Send as / Replies go to** (computer): blast and per-person drafts carry a `From` and a `Reply-To` address, so replies go to e.g. admin@coopmed.com. `From` only works for an address your email account is allowed to send as (Outlook: a shared mailbox or "Send As" permission; Gmail: Settings › Accounts › Send mail as). Otherwise the email app sends from your own account; `Reply-To` still routes replies.
- **Clickable links:** write `https://…` or `[Sign up here](https://…)`. Drafts are sent as HTML with real links plus a plain-text copy; the phone and email-link options send "Sign up here: https://…", which email apps turn into a link.

## Names Miner Plus and EmailContacts (v1.6)

**Names Miner Plus** is Names Miner with keyword search of a mail account added. It finds everyone who sent you, received from you, or was copied on emails containing your keywords, then lets you message them.

- Works with Gmail and Google Workspace, Yahoo, iCloud, AOL, Zoho and any IMAP provider worldwide. Sign in with an **app password**, which is used for that search only and never saved.
- Keywords are matched in the **subject, body, from, to and cc**; tick any combination.
- Folders: **Inbox**, **Sent / Outbox**, Drafts, Archive, or all other folders. Trash, spam and Gmail's "All Mail" are skipped, and the same message is never counted twice.
- Contacts:
  - **Computer:** Yahoo and iCloud address books are read and filtered by keyword. Gmail contacts can't be read with an app password, so export them from contacts.google.com as a vCard file and drop it in step 1.
  - **Phone:** contacts synced from Gmail, Yahoo, Outlook and Samsung accounts are searched directly.
- Results show each person's email, name, how many matching emails, from/to/cc counts, keywords and last date.
  - **Use as email list** selects them for the 75-per-blast email sending.
  - Export people or messages as CSV.
- Downloads:
  - Phone: `NamesMinerPlus-Android-APK.zip`. It installs alongside Names Miner.
  - Computer: `NamesMinerPlus-Windows-Setup.exe`, `-Portable.exe`, `.zip`, or `NamesMinerPlus-Linux.*`.

**EmailContacts for Android** (`EmailContacts-Android-APK.zip`) is the same search as a small phone app with no SMS permissions. You can share the results as CSV or copy the selected addresses to paste into Bcc. It doesn't read mailbox (.mbox) files or WhatsApp chat exports; for those, use `EmailContacts-Tool.zip` on the computer.

## Microsoft 365 / Outlook sign-in (v1.7)

Company mail on Microsoft 365 (for example **admin@coopmed.com**) and Outlook.com/Hotmail can't be read with a password or app password any more, because Microsoft switched that off for all mail apps. Names Miner Plus, EmailContacts (phone) and the EmailContacts computer tool therefore offer a **Microsoft 365 / Outlook** option that signs in on Microsoft's own page:

1. Choose **Microsoft 365 / Outlook**, enter the email address and the **App (client) ID** (from the setup below), and press Search.
2. Names Miner shows a short code, copies it, and opens microsoft.com/devicelogin. Paste the code and sign in, with two-step verification as usual.
3. The search runs over Inbox, Sent Items and Outbox (plus Drafts, Archive or all folders if ticked) and the mailbox's contacts. Keywords are matched in subject, body, from, to and cc.

No password is stored. The sign-in lasts until the app is closed.

**One-time setup by the organisation's Microsoft 365 admin (about 5 minutes):**
1. Go to **entra.microsoft.com** and sign in as the admin.
2. **App registrations** › **New registration**.
   - Name: *Names Miner Plus*.
   - Supported account types: *Accounts in this organizational directory only*. For personal Outlook.com/Hotmail use, choose *any organizational directory and personal Microsoft accounts*.
   - Leave Redirect URI empty, then press **Register**.
3. Copy the **Application (client) ID** and paste it into Names Miner.
4. **Authentication** › Advanced settings › **Allow public client flows** = **Yes** › Save.
5. **API permissions** › Add a permission › Microsoft Graph › **Delegated** › **Mail.Read** and **Contacts.Read** › Add. Then press **Grant admin consent**.

The same ID works on every computer and phone in that organisation.

Computer tool, command line: `EmailContacts.exe --microsoft admin@coopmed.com --client-id <ID> --keyword TriSecure`. When started by double-click, choose option 5.

## v1.8: texts and WhatsApp search, 100 texts per hour, contact history

- **Search emails, text messages and WhatsApp (Plus):** tick any of the three. Use up to **6 search terms**. *Body* means the message text; *From/To/Cc* means the person's name or number.
  - **Phone:** texts are read straight from the phone (it asks permission once). WhatsApp chats come from exports: in a chat › ⋮ › More › Export chat › Without media, then choose the files.
  - **Computer:** WhatsApp exports (.txt/.zip) and text-message backups (.xml from apps such as "SMS Backup & Restore").
  - **Results:** each person found shows how many emails, texts and WhatsApp messages matched. *Use as text list* (phone) or *Use selected numbers for WhatsApp* (computer) loads them for sending.
  - **Names and numbers:** WhatsApp names are matched to numbers through your contacts. Your own name, which appears in every exported chat, is left out.
- **Automatic sending:** up to 100 texts per hour, evenly spaced (one every 36 s at 100). It keeps going hour after hour until everyone selected is sent, and still respects quiet hours and the good-neighbour limits.
  - **Duplicates:** a number written two ways (+1 246…, 246…) is sent once, and nobody gets the exact same message twice.
  - **Android prompt:** Android asks before an app sends more than about 30 texts in 30 minutes. Choose *Always allow*.
- **Contact history:** a lasting record of every contact, kept even after new lists or resets.
  - **What it records:** when and how each person was messaged (text, email, WhatsApp), the message, delivery reports, failures, replies, YES confirmations, opt-outs and passport codes. On the computer it also keeps WhatsApp *Read* (blue ticks) that you mark.
  - **Where to see it:** each contact row shows "Last contacted … · N times". *History* (phone) and *Contact history* (computer) let you search and export a summary CSV or every event.
  - **Opened texts:** texts and emails can't report when they are opened; delivery and replies show instead.

## v1.8.1: sending without the SMS permission

- **No-permission mode:** "One by one through my Messages app (no SMS permission needed)" opens each text in the phone's Messages app, ready to send. Tap Send, come back, then tap **Open next in Messages**. It uses the same duplicate checks, good-neighbour limits and contact history as automatic sending. Delivery reports and automatic reply tracking need the permission, so they aren't recorded in this mode.
- **If the permission is refused:** Names Miner now explains what's off and offers **Open settings** (the app's own Settings page, for *Allow restricted settings* and then *SMS › Allow*) or **Use Messages app**.
