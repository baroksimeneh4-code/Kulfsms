package com.kulfsms.app

import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.Telephony

class SmsReceiver : BroadcastReceiver() {

    companion object {
        var onSmsReceivedListener: ((sender: String, body: String, timestamp: Long) -> Unit)? = null
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Telephony.Sms.Intents.SMS_DELIVER_ACTION &&
            action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val grouped = linkedMapOf<String, StringBuilder>()
        var latestTimestamp = System.currentTimeMillis()

        for (sms in messages) {
            val sender = sms.displayOriginatingAddress ?: sms.originatingAddress ?: "Unknown"
            val body = sms.displayMessageBody ?: sms.messageBody ?: ""
            latestTimestamp = sms.timestampMillis
            grouped.getOrPut(sender) { StringBuilder() }.append(body)
        }

        for ((sender, bodyBuilder) in grouped) {
            val bodyStr = bodyBuilder.toString()
            if (action == Telephony.Sms.Intents.SMS_DELIVER_ACTION) {
                try {
                    val values = ContentValues().apply {
                        put(Telephony.Sms.ADDRESS, sender)
                        put(Telephony.Sms.BODY, bodyStr)
                        put(Telephony.Sms.DATE, latestTimestamp)
                        put(Telephony.Sms.READ, 0)
                    }
                    context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
                } catch (_: Exception) { }
            }
            onSmsReceivedListener?.invoke(sender, bodyStr, latestTimestamp)
        }
    }
}
