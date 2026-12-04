package com.guidepulse.smartcane.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class EmergencyContact(
    val name: String,
    val relationship: String,
    val email: String,
    val phone: String = "",
    val enabled: Boolean = true
)

object CanePrefs {
    private const val PREF_NAME = "guidepulse_cane_prefs"
    private const val KEY_DEVICE_ADDRESS = "ble_device_address"
    private const val KEY_DEVICE_NAME = "ble_device_name"
    private const val KEY_SERVICE_UUID = "service_uuid"
    private const val KEY_SOS_CHAR_UUID = "sos_char_uuid"
    private const val KEY_DEVICE_PREFIX = "device_prefix"
    private const val KEY_SERVICE_ENABLED = "service_enabled"
    private const val KEY_CONTACTS_JSON = "contacts_json"
    private const val KEY_LOGS = "event_logs"
    private const val KEY_SEEDED = "seeded_defaults"

    const val DEFAULT_DEVICE_PREFIX = "SmartCane"
    const val DEFAULT_SERVICE_UUID = "4fafc201-1fb5-459e-8fcc-c5c9c331914b"
    const val DEFAULT_SOS_CHAR_UUID = "beb5483e-36e1-4688-b7f5-ea07361b26a8"
    private const val INITIAL_CONTACTS_JSON = "[]"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun ensureSeeded(context: Context) {
        val p = prefs(context)
        if (!p.getBoolean(KEY_SEEDED, false)) {
            p.edit()
                .putString(KEY_SERVICE_UUID, DEFAULT_SERVICE_UUID)
                .putString(KEY_SOS_CHAR_UUID, DEFAULT_SOS_CHAR_UUID)
                .putString(KEY_DEVICE_PREFIX, DEFAULT_DEVICE_PREFIX)
                .putString(KEY_CONTACTS_JSON, INITIAL_CONTACTS_JSON)
                .putBoolean(KEY_SEEDED, true)
                .apply()
        }
    }

    fun getDeviceAddress(context: Context): String? =
        prefs(context).getString(KEY_DEVICE_ADDRESS, null)

    fun getDeviceName(context: Context): String? =
        prefs(context).getString(KEY_DEVICE_NAME, null)

    fun saveBoundDevice(context: Context, address: String, name: String) {
        prefs(context).edit()
            .putString(KEY_DEVICE_ADDRESS, address)
            .putString(KEY_DEVICE_NAME, name)
            .apply()
    }

    fun getServiceUuid(context: Context): String =
        prefs(context).getString(KEY_SERVICE_UUID, DEFAULT_SERVICE_UUID) ?: DEFAULT_SERVICE_UUID

    fun getSosCharUuid(context: Context): String =
        prefs(context).getString(KEY_SOS_CHAR_UUID, DEFAULT_SOS_CHAR_UUID) ?: DEFAULT_SOS_CHAR_UUID

    fun getDevicePrefix(context: Context): String =
        prefs(context).getString(KEY_DEVICE_PREFIX, DEFAULT_DEVICE_PREFIX) ?: DEFAULT_DEVICE_PREFIX

    fun saveBleUuids(context: Context, serviceUuid: String, sosCharUuid: String) {
        prefs(context).edit()
            .putString(KEY_SERVICE_UUID, serviceUuid.trim())
            .putString(KEY_SOS_CHAR_UUID, sosCharUuid.trim())
            .apply()
    }

    fun isServiceEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SERVICE_ENABLED, false)

    fun setServiceEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SERVICE_ENABLED, enabled).apply()
    }

    fun getContacts(context: Context): List<EmergencyContact> {
        ensureSeeded(context)
        val raw = prefs(context).getString(KEY_CONTACTS_JSON, "[]") ?: "[]"
        val list = mutableListOf<EmergencyContact>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val email = obj.optString("email", "").trim()
                val phone = obj.optString("phone", "").trim()
                if (email.isNotEmpty() || phone.isNotEmpty()) {
                    list.add(
                        EmergencyContact(
                            name = obj.optString("name", "緊急聯絡人"),
                            relationship = obj.optString("relationship", "親友"),
                            email = email,
                            phone = phone,
                            enabled = obj.optBoolean("enabled", true)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun saveContacts(context: Context, contacts: List<EmergencyContact>) {
        val arr = JSONArray()
        contacts.forEach { c ->
            arr.put(
                JSONObject().apply {
                    put("name", c.name)
                    put("relationship", c.relationship)
                    put("email", c.email)
                    put("phone", c.phone)
                    put("enabled", c.enabled)
                }
            )
        }
        prefs(context).edit().putString(KEY_CONTACTS_JSON, arr.toString()).apply()
    }

    fun appendLog(context: Context, message: String) {
        val ts = SimpleDateFormat("MM-dd HH:mm:ss", Locale.TAIWAN).format(Date())
        val prev = prefs(context).getString(KEY_LOGS, "") ?: ""
        val lines = ("[$ts] $message\n$prev")
            .lines()
            .filter { it.isNotBlank() }
            .take(25)
            .joinToString("\n")
        prefs(context).edit().putString(KEY_LOGS, lines).apply()
    }

    fun getLogs(context: Context): String =
        prefs(context).getString(KEY_LOGS, "尚無事件紀錄") ?: "尚無事件紀錄"
}
