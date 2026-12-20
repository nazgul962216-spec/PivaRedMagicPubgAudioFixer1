package com.piva.pubgaudiocalibrator

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

class MainActivity : AppCompatActivity() {

    private lateinit var audioManager: AudioManager
    private lateinit var tvUsbStatus: TextView
    private lateinit var tvDeviceDetails: TextView
    private lateinit var tvDspInfo: TextView
    private lateinit var tvDbLevel: TextView
    private lateinit var pbVuMeter: ProgressBar
    private lateinit var tvSignalAdvice: TextView
    private lateinit var btnToggleMonitor: Button
    private lateinit var btnRecordTest: Button
    private lateinit var tvTestStatus: TextView

    private var isMonitoring = false
    private var audioRecord: AudioRecord? = null
    private var preferredUsbDevice: AudioDeviceInfo? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sampleRate = 48000

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        tvUsbStatus = findViewById(R.id.tvUsbStatus)
        tvDeviceDetails = findViewById(R.id.tvDeviceDetails)
        tvDspInfo = findViewById(R.id.tvDspInfo)
        tvDbLevel = findViewById(R.id.tvDbLevel)
        pbVuMeter = findViewById(R.id.pbVuMeter)
        tvSignalAdvice = findViewById(R.id.tvSignalAdvice)
        btnToggleMonitor = findViewById(R.id.btnToggleMonitor)
        btnRecordTest = findViewById(R.id.btnRecordTest)
        tvTestStatus = findViewById(R.id.tvTestStatus)

