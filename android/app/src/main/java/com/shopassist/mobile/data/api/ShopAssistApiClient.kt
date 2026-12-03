package com.shopassist.mobile.data.api

import com.shopassist.mobile.UrlValidator
import com.shopassist.mobile.data.models.AlertsListResponse
import com.shopassist.mobile.data.models.ChatMessage
import com.shopassist.mobile.data.models.DailyPriceSummary
import com.shopassist.mobile.data.models.DueCheckResponse
import com.shopassist.mobile.data.models.MessageSender
import com.shopassist.mobile.data.models.PriceAlertItem
import com.shopassist.mobile.data.models.PriceHistoryEntry
import com.shopassist.mobile.data.models.PriceHistoryResponse
import com.shopassist.mobile.data.models.PriceHistoryStats
import com.shopassist.mobile.data.models.PriceUpdateEvent
import com.shopassist.mobile.data.models.ProductResearchResponse
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.RetailerOffer
import com.shopassist.mobile.data.models.RetailerStatusInfo
import com.shopassist.mobile.data.models.ServerHealth
import com.shopassist.mobile.data.models.SourceEvidence
import com.shopassist.mobile.data.models.SourceLink
import com.shopassist.mobile.data.models.VerifiedFact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

class ApiHttpException(
    val statusCode: Int,
    val errorCode: String? = null,
    val providerConfigured: Boolean? = null,
    override val message: String
) : Exception(message)

object ShopAssistApiClient {

    // Accommodate Render Free tier cold starts (30-50s) and multi-step live verification searches
    private const val CONNECT_TIMEOUT_MS = 45000
    private const val READ_TIMEOUT_MS = 75000
    private const val HEALTH_READ_TIMEOUT_MS = 45000

    private fun normalizeBaseUrl(baseUrl: String): String {
        return baseUrl.trim().removeSuffix("/")
    }

    private fun JSONObject.optSafeString(key: String, default: String? = null): String? {
        if (!has(key) || isNull(key)) return default
        val v = optString(key).trim()
        return if (v.isEmpty() || v.equals("null", ignoreCase = true)) default else v
    }

    private fun JSONObject.optSafeDouble(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        val d = optDouble(key, Double.NaN)
        return if (d.isNaN()) null else d
    }

    private fun JSONObject.optSafePositiveDouble(key: String): Double? {
        val d = optSafeDouble(key) ?: return null
        return if (d > 0.0) d else null
    }

    private fun JSONObject.optSafeInt(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        val v = optInt(key, Int.MIN_VALUE)
        return if (v == Int.MIN_VALUE) null else v
    }

    private fun JSONObject.optSafeHttpUrl(key: String): String? {
        val raw = optSafeString(key) ?: return null
        return if ((raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) &&
            UrlValidator.isValidHttpUrl(raw)
        ) {
            raw
        } else {
            null
        }
    }

    private fun parseApiHttpException(code: Int, errorText: String): ApiHttpException {
        val cleanFallback = errorText.ifBlank { "HTTP $code" }
        return try {
            val errJson = JSONObject(errorText)
            val errorMsg = errJson.optSafeString("message")
                ?: errJson.optSafeString("reply")
                ?: errJson.optSafeString("error")
                ?: cleanFallback
            val errorCode = errJson.optSafeString("error_code")
            val configured = if (errJson.has("configured") && !errJson.isNull("configured")) {
                errJson.optBoolean("configured")
            } else {
                null
            }
            ApiHttpException(
                statusCode = code,
                errorCode = errorCode,
                providerConfigured = configured,
                message = errorMsg
            )
        } catch (_: Exception) {
            ApiHttpException(
                statusCode = code,
                errorCode = null,
                providerConfigured = null,
                message = cleanFallback
            )
        }
    }

