package com.guidepulse.smartcane.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.guidepulse.smartcane.data.CanePrefs
import com.guidepulse.smartcane.service.BleSosForegroundService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            if (CanePrefs.isServiceEnabled(context) && !CanePrefs.getDeviceAddress(context).isNullOrBlank()) {
                val svcIntent = Intent(context, BleSosForegroundService::class.java).apply {
                    action = BleSosForegroundService.ACTION_START
                }
                ContextCompat.startForegroundService(context, svcIntent)
            }
        }
    }
}
