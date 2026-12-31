package com.myauto.user

data class TapStep(
    val text: String,
    val exactMatch: Boolean,
    val delayMs: Long
)

data class AutomationConfig(
    val targetPackage: String = "",
    val enabled: Boolean = false,
    val repeat: Boolean = false,
    val autoOpen: Boolean = true,
    val maxWaitMs: Long = 8000L,
    val maintenanceMode: Boolean = false,
    val maintenanceMsg: String = "",
    val notice: String = "",
    val minVersion: Int = 1,
    val updateUrl: String = "",
    val steps: List<TapStep> = emptyList()
)

data class LicenseResult(
    val valid: Boolean,
    val message: String,
    val key: String = "",
    val expiresAt: Long = 0L,
    val remainingText: String = "",
    val serverTime: Long = 0L
)
