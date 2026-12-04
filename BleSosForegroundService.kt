package com.guidepulse.smartcane.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.guidepulse.smartcane.MainActivity
import com.guidepulse.smartcane.data.CanePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

class BleSosForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.guidepulse.smartcane.ACTION_START"
        const val ACTION_STOP = "com.guidepulse.smartcane.ACTION_STOP"
        const val BROADCAST_STATUS = "com.guidepulse.smartcane.BROADCAST_STATUS"
        const val EXTRA_STATUS_TEXT = "status_text"

        private const val CHANNEL_GUARDIAN = "guidepulse_guardian"
        private const val CHANNEL_SOS_ALERT = "guidepulse_sos_alert"
        private const val NOTIF_ID_GUARDIAN = 1001
        private const val NOTIF_ID_SOS = 2002
        private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var bluetoothGatt: BluetoothGatt? = null
    private var tts: TextToSpeech? = null
    private var lastSosHandledAt = 0L
    private var currentStatusText = "準備連線 ESP32..."

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        tts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.TRADITIONAL_CHINESE
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            CanePrefs.setServiceEnabled(this, false)
            disconnectGatt()
            updateStatus("背景守護已停止")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        CanePrefs.setServiceEnabled(this, true)
        startForegroundCompat("背景監聽 ESP32 藍牙訊號中...")
        connectToSavedEsp32()
        return START_STICKY
    }

    override fun onDestroy() {
        disconnectGatt()
        tts?.stop()
        tts?.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(contentText: String) {
        val notification = buildGuardianNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var types = 0
            if (hasBluetoothConnectPermission()) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            if (LocationHelper.hasFineOrCoarseLocation(this)) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            if (types != 0) {
                startForeground(NOTIF_ID_GUARDIAN, notification, types)
            } else {
                startForeground(NOTIF_ID_GUARDIAN, notification)
            }
        } else {
            startForeground(NOTIF_ID_GUARDIAN, notification)
        }
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    private fun connectToSavedEsp32() {
        val address = CanePrefs.getDeviceAddress(this)
        if (address.isNullOrBlank()) {
            updateStatus("尚未綁定 ESP32，請先在 App 內掃描選擇裝置")
            return
        }
        if (!hasBluetoothConnectPermission()) {
            updateStatus("缺少藍牙連線權限，請開啟 App 授權")
            return
        }

        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            updateStatus("手機藍牙未開啟，等待藍牙開啟後重連...")
            return
        }

        disconnectGatt()
        val device = adapter.getRemoteDevice(address)
        val deviceLabel = CanePrefs.getDeviceName(this) ?: address
        updateStatus("正在背景連線至 $deviceLabel（支援自動重連）...")

        // autoConnect = true：即使距離暫時過遠斷線，ESP32 靠近時系統會在背景自動連回
        bluetoothGatt = device.connectGatt(
            this,
            true,
            gattCallback,
            android.bluetooth.BluetoothDevice.TRANSPORT_LE
        )
    }

    @SuppressLint("MissingPermission")
    private fun disconnectGatt() {
        bluetoothGatt?.let { gatt ->
            try {
                gatt.disconnect()
                gatt.close()
            } catch (_: Exception) {
            }
        }
        bluetoothGatt = null
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val deviceLabel = CanePrefs.getDeviceName(this@BleSosForegroundService) ?: gatt.device.address
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                updateStatus("已連線 $deviceLabel，正在訂閱 SOS 通知...")
                CanePrefs.appendLog(this@BleSosForegroundService, "BLE 已連線：$deviceLabel")
                gatt.requestMtu(128)
                gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                updateStatus("與 $deviceLabel 斷線，背景等待自動重連中...")
                CanePrefs.appendLog(this@BleSosForegroundService, "BLE 已斷線，等待自動重連")
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            // 僅確保加大封包緩衝，不阻塞服務探索
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                updateStatus("藍牙服務探索失敗 ($status)")
                return
            }

            val targetServiceUuid = safeUuid(CanePrefs.getServiceUuid(this@BleSosForegroundService))
            val targetCharUuid = safeUuid(CanePrefs.getSosCharUuid(this@BleSosForegroundService))

            val sosChar = if (targetServiceUuid != null && targetCharUuid != null) {
                gatt.getService(targetServiceUuid)?.getCharacteristic(targetCharUuid)
            } else {
                null
            } ?: findAnyNotifyCharacteristic(gatt)

            if (sosChar == null) {
                updateStatus("找不到 ESP32 的 SOS Notify 特徵值，請檢查 UUID")
                return
            }

            gatt.setCharacteristicNotification(sosChar, true)
            val cccd = sosChar.getDescriptor(CCCD_UUID)
            if (cccd != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(cccd)
                }
            }
            val deviceLabel = CanePrefs.getDeviceName(this@BleSosForegroundService) ?: "ESP32"
            updateStatus("背景守護中：已連線 $deviceLabel（鎖屏可自動寄信）")
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            @Suppress("DEPRECATION")
            val bytes = characteristic.value ?: return
            handleIncomingBleBytes(bytes)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleIncomingBleBytes(value)
        }
    }

    private fun findAnyNotifyCharacteristic(gatt: BluetoothGatt): BluetoothGattCharacteristic? {
        for (service in gatt.services) {
            for (ch in service.characteristics) {
                if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
                    return ch
                }
            }
        }
        return null
    }

    private fun safeUuid(raw: String): UUID? = try {
        UUID.fromString(raw.trim())
    } catch (_: Exception) {
        null
    }

    private fun handleIncomingBleBytes(bytes: ByteArray) {
        val rawText = String(bytes, StandardCharsets.UTF_8)
            .replace("\u0000", "")
            .trim()
        if (rawText.isEmpty()) return

        CanePrefs.appendLog(this, "收到 ESP32 藍牙訊息：$rawText")
        val reason = parseSosReason(rawText) ?: return

        val now = System.currentTimeMillis()
        if (now - lastSosHandledAt < 10_000L) return
        lastSosHandledAt = now

        triggerBackgroundSos(reason)
    }

    private fun parseSosReason(raw: String): String? {
        val upper = raw.uppercase(Locale.US)
        if (raw.startsWith("{")) {
            try {
                val json = JSONObject(raw)
                val sosVal = json.opt("sos")
                val triggered = sosVal == 1 || sosVal == true ||
                    sosVal?.toString()?.equals("true", true) == true ||
                    json.optString("type").equals("SOS", true)
                if (triggered) {
                    return when (json.optString("reason").lowercase(Locale.US)) {
                        "fall" -> "導盲杖跌倒偵測警報"
                        "water" -> "導盲杖積水警報"
                        else -> "導盲杖實體 SOS 按鈕"
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (upper.contains("SOS") || upper.contains("\"SOS\":1") || upper.contains("\"SOS\":TRUE")) {
            return when {
                upper.contains("FALL") -> "導盲杖跌倒偵測警報"
                upper.contains("WATER") -> "導盲杖積水警報"
                else -> "導盲杖實體 SOS 按鈕"
            }
        }
        return null
    }

    private fun triggerBackgroundSos(reason: String) {
        vibrateUrgent()
        speak("接收到導盲杖求救警報，正在自動傳送簡訊與定位信件")

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GuidePulse:SosSend")
        wakeLock.acquire(20_000L)

        serviceScope.launch {
            try {
                val location = LocationHelper.getBestLocation(this@BleSosForegroundService)
                val contacts = CanePrefs.getContacts(this@BleSosForegroundService)

                // 1) 背景自動傳送手機簡訊（免網路、免 Google 登入即可送出）
                val smsResult = SmsSosSender.sendSosSms(
                    context = this@BleSosForegroundService,
                    contacts = contacts,
                    location = location,
                    sosReason = reason
                )

                // 2) 背景自動寄送 Gmail
                val gmailResult = GmailSosSender.sendSosEmail(
                    context = this@BleSosForegroundService,
                    contacts = contacts,
                    location = location,
                    sosReason = reason
                )

                val summaryParts = mutableListOf<String>()
                smsResult.onSuccess { count ->
                    summaryParts.add("簡訊已發送給 $count 位聯絡人")
                }.onFailure { err ->
                    summaryParts.add("簡訊未送出：${err.message}")
                }

                gmailResult.onSuccess {
                    val count = contacts.count { it.enabled && it.email.isNotBlank() }
                    summaryParts.add("Gmail 已寄給 $count 位聯絡人")
                }.onFailure { err ->
                    summaryParts.add("Gmail 未寄出：${err.message}")
                }

                val summary = summaryParts.joinToString("；")
                CanePrefs.appendLog(this@BleSosForegroundService, "SOS 處理結果：$summary")

                if (smsResult.isSuccess || gmailResult.isSuccess) {
                    showSosResultNotification("SOS 求救通知已自動發出", summary)
                    speak("求救通知與手機定位已自動送出")
                } else {
                    showSosResultNotification("SOS 自動通知失敗", summary)
                    speak("求救通知發送失敗，請檢查手機權限或訊號")
                }
            } finally {
                if (wakeLock.isHeld) {
                    wakeLock.release()
                }
            }
        }
    }

    private fun vibrateUrgent() {
        val pattern = longArrayOf(0, 350, 120, 350, 120, 500)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }

    private fun speak(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sos_tts")
    }

    private fun updateStatus(text: String) {
        currentStatusText = text
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID_GUARDIAN, buildGuardianNotification(text))
        sendBroadcast(Intent(BROADCAST_STATUS).apply {
            setPackage(packageName)
            putExtra(EXTRA_STATUS_TEXT, text)
        })
    }

    private fun buildGuardianNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_GUARDIAN)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("GuidePulse 導盲杖背景守護中")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun showSosResultNotification(title: String, body: String) {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_SOS_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID_SOS, notif)
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val guardianChannel = NotificationChannel(
            CHANNEL_GUARDIAN,
            "ESP32 背景藍牙守護",
            NotificationManager.IMPORTANCE_LOW
        )
        val sosChannel = NotificationChannel(
            CHANNEL_SOS_ALERT,
            "SOS 緊急求救寄信通知",
            NotificationManager.IMPORTANCE_HIGH
        )
        nm.createNotificationChannel(guardianChannel)
        nm.createNotificationChannel(sosChannel)
    }
}
