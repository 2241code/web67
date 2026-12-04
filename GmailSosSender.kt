package com.guidepulse.smartcane.service

import android.content.Context
import android.location.Location
import android.util.Base64
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.guidepulse.smartcane.data.EmergencyContact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object GmailSosSender {

    const val GMAIL_SEND_SCOPE = "https://www.googleapis.com/auth/gmail.send"
    private const val OAUTH_SCOPE = "oauth2:$GMAIL_SEND_SCOPE"

    suspend fun sendSosEmail(
        context: Context,
        contacts: List<EmergencyContact>,
        location: Location?,
        sosReason: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val active = contacts.filter { it.enabled && it.email.isNotBlank() }
        if (active.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("尚未設定有效的緊急聯絡人 Email"))
        }

        val signInAccount = GoogleSignIn.getLastSignedInAccount(context)
        val androidAccount = signInAccount?.account
        val senderEmail = signInAccount?.email
        if (androidAccount == null || senderEmail.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException("尚未登入 Google 帳號，請先打開 App 登入一次"))
        }

        val senderName = signInAccount.displayName ?: "智慧導盲杖使用者"
        val rawMime = buildMimeMessage(
            senderName = senderName,
            senderEmail = senderEmail,
            recipients = active.map { it.email.trim() },
            location = location,
            sosReason = sosReason
        )
        val encodedRaw = Base64.encodeToString(
            rawMime.toByteArray(StandardCharsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )

        try {
            var token = GoogleAuthUtil.getToken(context, androidAccount, OAUTH_SCOPE)
            var response = postGmailSend(token, encodedRaw)
            if (response.first == 401) {
                GoogleAuthUtil.clearToken(context, token)
                token = GoogleAuthUtil.getToken(context, androidAccount, OAUTH_SCOPE)
                response = postGmailSend(token, encodedRaw)
            }

            if (response.first in 200..299) {
                val msgId = try {
                    JSONObject(response.second).optString("id", "sent")
                } catch (_: Exception) {
                    "sent"
                }
                Result.success(msgId)
            } else {
                Result.failure(IllegalStateException("Gmail API 錯誤 (${response.first}): ${response.second}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun postGmailSend(accessToken: String, encodedRaw: String): Pair<Int, String> {
        val url = URL("https://gmail.googleapis.com/gmail/v1/users/me/messages/send")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }

        val payload = JSONObject().put("raw", encodedRaw).toString()
        OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
            writer.write(payload)
            writer.flush()
        }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.let {
            BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).use { r -> r.readText() }
        } ?: ""
        conn.disconnect()
        return Pair(code, body)
    }

    private fun encodeHeaderUtf8(text: String): String {
        val b64 = Base64.encodeToString(
            text.toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP
        )
        return "=?UTF-8?B?$b64?="
    }

    private fun buildMimeMessage(
        senderName: String,
        senderEmail: String,
        recipients: List<String>,
        location: Location?,
        sosReason: String
    ): String {
        val timeText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.TAIWAN).format(Date())
        val subject = "[緊急求救 SOS] $senderName 的智慧導盲杖觸發警報"

        val locationBlock = if (location != null) {
            val lat = String.format(Locale.US, "%.6f", location.latitude)
            val lng = String.format(Locale.US, "%.6f", location.longitude)
            val acc = location.accuracy.toInt()
            val mapsUrl = "https://maps.google.com/?q=$lat,$lng"
            """
            <p><strong>手機目前 GPS 座標：</strong>$lat, $lng（精準度約 ±${acc} 公尺）</p>
            <p><a href="$mapsUrl" style="display:inline-block;padding:12px 20px;background:#dc2626;color:#ffffff;text-decoration:none;border-radius:8px;font-weight:bold;">在 Google 地圖開啟求救位置</a></p>
            <p>地圖連結：$mapsUrl</p>
            """.trimIndent()
        } else {
            "<p><strong>GPS 定位：</strong>目前無法取得即時 GPS 座標（可能位於室內或尚未開啟背景定位權限）。</p>"
        }

        val htmlBody = """
            <!DOCTYPE html>
            <html>
            <body style="font-family:sans-serif;line-height:1.6;color:#0f172a;">
              <div style="max-width:560px;margin:0 auto;border:2px solid #dc2626;border-radius:12px;padding:20px;">
                <h2 style="color:#dc2626;margin-top:0;">智慧導盲杖緊急求救通知 (SOS)</h2>
                <p><strong>觸發時間：</strong>$timeText</p>
                <p><strong>觸發來源：</strong>$sosReason</p>
                <p><strong>寄件使用者：</strong>$senderName ($senderEmail)</p>
                <hr style="border:none;border-top:1px solid #e2e8f0;margin:16px 0;" />
                $locationBlock
                <p style="font-size:12px;color:#64748b;margin-top:20px;">此信件由 GuidePulse Android 原生背景服務自動透過藍牙接收 ESP32 訊號後寄出。</p>
              </div>
            </body>
            </html>
        """.trimIndent()

        val bodyB64 = Base64.encodeToString(
            htmlBody.toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP
        )

        return listOf(
            "From: ${encodeHeaderUtf8(senderName)} <$senderEmail>",
            "To: ${recipients.joinToString(", ")}",
            "Subject: ${encodeHeaderUtf8(subject)}",
            "MIME-Version: 1.0",
            "Content-Type: text/html; charset=UTF-8",
            "Content-Transfer-Encoding: base64",
            "",
            bodyB64
        ).joinToString("\r\n")
    }
}
