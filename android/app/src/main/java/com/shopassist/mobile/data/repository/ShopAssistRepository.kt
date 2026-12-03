package com.shopassist.mobile.data.repository

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.shopassist.mobile.data.api.ShopAssistApiClient
import com.shopassist.mobile.data.models.AlertsListResponse
import com.shopassist.mobile.data.models.ChatMessage
import com.shopassist.mobile.data.models.DueCheckResponse
import com.shopassist.mobile.data.models.PriceAlertItem
import com.shopassist.mobile.data.models.PriceHistoryResponse
import com.shopassist.mobile.data.models.PriceUpdateEvent
import com.shopassist.mobile.data.models.ProductResearchResponse
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.RecentResearchItem
import com.shopassist.mobile.data.models.ServerHealth
import org.json.JSONArray
import org.json.JSONObject

class ShopAssistRepository(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var serverUrl: String
        get() {
            val saved = prefs.getString(KEY_SERVER_URL, null)
            if (!saved.isNullOrBlank()) {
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

    var preferredCurrency: String
        get() = prefs.getString(KEY_CURRENCY, "INR") ?: "INR"
        set(value) = prefs.edit().putString(KEY_CURRENCY, value.trim().ifBlank { "INR" }).apply()

    var preferredMarket: String
        get() = prefs.getString(KEY_MARKET, "India") ?: "India"
        set(value) = prefs.edit().putString(KEY_MARKET, value.trim().ifBlank { "India" }).apply()

    var priceCheckFrequencyHours: Int
        get() = prefs.getInt(KEY_CHECK_FREQ_HOURS, 6).coerceIn(1, 72)
        set(value) = prefs.edit().putInt(KEY_CHECK_FREQ_HOURS, value.coerceIn(1, 72)).apply()

    var preferredRetailers: Set<String>
        get() = prefs.getStringSet(KEY_PREFERRED_RETAILERS, emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_PREFERRED_RETAILERS, value).apply()

    var lastAutoCheckEpochMs: Long
        get() = prefs.getLong(KEY_LAST_AUTO_CHECK_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_AUTO_CHECK_MS, value).apply()

    var lastDailySummaryDate: String
        get() = prefs.getString(KEY_LAST_DAILY_SUMMARY_DATE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_DAILY_SUMMARY_DATE, value).apply()

    var dismissedUpdateEventIds: Set<String>
        get() = prefs.getStringSet(KEY_DISMISSED_EVENT_IDS, emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_DISMISSED_EVENT_IDS, value).apply()

    fun dismissedEventKey(id: Int, checkedAt: String?): String {
        val ts = checkedAt?.trim().orEmpty()
        return if (ts.isNotEmpty()) "$id:$ts" else id.toString()
    }

    fun markUpdateEventsDismissedLocally(ids: List<Int>) {
        if (ids.isEmpty()) return
        val updated = dismissedUpdateEventIds.toMutableSet()
        ids.forEach { updated.add(it.toString()) }
        val trimmed = if (updated.size > 100) updated.toList().takeLast(100).toSet() else updated
        dismissedUpdateEventIds = trimmed
    }

    fun markEventsDismissedLocally(events: List<PriceUpdateEvent>) {
        if (events.isEmpty()) return
        val updated = dismissedUpdateEventIds.toMutableSet()
        events.forEach { updated.add(dismissedEventKey(it.id, it.checkedAt)) }
        // Bound stored keys to avoid unbounded prefs growth
        val trimmed = if (updated.size > 100) updated.toList().takeLast(100).toSet() else updated
        dismissedUpdateEventIds = trimmed
    }

    fun isEventDismissedLocally(id: Int, checkedAt: String? = null): Boolean {
        val key = dismissedEventKey(id, checkedAt)
        if (dismissedUpdateEventIds.contains(key)) return true
        return checkedAt.isNullOrBlank() && dismissedUpdateEventIds.contains(id.toString())
    }

    fun shouldRunAutoCheckNow(nowMs: Long = System.currentTimeMillis()): Boolean {
        val cooldownMs = priceCheckFrequencyHours * 3600L * 1000L
        val last = lastAutoCheckEpochMs
        return last <= 0L || (nowMs - last) >= cooldownMs
    }

    fun isRunningOnEmulator(): Boolean = isEmulator()

    suspend fun checkHealth(): Result<ServerHealth> = ShopAssistApiClient.getHealth(serverUrl)

    suspend fun sendChatMessage(message: String, history: List<ChatMessage> = emptyList()): Result<String> =
        ShopAssistApiClient.sendChatMessage(serverUrl, message, history)

    suspend fun searchProducts(query: String, store: String? = null): Result<List<ProductSearchResult>> =
        ShopAssistApiClient.searchProducts(serverUrl, query, store)

    suspend fun researchProducts(query: String, store: String? = null, refresh: Boolean = false): Result<ProductResearchResponse> =
        ShopAssistApiClient.researchProducts(serverUrl, query, store, refresh)

    suspend fun getPriceAlerts(email: String? = null): Result<List<PriceAlertItem>> =
        getPriceAlertsWithUpdates(email).map { it.alerts }

    suspend fun getPriceAlertsWithUpdates(email: String? = null): Result<AlertsListResponse> {
        val targetEmail = if (!email.isNullOrBlank()) email else savedEmail
        val result = ShopAssistApiClient.getPriceAlertsWithUpdates(serverUrl, targetEmail)
        if (result.isSuccess) {
            val payload = result.getOrThrow()
            if (payload.alerts.isNotEmpty()) {
                saveAlertsLocalBackup(payload.alerts)
            } else {
                val backup = loadAlertsLocalBackup()
                if (backup.isNotEmpty()) {
                    // Render Free SQLite resets on container spin-down; transparently re-sync local alert definitions
                    val restored = ArrayList<PriceAlertItem>()
                    for (b in backup.take(payload.maxAlerts)) {
                        val createRes = ShopAssistApiClient.createPriceAlert(
                            serverUrl = serverUrl,
                            product = b.product,
                            targetPrice = b.targetPrice,
                            store = b.store,
                            productUrl = b.productUrl,
                            email = b.email ?: savedEmail,
                            exactVariant = b.exactVariant,
                            exactModel = b.exactModel,
                            currentPrice = b.currentPrice,
                            currentSource = b.currentSource
                        )
                        if (createRes.isSuccess) {
                            restored.add(createRes.getOrThrow())
                        }
                    }
                    if (restored.isNotEmpty()) {
                        saveAlertsLocalBackup(restored)
                        return Result.success(
                            AlertsListResponse(
                                alerts = restored,
                                pendingUpdates = payload.pendingUpdates,
                                maxAlerts = payload.maxAlerts
                            )
                        )
                    }
                }
            }
        }
        return result
    }

    suspend fun createPriceAlert(
        product: String,
        targetPrice: Double,
        store: String = "Any store",
        productUrl: String? = null,
        email: String? = null,
        exactVariant: String? = null,
        exactModel: String? = null,
        currentPrice: Double? = null,
        currentSource: String? = null
    ): Result<PriceAlertItem> {
        if (!email.isNullOrBlank()) {
            savedEmail = email
        }
        val res = ShopAssistApiClient.createPriceAlert(
            serverUrl = serverUrl,
            product = product,
            targetPrice = targetPrice,
            store = store,
            productUrl = productUrl,
            email = email ?: savedEmail,
            exactVariant = exactVariant,
            exactModel = exactModel,
            currentPrice = currentPrice,
            currentSource = currentSource
        )
        res.onSuccess { created ->
            val current = loadAlertsLocalBackup().filterNot {
                it.product.equals(created.product, ignoreCase = true) && it.store == created.store
            }
            saveAlertsLocalBackup(listOf(created) + current)
        }
        return res
    }

    suspend fun updatePriceAlert(
        alertId: Int,
        targetPrice: Double,
        store: String,
        exactVariant: String? = null,
        productUrl: String? = null
    ): Result<PriceAlertItem> {
        val res = ShopAssistApiClient.updatePriceAlert(
            serverUrl = serverUrl,
            alertId = alertId,
            targetPrice = targetPrice,
            store = store,
            exactVariant = exactVariant,
            productUrl = productUrl
        )
        res.onSuccess { updated ->
            val current = loadAlertsLocalBackup().map { if (it.id == updated.id) updated else it }
            saveAlertsLocalBackup(current)
        }
        return res
    }

    suspend fun checkPriceAlert(alertId: Int): Result<Pair<String, PriceAlertItem?>> =
        ShopAssistApiClient.checkPriceAlert(serverUrl, alertId)

    suspend fun checkDuePriceAlerts(force: Boolean = false): Result<DueCheckResponse> {
        val res = ShopAssistApiClient.checkDuePriceAlerts(serverUrl, priceCheckFrequencyHours, force)
        res.onSuccess { due ->
            lastAutoCheckEpochMs = System.currentTimeMillis()
            if (due.alerts.isNotEmpty()) {
                saveAlertsLocalBackup(due.alerts)
            }
        }
        return res
    }

    suspend fun getPriceAlertHistory(alertId: Int): Result<PriceHistoryResponse> =
        ShopAssistApiClient.getPriceAlertHistory(serverUrl, alertId)

    suspend fun acknowledgePriceUpdates(eventIds: List<Int>, action: String = "dismissed"): Result<Int> {
        markUpdateEventsDismissedLocally(eventIds)
        return ShopAssistApiClient.acknowledgePriceUpdates(serverUrl, eventIds, action)
    }

    suspend fun acknowledgePriceUpdateEvents(events: List<PriceUpdateEvent>, action: String = "dismissed"): Result<Int> {
        markEventsDismissedLocally(events)
        return ShopAssistApiClient.acknowledgePriceUpdates(serverUrl, events.map { it.id }, action)
    }

    suspend fun clearCaches(): Result<String> {
        prefs.edit().remove(KEY_RECENT_RESEARCH).apply()
        return ShopAssistApiClient.clearBackendCache(serverUrl)
    }

    suspend fun deletePriceAlert(alertId: Int): Result<String> {
        val res = ShopAssistApiClient.deletePriceAlert(serverUrl, alertId)
        res.onSuccess {
            val filtered = loadAlertsLocalBackup().filterNot { it.id == alertId }
            saveAlertsLocalBackup(filtered)
        }
        return res
    }

    fun recordRecentResearch(query: String, item: ProductSearchResult) {
        val existing = getRecentResearch().filterNot {
            it.title.equals(item.title, ignoreCase = true) || it.query.equals(query, ignoreCase = true)
        }
        val entry = RecentResearchItem(
            query = query.trim(),
            title = item.title,
            priceDisplay = item.price,
            store = item.store,
            verificationStatus = item.verificationStatus ?: "UNVERIFIED",
            timestampMs = System.currentTimeMillis()
        )
        val merged = (listOf(entry) + existing).take(6)
        val arr = JSONArray()
        merged.forEach { r ->
            arr.put(JSONObject().apply {
                put("query", r.query)
                put("title", r.title)
                put("priceDisplay", r.priceDisplay)
                put("store", r.store)
                put("verificationStatus", r.verificationStatus)
                put("timestampMs", r.timestampMs)
            })
        }
        prefs.edit().putString(KEY_RECENT_RESEARCH, arr.toString()).apply()
    }

    fun getRecentResearch(): List<RecentResearchItem> {
        val raw = prefs.getString(KEY_RECENT_RESEARCH, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<RecentResearchItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val title = o.optString("title").trim()
                if (title.isEmpty()) continue
                list.add(
                    RecentResearchItem(
                        query = o.optString("query").ifBlank { title },
                        title = title,
                        priceDisplay = o.optString("priceDisplay").ifBlank { "Live price unavailable" },
                        store = o.optString("store").ifBlank { "Online Store" },
                        verificationStatus = o.optString("verificationStatus").ifBlank { "UNVERIFIED" },
                        timestampMs = o.optLong("timestampMs", 0L)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveAlertsLocalBackup(alerts: List<PriceAlertItem>) {
        val arr = JSONArray()
        alerts.take(7).forEach { a ->
            arr.put(JSONObject().apply {
                put("id", a.id)
                put("product", a.product)
                put("targetPrice", a.targetPrice)
                put("store", a.store)
                put("currentPrice", a.currentPrice ?: JSONObject.NULL)
                put("currentSource", a.currentSource ?: JSONObject.NULL)
                put("productUrl", a.productUrl ?: JSONObject.NULL)
                put("email", a.email ?: JSONObject.NULL)
                put("exactVariant", a.exactVariant ?: JSONObject.NULL)
                put("exactModel", a.exactModel ?: JSONObject.NULL)
            })
        }
        prefs.edit().putString(KEY_ALERTS_BACKUP, arr.toString()).apply()
    }

    private fun loadAlertsLocalBackup(): List<PriceAlertItem> {
        val raw = prefs.getString(KEY_ALERTS_BACKUP, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<PriceAlertItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val product = o.optString("product").trim()
                val targetPrice = o.optDouble("targetPrice", 0.0)
                if (product.isEmpty() || targetPrice <= 0.0) continue
                val cp = if (o.has("currentPrice") && !o.isNull("currentPrice")) o.optDouble("currentPrice") else null
                list.add(
                    PriceAlertItem(
                        id = o.optInt("id", 0),
                        product = product,
                        targetPrice = targetPrice,
                        store = o.optString("store").ifBlank { "Any store" },
                        currentPrice = cp?.takeIf { it > 0.0 },
                        currentSource = o.optString("currentSource").takeIf { it.isNotBlank() && it != "null" },
                        productUrl = o.optString("productUrl").takeIf { it.isNotBlank() && it != "null" },
                        email = o.optString("email").takeIf { it.isNotBlank() && it != "null" },
                        exactVariant = o.optString("exactVariant").takeIf { it.isNotBlank() && it != "null" },
                        exactModel = o.optString("exactModel").takeIf { it.isNotBlank() && it != "null" }
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        private const val PREFS_NAME = "shopassist_prefs"
        private const val KEY_SERVER_URL = "key_server_url"
        private const val KEY_SAVED_EMAIL = "key_saved_email"
        private const val KEY_CURRENCY = "key_currency"
        private const val KEY_MARKET = "key_market"
        private const val KEY_CHECK_FREQ_HOURS = "key_check_freq_hours"
        private const val KEY_PREFERRED_RETAILERS = "key_preferred_retailers"
        private const val KEY_LAST_AUTO_CHECK_MS = "key_last_auto_check_ms"
        private const val KEY_LAST_DAILY_SUMMARY_DATE = "key_last_daily_summary_date"
        private const val KEY_DISMISSED_EVENT_IDS = "key_dismissed_event_ids"
        private const val KEY_RECENT_RESEARCH = "key_recent_research"
        private const val KEY_ALERTS_BACKUP = "key_alerts_backup"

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
