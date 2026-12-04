package com.guidepulse.smartcane

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.guidepulse.smartcane.data.CanePrefs
import com.guidepulse.smartcane.data.EmergencyContact
import com.guidepulse.smartcane.databinding.ActivityMainBinding
import com.guidepulse.smartcane.service.BleSosForegroundService
import com.guidepulse.smartcane.service.GmailSosSender
import com.guidepulse.smartcane.service.LocationHelper
import com.guidepulse.smartcane.service.SmsSosSender
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var googleSignInClient: GoogleSignInClient
    private val scanHandler = Handler(Looper.getMainLooper())
    private var isScanning = false
    private val foundDevices = linkedMapOf<String, String>() // address -> name

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val denied = results.filterValues { !it }.keys
        if (denied.isNotEmpty()) {
            Toast.makeText(this, "部分權限未授予，可能影響藍牙或定位功能", Toast.LENGTH_LONG).show()
        }
        refreshUi()
    }

    private val googleSignInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            CanePrefs.appendLog(this, "已完成 Google 登入：${account.email}")
            Toast.makeText(this, "登入成功：${account.email}", Toast.LENGTH_SHORT).show()
        } catch (e: ApiException) {
            Toast.makeText(
                this,
                "Google 登入失敗 (code=${e.statusCode})，請確認已在 Google Cloud Console 設定 Android OAuth SHA-1",
                Toast.LENGTH_LONG
            ).show()
        }
        refreshUi()
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BleSosForegroundService.BROADCAST_STATUS) {
                val status = intent.getStringExtra(BleSosForegroundService.EXTRA_STATUS_TEXT)
                if (!status.isNullOrBlank()) {
                    binding.tvBleStatus.text = "狀態：$status"
                }
                binding.tvEventLogs.text = CanePrefs.getLogs(this@MainActivity)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        CanePrefs.ensureSeeded(this)
        binding.etServiceUuid.setText(CanePrefs.getServiceUuid(this))
        binding.etSosCharUuid.setText(CanePrefs.getSosCharUuid(this))

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(GmailSosSender.GMAIL_SEND_SCOPE))
            .build()
        googleSignInClient = GoogleSignIn.getClient(this, gso)

        setupClicks()
        requestRuntimePermissions()
        refreshUi()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(BleSosForegroundService.BROADCAST_STATUS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(statusReceiver, filter)
        }
        refreshUi()
    }

    override fun onStop() {
        try {
            unregisterReceiver(statusReceiver)
        } catch (_: Exception) {
        }
        super.onStop()
    }

    private fun setupClicks() {
        binding.btnScanEsp32.setOnClickListener {
            if (ensureBleAndLocationPermissions()) {
                showBleScanDialog()
            }
        }

        binding.btnToggleService.setOnClickListener {
            if (CanePrefs.isServiceEnabled(this)) {
                val stopIntent = Intent(this, BleSosForegroundService::class.java).apply {
                    action = BleSosForegroundService.ACTION_STOP
                }
                startService(stopIntent)
                CanePrefs.setServiceEnabled(this, false)
                refreshUi()
            } else {
                if (!ensureBleAndLocationPermissions()) return@setOnClickListener
                if (CanePrefs.getDeviceAddress(this).isNullOrBlank()) {
                    Toast.makeText(this, "請先掃描並綁定您的 ESP32 導盲杖", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val startIntent = Intent(this, BleSosForegroundService::class.java).apply {
                    action = BleSosForegroundService.ACTION_START
                }
                ContextCompat.startForegroundService(this, startIntent)
                CanePrefs.setServiceEnabled(this, true)
                refreshUi()
            }
        }

        binding.btnRequestBgLocation.setOnClickListener {
            requestBackgroundLocationAndBatteryExemption()
        }

        binding.btnGoogleSignIn.setOnClickListener {
            googleSignInLauncher.launch(googleSignInClient.signInIntent)
        }

        binding.btnGoogleSignOut.setOnClickListener {
            googleSignInClient.signOut().addOnCompleteListener {
                Toast.makeText(this, "已登出 Google 帳號", Toast.LENGTH_SHORT).show()
                refreshUi()
            }
        }

        binding.btnAddContact.setOnClickListener {
            showAddContactDialog()
        }

        binding.btnClearContacts.setOnClickListener {
            CanePrefs.saveContacts(this, emptyList())
            refreshUi()
        }

        binding.btnSaveUuid.setOnClickListener {
            val svc = binding.etServiceUuid.text?.toString().orEmpty()
            val chr = binding.etSosCharUuid.text?.toString().orEmpty()
            CanePrefs.saveBleUuids(this, svc, chr)
            Toast.makeText(this, "已儲存 BLE UUID 設定", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestSosEmail.setOnClickListener {
            lifecycleScope.launch {
                val loc = LocationHelper.getBestLocation(this@MainActivity)
                val contacts = CanePrefs.getContacts(this@MainActivity)
                val smsRes = SmsSosSender.sendSosSms(
                    context = this@MainActivity,
                    contacts = contacts,
                    location = loc,
                    sosReason = "Android App 手動測試觸發"
                )
                val gmailRes = GmailSosSender.sendSosEmail(
                    context = this@MainActivity,
                    contacts = contacts,
                    location = loc,
                    sosReason = "Android App 手動測試觸發"
                )
                val msg = buildString {
                    append(smsRes.fold({ "簡訊成功($it)" }, { "簡訊失敗(${it.message})" }))
                    append(" / ")
                    append(gmailRes.fold({ "Gmail成功" }, { "Gmail未寄出(${it.message})" }))
                }
                CanePrefs.appendLog(this@MainActivity, "測試觸發：$msg")
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                refreshUi()
            }
        }
    }

    private fun refreshUi() {
        val devName = CanePrefs.getDeviceName(this)
        val devAddr = CanePrefs.getDeviceAddress(this)
        binding.tvBoundDevice.text = if (!devAddr.isNullOrBlank()) {
            "已綁定裝置：${devName ?: "ESP32"} ($devAddr)"
        } else {
            "已綁定裝置：尚未選擇"
        }

        val running = CanePrefs.isServiceEnabled(this)
        binding.btnToggleService.text = if (running) "停止背景守護" else "啟動背景守護"
        if (!running) {
            binding.tvBleStatus.text = "狀態：背景守護尚未啟動"
        }

        val account = GoogleSignIn.getLastSignedInAccount(this)
        binding.tvGoogleAccount.text = if (account != null) {
            "已永久登入：${account.email}（螢幕關閉時背景仍可自動寄信）"
        } else {
            "尚未登入 Google 帳號（若僅用簡訊求救可免登入）"
        }

        val contacts = CanePrefs.getContacts(this)
        binding.tvContactsList.text = if (contacts.isEmpty()) {
            "尚未設定緊急聯絡人，請點擊「新增聯絡人」"
        } else {
            contacts.joinToString("\n") { c ->
                val phoneText = if (c.phone.isNotBlank()) "📱 ${c.phone}" else "未設手機"
                val mailText = if (c.email.isNotBlank()) "✉️ ${c.email}" else "未設信箱"
                "• ${c.name} (${c.relationship})：$phoneText / $mailText"
            }
        }

        binding.tvEventLogs.text = CanePrefs.getLogs(this)
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.SEND_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun ensureBleAndLocationPermissions(): Boolean {
        val missing = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        if (!LocationHelper.hasFineOrCoarseLocation(this)) {
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return false
        }
        return true
    }

    private fun requestBackgroundLocationAndBatteryExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } else {
            Toast.makeText(this, "已設定忽略電池最佳化與背景權限", Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("MissingPermission")
    private fun showBleScanDialog() {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter
        val scanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || scanner == null) {
            Toast.makeText(this, "請先開啟手機藍牙", Toast.LENGTH_SHORT).show()
            return
        }

        foundDevices.clear()
        val items = mutableListOf<String>()
        val addresses = mutableListOf<String>()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val addr = device.address ?: return
                val name = device.name ?: result.scanRecord?.deviceName ?: return
                if (!foundDevices.containsKey(addr)) {
                    foundDevices[addr] = name
                    items.add("$name ($addr)")
                    addresses.add(addr)
                }
            }
        }

        isScanning = true
        scanner.startScan(callback)
        Toast.makeText(this, "正在掃描 4 秒，請確認 ESP32 已開機...", Toast.LENGTH_SHORT).show()

        scanHandler.postDelayed({
            if (isScanning) {
                isScanning = false
                try {
                    scanner.stopScan(callback)
                } catch (_: Exception) {
                }
            }
            if (addresses.isEmpty()) {
                AlertDialog.Builder(this)
                    .setTitle("未找到帶名稱的藍牙裝置")
                    .setMessage("請確認 ESP32 已通電並執行藍牙廣播（預設名稱 SmartCane）。")
                    .setPositiveButton("確定", null)
                    .show()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("選擇要綁定的 ESP32 導盲杖")
                    .setItems(items.toTypedArray()) { _, which ->
                        val addr = addresses[which]
                        val name = foundDevices[addr] ?: "ESP32"
                        CanePrefs.saveBoundDevice(this, addr, name)
                        CanePrefs.appendLog(this, "已綁定 ESP32：$name ($addr)")
                        refreshUi()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }, 4000L)
    }

    private fun showAddContactDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etName = EditText(this).apply { hint = "聯絡人姓名（例如：王小明）" }
        val etRel = EditText(this).apply { hint = "關係（例如：家人）" }
        val etPhone = EditText(this).apply {
            hint = "手機號碼（用於自動傳簡訊，例：0912345678）"
            inputType = android.text.InputType.TYPE_CLASS_PHONE
        }
        val etEmail = EditText(this).apply {
            hint = "Gmail 信箱（選填，用於自動寄信）"
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        layout.addView(etName)
        layout.addView(etRel)
        layout.addView(etPhone)
        layout.addView(etEmail)

        AlertDialog.Builder(this)
            .setTitle("新增緊急聯絡人")
            .setView(layout)
            .setPositiveButton("新增") { _, _ ->
                val phone = etPhone.text.toString().trim()
                val email = etEmail.text.toString().trim()
                if (phone.isNotEmpty() || email.isNotEmpty()) {
                    val updated = CanePrefs.getContacts(this).toMutableList()
                    updated.add(
                        0,
                        EmergencyContact(
                            name = etName.text.toString().trim().ifEmpty { "緊急聯絡人" },
                            relationship = etRel.text.toString().trim().ifEmpty { "親友" },
                            email = email,
                            phone = phone,
                            enabled = true
                        )
                    )
                    CanePrefs.saveContacts(this, updated)
                    refreshUi()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
