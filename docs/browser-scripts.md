# Browser: adding your own scripts

KaivoFlow's browser runs small tools on the websites you choose: downloaders, page tweaks, helpers. The
built-in X / Instagram / Reddit downloader is one of them. Open them from the browser menu: the **Scripts** tile.
The **(i)** button on that screen shows these same rules inside the app.

KaivoFlow checks everything you add. If something is wrong it tells you exactly what to fix and adds nothing,
so you never end up with a half-working script.

## When a script runs

1. It has a header with `@name` and at least one `@match` (or, in a pack, `manifest.json` lists it).
2. The page address matches one of its `@match` patterns.
3. **Run scripts** is on, and the script's own switch is on (every script has one; a pack also has one for all
   of its scripts).
4. The page has finished loading. After adding or editing a script, reload the page.

## 1. One script file (`.js`)

Add it with **Add a script › Script file** (or **From a link**).

```js
// ==UserScript==
// @name     My downloader
// @match    *://*.example.com/*
// @version  1.0
// ==/UserScript==

Kaivo.button('Save images', async () => {
  const urls = [...document.images].map(i => i.src);
  await Kaivo.downloadAll(urls, 'example');
});
```

Optional header lines: `@exclude` (a page to skip), `@description`, `@version`. Adding a script with the same
`@name` again updates it.

Refused when: there is no header, no `@name`, no `@match`, a match pattern is invalid, there is no code under
the header, the file is not `.js`, or it is larger than 2 MB.

## 2. A folder or `.zip` of scripts

Add it with **Add a script › Folder** or **.zip**. Pick the folder the scripts are in (not the folder above it).
Every `.js` file in it must have the header above; each becomes its own script. If one file is wrong, the error
names that file and nothing is added.

```
my-scripts/
  photos.user.js
  videos.user.js
```

## 3. A script pack (`manifest.json`)

For bigger tools with several files, like the built-in social downloader. Same **Folder** / **.zip** buttons;
a folder with `manifest.json` in its top level is read as a pack.

```
my-pack/
  manifest.json
  x.js
  reddit.js
  style.css      (optional)
```

```json
{
  "manifest_version": 3,
  "name": "My pack",
  "version": "1.0",
  "content_scripts": [
    { "matches": ["*://*.x.com/*"], "js": ["x.js"], "css": ["style.css"] },
    { "matches": ["*://*.reddit.com/*"], "js": ["reddit.js"] }
  ]
}
```

- Every file listed in `js` and `css` must be in the folder.
- Adding the same pack again updates it and keeps each script's switch.

Refused when: `manifest.json` is not valid JSON, `manifest_version` or `name` is missing, there are no
`content_scripts`, an entry has no `matches` or no `js`, a listed file is missing, a match pattern is invalid,
or the pack is larger than 25 MB.

## Site patterns

| Pattern | Runs on |
| --- | --- |
| `*://*.example.com/*` | every page of example.com and its subdomains |
| `https://example.com/watch*` | only pages that start like this |
| `<all_urls>` | every website |

## Downloads

Files go through KaivoFlow's own download engine one after another, each file split over many connections, listed in
the browser's Downloads screen, saved into `Download/KaivoFlow/<folder>`. The script keeps showing its own
progress.

- Kaivo helpers: `Kaivo.download(url, name, folder)`, `Kaivo.downloadAll(list, folder, onEach)` (one file after
  another), `Kaivo.pool(limit)` (a download queue, one at a time unless you pass a limit), `Kaivo.progressGroup(update)`
  (one progress figure when files overlap), `Kaivo.fetchText(url)`, `Kaivo.toast(text)`, `Kaivo.storage.get/set`,
  `Kaivo.button(label, onClick)`.
- Scripts written for Chrome also work: `chrome.runtime.connect` / `sendMessage` with
  `{ action: 'DOWNLOAD_FILE', url, filename, folder }`, `chrome.storage`, `chrome.runtime.getURL`.

## What doesn't run (skipped, the rest still runs)

- Background pages / service workers, toolbar popups, options pages, side panels, devtools pages, and APIs such as
  `chrome.tabs`.
- `all_frames` (scripts run in the main page only) and `run_at: document_start` (they run after the page loads).
- In single scripts: `@require` and `GM_*` functions. Put the library's code inside the script and use the
  Kaivo helpers instead.

These are shown as notes after a successful install.

### Why not full browser extensions?

Android's WebView, which this browser uses, has no extension engine. Firefox for Android can run extensions only
because it ships its own browser engine (Gecko). KaivoFlow runs the part of an extension that does the work on the
page — its content scripts — so most downloader extensions work as a script pack.
