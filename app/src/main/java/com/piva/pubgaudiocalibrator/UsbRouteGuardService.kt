package com.piva.pubgaudiocalibrator

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * خدمة خلفية خفيفة تعمل أثناء تشغيل PUBG Mobile دون حجز المايكروفون (لا تستخدم AudioRecord).
 * مهمتها مراقبة استقرار اتصال PIVA DS7 Pro وإعادة تثبيت توجيه المحادثة على USB Audio
 * إذا حاول نظام ريد ماجيك التحويل إلى المايك الداخلي أو السبيكر.
 */
class UsbRouteGuardService : Service() {

    companion object {
        const val CHANNEL_ID = "piva_usb_guard_channel"
        const val NOTIF_ID = 707
    }

    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            enforceUsbCommunicationRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            val usbRemoved = removedDevices?.any { isUsbAudioDevice(it) } == true
            if (usbRemoved) {
                vibrateWarning()
            }
            enforceUsbCommunicationRoute()
        }
    }

    private var commListener: Any? = null

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannel()

        startForeground(NOTIF_ID, buildNotification("جارٍ تثبيت مسار PIVA USB Audio لببجي..."))

        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
                if (device == null || !isUsbAudioDevice(device)) {
                    // إعادة طلب التوجيه إلى USB فوراً إذا توفرت الوصلة
                    mainHandler.postDelayed({ enforceUsbCommunicationRoute() }, 150)
                } else {
                    updateNotification("نشط لببجي: ${device.productName} (USB Audio مثبت)")
                }
            }
            commListener = listener
            audioManager.addOnCommunicationDeviceChangedListener(
                ContextCompat.getMainExecutor(this),
                listener
            )
        }

        enforceUsbCommunicationRoute()
    }

    private fun isUsbAudioDevice(dev: AudioDeviceInfo): Boolean {
        return dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                dev.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
    }

    private fun enforceUsbCommunicationRoute() {
        // منع السبيكر أو البلوتوث SCO من خطف مسار صوت ببجي
        try {
            if (audioManager.isSpeakerphoneOn) {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
            }
            if (audioManager.isMicrophoneMute) {
                audioManager.isMicrophoneMute = false
            }
        } catch (_: Exception) {}

        val usbInput = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { isUsbAudioDevice(it) }

        if (usbInput != null) {
            var locked = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val targetComm = audioManager.availableCommunicationDevices
                    .firstOrNull { isUsbAudioDevice(it) }
                if (targetComm != null) {
                    locked = audioManager.setCommunicationDevice(targetComm)
                }
            }
            val statusMsg = if (locked) {
                "مثبت ونشط: ${usbInput.productName} (محمي من التحول لمايك المروحة)"
            } else {
                "متصل: ${usbInput.productName} (جاهز لالتقاط ببجي عبر USB)"
            }
            updateNotification(statusMsg)
        } else {
            updateNotification("تنبيه: فصلت وصلة PIVA USB! التابلت يستخدم المايك الداخلي الآن")
        }
    }

    private fun vibrateWarning() {
        try {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib?.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {}
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "حارس مسار PIVA USB لببجي",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "يبقي توجيه صوت المحادثة مثبتاً على PIVA DS7 Pro أثناء اللعب"
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("حارس صوت PIVA لريد ماجيك")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        notificationManager.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = commListener as? AudioManager.OnCommunicationDeviceChangedListener
            if (listener != null) {
                try {
                    audioManager. removeOnCommunicationDeviceChangedListener(listener)
                } catch (_: Exception) {}
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
