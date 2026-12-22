package com.kulfsms.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

class SmsStatusReceiver : BroadcastReceiver() {

    companion object {
        var onStatusListener: ((msgId: String, status: String) -> Unit)? = null
        var onMmsDownloadedListener: ((sender: String, text: String, imageDataUrl: String?, timestamp: Long) -> Unit)? = null
    }

    override fun onReceive(context: Context, intent: Intent) {
        val msgId = intent.getStringExtra("msg_id")
        when (intent.action) {
            MainActivity.ACTION_SMS_SENT -> {
                if (msgId != null) {
                    onStatusListener?.invoke(msgId, if (resultCode == Activity.RESULT_OK) "sent" else "failed")
                }
            }
            MainActivity.ACTION_SMS_DELIVERED -> {
                if (msgId != null && resultCode == Activity.RESULT_OK) {
                    onStatusListener?.invoke(msgId, "delivered")
                }
            }
            MainActivity.ACTION_MMS_SENT -> {
                intent.getStringExtra("pdu_path")?.let { path ->
                    try { File(path).delete() } catch (_: Exception) { }
                }
                if (msgId != null) {
                    onStatusListener?.invoke(msgId, if (resultCode == Activity.RESULT_OK) "sent" else "failed")
                }
            }
            MainActivity.ACTION_MMS_DOWNLOADED -> {
                val path = intent.getStringExtra("pdu_path") ?: return
                val file = File(path)
                if (resultCode == Activity.RESULT_OK && file.exists()) {
                    try {
                        val parsed = MmsHelper.parseRetrieveConf(file.readBytes())
                        onMmsDownloadedListener?.invoke(
                            parsed.sender,
                            parsed.text,
                            parsed.imageDataUrl,
                            System.currentTimeMillis()
                        )
                    } catch (_: Exception) { }
                }
                try { file.delete() } catch (_: Exception) { }
            }
        }
    }
}
