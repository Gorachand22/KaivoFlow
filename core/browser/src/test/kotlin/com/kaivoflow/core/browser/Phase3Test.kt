package com.kaivoflow.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class Phase3Test {

    // region Site rules

    @Test fun `site rule applies to subdomains and the most specific wins`() {
        val rules = listOf(SiteRule("example.com", javaScript = false), SiteRule("m.example.com", javaScript = true))
        assertEquals(true, SiteRules.find(rules, "m.example.com")?.javaScript)
        assertEquals(false, SiteRules.find(rules, "www.example.com")?.javaScript)
        assertEquals(false, SiteRules.find(rules, "a.b.example.com")?.javaScript)
        assertNull(SiteRules.find(rules, "notexample.com"))
    }

    @Test fun `upsert creates, edits and drops empty rules`() {
        var rules = SiteRules.upsert(emptyList(), "https://www.Example.com/path") { it.copy(textZoom = 130) }
        assertEquals(listOf(SiteRule("example.com", textZoom = 130)), rules)
        rules = SiteRules.upsert(rules, "example.com") { it.copy(javaScript = false) }
        assertEquals(2, rules.single().overrideCount)
        rules = SiteRules.upsert(rules, "example.com") { it.copy(javaScript = null, textZoom = null) }
        assertTrue(rules.isEmpty())
    }

    @Test fun `effective settings fall back to global values`() {
        val s = BrowserSettings(javaScript = true, textZoom = 100, adBlockWhitelist = setOf("news.com"), siteRules = listOf(SiteRule("news.com", javaScript = false, camera = SitePermission.Block)))
        val e = SiteRules.effective(s, "news.com")
        assertFalse(e.javaScript)
        assertFalse(e.adBlock)
        assertEquals(SitePermission.Block, e.camera)
        assertEquals(SitePermission.Ask, e.microphone)
        val other = SiteRules.effective(s, "other.org")
        assertTrue(other.javaScript && other.adBlock)
        assertEquals(listOf("news.com"), SiteRules.knownHosts(s))
    }

    // endregion

    // region Passwords

    @Test fun `vault offers save, then update, then nothing`() {
        var logins = emptyList<SavedLogin>()
        assertEquals(LoginOffer.Save, LoginVault.offerFor(logins, "github.com", "me", "pw1", emptySet()))
        logins = LoginVault.save(logins, "github.com", "me", "pw1", 1) { "a" }
        assertNull(LoginVault.offerFor(logins, "github.com", "ME ", "pw1", emptySet()))
        assertEquals(LoginOffer.Update, LoginVault.offerFor(logins, "github.com", "me", "pw2", emptySet()))
        logins = LoginVault.save(logins, "github.com", "me", "pw2", 2) { "b" }
        assertEquals(1, logins.size)
        assertEquals("pw2", logins.single().password)
        assertNull(LoginVault.offerFor(logins, "bank.com", "x", "y", setOf("bank.com")))
        assertNull(LoginVault.offerFor(logins, "site.com", "x", "", emptySet()))
    }

    @Test fun `logins match the same site's subdomains with the exact host first`() {
        val logins = listOf(
            SavedLogin("1", "accounts.google.com", "a", "p"),
            SavedLogin("2", "mail.google.com", "b", "p"),
            SavedLogin("3", "google.org", "c", "p"),
        )
        assertEquals(listOf("2", "1"), LoginVault.forHost(logins, "mail.google.com").map { it.id })
    }

    @Test fun `reused passwords across different sites are flagged`() {
        val logins = listOf(SavedLogin("1", "a.com", "u", "same"), SavedLogin("2", "b.com", "u", "same"), SavedLogin("3", "c.com", "u", "unique"))
        assertEquals(setOf("1", "2"), LoginVault.reused(logins))
    }

    @Test fun `generated passwords mix every character kind`() {
        val pw = LoginVault.generate(16, java.util.Random(7))
        assertEquals(16, pw.length)
        assertTrue(pw.any(Char::isUpperCase) && pw.any(Char::isLowerCase) && pw.any(Char::isDigit) && pw.any { !it.isLetterOrDigit() })
        assertEquals("Strong", LoginVault.strength(pw))
        assertEquals("Weak", LoginVault.strength("abc"))
    }

    @Test fun `chrome csv round trips including commas and quotes`() {
        val csv = "name,url,username,password,note\nsite,https://x.com/login,\"me, myself\",\"pa\"\"ss\",\n,https://y.com,,only,\n"
        val rows = PasswordCsv.parse(csv)
        assertEquals(2, rows.size)
        assertEquals("me, myself", rows[0].username)
        assertEquals("pa\"ss", rows[0].password)
        val out = PasswordCsv.format(listOf(SavedLogin("1", "x.com", "me, myself", "pa\"ss")))
        assertEquals("pa\"ss", PasswordCsv.parse(out).single().password)
    }

    @Test fun `2-step keys travel in csv`() {
        val bw = "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n,,login,X,,,0,https://x.com,me,pw,JBSWY3DPEHPK3PXP\n,,login,Y,,,0,https://y.com,you,pw2,not a key!\n"
        val rows = PasswordCsv.parse(bw)
        assertEquals("JBSWY3DPEHPK3PXP", rows[0].totp)
        assertEquals("", rows[1].totp)
        val out = PasswordCsv.format(listOf(SavedLogin("1", "x.com", "me", "pw", totp = "JBSWY3DPEHPK3PXP")))
        assertEquals("JBSWY3DPEHPK3PXP", PasswordCsv.parse(out).single().totp)
    }

    // endregion

    // region Cookies

    @Test fun `netscape cookies parse with http-only lines`() {
        val text = "# Netscape HTTP Cookie File\n.example.com\tTRUE\t/\tTRUE\t1999999999\tsid\tabc\n#HttpOnly_example.com\tFALSE\t/a\tFALSE\t0\tk\tv\tw\n"
        val list = CookieFile.parse(text)
        assertEquals(2, list.size)
        assertTrue(list[0].includeSubdomains && list[0].secure)
        assertTrue(list[1].httpOnly)
        assertEquals("v\tw", list[1].value)
        assertEquals(list, CookieFile.parse(CookieFile.toNetscape(list)))
    }

    @Test fun `json cookie export from extensions parses`() {
        val json = """[{"domain":".site.com","name":"a","value":"1","path":"/","secure":true,"httpOnly":false,"hostOnly":false,"expirationDate":1999999999.5},{"domain":"site.com","name":"b","value":"2","session":true}]"""
        val list = CookieFile.parse(json)
        assertEquals(2, list.size)
        assertEquals(1999999999L, list[0].expires)
        assertEquals(0L, list[1].expires)
    }

    @Test fun `set-cookie header carries domain, expiry and flags`() {
        val c = CookieEntry(".site.com", "a", "1", secure = true, httpOnly = true, expires = 2_000_000_000)
        val header = CookieFile.toSetCookie(c, 1_000)!!
        assertTrue(header.startsWith("a=1; Domain=site.com; Path=/; Expires="))
        assertTrue(header.endsWith("; Secure; HttpOnly"))
        assertNull(CookieFile.toSetCookie(c.copy(expires = 10), 1_000))
        assertEquals("https://site.com/", CookieFile.urlFor(c))
    }

    @Test fun `cookie header becomes entries for export`() {
        val list = CookieFile.fromHeader("www.site.com", "a=1; b=x=y; bad", 0)
        assertEquals(listOf("a", "b"), list.map { it.name })
        assertEquals("x=y", list[1].value)
        assertEquals(".site.com", list[0].domain)
    }

    // endregion

    // region Bookmarks & backup

    @Test fun `bookmark html round trips with folders`() {
        val marks = listOf(Bookmark("https://a.com", "A & B", "", 5_000), Bookmark("https://b.com", "B", "Work", 0))
        val parsed = BookmarkHtml.parse(BookmarkHtml.format(marks))
        assertEquals(listOf("https://a.com", "https://b.com"), parsed.map { it.url })
        assertEquals("A & B", parsed[0].title)
        assertEquals("Work", parsed[1].folder)
        assertEquals(5_000L, parsed[0].addedAt)
    }

    @Test fun `bookmark merge skips duplicates`() {
        val lib = BrowserLibrary(bookmarks = listOf(Bookmark("https://a.com", "A")))
        val (merged, added) = BookmarkHtml.merge(lib, listOf(Bookmark("https://a.com", "A2"), Bookmark("https://c.com", "C")))
        assertEquals(1, added)
        assertEquals(2, merged.bookmarks.size)
    }

    @Test fun `backup survives json`() {
        val backup = BrowserBackup(createdAt = 1, settings = BrowserSettings(siteRules = listOf(SiteRule("x.com", javaScript = false))), library = BrowserLibrary(bookmarks = listOf(Bookmark("https://a.com", "A"))))
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val back = json.decodeFromString(BrowserBackup.serializer(), json.encodeToString(BrowserBackup.serializer(), backup))
        assertEquals(backup, back)
    }

    // endregion

    // region Downloads

    private fun task(scheduledAt: Long = 0, wifiOnly: Boolean = false) = DownloadTask("1", "https://x/f", "f", MediaKind.Other, "KaivoFlow", scheduledAt = scheduledAt, wifiOnly = wifiOnly)

    @Test fun `download conditions in priority order`() {
        val ok = DeviceState(now = 100)
        assertNull(DownloadConditions.blocker(task(), ok, false, 0))
        assertEquals(DownloadBlocker.Scheduled(500), DownloadConditions.blocker(task(scheduledAt = 500), ok, false, 0))
        assertEquals(DownloadBlocker.NoNetwork, DownloadConditions.blocker(task(), ok.copy(online = false), false, 0))
        assertEquals(DownloadBlocker.NeedsWifi, DownloadConditions.blocker(task(wifiOnly = true), ok.copy(unmetered = false), false, 0))
        assertEquals(DownloadBlocker.NeedsWifi, DownloadConditions.blocker(task(), ok.copy(unmetered = false), true, 0))
        assertEquals(DownloadBlocker.LowBattery(10, 20), DownloadConditions.blocker(task(), ok.copy(batteryPercent = 10), false, 20))
        assertNull(DownloadConditions.blocker(task(), ok.copy(batteryPercent = 10, charging = true), false, 20))
    }

    @Test fun `next clock time rolls over to tomorrow`() {
        val zone = ZoneOffset.UTC
        val now = java.time.LocalDateTime.of(2026, 11, 27, 22, 0).toInstant(zone).toEpochMilli()
        val later = DownloadConditions.nextAt(23, 30, now, zone)
        assertEquals(90 * 60_000L, later - now)
        val tomorrow = DownloadConditions.nextAt(2, 0, now, zone)
        assertEquals(4 * 3600_000L, tomorrow - now)
    }

    @Test fun `network errors are told apart from dead links`() {
        assertTrue(DownloadConditions.isNetworkError("Unable to resolve host \"x\""))
        assertTrue(DownloadConditions.isNetworkError("timeout"))
        assertTrue(DownloadConditions.isNetworkError("HTTP 503"))
        assertFalse(DownloadConditions.isNetworkError("HTTP 404"))
        assertFalse(DownloadConditions.isNetworkError("HTTP 403 connection"))
    }

    @Test fun `checksums detect the algorithm and compare loosely`() {
        assertEquals("MD5", Checksums.algorithmFor("D41D8CD98F00B204E9800998ECF8427E"))
        assertEquals("SHA-256", Checksums.algorithmFor("sha256:" + "a".repeat(64)))
        assertNull(Checksums.algorithmFor("xyz"))
        assertTrue(Checksums.matches(" D41D8CD98F00B204E9800998ECF8427E ", "d41d8cd98f00b204e9800998ecf8427e"))
        assertEquals("00ff", Checksums.toHex(byteArrayOf(0, -1)))
    }

    @Test fun `zip entries cannot escape the folder`() {
        assertEquals("a/b.txt", ZipPaths.safe("./a//b.txt"))
        assertNull(ZipPaths.safe("../evil.sh"))
        assertNull(ZipPaths.safe("a/../../b"))
        assertEquals("etc/passwd", ZipPaths.safe("/etc/passwd"))
        assertNull(ZipPaths.safe("/"))
    }

    @Test fun `new statuses are pending, not active`() {
        assertTrue(DownloadStatus.Waiting.isPending && DownloadStatus.Scheduled.isPending)
        assertFalse(DownloadStatus.Waiting.isActive)
    }

    // endregion

    // region Tabs & search

    @Test fun `inactive tabs close but the showing one stays`() {
        val day = 24L * 3600 * 1000
        val now = 100 * day
        val s = TabsState(
            tabs = listOf(BrowserTab("old", lastActiveAt = now - 10 * day, openedAt = 1), BrowserTab("new", lastActiveAt = now - day, openedAt = 1), BrowserTab("sel", lastActiveAt = now - 30 * day, openedAt = 1)),
            selectedId = "sel",
        )
        val (next, closed) = s.closeInactive(now, 7)
        assertEquals(listOf("old"), closed)
        assertEquals(listOf("new", "sel"), next.tabs.map { it.id })
        assertTrue(s.closeInactive(now, 0).second.isEmpty())
    }

    @Test fun `tab search matches title and address within a mode`() {
        val s = TabsState(listOf(BrowserTab("1", "https://kotlinlang.org", "Kotlin"), BrowserTab("2", "https://x.com", "X", incognito = true)))
        assertEquals(listOf("1"), s.search("kotlin", false).map { it.id })
        assertTrue(s.search("x.com", false).isEmpty())
    }

    @Test fun `custom search engine uses its template`() {
        assertEquals("https://s.example/?q=a+b", UrlResolver.resolve("a b", SearchEngine.Custom, "https://s.example/?q=%s"))
        assertTrue(UrlResolver.resolve("a b", SearchEngine.Custom, "").startsWith("https://www.google.com/search?q="))
        assertNotNull(SearchEngine.Perplexity)
    }

    // endregion

    // region File names

    @Test fun `hash names are replaced by the page title`() {
        val name = MediaSniffer.fileName("https://cdn.example.com/get_file/39/2211a90bfe8e9db3e0518b4220985b86/189000/bea995f437fbd351c502.mp4", null, "video/mp4", "Big Buck Bunny - Example", preferTitle = true)
        assertEquals("Big Buck Bunny.mp4", name)
        assertEquals("Holiday.mp4", MediaSniffer.fileName("https://x.com/v/12345678.mp4", null, null, "Holiday", preferTitle = false))
    }

    @Test fun `real names are kept`() {
        assertEquals("report-2025.pdf", MediaSniffer.fileName("https://x.com/files/report-2025.pdf", null, null, "Some page", preferTitle = false))
        assertEquals("My Song.mp3", MediaSniffer.fileName("https://x.com/dl?id=1", "attachment; filename=\"My Song.mp3\"", null, "Page", preferTitle = true))
    }

    @Test fun `meaningless names and site suffixes`() {
        assertTrue(MediaSniffer.isMeaninglessName("bea995f437fbd351c502.mp4"))
        assertTrue(MediaSniffer.isMeaninglessName("video.mp4"))
        assertTrue(MediaSniffer.isMeaninglessName("1897263.mp4"))
        assertFalse(MediaSniffer.isMeaninglessName("holiday in goa.mp4"))
        assertEquals("Cats compilation", MediaSniffer.cleanTitle("Cats   compilation | YouTube", "https://www.youtube.com/watch?v=1"))
        assertEquals("A - B", MediaSniffer.cleanTitle("A - B", "https://news.org/x"))
    }

    // endregion

    // region Request types in filter rules

    @Test fun frameOnlyRuleDoesNotBlockTheSitesOwnFiles() {
        val b = AdBlocker.parse("||site.com^\$subdocument,~third-party\n||ads.net^\$script\n/banner/*\$image,~stylesheet")
        val css = "https://www.site.com/static/style.css"
        val js = "https://cdn.site.com/js/app.js"
        assertFalse(b.shouldBlock(css, "www.site.com", types = ResourceType.guess(css, "text/css,*/*;q=0.1")))
        assertFalse(b.shouldBlock(js, "www.site.com", types = ResourceType.guess(js, "*/*")))
        val frame = "https://www.site.com/embed/1"
        assertTrue(b.shouldBlock(frame, "www.site.com", types = ResourceType.guess(frame, "text/html,application/xhtml+xml")))
        // A host rule limited to scripts blocks its scripts, not its images.
        assertTrue(b.shouldBlock("https://ads.net/a.js", "www.site.com", types = ResourceType.guess("https://ads.net/a.js", "*/*")))
        assertFalse(b.shouldBlock("https://ads.net/a.png", "www.site.com", types = ResourceType.guess("https://ads.net/a.png", "image/webp,*/*")))
        assertTrue(b.shouldBlock("https://x.org/banner/1.png", null, types = setOf(ResourceType.Image)))
        // Unknown type keeps the old behaviour.
        assertTrue(b.shouldBlock(css, "www.site.com"))
    }

    @Test fun repairsBinExtensions() {
        assertEquals("mp4", MediaSniffer.extensionOf("https://cdn.site.com/get_file/1/abc/12345.mp4/?rnd=9"))
        assertNull(MediaSniffer.extensionOf("https://a.com/"))
        assertEquals("Clip.mp4", MediaSniffer.withRealExtension("Clip.bin", null, MediaKind.Video))
        assertEquals("Clip.webm", MediaSniffer.withRealExtension("Clip.bin", "video/webm", MediaKind.Video))
        assertEquals("Song.mp3", MediaSniffer.withRealExtension("Song", null, MediaKind.Audio))
        assertEquals("a.zip", MediaSniffer.withRealExtension("a.zip", "video/mp4", MediaKind.Video))
    }

    @Test fun guessesRequestTypes() {
        assertEquals(setOf(ResourceType.Stylesheet), ResourceType.guess("https://a.com/x.css?v=1", "*/*"))
        assertEquals(setOf(ResourceType.Image), ResourceType.guess("https://a.com/pic", "image/avif,image/webp,*/*"))
        assertEquals(setOf(ResourceType.Font), ResourceType.guess("https://a.com/f.woff2?ver=3", "*/*"))
        assertEquals(setOf(ResourceType.Document), ResourceType.guess("https://a.com/", "text/html", mainFrame = true))
        assertTrue(ResourceType.Xhr in ResourceType.guess("https://a.com/api/list", "*/*"))
    }

    // endregion

    // region Drag to reorder tabs

    @Test fun reorderMovesTabsAndKeepsGroupsTogether() {
        var s = TabsState(listOf("a", "b", "c", "d", "e").map { BrowserTab(it) }, "a")
        s = s.reorder("a", "c", after = true)
        assertEquals(listOf("b", "c", "a", "d", "e"), s.tabs.map { it.id })
        s = s.reorder("e", "b", after = false)
        assertEquals(listOf("e", "b", "c", "a", "d"), s.tabs.map { it.id })
        // Group c+a, then drop d before the group card: d stays outside, the group stays whole.
        s = s.createGroup("g", listOf("c", "a"))
        s = s.reorder("d", "g", after = false)
        assertEquals(listOf("e", "b", "d", "c", "a"), s.tabs.map { it.id })
        assertNull(s.tabs.first { it.id == "d" }.groupId)
        s = s.reorder("e", "g", after = true)
        assertEquals(listOf("b", "d", "c", "a", "e"), s.tabs.map { it.id })
        // Inside the group: reorder keeps membership.
        s = s.reorder("a", "c", after = false)
        assertEquals(listOf("b", "d", "a", "c", "e"), s.tabs.map { it.id })
        assertEquals("g", s.tabs.first { it.id == "a" }.groupId)
    }

    // endregion
}
