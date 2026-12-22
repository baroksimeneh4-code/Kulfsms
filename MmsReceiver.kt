package com.kulfsms.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.FileProvider
import java.io.File

class MmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "android.provider.Telephony.WAP_PUSH_DELIVER") return
        val pduData = intent.getByteArrayExtra("data") ?: return
        val contentLocation = MmsHelper.extractContentLocation(pduData) ?: return

        try {
            val outFile = File(MmsHelper.mmsCacheDir(context), "recv_${System.currentTimeMillis()}.pdu")
            outFile.createNewFile()
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )

            val doneIntent = Intent(MainActivity.ACTION_MMS_DOWNLOADED, null, context, SmsStatusReceiver::class.java).apply {
                putExtra("pdu_path", outFile.absolutePath)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                outFile.name.hashCode(),
                doneIntent,
                flags
            )

            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            smsManager.downloadMultimediaMessage(context, contentLocation, contentUri, null, pendingIntent)
        } catch (_: Exception) { }
    }
}
