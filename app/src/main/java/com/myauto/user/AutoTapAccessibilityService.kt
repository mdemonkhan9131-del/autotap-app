package com.myauto.user

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class AutoTapAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: AutoTapAccessibilityService? = null
        @Volatile var isRunning: Boolean = false
        @Volatile var licenseValid: Boolean = false
        @Volatile var lastConfig: AutomationConfig? = null
        @Volatile var currentStatus: String = "বন্ধ আছে"
        @Volatile var onStateChanged: (() -> Unit)? = null

        fun setStatus(text: String) {
            currentStatus = text
            onStateChanged?.invoke()
        }

        fun toggleStartStop(context: android.content.Context) {
            if (!licenseValid) {
                isRunning = false
                setStatus("আগে বৈধ লাইসেন্স কী দিয়ে লগইন করুন!")
                return
            }
            if (isRunning) {
                isRunning = false
                setStatus("⏸️ বিরতি (Paused)")
            } else {
                val cfg = lastConfig
                if (cfg != null && cfg.maintenanceMode) {
                    setStatus("🛠️ Maintenance চলছে")
                    return
                }
                isRunning = true
                instance?.resetSteps()
                setStatus("▶️ চলছে...")
                val pkg = cfg?.targetPackage.orEmpty()
                if (pkg.isNotBlank() && (cfg?.autoOpen != false)) {
                    openTargetApp(context, pkg)
                }
            }
        }

        fun openTargetApp(context: android.content.Context, packageName: String): Boolean {
            return try {
                val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                context.startActivity(launch)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var syncExecutor: ScheduledExecutorService? = null

    private var stepIndex = 0
    private var nextStepAllowedAt = 0L
    private var stepWaitStartedAt = 0L
    private var lastAutoOpenAt = 0L
    private var lastLicenseCheckAt = 0L

    private val engineTick = object : Runnable {
        override fun run() {
            try {
                processAutomationStep()
            } catch (e: Exception) {
                setStatus("ত্রুটি: ${e.message ?: "Unknown"}")
            }
            mainHandler.postDelayed(this, 450L)
        }
    }

    fun resetSteps() {
        stepIndex = 0
        nextStepAllowedAt = 0L
        stepWaitStartedAt = 0L
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        setStatus("অ্যাক্সেসিবিলিটি সার্ভিস চালু আছে")
        startSyncLoop()
        mainHandler.removeCallbacks(engineTick)
        mainHandler.postDelayed(engineTick, 500L)
    }

    private fun startSyncLoop() {
        syncExecutor?.shutdownNow()
        syncExecutor = Executors.newSingleThreadScheduledExecutor()
        syncExecutor?.scheduleWithFixedDelay({
            try {
                val cfg = FirebaseApi.fetchConfig()
                if (cfg != null) {
                    lastConfig = cfg
                    if (cfg.maintenanceMode && isRunning) {
                        isRunning = false
                        setStatus("🛠️ Maintenance Mode চালু হয়েছে")
                    }
                }
                val now = System.currentTimeMillis()
                if (now - lastLicenseCheckAt > AppConfig.LICENSE_RECHECK_MS) {
                    lastLicenseCheckAt = now
                    val savedKey = getSharedPreferences(AppConfig.PREFS_NAME, MODE_PRIVATE)
                        .getString(AppConfig.KEY_SAVED_LICENSE, "").orEmpty()
                    if (savedKey.isNotBlank()) {
                        val res = FirebaseApi.verifyAndActivateKey(applicationContext, savedKey)
                        licenseValid = res.valid
                        if (!res.valid && isRunning) {
                            isRunning = false
                            setStatus(res.message)
                        }
                    } else {
                        licenseValid = false
                        isRunning = false
                    }
                }
                onStateChanged?.invoke()
            } catch (_: Exception) {
            }
        }, 0L, AppConfig.CONFIG_SYNC_MS, TimeUnit.MILLISECONDS)
    }

    private fun processAutomationStep() {
        if (!isRunning) return
        if (!licenseValid) {
            isRunning = false
            setStatus("⛔ লাইসেন্স কী মেয়াদ শেষ বা অবৈধ")
            return
        }

        val cfg = lastConfig ?: run {
            setStatus("অ্যাডমিন সেটিংস লোড হচ্ছে...")
            return
        }

        if (cfg.maintenanceMode) {
            isRunning = false
            setStatus("🛠️ Maintenance: ${cfg.maintenanceMsg}")
            return
        }

        if (!cfg.enabled) {
            setStatus("⏸️ অ্যাডমিন থেকে অটোমেশন OFF আছে")
            return
        }

        if (cfg.targetPackage.isBlank()) {
            setStatus("⚠️ অ্যাডমিনে Package Name দেওয়া হয়নি")
            return
        }

        if (cfg.steps.isEmpty()) {
            setStatus("⚠️ অ্যাডমিনে কোনো ট্যাপ স্টেপ নেই")
            return
        }

        if (cfg.minVersion > AppConfig.APP_VERSION_CODE) {
            isRunning = false
            setStatus("⬆️ নতুন আপডেট প্রয়োজন")
            return
        }

        val now = System.currentTimeMillis()
        val root = rootInActiveWindow
        val activePkg = root?.packageName?.toString().orEmpty()

        // কঠোর নিয়ম: শুধু টার্গেট অ্যাপ খোলা থাকলেই ট্যাপ করবে!
        if (activePkg != cfg.targetPackage) {
            if (cfg.autoOpen && now - lastAutoOpenAt > 6000L) {
                lastAutoOpenAt = now
                openTargetApp(this, cfg.targetPackage)
            }
            setStatus("⏳ টার্গেট অ্যাপের অপেক্ষায় (${cfg.targetPackage})...")
            return
        }

        if (now < nextStepAllowedAt) return

        if (stepIndex >= cfg.steps.size) {
            stepIndex = 0
        }

        val step = cfg.steps[stepIndex]
        val matched = findMatchingNode(root, step.text, step.exactMatch)

        if (matched != null) {
            stepWaitStartedAt = 0L
            val tapped = clickNodeOrCenter(matched)
            if (tapped) {
                setStatus("✅ ট্যাপ হয়েছে: \"${step.text}\" (#${stepIndex + 1})")
                stepIndex++
                nextStepAllowedAt = now + step.delayMs
                if (stepIndex >= cfg.steps.size) {
                    if (cfg.repeat) {
                        stepIndex = 0
                    } else {
                        isRunning = false
                        stepIndex = 0
                        setStatus("🎉 সব স্টেপ সম্পন্ন হয়েছে!")
                    }
                }
            } else {
                setStatus("⚠️ বাটনটি পাওয়া গেছে কিন্তু ক্লিক করা যায়নি: \"${step.text}\"")
                nextStepAllowedAt = now + 800L
            }
        } else {
            // না পেলে অন্য কোথাও কখনোই ট্যাপ করবে না — শুধু অপেক্ষা করে আবার খুঁজবে
            if (stepWaitStartedAt == 0L) stepWaitStartedAt = now
            val waited = now - stepWaitStartedAt
            if (waited > cfg.maxWaitMs) {
                stepWaitStartedAt = 0L
                setStatus("🔍 \"${step.text}\" পাওয়া যায়নি (অন্য কোথাও ট্যাপ করা হয়নি)")
            } else {
                setStatus("🔍 খোঁজা হচ্ছে: \"${step.text}\" (#${stepIndex + 1})...")
            }
        }
    }

    private fun findMatchingNode(
        node: AccessibilityNodeInfo?,
        target: String,
        exactMatch: Boolean
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        val t = target.trim()
        if (t.isEmpty()) return null

        val nodeText = node.text?.toString()?.trim().orEmpty()
        val nodeDesc = node.contentDescription?.toString()?.trim().orEmpty()

        val textMatch = if (exactMatch) {
            nodeText.equals(t, ignoreCase = true) || nodeDesc.equals(t, ignoreCase = true)
        } else {
            nodeText.contains(t, ignoreCase = true) || nodeDesc.contains(t, ignoreCase = true)
        }

        if (textMatch && node.isVisibleToUser) {
            return node
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findMatchingNode(child, t, exactMatch)
            if (found != null) return found
        }
        return null
    }

    private fun clickNodeOrCenter(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < 5) {
            if (current.isClickable && current.isEnabled) {
                val ok = current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (ok) return true
            }
            current = current.parent
            hops++
        }
        return tapNodeCenterGesture(node)
    }

    private fun tapNodeCenterGesture(node: AccessibilityNodeInfo): Boolean {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty || rect.centerX() <= 0 || rect.centerY() <= 0) return false

        val path = Path().apply {
            moveTo(rect.centerX().toFloat(), rect.centerY().toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 80L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // মূল প্রসেসিং engineTick লুপেই নিরাপদভাবে চলে
    }

    override fun onInterrupt() {
        isRunning = false
        setStatus("সার্ভিস বাধাপ্রাপ্ত হয়েছে")
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        syncExecutor?.shutdownNow()
        instance = null
        super.onDestroy()
    }
}
