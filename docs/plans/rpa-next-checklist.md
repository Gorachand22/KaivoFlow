# RPA studio: what to add next (for your decision)

Written 2026-12-06. Tick what you want; I build in that order. Each line says what it is and why it matters on a phone.
Marks: ★ = big win for most users, ◆ = power-user win, ○ = nice to have.

## A. Categories the desktop product has that we still don't (possible on a phone)

These 12 already show as "soon" in our Actions pane.

- [ ] ★ **AI (LLM)**: Ask AI, Extract fields from text (bill amount, date, name), Classify (spam / payment / OTP),
      Summarize, Translate, Write a reply. Use the cloud key the person gives, or the phone's on-device model when
      available. The desktop product added "Invoke local LLM" in mid-2026; we can do it on-device too.
- [ ] ★ **Text**: split, replace, trim, change case, pad, find with pattern, text to number/date, join list.
- [ ] ★ **Date time**: now, add/subtract, difference, format, convert time zone, is weekend.
- [ ] ★ **Message boxes**: show message, ask for input, pick from list, pick a date, confirm Yes/No. They show as
      a pop-up over any app while a flow runs.
- [ ] ★ **Clipboard**: get text, set text, clear. Pairs with the recorder (copy a value from an app).
- [ ] ★ **OCR**: read text from the screen or an image, with no internet (on-device text recognition). It also
      gives "Tap the text 'Pay'" when an app has no readable elements (games, some banking apps).
- [ ] ◆ **Email**: send (with attachments) through the person's mail account, read new mails, wait for a mail with a code.
- [ ] ◆ **PDF**: extract text and tables, merge, split, pages to images, and make a PDF from text or images.
- [ ] ◆ **Cryptography**: hash (SHA-256/MD5), encrypt/decrypt text and files (AES, PGP), Base64. The desktop
      product added PGP in 2026.
- [ ] ◆ **XML / JSON**: read, query (XPath / JSON path), change and write.
- [ ] ○ **FTP / SFTP**: upload, download, list.
- [ ] ○ **Database**: SQLite files on the phone, and remote databases through a web API.

Categories we deliberately skip (Windows-only, no phone equivalent): Windows services, Active Directory, Terminal
emulation, CMD sessions, Outlook/Exchange desktop, Workqueues.

## B. New in the desktop product and its cloud side in 2026 (and our version)

- [ ] ★ **AI builds and fixes flows (assistant)**. Their assistant docks as a side panel on the right of the
      designer: "Create a flow", "Add a step that…", "Help me understand", "Summarize actions", and "Repair errors"
      (preview). Ours: a glass bottom sheet with the same skills, plus "Record this part" placeholders that open our
      recorder, and "Explain this failure and fix it" from a failed run.
- [ ] ★ **Self-healing elements**. When a selector stops finding an element, try the other selectors, the
      picture, and the text near it, then save the fix with a note. We already have Repair; this makes it automatic.
- [ ] ◆ **Dynamic elements ("Get UI control / web control")**: build an element from a variable at run time,
      such as the row whose text is %Name%.
- [ ] ◆ **Flow chart view** of a flow (blocks and branches as a map), next to our list view.
- [ ] ◆ **Agent step**: hand one step to an AI agent ("decide if this bill looks wrong") inside a normal flow.
- [ ] ○ **Environment values**: named settings shared by all flows (API keys, folder paths), kept apart from the flow.

Their "Record with Copilot" (AI recorder) is deprecated; our finger-first recorder already covers that need better.

## C. Ideas no desktop product has: make it a premium app

Recorder and running
- [ ] ★ **Run history with replay**: every run keeps a short picture trail of each step, so you can see where
      it failed, like a video of the run.
- [ ] ★ **Smart waits**: "wait until the screen stops changing" instead of fixed waits, learned while recording.
- [ ] ★ **Home-screen widget and Quick-Settings tile**: run a favourite flow with one tap.
- [ ] ★ **Run from share sheet**: share a link or text to a flow, and it runs with that as input.
- [ ] ◆ **Voice start**: "Hey phone, run Pay electricity bill" through the assistant's app actions.
- [ ] ◆ **Variables inspector on the recorder**: read a value while recording and use it in the next step.

Triggers (the phone is always with you)
- [ ] ★ **Location triggers**: arriving at or leaving a place (home, office), with no tracking history kept.
- [ ] ★ **Wi-Fi / Bluetooth triggers**: car Bluetooth connects, home Wi-Fi joins.
- [ ] ◆ **NFC tag trigger**: tap a sticker to run a flow.
- [ ] ◆ **Calendar trigger**: 10 minutes before a meeting.

Trust and safety
- [ ] ★ **Secret vault**: passwords and keys stored encrypted with the phone's keystore, used by steps without
      ever showing in the flow or logs.
- [ ] ★ **Dry run**: run a flow without tapping anything, showing what each step would do.
- [ ] ◆ **Per-flow permissions**: a flow lists what it may touch (apps, files, internet), and the run blocks the rest.

Sharing and growth
- [ ] ★ **Flow gallery / templates**: ready flows (save OTPs to a sheet, auto-reply, daily report) to start from.
- [ ] ◆ **Export with checks**: on import, show which apps, permissions and elements the flow needs.
- [ ] ○ **Backup to the person's own cloud drive**, and restore on a new phone.

## D. Done in this round (for reference)

Schedule from each flow's menu (at a time / every few minutes); flow export and import (.kfrpa files, images
inside, triggers off on import); picture clean-up and compact storage; brand names removed from what users read;
action search by any words; catalog quality test over every action.

## Sources

- [Power Automate 2026 release wave 1 planned features](https://learn.microsoft.com/en-us/power-platform/release-plan/2026wave1/power-automate/planned-features)
- [Desktop release notes 2606](https://learn.microsoft.com/en-us/power-platform/released-versions/power-automate-desktop/2606), [2607](https://learn.microsoft.com/en-us/power-platform/released-versions/power-automate-desktop/2607), [2610](https://learn.microsoft.com/en-us/power-platform/released-versions/power-automate-desktop/2610)
- [Copilot in the desktop product](https://learn.microsoft.com/en-us/power-automate/desktop-flows/copilot-in-power-automate-for-desktop)
- [Copilot overview](https://learn.microsoft.com/en-us/power-automate/copilot-overview)
