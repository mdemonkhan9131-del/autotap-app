package com.myauto.user

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())

    private lateinit var noticeTv: TextView
    private lateinit var keyInput: EditText
    private lateinit var keyStatusTv: TextView
    private lateinit var overlayStatusTv: TextView
    private lateinit var accStatusTv: TextView
    private lateinit var configInfoTv: TextView
    private lateinit var liveStatusTv: TextView
    private lateinit var floatBtn: Button
    private lateinit var runBtn: Button
    private lateinit var updateBtn: Button
    private lateinit var controlCard: LinearLayout

    private var currentUpdateUrl = ""
    private var isLicenseActive = false

    private val uiTicker = object : Runnable {
        override fun run() {
            refreshDynamicUi()
            uiHandler.postDelayed(this, 800L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        buildUi()

        AutoTapAccessibilityService.onStateChanged = {
            runOnUiThread { refreshDynamicUi() }
        }

        val savedKey = getSharedPreferences(AppConfig.PREFS_NAME, MODE_PRIVATE)
            .getString(AppConfig.KEY_SAVED_LICENSE, "").orEmpty()
        if (savedKey.isNotBlank()) {
            keyInput.setText(savedKey)
            verifyKeyAsync(savedKey)
        }
        fetchConfigAsync()
    }

    override fun onResume() {
        super.onResume()
        refreshDynamicUi()
        uiHandler.removeCallbacks(uiTicker)
        uiHandler.post(uiTicker)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(uiTicker)
        super.onPause()
    }

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun makeCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(14)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor("#334155"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
    }

    private fun makeText(text: String, sizeSp: Float, colorHex: String, bold: Boolean = false): TextView {
        return TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(Color.parseColor(colorHex))
            if (bold) setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
    }

    private fun makeBtn(label: String, bgHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(10).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply { topMargin = dp(6) }
            setOnClickListener { onClick() }
        }
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1120"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, pad, pad, dp(32))
        }

        // Header
        root.addView(makeText("⚡ ${getString(R.string.app_name)}", 22f, "#38BDF8", true).apply {
            gravity = Gravity.CENTER
        })

        // Notice Card
        val noticeCard = makeCard()
        noticeTv = makeText("অ্যাডমিন নোটিশ লোড হচ্ছে...", 13f, "#E2E8F0")
        updateBtn = makeBtn("⬇️ নতুন আপডেট ডাউনলোড করুন", "#D97706") {
            if (currentUpdateUrl.startsWith("https://")) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentUpdateUrl)))
            }
        }.apply { visibility = View.GONE }
        noticeCard.addView(makeText("📢 অ্যাডমিন নোটিশ", 14f, "#FBBF24", true))
        noticeCard.addView(noticeTv)
        noticeCard.addView(updateBtn)
        root.addView(noticeCard)

        // License Key Card
        val keyCard = makeCard()
        keyCard.addView(makeText("🔑 লাইসেন্স কী লগইন", 15f, "#38BDF8", true))
        val deviceId = FirebaseApi.getDeviceId(this)
        keyCard.addView(makeText("Device ID: $deviceId", 11f, "#94A3B8"))
        keyInput = EditText(this).apply {
            hint = "KEY-XXXX-XXXX-XXXX"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            setSingleLine(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F172A"))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#475569"))
            }
        }
        keyStatusTv = makeText("এখনো কোনো Key অ্যাক্টিভ করা হয়নি।", 13f, "#FCA5A5")
        keyCard.addView(keyInput)
        keyCard.addView(makeBtn("🔓 Key অ্যাক্টিভ করুন", "#16A34A") {
            verifyKeyAsync(keyInput.text.toString())
        })
        keyCard.addView(keyStatusTv)
        root.addView(keyCard)

        // Permissions Card
        val permCard = makeCard()
        permCard.addView(makeText("🛡️ প্রয়োজনীয় পারমিশন", 15f, "#38BDF8", true))
        overlayStatusTv = makeText("Display over other apps: চেক হচ্ছে...", 13f, "#CBD5E1")
        permCard.addView(overlayStatusTv)
        permCard.addView(makeBtn("1. Display Over Other Apps চালু করুন", "#0284C7") {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        })
        accStatusTv = makeText("Accessibility Service: চেক হচ্ছে...", 13f, "#CBD5E1").apply {
            setPadding(0, dp(10), 0, 0)
        }
        permCard.addView(accStatusTv)
        permCard.addView(makeBtn("2. Accessibility Permission চালু করুন", "#7C3AED") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(permCard)

        // Control Card
        controlCard = makeCard().apply { visibility = View.GONE }
        controlCard.addView(makeText("🤖 অটোমেশন কন্ট্রোল", 15f, "#38BDF8", true))
        configInfoTv = makeText("অ্যাডমিন কনফিগ লোড হচ্ছে...", 12f, "#CBD5E1")
        liveStatusTv = makeText("স্ট্যাটাস: বন্ধ আছে", 13f, "#4ADE80", true)
        floatBtn = makeBtn("🫧 ফ্লোটিং লোগো দেখান", "#0EA5E9") {
            toggleFloatingLogo()
        }
        runBtn = makeBtn("▶️ অটো-ট্যাপ শুরু করুন", "#16A34A") {
            if (!isAccessibilityEnabled()) {
                Toast.makeText(this, "আগে Accessibility Permission দিন!", Toast.LENGTH_SHORT).show()
                return@makeBtn
            }
            AutoTapAccessibilityService.toggleStartStop(this)
            refreshDynamicUi()
        }
        controlCard.addView(configInfoTv)
        controlCard.addView(liveStatusTv)
        controlCard.addView(floatBtn)
        controlCard.addView(runBtn)
        controlCard.addView(makeBtn("🔄 অ্যাডমিন সেটিংস রিফ্রেশ", "#475569") {
            fetchConfigAsync()
        })
        root.addView(controlCard)

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun verifyKeyAsync(rawKey: String) {
        keyStatusTv.text = "চেক করা হচ্ছে..."
        keyStatusTv.setTextColor(Color.parseColor("#FDE047"))
        bgExecutor.execute {
            val res = FirebaseApi.verifyAndActivateKey(applicationContext, rawKey)
            runOnUiThread {
                isLicenseActive = res.valid
                AutoTapAccessibilityService.licenseValid = res.valid
                if (res.valid) {
                    getSharedPreferences(AppConfig.PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putString(AppConfig.KEY_SAVED_LICENSE, res.key)
                        .apply()
                    keyStatusTv.text = "${res.message}\n⏳ ${res.remainingText}"
                    keyStatusTv.setTextColor(Color.parseColor("#4ADE80"))
                    controlCard.visibility = View.VISIBLE
                    fetchConfigAsync()
                } else {
                    AutoTapAccessibilityService.isRunning = false
                    keyStatusTv.text = res.message
                    keyStatusTv.setTextColor(Color.parseColor("#F87171"))
                    controlCard.visibility = View.GONE
                }
                refreshDynamicUi()
            }
        }
    }

    private fun fetchConfigAsync() {
        bgExecutor.execute {
            val cfg = FirebaseApi.fetchConfig()
            runOnUiThread {
                if (cfg != null) {
                    AutoTapAccessibilityService.lastConfig = cfg
                }
                refreshDynamicUi()
            }
        }
    }

    private fun toggleFloatingLogo() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "আগে Display Over Other Apps পারমিশন দিন!", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, FloatingService::class.java)
        if (FloatingService.isShowing) {
            stopService(intent)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }
        uiHandler.postDelayed({ refreshDynamicUi() }, 300L)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, AutoTapAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        while (splitter.hasNext()) {
            if (splitter.next().equals(expected, ignoreCase = true)) return true
        }
        return false
    }

    private fun refreshDynamicUi() {
        val overlayOk = Settings.canDrawOverlays(this)
        val accOk = isAccessibilityEnabled()

        overlayStatusTv.text = if (overlayOk) "✅ Display over other apps: চালু আছে" else "❌ Display over other apps: বন্ধ আছে"
        overlayStatusTv.setTextColor(Color.parseColor(if (overlayOk) "#4ADE80" else "#F87171"))

        accStatusTv.text = if (accOk) "✅ Accessibility Service: চালু আছে" else "❌ Accessibility Service: বন্ধ আছে"
        accStatusTv.setTextColor(Color.parseColor(if (accOk) "#4ADE80" else "#F87171"))

        val cfg = AutoTapAccessibilityService.lastConfig
        if (cfg != null) {
            noticeTv.text = when {
                cfg.maintenanceMode -> "🛠️ Maintenance Mode: ${cfg.maintenanceMsg.ifEmpty { "অ্যাপ সাময়িক বন্ধ আছে" }}"
                cfg.notice.isNotBlank() -> cfg.notice
                else -> "কোনো নতুন নোটিশ নেই।"
            }
            if (cfg.minVersion > AppConfig.APP_VERSION_CODE && cfg.updateUrl.startsWith("https://")) {
                currentUpdateUrl = cfg.updateUrl
                updateBtn.visibility = View.VISIBLE
            } else {
                updateBtn.visibility = View.GONE
            }
            configInfoTv.text =
                "📦 টার্গেট অ্যাপ: ${cfg.targetPackage.ifBlank { "দেওয়া হয়নি" }}\n" +
                "⚡ অ্যাডমিন সুইচ: ${if (cfg.enabled) "ON" else "OFF"} | 🔁 Loop: ${if (cfg.repeat) "হ্যাঁ" else "না"}\n" +
                "🎯 মোট ট্যাপ স্টেপ: ${cfg.steps.size}টি"
        }

        liveStatusTv.text = "স্ট্যাটাস: ${AutoTapAccessibilityService.currentStatus}"
        floatBtn.text = if (FloatingService.isShowing) "🫧 ফ্লোটিং লোগো বন্ধ করুন" else "🫧 ফ্লোটিং লোগো দেখান"
        runBtn.text = if (AutoTapAccessibilityService.isRunning) "⏹️ অটো-ট্যাপ বন্ধ করুন" else "▶️ অটো-ট্যাপ শুরু করুন"
    }
}
