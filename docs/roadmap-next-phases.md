# KaivoFlow: gap analysis and next phases

Written 2026-11-26, after the AI phase. Each future phase covers one category.

## Where we stand (Step catalog)

| Area | Now in KaivoFlow | n8n / Make / Zapier | MacroDroid / Tasker |
|---|---|---|---|
| Logic and data | If, Switch, Merge, Loop, Wait, Stop, Error flow, Sub-flow, Ask me on the phone, Filter, Sort, Limit, Dedupe, Compare, Aggregate, Summarize, Rename, Split out, Set, Date, Math, Text, CSV, XML, HTML, Markdown, iCal, JSON, PDF, Crypto, JWT, TOTP | Same core set; also Respond to Webhook, Form trigger, Execute Command, FTP/SSH | Variables, constraints, loops, dialogs |
| AI | Agent (tools, skills, sub-agents, memory on the phone), Basic LLM, Chat, Extract, Classify, Sentiment, Summarize, Guardrails (offline, Indian PII), Text splitter, Embeddings, Knowledge base on the phone (words offline or meaning), Answer from my knowledge, Chat memory | ~140 AI nodes; most are vendor variants (20 chat models, 13 embeddings, 20 vector stores, 10 memory backends) | Almost none |
| Phone triggers | SMS, notification, call, power, screen, battery, Wi-Fi, Bluetooth, headset, boot, airplane, app install, app opened, ringer, DND, dark mode, network, shake, NFC, place, share, schedule, webhook | Not on the phone | All of these, plus calendar event, clipboard, volume buttons, activity (walking/driving), weather, sunrise/sunset |
| Phone actions | Notification, SMS, dial, alarm, timer, media, ringer, volume, DND, display, wallpaper, torch, vibrate, speak, sound, clipboard, share, open app/link, email draft, file, location, contact, calendar, sensor, app usage, installed apps, device info | Not on the phone | Plus screenshot, lock screen, tap/scroll UI (accessibility), mobile data/hotspot toggles (root), keyboard input |
| Apps (SaaS) | HTTP, GraphQL, WebDAV, RSS, Google Sheets, Notion, Telegram, Slack, Discord, generic connector | 400 to 7,000 apps | Few |

### What makes KaivoFlow better already
- Runs on the phone with no server and no monthly fee; data never leaves the phone unless a Step sends it.
- Phone triggers and AI in one Flow (n8n cannot see an SMS; MacroDroid cannot run an agent).
- Guardrails work offline and know Aadhaar, PAN, IFSC, UPI and Indian phone numbers.
- The knowledge base works offline by words, and by meaning when a key is added.
- One-tap fixes when publishing, so Flows keep running with the screen off.

## Biggest gaps, in order

1. **Apps people in India use**: WhatsApp Business (Cloud API), Gmail send/read, Google Calendar/Drive, Razorpay, Shiprocket, Tally export, UPI payment links. Without these, small businesses cannot replace Zapier.
2. **Forms and chat on the phone**: a Form trigger (a local page or a share link) and a Chat trigger so customers can talk to an agent.
3. **Accessibility actions** (opt-in): read the screen, tap, type, screenshot, lock the screen, volume-button trigger. This is MacroDroid's power feature.
4. **Calendar, activity and weather triggers**: "10 minutes before a meeting", "when I start driving", "if it will rain tomorrow".
5. **Images and voice in AI**: describe a photo or bill, speech to text, generate an image.
6. **Templates gallery**: 50 ready Flows by persona (student, kirana shop, clinic, office).
7. **Team and devices**: share a Flow by link or QR, run a Flow on another of your phones.

## Next phase: business suite (Zoho-style), only what automation can serve

Researched from the Zoho Corporation page on Google Play (about 100 apps). Meetings, social media, browsers, webinars, remote desktop and admin consoles are left out on purpose.

| Zoho app | What businesses use it for | KaivoFlow version (Steps + a small screen) | Who it helps |
|---|---|---|---|
| Books, Invoice, GST Invoice Generator, GST Billing | GST invoices, payment reminders | Invoice maker (PDF with GST), "remind unpaid invoices" Flow, UPI link in the SMS | Kirana, freelancers, small firms |
| Daybook (ledger) | Udhaar/credit book | Khata: who owes what, auto WhatsApp/SMS reminders, daily total | Kirana, local shops |
| Inventory, Inventory Stock Tracker | Stock in and out | Stock table with low-stock alert, barcode scan in, reorder message to supplier | Shops, small warehouses |
| POS (retail, restaurant, waiter) | Billing at the counter | Quick bill from the phone, day-end sales summary by AI | Shops, cafés |
| Expense, Spend | Receipts and claims | Snap a bill, AI reads amount and GST, adds to the expense table | Everyone |
| CRM, Bigin | Leads and follow-ups | Lead table from calls, SMS and forms; follow-up reminders; AI writes the reply | Agents, sales teams |
| Desk, SalesIQ, TeamInbox | Support tickets and live chat | Knowledge-base agent answers SMS/WhatsApp, hands hard ones to you with Ask me on the phone | Shops, clinics, services |
| Bookings | Appointments | Booking form, calendar slot, reminder the day before, no-show follow-up | Clinics, salons, tutors |
| Forms | Collect data | Form trigger that fills a table and starts a Flow | Everyone |
| People, Shifts, Payroll employee portal | Attendance and shifts | Attendance by place (geofence) or NFC tag, monthly hours summary | Small teams |
| Projects, Sprints, ToDo, Tables | Tasks | Task table with due-date reminders and a daily AI plan | Students, teams |
| Sign | e-sign | Out of scope (legal weight); can send a PDF for signing through an app later | |
| Analytics | Dashboards | Monitor screen per table: totals by day, charts, AI "what changed this week" | Owners |
| Commerce, Vikra seller | Online store orders | Order webhook from Shopify/WooCommerce/Meesho into the order table, packing alerts | Online sellers |
| Recruit | Hiring | Out of scope for now | |
| Classes, Campus, Learn | Coaching and courses | Fee reminders, attendance, homework reminders to parents | Tutors, coaching |
| Scanner | Scan documents | Scan to PDF Step plus AI extract | Everyone |
| FSM, RouteIQ | Field visits | Visit log by place, route of the day from the visit table | Field sales |

### Build order for that phase
1. **Tables 2.0** (the base for all of the above): typed columns, views, a simple screen per table.
2. Khata (credit book) + reminders.
3. Invoice + GST PDF + UPI link.
4. Stock + low-stock alert + barcode.
5. Bookings + reminders.
6. Leads/CRM + AI replies.
7. Expenses with bill photo reading.
8. Persona starter packs: Student, Kirana, Clinic, Coaching, Office.