    private fun parsePriceAlertItem(obj: JSONObject, fallbackId: Int = 0): PriceAlertItem {
        return PriceAlertItem(
            id = obj.optInt("id", fallbackId),
            product = obj.optSafeString("product") ?: obj.optSafeString("title") ?: "Tracked Item",
            targetPrice = obj.optDouble("target_price", 0.0),
            store = obj.optSafeString("store") ?: "Any store",
            currentPrice = obj.optSafePositiveDouble("current_price"),
            currentSource = obj.optSafeString("current_source"),
            currentTitle = obj.optSafeString("current_title"),
            productUrl = obj.optSafeHttpUrl("product_url"),
            status = obj.optSafeString("status") ?: "waiting",
            lastChecked = obj.optSafeString("last_checked"),
            nextCheck = obj.optSafeString("next_check"),
            alerted = obj.optBoolean("alerted", false),
            lastError = obj.optSafeString("last_error"),
            createdAt = obj.optSafeString("created_at"),
            email = obj.optSafeString("email"),
            productId = obj.optSafeString("product_id"),
            exactModel = obj.optSafeString("exact_model"),
            exactVariant = obj.optSafeString("exact_variant"),
            initialVerifiedPrice = obj.optSafePositiveDouble("initial_verified_price"),
            lastVerifiedPrice = obj.optSafePositiveDouble("last_verified_price"),
            lastCheckStatus = obj.optSafeString("last_check_status"),
            historyCount = obj.optInt("history_count", 0),
            updatedAt = obj.optSafeString("updated_at")
        )
    }

    private fun parseUpdateEvent(obj: JSONObject): PriceUpdateEvent? {
        val id = obj.optInt("id", 0)
        if (id <= 0) return null
        return PriceUpdateEvent(
            id = id,
            alertId = obj.optInt("alert_id", 0),
            product = obj.optSafeString("product") ?: "Tracked Item",
            variant = obj.optSafeString("variant"),
            retailer = obj.optSafeString("retailer"),
            previousPrice = obj.optSafePositiveDouble("previous_price"),
            currentPrice = obj.optSafePositiveDouble("current_price"),
            difference = obj.optSafeDouble("difference"),
            targetPrice = obj.optDouble("target_price", 0.0),
            targetReached = obj.optBoolean("target_reached", false),
            outcome = obj.optSafeString("outcome") ?: "unchanged",
            sourceName = obj.optSafeString("source_name"),
            sourceUrl = obj.optSafeHttpUrl("source_url"),
            checkedAt = obj.optSafeString("checked_at"),
            displayedAt = obj.optSafeString("displayed_at"),
            dismissedAt = obj.optSafeString("dismissed_at")
        )
    }

    private fun JSONArray?.toUpdateEvents(): List<PriceUpdateEvent> {
        if (this == null) return emptyList()
        val list = ArrayList<PriceUpdateEvent>(length())
        for (i in 0 until length()) {
            val obj = optJSONObject(i) ?: continue
            parseUpdateEvent(obj)?.let { list.add(it) }
        }
        return list
    }

