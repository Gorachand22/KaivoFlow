package com.kaivoflow.core.browser

import kotlinx.serialization.Serializable

/** One saved sign-in. Stored only encrypted on the device; never sent anywhere. */
@Serializable
data class SavedLogin(
    val id: String,
    val host: String,
    val username: String,
    val password: String,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val lastUsedAt: Long = 0,
    val timesUsed: Int = 0,
    val note: String = "",
    /** Two-step sign-in: an otpauth:// link or base32 secret (see [Totp]). Empty when none. */
    val totp: String = "",
)

/** What to ask the person after they sign in somewhere. */
enum class LoginOffer { Save, Update }

/** Rules for the password vault: matching sites, saving, updating. Pure, so every rule is unit-tested. */
object LoginVault {

    /** Logins for [host]: exact host first, then other subdomains of the same site, most used first. */
    fun forHost(logins: List<SavedLogin>, host: String?): List<SavedLogin> {
        if (host.isNullOrBlank()) return emptyList()
        val h = SiteRules.normalize(host)
        val base = AdBlocker.baseDomain(h)
        return logins.filter { SiteRules.normalize(it.host) == h || AdBlocker.baseDomain(SiteRules.normalize(it.host)) == base }
            .sortedWith(compareBy<SavedLogin>({ if (SiteRules.normalize(it.host) == h) 0 else 1 }, { -it.lastUsedAt }, { -it.timesUsed }))
    }

    /** Null when nothing needs asking (empty password, already saved, or the site is on the never list). */
    fun offerFor(logins: List<SavedLogin>, host: String, username: String, password: String, never: Set<String>): LoginOffer? {
        if (password.isBlank() || host.isBlank()) return null
        if (AdBlocker.isListed(host, never)) return null
        val same = logins.firstOrNull { matchesAccount(it, host, username) } ?: return LoginOffer.Save
        return if (same.password == password) null else LoginOffer.Update
    }

    /** Saves or updates the account; returns the new list. */
    fun save(logins: List<SavedLogin>, host: String, username: String, password: String, now: Long, newId: () -> String): List<SavedLogin> {
        val h = SiteRules.normalize(host)
        val existing = logins.firstOrNull { matchesAccount(it, h, username) }
        return if (existing != null) logins.map { if (it.id == existing.id) it.copy(password = password, updatedAt = now) else it }
        else logins + SavedLogin(newId(), h, username.trim(), password, createdAt = now, updatedAt = now)
    }

    fun markUsed(logins: List<SavedLogin>, id: String, now: Long): List<SavedLogin> =
        logins.map { if (it.id == id) it.copy(lastUsedAt = now, timesUsed = it.timesUsed + 1) else it }

    fun search(logins: List<SavedLogin>, query: String): List<SavedLogin> {
        val q = query.trim()
        val sorted = logins.sortedWith(compareBy({ it.host }, { it.username.lowercase() }))
        return if (q.isEmpty()) sorted else sorted.filter { it.host.contains(q, true) || it.username.contains(q, true) }
    }

    /** Several sites using one password is worth a warning. Returns ids of logins that share their password. */
    fun reused(logins: List<SavedLogin>): Set<String> =
        logins.groupBy { it.password }.filter { (pw, list) -> pw.isNotEmpty() && list.map { AdBlocker.baseDomain(it.host) }.distinct().size > 1 }
            .values.flatten().map { it.id }.toSet()

    /** A rough strength label for the list: Weak, Fair or Strong. */
    fun strength(password: String): String {
        var score = 0
        if (password.length >= 8) score++
        if (password.length >= 12) score++
        if (password.any(Char::isUpperCase) && password.any(Char::isLowerCase)) score++
        if (password.any(Char::isDigit)) score++
        if (password.any { !it.isLetterOrDigit() }) score++
        return when { score <= 2 -> "Weak"; score <= 3 -> "Fair"; else -> "Strong" }
    }

    /** A random password for sign-up forms: letters, digits and symbols, no look-alike characters. */
    fun generate(length: Int = 16, random: java.util.Random = java.security.SecureRandom()): String {
        val sets = listOf("abcdefghijkmnpqrstuvwxyz", "ABCDEFGHJKLMNPQRSTUVWXYZ", "23456789", "!@#\$%^&*-_=+?")
        val all = sets.joinToString("")
        val chars = MutableList(length.coerceIn(8, 64)) { all[random.nextInt(all.length)] }
        sets.forEachIndexed { i, set -> chars[i] = set[random.nextInt(set.length)] }
        chars.shuffle(random)
        return chars.joinToString("")
    }

    private fun matchesAccount(l: SavedLogin, host: String, username: String) =
        SiteRules.normalize(l.host) == SiteRules.normalize(host) && l.username.trim().equals(username.trim(), ignoreCase = true)
}

/** Import and export in the CSV layout Chrome, Edge, Brave and most password managers use. */
object PasswordCsv {
    data class Row(val url: String, val username: String, val password: String, val note: String = "", val totp: String = "")

    fun parse(text: String): List<Row> {
        val records = records(text.removePrefix("﻿"))
        if (records.isEmpty()) return emptyList()
        val header = records.first().map { it.trim().lowercase() }
        val hasHeader = header.any { it == "password" || it == "login_password" }
        val url = if (hasHeader) header.indexOfFirst { it == "url" || it == "website" || it == "login_uri" || it == "origin" } else 0
        val user = if (hasHeader) header.indexOfFirst { it == "username" || it == "login" || it == "login_username" || it == "user" } else 1
        val pass = if (hasHeader) header.indexOfFirst { it == "password" || it == "login_password" } else 2
        val note = if (hasHeader) header.indexOfFirst { it == "note" || it == "notes" || it == "extra" } else -1
        // Bitwarden (login_totp), 1Password / Proton (otpauth, one-time password), KeePassXC (totp).
        val totp = if (hasHeader) header.indexOfFirst { it == "totp" || it == "login_totp" || it == "otpauth" || it == "one-time password" || it == "otp" } else -1
        return records.drop(if (hasHeader) 1 else 0).mapNotNull { r ->
            val p = r.getOrNull(pass)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val u = r.getOrNull(url).orEmpty().trim()
            if (u.isEmpty()) return@mapNotNull null
            Row(u, r.getOrNull(user).orEmpty(), p, if (note >= 0) r.getOrNull(note).orEmpty() else "", if (totp >= 0) r.getOrNull(totp).orEmpty().trim().takeIf { Totp.parse(it) != null }.orEmpty() else "")
        }
    }

    fun format(logins: List<SavedLogin>): String = buildString {
        append("name,url,username,password,note,totp\n")
        logins.sortedBy { it.host }.forEach { l ->
            append(listOf(l.host, "https://${l.host}/", l.username, l.password, l.note, l.totp).joinToString(",") { quote(it) }).append('\n')
        }
    }

    private fun quote(s: String): String = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    /** RFC 4180 records: quoted fields may hold commas, quotes ("") and line breaks. */
    private fun records(text: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') { if (i + 1 < text.length && text[i + 1] == '"') { field.append('"'); i++ } else quoted = false }
                else field.append(c)
            } else when (c) {
                '"' -> quoted = true
                ',' -> { row.add(field.toString()); field.clear() }
                '\r' -> Unit
                '\n' -> { row.add(field.toString()); field.clear(); if (row.any { it.isNotEmpty() }) out.add(row); row = mutableListOf() }
                else -> field.append(c)
            }
            i++
        }
        row.add(field.toString())
        if (row.any { it.isNotEmpty() }) out.add(row)
        return out
    }
}
