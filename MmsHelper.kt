package com.kulfsms.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telephony.SmsManager
import android.util.Base64
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Minimal WAP/MMS PDU encoder & decoder for carrier MMS (m-send-req / m-notification-ind / m-retrieve-conf).
 * Uses Android SmsManager.sendMultimediaMessage / downloadMultimediaMessage with FileProvider URIs.
 */
object MmsHelper {

    data class ParsedMms(
        val sender: String,
        val text: String,
        val imageDataUrl: String?
    )

    fun mmsCacheDir(context: Context): File {
        val dir = File(context.cacheDir, "mms")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun sendImageMms(
        context: Context,
        smsManager: SmsManager,
        recipient: String,
        text: String,
        imageDataUrl: String,
        msgId: String
    ): Boolean {
        return try {
            val commaIdx = imageDataUrl.indexOf(',')
            if (commaIdx < 0) return false
            val header = imageDataUrl.substring(0, commaIdx)
            val base64 = imageDataUrl.substring(commaIdx + 1)
            val imgBytes = Base64.decode(base64, Base64.DEFAULT)
            val mimeType = if (header.contains("png")) "image/png" else "image/jpeg"
            val ext = if (mimeType == "image/png") "png" else "jpg"

            val pduBytes = buildSendReqPdu(recipient, text, imgBytes, mimeType, "image.$ext", msgId)
            val pduFile = File(mmsCacheDir(context), "send_${msgId.hashCode()}.pdu")
            pduFile.writeBytes(pduBytes)

            val contentUri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                pduFile
            )

            val sentIntent = Intent(MainActivity.ACTION_MMS_SENT, null, context, SmsStatusReceiver::class.java).apply {
                putExtra("msg_id", msgId)
                putExtra("pdu_path", pduFile.absolutePath)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pendingIntent = PendingIntent.getBroadcast(context, msgId.hashCode(), sentIntent, flags)

            smsManager.sendMultimediaMessage(context, contentUri, null, null, pendingIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun extractContentLocation(notifPdu: ByteArray): String? {
        // Scan for Content-Location header (0x83) in m-notification-ind PDU
        var i = 0
        while (i < notifPdu.size - 1) {
            if ((notifPdu[i].toInt() and 0xFF) == 0x83) {
                val start = i + 1
                var end = start
                while (end < notifPdu.size && notifPdu[end].toInt() != 0x00) end++
                val url = String(notifPdu, start, end - start, StandardCharsets.US_ASCII)
                if (url.startsWith("http://") || url.startsWith("https://")) return url
            }
            i++
        }
        return null
    }

    fun parseRetrieveConf(pdu: ByteArray): ParsedMms {
        val rawStr = String(pdu, StandardCharsets.ISO_8859_1)
        // Best-effort extraction of sender (From header 0x89), image/jpeg or image/png bytes
        var sender = "MMS"
        val fromIdx = indexOfByte(pdu, 0x89)
        if (fromIdx >= 0) {
            var p = fromIdx + 1
            if (p < pdu.size) {
                // Skip length byte and address-present-token (0x80)
                if ((pdu[p].toInt() and 0xFF) < 0x80) p++
                if (p < pdu.size && (pdu[p].toInt() and 0xFF) == 0x80) p++
                var end = p
                while (end < pdu.size && pdu[end].toInt() != 0x00) end++
                val addr = String(pdu, p, end - p, StandardCharsets.US_ASCII)
                if (addr.isNotBlank()) sender = addr.replace("/TYPE=PLMN", "")
            }
        }

        // Locate JPEG (FF D8 FF) or PNG (89 50 4E 47) payload inside PDU
        var imgDataUrl: String? = null
        val jpegStart = indexOfBytes(pdu, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))
        if (jpegStart >= 0) {
            val jpegEnd = lastIndexOfBytes(pdu, byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
            if (jpegEnd > jpegStart) {
                val slice = pdu.copyOfRange(jpegStart, jpegEnd + 2)
                imgDataUrl = "data:image/jpeg;base64," + Base64.encodeToString(slice, Base64.NO_WRAP)
            }
        } else {
            val pngStart = indexOfBytes(pdu, byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
            if (pngStart >= 0) {
                val pngEnd = lastIndexOfBytes(pdu, byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte()))
                if (pngEnd > pngStart) {
                    val slice = pdu.copyOfRange(pngStart, pngEnd + 8)
                    imgDataUrl = "data:image/png;base64," + Base64.encodeToString(slice, Base64.NO_WRAP)
                }
            }
        }

        val text = if (imgDataUrl != null) "📷 MMS Photo" else rawStr.take(120).filter { it.code in 32..126 }.trim()
        return ParsedMms(sender, text.ifBlank { "MMS Message" }, imgDataUrl)
    }

    private fun buildSendReqPdu(
        recipient: String,
        text: String,
        imgBytes: ByteArray,
        imgMime: String,
        imgName: String,
        txId: String
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // X-Mms-Message-Type: m-send-req (0x80)
        out.write(0x8C); out.write(0x80)
        // X-Mms-Transaction-ID
        out.write(0x98); writeTextString(out, txId.take(24))
        // X-Mms-MMS-Version: 1.3 (0x93)
        out.write(0x8D); out.write(0x93)
        // From: insert-address-token (0x81)
        out.write(0x89); out.write(0x01); out.write(0x81)
        // To: recipient/TYPE=PLMN
        out.write(0x97); writeTextString(out, "$recipient/TYPE=PLMN")
        // Content-Type: application/vnd.wap.multipart.mixed (0xA3)
        out.write(0x84); out.write(0xA3)

        val partsCount = if (text.isNotBlank()) 2 else 1
        writeUintvar(out, partsCount)

        if (text.isNotBlank()) {
            val txtBytes = text.toByteArray(StandardCharsets.UTF_8)
            val txtCt = "text/plain".toByteArray(StandardCharsets.US_ASCII)
            writeUintvar(out, txtCt.size + 1)
            writeUintvar(out, txtBytes.size)
            out.write(txtCt); out.write(0x00)
            out.write(txtBytes)
        }

        // Image part
        val ctOut = ByteArrayOutputStream()
        ctOut.write(imgMime.toByteArray(StandardCharsets.US_ASCII))
        ctOut.write(0x00)
        // Name parameter (0x85)
        ctOut.write(0x85)
        ctOut.write(imgName.toByteArray(StandardCharsets.US_ASCII))
        ctOut.write(0x00)
        val imgHeader = ctOut.toByteArray()

        writeUintvar(out, imgHeader.size)
        writeUintvar(out, imgBytes.size)
        out.write(imgHeader)
        out.write(imgBytes)

        return out.toByteArray()
    }

    private fun writeTextString(out: ByteArrayOutputStream, s: String) {
        out.write(s.toByteArray(StandardCharsets.US_ASCII))
        out.write(0x00)
    }

    private fun writeUintvar(out: ByteArrayOutputStream, value: Int) {
        val buf = ByteArray(5)
        var v = value
        var count = 0
        buf[count++] = (v and 0x7F).toByte()
        v = v ushr 7
        while (v > 0) {
            buf[count++] = ((v and 0x7F) or 0x80).toByte()
            v = v ushr 7
        }
        for (i in count - 1 downTo 0) {
            out.write(buf[i].toInt())
        }
    }

    private fun indexOfByte(data: ByteArray, target: Int): Int {
        for (i in data.indices) {
            if ((data[i].toInt() and 0xFF) == target) return i
        }
        return -1
    }

    private fun indexOfBytes(data: ByteArray, pattern: ByteArray): Int {
        outer@ for (i in 0..data.size - pattern.size) {
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun lastIndexOfBytes(data: ByteArray, pattern: ByteArray): Int {
        outer@ for (i in data.size - pattern.size downTo 0) {
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