    suspend fun getHealth(serverUrl: String): Result<ServerHealth> = withContext(Dispatchers.IO) {
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/health"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = HEALTH_READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val geminiConfigured = json.optBoolean("gemini_configured", false)
                val researchConfigured = json.optBoolean("research_configured", geminiConfigured)
                val groundingEnabled = json.optBoolean("grounding_enabled", false)
                val health = ServerHealth(
                    status = json.optSafeString("status") ?: "healthy",
                    service = json.optSafeString("service") ?: "ShopAssist AI",
                    geminiConfigured = geminiConfigured,
                    geminiModel = json.optSafeString("gemini_model") ?: "gemini-3.5-flash-lite",
                    serpapiConfigured = json.optBoolean(
                        "verification_engine_enabled",
                        json.optBoolean("research_configured", researchConfigured)
                    ),
                    checkIntervalHours = json.optInt("check_interval_hours", 24),
                    maxAlertsPerEmail = json.optInt("max_price_alerts", json.optInt("max_alerts_per_email", 7)),
                    serverTime = json.optSafeString("server_time") ?: "",
                    researchConfigured = researchConfigured,
                    groundingEnabled = groundingEnabled,
                    provider = json.optSafeString("search_provider")
                        ?: json.optSafeString("provider")
                        ?: "gemini"
                )
                Result.success(health)
            } else {
                val errorStream = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                Result.failure(ApiHttpException(code, null, null, "HTTP $code: $errorStream"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sendChatMessage(
        serverUrl: String,
        message: String,
        history: List<ChatMessage> = emptyList()
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/chat"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }

            val payload = JSONObject().apply {
                put("message", message)
                if (history.isNotEmpty()) {
                    val historyArray = JSONArray()
                    history.filter { !it.isError && !it.isTyping }.takeLast(8).forEach { msg ->
                        val item = JSONObject().apply {
                            put("role", if (msg.sender == MessageSender.USER) "user" else "assistant")
                            put("content", msg.text)
                        }
                        historyArray.put(item)
                    }
                    put("history", historyArray)
                }
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val reply = json.optSafeString("reply") ?: ""
                if (reply.isNotEmpty()) {
                    Result.success(reply)
                } else {
                    Result.failure(Exception("Empty reply received from AI assistant."))
                }
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "Server error $code"
                Result.failure(parseApiHttpException(code, errorText))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val list = ArrayList<String>(length())
        for (i in 0 until length()) {
            val v = optString(i).trim()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                list.add(v)
            }
        }
        return list
    }

    private fun JSONArray?.toSourceLinks(): List<SourceLink> {
        if (this == null) return emptyList()
        val list = ArrayList<SourceLink>(length())
        for (i in 0 until length()) {
            val obj = optJSONObject(i) ?: continue
            val url = obj.optSafeHttpUrl("url") ?: continue
            val title = obj.optSafeString("title") ?: url
            list.add(SourceLink(title = title, url = url))
        }
        return list
    }

    private fun JSONArray?.toSourceEvidenceList(): List<SourceEvidence> {
        if (this == null) return emptyList()
        val list = ArrayList<SourceEvidence>(length())
        for (i in 0 until length()) {
            val obj = optJSONObject(i) ?: continue
            val url = obj.optSafeHttpUrl("url") ?: continue
            val name = obj.optSafeString("name") ?: obj.optSafeString("title") ?: "Web Source"
            list.add(
                SourceEvidence(
                    name = name,
                    title = obj.optSafeString("title") ?: name,
                    url = url,
                    tier = obj.optSafeString("tier") ?: "web",
                    supportedInfo = obj.optSafeString("supported_info") ?: "General product reference",
                    retrievedAt = obj.optSafeString("retrieved_at")
                )
            )
        }
        return list
    }

    private fun JSONArray?.toRetailerOffers(defaultDirectRetailer: Boolean = true): List<RetailerOffer> {
        if (this == null) return emptyList()
        val list = ArrayList<RetailerOffer>(length())
        for (i in 0 until length()) {
            val obj = optJSONObject(i) ?: continue
            val priceVal = obj.optDouble("price", Double.NaN)
            if (priceVal.isNaN() || priceVal <= 0.0) continue
            list.add(
                RetailerOffer(
                    retailer = obj.optSafeString("retailer") ?: "Online Store",
                    model = obj.optSafeString("model") ?: "Matched Product",
                    variant = obj.optSafeString("variant") ?: "Standard",
                    price = priceVal,
                    priceDisplay = obj.optSafeString("price_display")
                        ?: String.format(Locale("en", "IN"), "₹%,.0f", priceVal),
                    currency = obj.optSafeString("currency") ?: "INR",
                    discount = obj.optSafeString("discount"),
                    availability = obj.optSafeString("availability"),
                    productUrl = obj.optSafeHttpUrl("product_url"),
                    sourceName = obj.optSafeString("source_name"),
                    sourceUrl = obj.optSafeHttpUrl("source_url"),
                    retrievedAt = obj.optSafeString("retrieved_at"),
                    verificationStatus = obj.optSafeString("verification_status") ?: "PARTIALLY_VERIFIED",
                    retailerId = obj.optSafeString("retailer_id") ?: "",
                    productTitle = obj.optSafeString("product_title"),
                    exactModel = obj.optSafeString("exact_model"),
                    variantKey = obj.optSafeString("variant_key"),
                    storage = obj.optSafeString("storage"),
                    ram = obj.optSafeString("ram"),
                    colour = obj.optSafeString("colour"),
                    condition = obj.optSafeString("condition"),
                    modelNumber = obj.optSafeString("model_number"),
                    directRetailer = obj.optBoolean("direct_retailer", defaultDirectRetailer),
                    originalPrice = obj.optSafePositiveDouble("original_price"),
                    originalPriceDisplay = obj.optSafeString("original_price_display"),
                    rating = obj.optSafePositiveDouble("rating"),
                    reviews = obj.optSafeInt("reviews"),
                    variantSpecified = obj.optBoolean("variant_specified", false),
                    sellerName = obj.optSafeString("seller_name"),
                    sourceType = obj.optSafeString("source_type"),
                    sourceTitle = obj.optSafeString("source_title"),
                    extractionMethod = obj.optSafeString("extraction_method"),
                    freshnessStatus = obj.optSafeString("freshness_status"),
                    variantMatchStatus = obj.optSafeString("variant_match_status"),
                    unavailableReason = obj.optSafeString("unavailable_reason"),
                    conditionalDiscounts = obj.optJSONArray("conditional_discounts").toStringList(),
                    inStock = obj.optBoolean("in_stock", true),
                    mentionedRetailer = obj.optSafeString("mentioned_retailer")
                )
            )
        }
        return list
    }

    private fun JSONObject?.toRetailerStatuses(): Map<String, RetailerStatusInfo> {
        if (this == null) return emptyMap()
        val map = LinkedHashMap<String, RetailerStatusInfo>()
        val keys = keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val stObj = optJSONObject(key) ?: continue
            map[key] = RetailerStatusInfo(
                retailerId = stObj.optSafeString("retailer_id") ?: key,
                retailerName = stObj.optSafeString("retailer_name") ?: key,
                tier = stObj.optSafeString("tier") ?: "tier1_direct",
                status = stObj.optSafeString("status") ?: "unavailable",
                errorReason = stObj.optSafeString("error_reason"),
                retrievedAt = stObj.optSafeString("retrieved_at"),
                checkedUrl = stObj.optSafeHttpUrl("checked_url"),
                httpStatus = stObj.optSafeInt("http_status")
            )
        }
        return map
    }

    private fun JSONArray?.toVerifiedFacts(): List<VerifiedFact> {
        if (this == null) return emptyList()
        val list = ArrayList<VerifiedFact>(length())
        for (i in 0 until length()) {
            val obj = optJSONObject(i) ?: continue
            val key = obj.optSafeString("fact") ?: continue
            val label = obj.optSafeString("label") ?: key
            list.add(
                VerifiedFact(
                    fact = key,
                    label = label,
                    value = obj.optSafeString("value"),
                    status = obj.optSafeString("status") ?: "UNAVAILABLE",
                    sourceName = obj.optSafeString("source_name"),
                    sourceUrl = obj.optSafeHttpUrl("source_url"),
                    retrievedAt = obj.optSafeString("retrieved_at")
                )
            )
        }
        return list
    }

    suspend fun searchProducts(
        serverUrl: String,
        query: String,
        store: String? = null
    ): Result<List<ProductSearchResult>> = researchProducts(serverUrl, query, store).map { it.items }

    suspend fun researchProducts(
        serverUrl: String,
        query: String,
        store: String? = null,
        refresh: Boolean = false
    ): Result<ProductResearchResponse> = withContext(Dispatchers.IO) {
        try {
            val encodedQ = URLEncoder.encode(query.trim(), "UTF-8")
            val storeParam = if (!store.isNullOrBlank() && store != "All Stores" && store != "Any store") {
                "&store=" + URLEncoder.encode(store.trim(), "UTF-8")
            } else {
                ""
            }
            val refreshParam = if (refresh) "&refresh=true" else ""
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/search-products?q=$encodedQ$storeParam$refreshParam"

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val itemsArray = json.optJSONArray("results") ?: json.optJSONArray("products") ?: JSONArray()
                val list = ArrayList<ProductSearchResult>()
                for (i in 0 until itemsArray.length()) {
                    val obj = itemsArray.getJSONObject(i)
                    val rawPrice = obj.opt("price")
                    val formattedPrice = when (rawPrice) {
                        is Number -> String.format(Locale("en", "IN"), "₹%,.2f", rawPrice.toDouble())
                        is String -> {
                            val trimmed = rawPrice.trim()
                            if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) {
                                "Live price unavailable"
                            } else if (trimmed.all { it.isDigit() || it == ',' || it == '.' }) {
                                "₹$trimmed"
                            } else {
                                trimmed
                            }
                        }
                        else -> "Live price unavailable"
                    }

                    val storeName = obj.optSafeString("store")
                        ?: obj.optSafeString("source")
                        ?: "No verified retailer"

                    list.add(
                        ProductSearchResult(
                            title = obj.optSafeString("title") ?: "Untitled Product",
                            price = formattedPrice,
                            store = storeName,
                            thumbnail = obj.optSafeHttpUrl("thumbnail"),
                            productUrl = obj.optSafeHttpUrl("product_url"),
                            rating = obj.optSafePositiveDouble("rating"),
                            reviews = obj.optSafeInt("reviews"),
                            delivery = obj.optSafeString("delivery"),
                            brand = obj.optSafeString("brand"),
                            model = obj.optSafeString("model"),
                            category = obj.optSafeString("category"),
                            specs = obj.optJSONArray("specs").toStringList(),
                            pros = obj.optJSONArray("pros").toStringList(),
                            cons = obj.optJSONArray("cons").toStringList(),
                            bestFor = obj.optSafeString("best_for"),
                            priceStatus = obj.optSafeString("price_status"),
                            verificationStatus = obj.optSafeString("verification_status"),
                            retrievedAt = obj.optSafeString("retrieved_at") ?: json.optSafeString("retrieved_at"),
                            sourceUrls = obj.optJSONArray("source_urls").toSourceLinks(),
                            sources = obj.optJSONArray("sources").toSourceEvidenceList(),
                            retailerOffers = obj.optJSONArray("retailer_offers").toRetailerOffers(),
                            verifiedFacts = obj.optJSONArray("verified_facts").toVerifiedFacts(),
                            estimateBasis = obj.optSafeString("estimate_basis"),
                            estimateReferenceDate = obj.optSafeString("estimate_reference_date"),
                            estimateReasonUnverified = obj.optSafeString("estimate_reason_unverified"),
                            currency = obj.optSafeString("currency") ?: "INR",
                            excludedResultsCount = obj.optInt("excluded_results_count", 0),
                            excludedReasons = obj.optJSONArray("excluded_reasons").toStringList(),
                            productId = obj.optSafeString("product_id"),
                            exactModel = obj.optSafeString("exact_model"),
                            variant = obj.optSafeString("variant"),
                            variantKey = obj.optSafeString("variant_key"),
                            storage = obj.optSafeString("storage"),
                            ram = obj.optSafeString("ram"),
                            colour = obj.optSafeString("colour"),
                            condition = obj.optSafeString("condition"),
                            modelNumber = obj.optSafeString("model_number"),
                            lowestVerifiedPrice = obj.optSafePositiveDouble("lowest_verified_price"),
                            highestVerifiedPrice = obj.optSafePositiveDouble("highest_verified_price"),
                            variantComparisonNote = obj.optSafeString("variant_comparison_note"),
                            sellerName = obj.optSafeString("seller_name"),
                            conditionalDiscounts = obj.optJSONArray("conditional_discounts").toStringList(),
                            availability = obj.optSafeString("availability"),
                            freshnessStatus = obj.optSafeString("freshness_status"),
                            sourceType = obj.optSafeString("source_type"),
                            extractionMethod = obj.optSafeString("extraction_method"),
                            thirdPartyOffers = obj.optJSONArray("third_party_offers").toRetailerOffers(defaultDirectRetailer = false),
                            retailerStatuses = obj.optJSONObject("retailer_statuses").toRetailerStatuses()
                        )
                    )
                }
                Result.success(
                    ProductResearchResponse(
                        query = json.optSafeString("query") ?: query.trim(),
                        queryType = json.optSafeString("query_type") ?: "product_research",
                        provider = json.optSafeString("provider_used")
                            ?: json.optSafeString("provider")
                            ?: "tavily_keyless",
                        model = json.optSafeString("model") ?: "gemini-3.5-flash-lite",
                        researchMode = json.optSafeString("research_mode") ?: "evidence_verified",
                        groundingUsed = json.optBoolean("grounding_used", false),
                        comparisonSummary = json.optSafeString("comparison_summary") ?: "",
                        disclaimer = json.optSafeString("disclaimer") ?: "",
                        retrievedAt = json.optSafeString("retrieved_at"),
                        cached = json.optBoolean("cached", false),
                        sourceUrls = json.optJSONArray("source_urls").toSourceLinks(),
                        items = list,
                        priceStale = json.optBoolean("price_stale", false),
                        excludedResultsCount = json.optInt("excluded_results_count", 0),
                        excludedReasons = json.optJSONArray("excluded_reasons").toStringList(),
                        storeFilterApplied = json.optSafeString("store_filter")
                    )
                )
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                Result.failure(parseApiHttpException(code, errorText))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getPriceAlerts(serverUrl: String, email: String? = null): Result<List<PriceAlertItem>> =
        getPriceAlertsWithUpdates(serverUrl, email).map { it.alerts }

    suspend fun getPriceAlertsWithUpdates(serverUrl: String, email: String? = null): Result<AlertsListResponse> =
        withContext(Dispatchers.IO) {
            try {
                val emailParam = if (!email.isNullOrBlank()) {
                    "?email=" + URLEncoder.encode(email.trim(), "UTF-8")
                } else {
                    ""
                }
                val endpoint = "${normalizeBaseUrl(serverUrl)}/api/price-alerts$emailParam"

                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = 20000
                    setRequestProperty("Accept", "application/json")
                }

                val code = conn.responseCode
                if (code in 200..299) {
                    val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(responseText)
                    val alertsArray = json.optJSONArray("alerts") ?: JSONArray()
                    val list = ArrayList<PriceAlertItem>()
                    for (i in 0 until alertsArray.length()) {
                        val obj = alertsArray.getJSONObject(i)
                        list.add(parsePriceAlertItem(obj))
                    }
                    val updates = json.optJSONArray("pending_updates").toUpdateEvents()
                    Result.success(
                        AlertsListResponse(
                            alerts = list,
                            pendingUpdates = updates,
                            maxAlerts = json.optInt("max_alerts", 7)
                        )
                    )
                } else {
                    val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                    Result.failure(parseApiHttpException(code, errorText))
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun createPriceAlert(
        serverUrl: String,
        product: String,
        targetPrice: Double,
        store: String = "Any store",
        productUrl: String? = null,
        email: String? = null,
        exactVariant: String? = null,
        exactModel: String? = null,
        currentPrice: Double? = null,
        currentSource: String? = null
    ): Result<PriceAlertItem> = withContext(Dispatchers.IO) {
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/price-alerts"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }

            val payload = JSONObject().apply {
                put("product", product.trim())
                put("target_price", targetPrice)
                put("store", store.trim())
                if (!productUrl.isNullOrBlank()) put("product_url", productUrl.trim())
                if (!email.isNullOrBlank()) put("email", email.trim())
                if (!exactVariant.isNullOrBlank()) put("exact_variant", exactVariant.trim())
                if (!exactModel.isNullOrBlank()) put("exact_model", exactModel.trim())
                if (currentPrice != null && currentPrice > 0.0) put("current_price", currentPrice)
                if (!currentSource.isNullOrBlank()) put("current_source", currentSource.trim())
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val alertObj = json.optJSONObject("alert") ?: JSONObject()
                Result.success(parsePriceAlertItem(alertObj))
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                Result.failure(parseApiHttpException(code, errorText))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updatePriceAlert(
        serverUrl: String,
        alertId: Int,
        targetPrice: Double,
        store: String,
        exactVariant: String? = null,
        productUrl: String? = null
    ): Result<PriceAlertItem> = withContext(Dispatchers.IO) {
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/price-alerts/$alertId"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }

            val payload = JSONObject().apply {
                put("target_price", targetPrice)
                put("store", store.trim())
                put("exact_variant", exactVariant?.trim() ?: "")
                put("product_url", productUrl?.trim() ?: "")
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val alertObj = json.optJSONObject("alert") ?: JSONObject()
                Result.success(parsePriceAlertItem(alertObj, alertId))
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                Result.failure(parseApiHttpException(code, errorText))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun checkPriceAlert(serverUrl: String, alertId: Int): Result<Pair<String, PriceAlertItem?>> = withContext(Dispatchers.IO) {
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/price-alerts/$alertId/check"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 35000
                setRequestProperty("Accept", "application/json")
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val msg = json.optSafeString("message") ?: "Price check completed."
                val alertItem = json.optJSONObject("alert")?.let { parsePriceAlertItem(it, alertId) }
                Result.success(Pair(msg, alertItem))
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                Result.failure(parseApiHttpException(code, errorText))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun checkDuePriceAlerts(
        serverUrl: String,
        minIntervalHours: Int = 6,
        force: Boolean = false
    ): Result<DueCheckResponse> = withContext(Dispatchers.IO) {
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/price-alerts/check-due"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 60000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }
            val payload = JSONObject().apply {
                put("min_interval_hours", minIntervalHours)
                put("force", force)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val alertsArr = json.optJSONArray("alerts") ?: JSONArray()
                val alertsList = ArrayList<PriceAlertItem>()
                for (i in 0 until alertsArr.length()) {
                    alertsList.add(parsePriceAlertItem(alertsArr.getJSONObject(i)))
                }
                val updates = json.optJSONArray("pending_updates").toUpdateEvents()
                val summaryObj = json.optJSONObject("daily_summary")
                val dailySummary = summaryObj?.let { s ->
                    val bestDrop = s.optJSONObject("best_drop")
                    DailyPriceSummary(
                        date = s.optSafeString("date") ?: "",
                        totalMonitored = s.optInt("total_monitored", alertsList.size),
                        checkedNowCount = s.optInt("checked_now_count", 0),
                        dropsCount = s.optInt("drops_count", 0),
                        increasesCount = s.optInt("increases_count", 0),
                        unchangedCount = s.optInt("unchanged_count", 0),
                        unavailableCount = s.optInt("unavailable_count", 0),
                        targetReachedCount = s.optInt("target_reached_count", 0),
                        bestDropProduct = bestDrop?.optSafeString("product"),
                        bestDropRetailer = bestDrop?.optSafeString("retailer"),
                        bestDropDifference = bestDrop?.optSafeDouble("difference"),
                        lastCheckedAt = s.optSafeString("last_checked_at")
                    )
                }
                Result.success(
                    DueCheckResponse(
                        status = json.optSafeString("status") ?: "success",
                        checkedCount = json.optInt("checked_count", 0),
                        skippedCount = json.optInt("skipped_count", 0),
                        minIntervalHours = json.optInt("min_interval_hours", minIntervalHours),
                        lastCheckedAt = json.optSafeString("last_checked_at"),
                        alerts = alertsList,
                        pendingUpdates = updates,
                        dailySummary = dailySummary
                    )
                )
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                Result.failure(parseApiHttpException(code, errorText))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getPriceAlertHistory(serverUrl: String, alertId: Int): Result<PriceHistoryResponse> =
        withContext(Dispatchers.IO) {
            try {
                val endpoint = "${normalizeBaseUrl(serverUrl)}/api/price-alerts/$alertId/history"
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = 20000
                    setRequestProperty("Accept", "application/json")
                }

                val code = conn.responseCode
                if (code in 200..299) {
                    val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(responseText)
                    val alertObj = json.optJSONObject("alert") ?: JSONObject()
                    val alertItem = parsePriceAlertItem(alertObj, alertId)
                    val histArr = json.optJSONArray("history") ?: JSONArray()
                    val entries = ArrayList<PriceHistoryEntry>(histArr.length())
                    for (i in 0 until histArr.length()) {
                        val h = histArr.getJSONObject(i)
                        entries.add(
                            PriceHistoryEntry(
                                id = h.optInt("id", 0),
                                alertId = h.optInt("alert_id", alertId),
                                productId = h.optSafeString("product_id"),
                                variant = h.optSafeString("variant"),
                                retailer = h.optSafeString("retailer"),
                                previousPrice = h.optSafePositiveDouble("previous_price"),
                                price = h.optSafePositiveDouble("price"),
                                currency = h.optSafeString("currency") ?: "INR",
                                changeAmount = h.optSafeDouble("change_amount"),
                                changePercent = h.optSafeDouble("change_percent"),
                                outcome = h.optSafeString("outcome") ?: "initial",
                                sourceUrl = h.optSafeHttpUrl("source_url"),
                                verificationStatus = h.optSafeString("verification_status"),
                                retrievedAt = h.optSafeString("retrieved_at")
                            )
                        )
                    }
                    val statsObj = json.optJSONObject("stats")
                    val stats = PriceHistoryStats(
                        totalObservations = statsObj?.optInt("total_observations", entries.size) ?: entries.size,
                        verifiedObservations = statsObj?.optInt("verified_observations", 0) ?: 0,
                        initialPrice = statsObj?.optSafePositiveDouble("initial_price"),
                        latestPrice = statsObj?.optSafePositiveDouble("latest_price"),
                        minPrice = statsObj?.optSafePositiveDouble("min_price"),
                        maxPrice = statsObj?.optSafePositiveDouble("max_price")
                    )
                    Result.success(PriceHistoryResponse(alert = alertItem, history = entries, stats = stats))
                } else {
                    val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                    Result.failure(parseApiHttpException(code, errorText))
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun acknowledgePriceUpdates(
        serverUrl: String,
        eventIds: List<Int>,
        action: String = "dismissed"
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (eventIds.isEmpty()) return@withContext Result.success(0)
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/price-updates/acknowledge"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }
            val payload = JSONObject().apply {
                put("event_ids", JSONArray(eventIds))
                put("action", action)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                Result.success(json.optInt("updated", 0))
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                Result.failure(parseApiHttpException(code, errorText))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun clearBackendCache(serverUrl: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/cache/clear"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 15000
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                Result.success(json.optSafeString("message") ?: "Cache cleared.")
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                Result.failure(parseApiHttpException(code, errorText))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deletePriceAlert(serverUrl: String, alertId: Int): Result<String> = withContext(Dispatchers.IO) {
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/price-alerts/$alertId"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "DELETE"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 10000
                setRequestProperty("Accept", "application/json")
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val msg = json.optSafeString("message") ?: "Alert removed."
                Result.success(msg)
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                Result.failure(parseApiHttpException(code, errorText))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
