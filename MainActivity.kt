package com.kulfsms.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        const val ACTION_SMS_SENT = "com.kulfsms.app.SMS_SENT"
        const val ACTION_SMS_DELIVERED = "com.kulfsms.app.SMS_DELIVERED"
        const val ACTION_MMS_SENT = "com.kulfsms.app.MMS_SENT"
        const val ACTION_MMS_DOWNLOADED = "com.kulfsms.app.MMS_DOWNLOADED"
    }

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val requiredPermissions = arrayOf(
        Manifest.permission.SEND_SMS,
        Manifest.permission.RECEIVE_SMS,
        Manifest.permission.READ_SMS,
        Manifest.permission.READ_PHONE_STATE
    )

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val granted = hasAllSmsPermissions()
        runOnUiThread {
            webView.evaluateJavascript(
                "window.onSmsPermissionResult && window.onSmsPermissionResult($granted);",
                null
            )
        }
    }

    private val defaultSmsRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { _ -> }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val results: Array<Uri>? = when {
            result.resultCode != RESULT_OK || data == null -> null
            data.data != null -> arrayOf(data.data!!)
            data.clipData != null -> Array(data.clipData!!.itemCount) { i ->
                data.clipData!!.getItemAt(i).uri
            }
            else -> null
        }
        filePathCallback?.onReceiveValue(results)
        filePathCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webview)
        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.mediaPlaybackRequiresUserGesture = false

        webView.addJavascriptInterface(AndroidSmsBridge(this), "AndroidSMS")

        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                val intent = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                return try {
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: Exception) {
                    filePathCallback = null
                    false
                }
            }
        }

        SmsReceiver.onSmsReceivedListener = { sender, body, timestamp ->
            val safeSender = JSONObject.quote(sender)
            val safeBody = JSONObject.quote(body)
            runOnUiThread {
                webView.evaluateJavascript(
                    "window.onNativeSmsReceived && window.onNativeSmsReceived($safeSender, $safeBody, $timestamp);",
                    null
                )
            }
        }

        SmsStatusReceiver.onStatusListener = { msgId, status ->
            val safeId = JSONObject.quote(msgId)
            val safeStatus = JSONObject.quote(status)
            val timeStr = JSONObject.quote(SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()))
            runOnUiThread {
                webView.evaluateJavascript(
                    "window.onSmsDeliveryStatus && window.onSmsDeliveryStatus($safeId, $safeStatus, $timeStr);",
                    null
                )
            }
        }

        SmsStatusReceiver.onMmsDownloadedListener = { sender, text, imageDataUrl, timestamp ->
            val safeSender = JSONObject.quote(sender)
            val safeText = JSONObject.quote(text)
            val safeImg = if (imageDataUrl != null) JSONObject.quote(imageDataUrl) else "null"
            runOnUiThread {
                webView.evaluateJavascript(
                    "window.onNativeMmsReceived && window.onNativeMmsReceived($safeSender, $safeText, $safeImg, $timestamp);",
                    null
                )
            }
        }

        webView.loadUrl("file:///android_asset/KulfSMS.html")

        if (!hasAllSmsPermissions()) {
            permissionLauncher.launch(requiredPermissions)
        }
        requestDefaultSmsAppIfNeeded()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    override fun onDestroy() {
        SmsReceiver.onSmsReceivedListener = null
        SmsStatusReceiver.onStatusListener = null
        SmsStatusReceiver.onMmsDownloadedListener = null
        super.onDestroy()
    }

    private fun isDefaultSmsApp(): Boolean =
        Telephony.Sms.getDefaultSmsPackage(this) == packageName

    private fun requestDefaultSmsAppIfNeeded() {
        if (isDefaultSmsApp()) return
        runOnUiThread {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val roleManager = getSystemService(RoleManager::class.java)
                if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                    val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
                    defaultSmsRoleLauncher.launch(intent)
                    return@runOnUiThread
                }
            }
            @Suppress("DEPRECATION")
            val intent = Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, packageName)
            }
            try {
                defaultSmsRoleLauncher.launch(intent)
            } catch (_: Exception) { }
        }
    }

    private fun hasAllSmsPermissions(): Boolean {
        return requiredPermissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    inner class AndroidSmsBridge(private val context: Context) {

        @JavascriptInterface
        fun hasSmsPermissions(): Boolean = hasAllSmsPermissions()

        @JavascriptInterface
        fun isDefaultSms(): Boolean = isDefaultSmsApp()

        @JavascriptInterface
        fun requestSmsPermissions() {
            runOnUiThread {
                permissionLauncher.launch(requiredPermissions)
            }
        }

        @JavascriptInterface
        fun requestDefaultSmsRole() {
            requestDefaultSmsAppIfNeeded()
        }

        @JavascriptInterface
        fun sendMms(phone: String, text: String, imageDataUrl: String, simSlot: Int, msgId: String): Boolean {
            if (!hasAllSmsPermissions()) return false
            if (phone.isBlank() || imageDataUrl.isBlank()) return false
            val smsManager = getSmsManagerForSlot(simSlot)
            return MmsHelper.sendImageMms(context, smsManager, phone, text, imageDataUrl, msgId)
        }

        @JavascriptInterface
        fun sendSms(phone: String, message: String, simSlot: Int): Boolean =
            sendSmsWithId(phone, message, simSlot, "m-${System.currentTimeMillis()}")

        @JavascriptInterface
        fun sendSmsWithId(phone: String, message: String, simSlot: Int, msgId: String): Boolean {
            if (!hasAllSmsPermissions()) return false
            if (phone.isBlank() || message.isBlank()) return false

            return try {
                val smsManager = getSmsManagerForSlot(simSlot)
                val parts = smsManager.divideMessage(message)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

                val sentIntents = ArrayList<PendingIntent>(parts.size)
                val deliveryIntents = ArrayList<PendingIntent>(parts.size)
                for (i in parts.indices) {
                    val sentIntent = Intent(ACTION_SMS_SENT, null, context, SmsStatusReceiver::class.java).apply {
                        putExtra("msg_id", msgId)
                        putExtra("part", i)
                    }
                    val delIntent = Intent(ACTION_SMS_DELIVERED, null, context, SmsStatusReceiver::class.java).apply {
                        putExtra("msg_id", msgId)
                        putExtra("part", i)
                    }
                    sentIntents.add(PendingIntent.getBroadcast(context, msgId.hashCode() + i, sentIntent, flags))
                    deliveryIntents.add(PendingIntent.getBroadcast(context, (msgId + "_d").hashCode() + i, delIntent, flags))
                }

                if (parts.size > 1) {
                    smsManager.sendMultipartTextMessage(phone, null, parts, sentIntents, deliveryIntents)
                } else {
                    smsManager.sendTextMessage(phone, null, message, sentIntents[0], deliveryIntents[0])
                }

                if (isDefaultSmsApp()) {
                    try {
                        val values = ContentValues().apply {
                            put(Telephony.Sms.ADDRESS, phone)
                            put(Telephony.Sms.BODY, message)
                            put(Telephony.Sms.DATE, System.currentTimeMillis())
                            put(Telephony.Sms.READ, 1)
                        }
                        context.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, values)
                    } catch (_: Exception) { }
                }
                true
            } catch (e: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun getAvailableSims(): String {
            val arr = JSONArray()
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                return arr.toString()
            }
            return try {
                val subManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
                val list = subManager.activeSubscriptionInfoList ?: emptyList()
                for (info in list) {
                    val obj = JSONObject()
                    obj.put("slot", info.simSlotIndex)
                    obj.put("subId", info.subscriptionId)
                    obj.put("carrier", info.carrierName?.toString() ?: "SIM ${info.simSlotIndex + 1}")
                    arr.put(obj)
                }
                arr.toString()
            } catch (e: Exception) {
                arr.toString()
            }
        }

        private fun getSmsManagerForSlot(simSlot: Int): SmsManager {
            val defaultManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }

            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                return defaultManager
            }

            return try {
                val subManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
                val info = subManager.activeSubscriptionInfoList?.find { it.simSlotIndex == simSlot }
                if (info != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        defaultManager.createForSubscriptionId(info.subscriptionId)
                    } else {
                        @Suppress("DEPRECATION")
                        SmsManager.getSmsManagerForSubscriptionId(info.subscriptionId)
                    }
                } else {
                    defaultManager
                }
            } catch (e: Exception) {
                defaultManager
            }
        }
    }
}
