package com.myauto.user

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

object FirebaseApi {

    private data class HttpResp(val code: Int, val body: String, val serverTimeMs: Long)

    private fun baseUrl(): String {
        return AppConfig.FIREBASE_DB_URL.trim().trimEnd('/')
    }

    fun isConfigured(): Boolean {
        val url = baseUrl()
        return url.startsWith("https://") && !url.contains("YOUR-PROJECT")
    }

    @SuppressLint("HardwareIds")
    fun getDeviceId(context: Context): String {
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
    }

    private fun parseHttpDate(dateHeader: String?): Long {
        if (dateHeader.isNullOrBlank()) return System.currentTimeMillis()
        return try {
            val sdf = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("GMT")
            sdf.parse(dateHeader)?.time ?: System.currentTimeMillis()
        } catch (_: Exception) {
            System.currentTimeMillis()
        }
    }

    private fun request(method: String, fullUrl: String, jsonBody: String? = null): HttpResp {
        val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/json")
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        }
        if (jsonBody != null) {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(jsonBody) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.let { s ->
            BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
        } ?: ""
        val serverTime = parseHttpDate(conn.getHeaderField("Date"))
        conn.disconnect()
        return HttpResp(code, body, serverTime)
    }

    fun formatRemaining(ms: Long): String {
        if (ms <= 0L) return "মেয়াদ শেষ"
        val totalMinutes = ms / 60000L
        val days = totalMinutes / (60L * 24L)
        val hours = (totalMinutes % (60L * 24L)) / 60L
        val mins = totalMinutes % 60L
        return when {
            days > 0 -> "$days দিন $hours ঘণ্টা বাকি"
            hours > 0 -> "$hours ঘণ্টা $mins মিনিট বাকি"
            else -> "$mins মিনিট বাকি"
        }
    }

    fun verifyAndActivateKey(context: Context, rawKey: String): LicenseResult {
        if (!isConfigured()) {
            return LicenseResult(false, "AppConfig.kt ফাইলে Firebase URL বসানো হয়নি!")
        }
        val cleanKey = rawKey.trim()
        if (cleanKey.isEmpty()) {
            return LicenseResult(false, "অনুগ্রহ করে একটি লাইসেন্স কী লিখুন।")
        }
        return try {
            val encodedKey = URLEncoder.encode(cleanKey, "UTF-8")
            val url = "${baseUrl()}/license_keys/$encodedKey.json"
            val resp = request("GET", url)
            if (resp.code !in 200..299) {
                return LicenseResult(false, "সার্ভার ত্রুটি (HTTP ${resp.code})")
            }
            val body = resp.body.trim()
            if (body.isEmpty() || body == "null") {
                return LicenseResult(false, "❌ ভুল লাইসেন্স কী!")
            }

            val obj = JSONObject(body)
            val blocked = obj.optBoolean("blocked", false)
            if (blocked) {
                return LicenseResult(false, "⛔ এই Key অ্যাডমিন কর্তৃক ব্লক করা হয়েছে।")
            }

            val myDeviceId = getDeviceId(context)
            val boundDevice = obj.optString("deviceId", "")
            if (boundDevice.isNotEmpty() && boundDevice != myDeviceId) {
                return LicenseResult(false, "⚠️ এই Key অন্য একটি ডিভাইসে লক করা আছে।")
            }

            val durationDays = obj.optLong("durationDays", 1L).coerceAtLeast(1L)
            var activatedAt = obj.optLong("activatedAt", 0L)
            var expiresAt = obj.optLong("expiresAt", 0L)
            val now = resp.serverTimeMs
            var needSave = false

            if (activatedAt <= 0L || expiresAt <= 0L) {
                activatedAt = now
                expiresAt = now + durationDays * 86_400_000L
                needSave = true
            }
            if (boundDevice.isEmpty()) {
                needSave = true
            }

            if (now > expiresAt) {
                return LicenseResult(false, "⌛ এই Key-এর মেয়াদ শেষ হয়ে গেছে।")
            }

            if (needSave) {
                val updated = JSONObject().apply {
                    put("key", obj.optString("key", cleanKey))
                    put("durationDays", durationDays)
                    put("note", obj.optString("note", ""))
                    put("createdAt", obj.optLong("createdAt", now))
                    put("activatedAt", activatedAt)
                    put("expiresAt", expiresAt)
                    put("deviceId", myDeviceId)
                    put("blocked", false)
                }
                val putResp = request("PUT", url, updated.toString())
                if (putResp.code !in 200..299) {
                    return LicenseResult(false, "Key অ্যাক্টিভ করতে সমস্যা (HTTP ${putResp.code})")
                }
            }

            LicenseResult(
                valid = true,
                message = "✅ Key সক্রিয় আছে!",
                key = cleanKey,
                expiresAt = expiresAt,
                remainingText = formatRemaining(expiresAt - now),
                serverTime = now
            )
        } catch (e: Exception) {
            LicenseResult(false, "ইন্টারনেট বা সার্ভার সমস্যা: ${e.message ?: "Unknown"}")
        }
    }

    fun fetchConfig(): AutomationConfig? {
        if (!isConfigured()) return null
        return try {
            val resp = request("GET", "${baseUrl()}/automation_config.json")
            if (resp.code !in 200..299) return null
            val body = resp.body.trim()
            if (body.isEmpty() || body == "null") return AutomationConfig()

            val obj = JSONObject(body)
            val stepsArr = obj.optJSONArray("steps") ?: JSONArray()
            val stepsList = mutableListOf<TapStep>()
            for (i in 0 until stepsArr.length()) {
                val s = stepsArr.optJSONObject(i) ?: continue
                val text = s.optString("text", "").trim()
                if (text.isNotEmpty()) {
                    stepsList.add(
                        TapStep(
                            text = text,
                            exactMatch = s.optBoolean("exactMatch", false),
                            delayMs = s.optLong("delayMs", 1500L).coerceAtLeast(200L)
                        )
                    )
                }
            }

            AutomationConfig(
                targetPackage = obj.optString("targetPackage", "").trim(),
                enabled = obj.optBoolean("enabled", false),
                repeat = obj.optBoolean("repeat", false),
                autoOpen = obj.optBoolean("autoOpen", true),
                maxWaitMs = obj.optLong("maxWaitMs", 8000L).coerceAtLeast(500L),
                maintenanceMode = obj.optBoolean("maintenanceMode", false),
                maintenanceMsg = obj.optString("maintenanceMsg", "").trim(),
                notice = obj.optString("notice", "").trim(),
                minVersion = obj.optInt("minVersion", 1),
                updateUrl = obj.optString("updateUrl", "").trim(),
                steps = stepsList
            )
        } catch (_: Exception) {
            null
        }
    }
}