        findViewById<Button>(R.id.btnStartGuard).setOnClickListener {
            startGuardService()
            scanAndRouteUsbAudio()
            Toast.makeText(this, "تم تفعيل حارس مسار PIVA USB في الخلفية", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnStopGuard).setOnClickListener {
            stopService(Intent(this, UsbRouteGuardService::class.java))
            Toast.makeText(this, "تم إيقاف حارس الخلفية", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnLaunchPubg).setOnClickListener {
            prepareAndLaunchPubg()
        }

        btnToggleMonitor.setOnClickListener {
            if (checkPermissions()) {
                if (isMonitoring) stopMonitoring() else startMonitoring()
            }
        }

        btnRecordTest.setOnClickListener {
            if (checkPermissions()) {
                runPubgFiveSecondTest()
            }
        }

        findViewById<Button>(R.id.btnOpenSoundSettings).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_SOUND_SETTINGS))
            } catch (_: Exception) {}
        }

        findViewById<Button>(R.id.btnOpenDevSettings).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "فعّل خيارات المطور أولاً من حول الجهاز", Toast.LENGTH_SHORT).show()
            }
        }

        audioManager.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                scanAndRouteUsbAudio()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                scanAndRouteUsbAudio()
            }
        }, mainHandler)

        checkPermissions()
        inspectHardwareDsp()
        scanAndRouteUsbAudio()
    }

    private fun checkPermissions(): Boolean {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        return if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 102)
            false
        } else {
            true
        }
    }

    private fun inspectHardwareDsp() {
        val agc = if (AutomaticGainControl.isAvailable()) "مفعل بالنظام" else "غير مفعل"
        val ns = if (NoiseSuppressor.isAvailable()) "مفعل بالنظام" else "غير مفعل"
        val aec = if (AcousticEchoCanceler.isAvailable()) "مفعل بالنظام" else "غير مفعل"
        tvDspInfo.text = "معالجات ريد ماجيك الصوتية — AGC: $agc | عزل NS: $ns | صدى AEC: $aec"
    }

    private fun startGuardService() {
        val svcIntent = Intent(this, UsbRouteGuardService::class.java)
        ContextCompat.startForegroundService(this, svcIntent)
    }

    private fun prepareAndLaunchPubg() {
        // 1. تحرير المايك تماماً حتى تستلمه ببجي بدون أي تعارض
        if (isMonitoring) {
            stopMonitoring()
        }

        // 2. تثبيت مسار USB وتشغيل خدمة الحراسة بالخلفية
        scanAndRouteUsbAudio()
        startGuardService()

        if (preferredUsbDevice == null) {
            Toast.makeText(
                this,
                "تنبيه: وصلة PIVA USB غير مكتشفة! اشبكها أولاً قبل تشغيل ببجي حتى لا يلتقط صوت المروحة.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        // 3. البحث عن نسخة ببجي المثبتة وتشغيلها مباشرة
        val pubgPackages = listOf(
            "com.tencent.ig",
            "com.pubg.krmobile",
            "com.pubg.imobile",
            "com.vng.pubgmobile"
        )
        var launchIntent: Intent? = null
        for (pkg in pubgPackages) {
            launchIntent = packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) break
        }

        if (launchIntent != null) {
            Toast.makeText(
                this,
                "تم تحرير المايك وتثبيت PIVA USB! جارٍ تشغيل PUBG Mobile...",
                Toast.LENGTH_SHORT
            ).show()
            startActivity(launchIntent)
        } else {
            Toast.makeText(
                this,
                "تم تثبيت مسار PIVA USB بنجاح! افتح PUBG Mobile من الشاشة الرئيسية الآن.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun scanAndRouteUsbAudio() {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        var usbMic: AudioDeviceInfo? = null
        val names = mutableListOf<String>()

        for (dev in inputs) {
            val typeName = when (dev.type) {
                AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset"
                AudioDeviceInfo.TYPE_USB_DEVICE -> "USB Audio Bridge"
                AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB Accessory"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "سماعة سلكية 3.5mm"
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> "مايك التابلت الداخلي"
                else -> "مدخل (${dev.type})"
            }
            names.add("${dev.productName} ($typeName)")

            if (dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                dev.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
            ) {
                usbMic = dev
            }
        }

        preferredUsbDevice = usbMic
        tvDeviceDetails.text = "المداخل المكتشفة: " + names.joinToString(" | ")

        if (usbMic != null) {
            tvUsbStatus.text = "متصل وجاهز لببجي: ${usbMic.productName} (USB Audio)"
            tvUsbStatus.setTextColor(Color.parseColor("#22C55E"))

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val targetComm = audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_DEVICE
                }
                if (targetComm != null) {
                    audioManager.setCommunicationDevice(targetComm)
                }
            }
        } else {
            tvUsbStatus.text = "تحذير: PIVA USB غير متصل! التابلت يسحب من المايك الداخلي/المروحة"
            tvUsbStatus.setTextColor(Color.parseColor("#EF4444"))
        }
    }

    private fun startMonitoring() {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return

        try {
            val rec = AudioRecord(
                MediaRecorder.AudioSource.UNPROCESSED,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
            preferredUsbDevice?.let { rec.preferredDevice = it }

            // محاولة تعطيل AGC المزدوج على جلسة الفحص إن وجد
            if (AutomaticGainControl.isAvailable()) {
                try {
                    AutomaticGainControl.create(rec.audioSessionId)?.enabled = false
                } catch (_: Exception) {}
            }

            rec.startRecording()
            audioRecord = rec
            isMonitoring = true
            btnToggleMonitor.text = "إيقاف الفحص وتحرير المايك لببجي"
            btnToggleMonitor.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))

            thread(start = true) {
                val buffer = ShortArray(minBuf)
                while (isMonitoring) {
                    val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
                    if (read > 0) {
                        var sumSq = 0.0
                        var peak = 0
                        for (i in 0 until read) {
                            val s = buffer[i].toInt()
                            sumSq += s * s
                            val a = abs(s)
                            if (a > peak) peak = a
                        }
                        val rms = sqrt(sumSq / read)
                        val db = if (rms > 1.0) 20.0 * log10(rms / 32768.0) else -90.0
                        val peakDb = if (peak > 1) 20.0 * log10(peak / 32768.0) else -90.0
                        val progress = ((db + 60.0) / 60.0 * 100.0).toInt().coerceIn(0, 100)

                        mainHandler.post {
                            tvDbLevel.text = String.format("المستوى: %.1f dBFS (الذروة: %.1f dB)", db, peakDb)
                            pbVuMeter.progress = progress

                            when {
                                peakDb > -3.0 -> {
                                    tvSignalAdvice.text = "تشويه (Clipping)! إشارة الكمبيوتر عالية وستكتمها ببجي. اخفض مخرج PIVA في ويندوز إلى 65%."
                                    tvSignalAdvice.setTextColor(Color.parseColor("#EF4444"))
                                }
                                db in -22.0..-6.0 -> {
                                    tvSignalAdvice.text = "نقاء مثالي لببجي! اضغط (تثبيت مسار PIVA وتشغيل PUBG Mobile الآن)."
                                    tvSignalAdvice.setTextColor(Color.parseColor("#22C55E"))
                                }
                                db < -42.0 -> {
                                    tvSignalAdvice.text = "الإشارة ضعيفة جداً. انقر على مايك الكمبيوتر للتأكد أن المكسر يرسل إلى USB Audio."
                                    tvSignalAdvice.setTextColor(Color.parseColor("#FACC15"))
                                }
                                else -> {
                                    tvSignalAdvice.text = "الإشارة جيدة — تحدث بصوت حماسي لاختبار عدم تجاوز -3 dB."
                                    tvSignalAdvice.setTextColor(Color.parseColor("#CBD5E1"))
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: SecurityException) {
            Toast.makeText(this, "يرجى السماح بصلاحية المايكروفون", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopMonitoring() {
        isMonitoring = false
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null
        btnToggleMonitor.text = "بدء فحص الإشارة الخام (Unprocessed)"
        btnToggleMonitor.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0D9488"))
    }

    private fun runPubgFiveSecondTest() {
        if (isMonitoring) stopMonitoring()

        btnRecordTest.isEnabled = false
        tvTestStatus.text = "جارٍ التسجيل لمدة 5 ثوانٍ عبر مسار المحادثة (VOICE_COMMUNICATION)..."

        thread(start = true) {
            val totalSamples = sampleRate * 5
            val recorded = ShortArray(totalSamples)
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )

            try {
                val rec = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                preferredUsbDevice?.let { rec.preferredDevice = it }
                rec.startRecording()

                var offset = 0
                while (offset < totalSamples) {
                    val toRead = minOf(minBuf, totalSamples - offset)
                    val read = rec.read(recorded, offset, toRead)
                    if (read <= 0) break
                    offset += read
                }
                rec.stop()
                rec.release()

                mainHandler.post {
                    tvTestStatus.text = "جارٍ إسماعك النتيجة الفعلية كما تصل لمحادثة ببجي..."
                }

                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                track.play()
                track.write(recorded, 0, offset)
                track.stop()
                track.release()

                mainHandler.post {
                    tvTestStatus.text = "انتهى الاختبار وتم تحرير المايك بالكامل! اضغط زر تشغيل PUBG الأخضر."
                    btnRecordTest.isEnabled = true
                }
            } catch (e: Exception) {
                mainHandler.post {
                    tvTestStatus.text = "تعذر إتمام التسجيل: ${e.localizedMessage}"
                    btnRecordTest.isEnabled = true
                }
            }
        }
    }

    override fun onDestroy() {
        stopMonitoring()
        super.onDestroy()
    }
}
