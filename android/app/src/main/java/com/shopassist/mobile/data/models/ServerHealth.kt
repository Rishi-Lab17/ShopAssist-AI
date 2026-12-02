package com.shopassist.mobile.data.models

data class ServerHealth(
    val status: String,
    val service: String,
    val geminiConfigured: Boolean,
    val geminiModel: String,
    val serpapiConfigured: Boolean,
    val checkIntervalHours: Int,
    val maxAlertsPerEmail: Int,
    val serverTime: String,
    val researchConfigured: Boolean = geminiConfigured,
    val groundingEnabled: Boolean = false,
    val provider: String = "gemini"
)
