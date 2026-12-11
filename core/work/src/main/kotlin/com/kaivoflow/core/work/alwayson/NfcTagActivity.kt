package com.kaivoflow.core.work.alwayson

import android.app.Activity
import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import com.kaivoflow.core.engine.alwayson.PhoneEventSparks
import com.kaivoflow.core.work.ReceiverEntryPoints
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Invisible entry for "NFC tag scanned": Android starts it when the phone touches a tag, it hands the tag (id, technologies
 * and any text or link written on it) to the Spark Inbox and closes at once. Nothing is shown and nothing else is read.
 */
class NfcTagActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
        finish()
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        val tag: Tag = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
        }) ?: return
        val id = tag.id?.joinToString("") { "%02X".format(it) }.orEmpty()
        if (id.isEmpty()) return
        val payload = mapOf(
            "tagId" to id,
            "techs" to tag.techList.map { it.substringAfterLast('.') },
            "text" to ndefText(intent),
        )
        val events = ReceiverEntryPoints.of(applicationContext).deviceEvents()
        // The Inbox write is one small database row; it runs off the main thread and never blocks longer than 3 seconds.
        Thread {
            runBlocking { withTimeoutOrNull(3_000) { events.phone(PhoneEventSparks.NFC, payload, "$id:${System.currentTimeMillis() / 2000}") } }
        }.start()
    }

    /** The first text or link record written on the tag, if any. */
    private fun ndefText(intent: Intent): String? {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, NdefMessage::class.java)?.toList()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)?.mapNotNull { it as? NdefMessage }
        } ?: return null
        val record = raw.firstOrNull()?.records?.firstOrNull() ?: return null
        return runCatching {
            when {
                record.tnf == NdefRecord.TNF_WELL_KNOWN && record.type.contentEquals(NdefRecord.RTD_TEXT) -> {
                    val p = record.payload
                    val langLength = p[0].toInt() and 0x3F
                    String(p, 1 + langLength, p.size - 1 - langLength, Charsets.UTF_8)
                }
                else -> record.toUri()?.toString()
            }
        }.getOrNull()
    }
}
