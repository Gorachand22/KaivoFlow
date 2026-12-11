package com.kaivoflow.core.work

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Questions waiting for a tap. A Run that asked holds the deferred; the receiver completes it. */
internal object PhoneQuestions {
    private val open = ConcurrentHashMap<String, CompletableDeferred<String>>()

    fun open(): Pair<String, CompletableDeferred<String>> {
        val id = UUID.randomUUID().toString()
        val d = CompletableDeferred<String>()
        open[id] = d
        return id to d
    }

    fun answer(id: String, value: String): Boolean = open[id]?.complete(value) == true

    fun close(id: String) { open.remove(id) }
}

/** Receives a tap on an answer button. A tap after the question timed out (or after the app restarted) does nothing. */
class PhoneQuestionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val answer = intent.getStringExtra(EXTRA_ANSWER) ?: return
        PhoneQuestions.answer(id, answer)
        val n = intent.getIntExtra(EXTRA_NOTIFICATION, 0)
        if (n != 0) context.getSystemService(NotificationManager::class.java)?.cancel(n)
    }

    companion object {
        const val ACTION = "com.kaivoflow.ASK_ANSWER"
        const val EXTRA_ID = "id"
        const val EXTRA_ANSWER = "answer"
        const val EXTRA_NOTIFICATION = "notification"
    }
}
