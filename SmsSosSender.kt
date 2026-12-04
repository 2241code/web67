package com.guidepulse.smartcane.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.guidepulse.smartcane.data.EmergencyContact
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SmsSosSender {

    fun hasSmsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

    fun sendSosSms(
        context: Context,
        contacts: List<EmergencyContact>,
        location: Location?,
        sosReason: String
    ): Result<Int> {
        if (!hasSmsPermission(context)) {
            return Result.failure(IllegalStateException("尚未授予傳送簡訊 (SEND_SMS) 權限"))
        }

        val phoneRecipients = contacts
            .filter { it.enabled && it.phone.isNotBlank() }
            .map { it.phone.trim() }
            .distinct()

        if (phoneRecipients.isEmpty()) {
            return Result.failure(IllegalStateException("聯絡人清單中尚未填入手機號碼"))
        }

        val smsManager: SmsManager = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
        } catch (e: Exception) {
            return Result.failure(e)
        }

        val timeText = SimpleDateFormat("MM/dd HH:mm", Locale.TAIWAN).format(Date())
        val locText = if (location != null) {
            val lat = String.format(Locale.US, "%.6f", location.latitude)
            val lng = String.format(Locale.US, "%.6f", location.longitude)
            "位置：https://maps.google.com/?q=$lat,$lng"
        } else {
            "目前無法取得即時 GPS 定位"
        }

        val message = "【緊急求救 SOS】($timeText) $sosReason，請立即聯繫我！$locText"
        val parts = smsManager.divideMessage(message)

        var sentCount = 0
        for (phone in phoneRecipients) {
            try {
                if (parts.size > 1) {
                    smsManager.sendMultipartTextMessage(phone, null, parts, null, null)
                } else {
                    smsManager.sendTextMessage(phone, null, message, null, null)
                }
                sentCount++
            } catch (e: Exception) {
                if (sentCount == 0) {
                    return Result.failure(e)
                }
            }
        }
        return Result.success(sentCount)
    }
}
