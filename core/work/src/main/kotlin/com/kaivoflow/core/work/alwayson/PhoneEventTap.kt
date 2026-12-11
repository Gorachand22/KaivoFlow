package com.kaivoflow.core.work.alwayson

import java.util.concurrent.CopyOnWriteArrayList

/**
 * A read-only tap on the phone events the Engine already receives (notifications and SMS), for other parts of the app
 * — the RPA studio's triggers — so they don't need a second notification listener or SMS receiver. Listeners see every
 * event before the Engine's own pre-filter and can't change what the Engine does. A listener that throws is ignored.
 */
object PhoneEventTap {
    fun interface NotificationListener { fun onNotification(app: String, title: String, text: String, postedAt: Long, ongoing: Boolean) }
    fun interface SmsListener { fun onSms(sender: String, body: String, receivedAt: Long) }

    private val notificationListeners = CopyOnWriteArrayList<NotificationListener>()
    private val smsListeners = CopyOnWriteArrayList<SmsListener>()

    fun addNotificationListener(l: NotificationListener) { notificationListeners.addIfAbsent(l) }
    fun addSmsListener(l: SmsListener) { smsListeners.addIfAbsent(l) }

    internal fun notification(app: String, title: CharSequence?, text: CharSequence?, postedAt: Long, ongoing: Boolean) =
        notificationListeners.forEach { runCatching { it.onNotification(app, title?.toString().orEmpty(), text?.toString().orEmpty(), postedAt, ongoing) } }

    internal fun sms(sender: String, body: String, receivedAt: Long) = smsListeners.forEach { runCatching { it.onSms(sender, body, receivedAt) } }
}
