package com.shopassist.mobile.data.repository

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.shopassist.mobile.BuildConfig
import com.shopassist.mobile.data.api.ShopAssistApiClient
import com.shopassist.mobile.data.models.ChatMessage
import com.shopassist.mobile.data.models.PriceAlertItem
import com.shopassist.mobile.data.models.ProductResearchResponse
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.ServerHealth

class ShopAssistRepository(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Environment-aware Server URL.
     * Defaults to the live production Render cloud backend (https://shopassist-ai-f6hl.onrender.com).
     * Migrates legacy local IP/emulator endpoints automatically to the live cloud backend.
     * Users can override via Settings.
     */
    var serverUrl: String
        get() {
            val saved = prefs.getString(KEY_SERVER_URL, null)
            if (!saved.isNullOrBlank()) {
                // Self-healing migration: migrate legacy local development addresses to the live cloud backend
                if (saved.contains("10.0.2.2") || saved.contains("192.168.31.5") || saved.contains("127.0.0.1")) {
                    val migrated = DEFAULT_PRODUCTION_URL
                    prefs.edit().putString(KEY_SERVER_URL, migrated).apply()
                    return migrated
                }
                return saved
            }

            val defaultUrl = DEFAULT_PRODUCTION_URL
            prefs.edit().putString(KEY_SERVER_URL, defaultUrl).apply()
            return defaultUrl
        }
        set(value) {
            prefs.edit().putString(KEY_SERVER_URL, value.trim()).apply()
        }

    var savedEmail: String
        get() = prefs.getString(KEY_SAVED_EMAIL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SAVED_EMAIL, value.trim()).apply()

    fun isRunningOnEmulator(): Boolean = isEmulator()

    suspend fun checkHealth(): Result<ServerHealth> {
        return ShopAssistApiClient.getHealth(serverUrl)
    }

    suspend fun sendChatMessage(message: String, history: List<ChatMessage> = emptyList()): Result<String> {
        return ShopAssistApiClient.sendChatMessage(serverUrl, message, history)
    }

    suspend fun searchProducts(query: String, store: String? = null): Result<List<ProductSearchResult>> {
        return ShopAssistApiClient.searchProducts(serverUrl, query, store)
    }

    suspend fun researchProducts(query: String, store: String? = null, refresh: Boolean = false): Result<ProductResearchResponse> {
        return ShopAssistApiClient.researchProducts(serverUrl, query, store, refresh)
    }

    suspend fun getPriceAlerts(email: String? = null): Result<List<PriceAlertItem>> {
        val targetEmail = if (!email.isNullOrBlank()) email else savedEmail
        return ShopAssistApiClient.getPriceAlerts(serverUrl, targetEmail)
    }

    suspend fun createPriceAlert(
        product: String,
        targetPrice: Double,
        store: String = "Any store",
        productUrl: String? = null,
        email: String? = null
    ): Result<PriceAlertItem> {
        if (!email.isNullOrBlank()) {
            savedEmail = email
        }
        return ShopAssistApiClient.createPriceAlert(serverUrl, product, targetPrice, store, productUrl, email ?: savedEmail)
    }

    suspend fun checkPriceAlert(alertId: Int): Result<Pair<String, PriceAlertItem?>> {
        return ShopAssistApiClient.checkPriceAlert(serverUrl, alertId)
    }

    suspend fun deletePriceAlert(alertId: Int): Result<String> {
        return ShopAssistApiClient.deletePriceAlert(serverUrl, alertId)
    }

    companion object {
        private const val PREFS_NAME = "shopassist_prefs"
        private const val KEY_SERVER_URL = "key_server_url"
        private const val KEY_SAVED_EMAIL = "key_saved_email"

        const val DEFAULT_PRODUCTION_URL = "https://shopassist-ai-f6hl.onrender.com"
        const val DEFAULT_EMULATOR_URL = "http://10.0.2.2:5000"
        const val DEFAULT_LAN_URL = "http://192.168.31.5:5000"
        const val DEFAULT_LOCALHOST_URL = "http://127.0.0.1:5000"

        fun isEmulator(): Boolean {
            return (Build.FINGERPRINT.startsWith("generic")
                    || Build.FINGERPRINT.startsWith("unknown")
                    || Build.MODEL.contains("google_sdk")
                    || Build.MODEL.contains("Emulator")
                    || Build.MODEL.contains("Android SDK built for x86")
                    || Build.MANUFACTURER.contains("Genymotion")
                    || (Build.BRAND.startsWith("generic") && Build.DEVICE.startsWith("generic"))
                    || "google_sdk" == Build.PRODUCT
                    || Build.HARDWARE.contains("goldfish")
                    || Build.HARDWARE.contains("ranchu"))
        }
    }
}
