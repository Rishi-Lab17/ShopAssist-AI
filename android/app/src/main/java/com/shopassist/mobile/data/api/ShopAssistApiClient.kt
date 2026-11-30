package com.shopassist.mobile.data.api

import com.shopassist.mobile.data.models.ChatMessage
import com.shopassist.mobile.data.models.MessageSender
import com.shopassist.mobile.data.models.PriceAlertItem
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.ServerHealth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object ShopAssistApiClient {

    // Accommodate Render Free tier initial container spin-up (30-50s cold start)
    private const val CONNECT_TIMEOUT_MS = 45000
    private const val READ_TIMEOUT_MS = 45000
    private const val HEALTH_READ_TIMEOUT_MS = 45000

    private fun normalizeBaseUrl(baseUrl: String): String {
        return baseUrl.trim().removeSuffix("/")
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
                val health = ServerHealth(
                    status = json.optString("status", "healthy"),
                    service = json.optString("service", "ShopAssist AI"),
                    geminiConfigured = json.optBoolean("gemini_configured", false),
                    geminiModel = json.optString("gemini_model", "gemini-3.8-flash"),
                    serpapiConfigured = json.optBoolean("searchapi_configured", json.optBoolean("serpapi_configured", false)),
                    checkIntervalHours = json.optInt("check_interval_hours", 24),
                    maxAlertsPerEmail = json.optInt("max_price_alerts", json.optInt("max_alerts_per_email", 7)),
                    serverTime = json.optString("server_time", "")
                )
                Result.success(health)
            } else {
                val errorStream = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                Result.failure(Exception("HTTP $code: $errorStream"))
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
                    // Send up to 8 recent non-error, non-typing messages for context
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
                val reply = json.optString("reply", "")
                if (reply.isNotEmpty()) {
                    Result.success(reply)
                } else {
                    Result.failure(Exception("Empty reply received from AI assistant."))
                }
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "Server error $code"
                val errorMsg = try {
                    val errJson = JSONObject(errorText)
                    errJson.optString("reply", errJson.optString("message", errJson.optString("error", errorText)))
                } catch (_: Exception) {
                    errorText
                }
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun searchProducts(
        serverUrl: String,
        query: String,
        store: String? = null
    ): Result<List<ProductSearchResult>> = withContext(Dispatchers.IO) {
        try {
            val encodedQ = URLEncoder.encode(query.trim(), "UTF-8")
            val storeParam = if (!store.isNullOrBlank() && store != "All Stores") {
                "&store=" + URLEncoder.encode(store.trim(), "UTF-8")
            } else {
                ""
            }
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/search-products?q=$encodedQ$storeParam"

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
                        is Number -> String.format("$%.2f", rawPrice.toDouble())
                        is String -> if (rawPrice.contains("$") || rawPrice.contains("₹") || rawPrice.contains("£") || rawPrice.contains("€")) {
                            rawPrice
                        } else {
                            "$$rawPrice"
                        }
                        else -> "Price unavailable"
                    }

                    val storeName = obj.optString("store").takeIf { it.isNotBlank() }
                        ?: obj.optString("source").takeIf { it.isNotBlank() }
                        ?: "Online Store"

                    list.add(
                        ProductSearchResult(
                            title = obj.optString("title", "Untitled Product"),
                            price = formattedPrice,
                            store = storeName,
                            thumbnail = obj.optString("thumbnail").takeIf { it.isNotBlank() },
                            productUrl = obj.optString("product_url").takeIf { it.isNotBlank() },
                            rating = if (obj.has("rating") && !obj.isNull("rating")) obj.optDouble("rating") else null,
                            reviews = if (obj.has("reviews") && !obj.isNull("reviews")) obj.optInt("reviews") else null,
                            delivery = obj.optString("delivery").takeIf { it.isNotBlank() }
                        )
                    )
                }
                Result.success(list)
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                val errorMsg = try {
                    val errJson = JSONObject(errorText)
                    errJson.optString("message", errJson.optString("error", errorText))
                } catch (_: Exception) {
                    errorText
                }
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getPriceAlerts(serverUrl: String, email: String? = null): Result<List<PriceAlertItem>> = withContext(Dispatchers.IO) {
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
                readTimeout = 12000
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
                    list.add(
                        PriceAlertItem(
                            id = obj.optInt("id", 0),
                            product = obj.optString("product", obj.optString("title", "Tracked Item")),
                            targetPrice = obj.optDouble("target_price", 0.0),
                            store = obj.optString("store", "Any store"),
                            currentPrice = if (obj.has("current_price") && !obj.isNull("current_price")) obj.optDouble("current_price") else null,
                            currentSource = obj.optString("current_source").takeIf { it.isNotBlank() },
                            currentTitle = obj.optString("current_title").takeIf { it.isNotBlank() },
                            productUrl = obj.optString("product_url").takeIf { it.isNotBlank() },
                            status = obj.optString("status", "waiting"),
                            lastChecked = obj.optString("last_checked").takeIf { it.isNotBlank() },
                            nextCheck = obj.optString("next_check").takeIf { it.isNotBlank() },
                            alerted = obj.optBoolean("alerted", false),
                            lastError = obj.optString("last_error").takeIf { it.isNotBlank() },
                            createdAt = obj.optString("created_at").takeIf { it.isNotBlank() },
                            email = obj.optString("email").takeIf { it.isNotBlank() }
                        )
                    )
                }
                Result.success(list)
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                val errorMsg = try {
                    val errJson = JSONObject(errorText)
                    errJson.optString("message", errJson.optString("error", errorText))
                } catch (_: Exception) {
                    errorText
                }
                Result.failure(Exception(errorMsg))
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
        email: String? = null
    ): Result<PriceAlertItem> = withContext(Dispatchers.IO) {
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/price-alerts"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }

            val payload = JSONObject().apply {
                put("product", product.trim())
                put("target_price", targetPrice)
                put("store", store.trim())
                if (!productUrl.isNullOrBlank()) {
                    put("product_url", productUrl.trim())
                }
                if (!email.isNullOrBlank()) {
                    put("email", email.trim())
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
                val alertObj = json.optJSONObject("alert") ?: JSONObject()
                val created = PriceAlertItem(
                    id = alertObj.optInt("id", 0),
                    product = alertObj.optString("product", product),
                    targetPrice = alertObj.optDouble("target_price", targetPrice),
                    store = alertObj.optString("store", store),
                    currentPrice = if (alertObj.has("current_price") && !alertObj.isNull("current_price")) alertObj.optDouble("current_price") else null,
                    currentSource = alertObj.optString("current_source").takeIf { it.isNotBlank() },
                    currentTitle = alertObj.optString("current_title").takeIf { it.isNotBlank() },
                    productUrl = alertObj.optString("product_url", productUrl ?: "").takeIf { it.isNotBlank() },
                    status = alertObj.optString("status", "waiting"),
                    lastChecked = alertObj.optString("last_checked").takeIf { it.isNotBlank() },
                    nextCheck = alertObj.optString("next_check").takeIf { it.isNotBlank() },
                    alerted = alertObj.optBoolean("alerted", false),
                    lastError = alertObj.optString("last_error").takeIf { it.isNotBlank() },
                    createdAt = alertObj.optString("created_at").takeIf { it.isNotBlank() },
                    email = alertObj.optString("email", email ?: "").takeIf { it.isNotBlank() }
                )
                Result.success(created)
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                val errorMsg = try {
                    val errJson = JSONObject(errorText)
                    errJson.optString("message", errJson.optString("error", errorText))
                } catch (_: Exception) {
                    errorText
                }
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun checkPriceAlert(serverUrl: String, alertId: Int): Result<String> = withContext(Dispatchers.IO) {
        try {
            val endpoint = "${normalizeBaseUrl(serverUrl)}/api/price-alerts/$alertId/check"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 20000
                setRequestProperty("Accept", "application/json")
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val msg = json.optString("message", "Price check has been queued.")
                Result.success(msg)
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                val errorMsg = try {
                    val errJson = JSONObject(errorText)
                    errJson.optString("message", errJson.optString("error", errorText))
                } catch (_: Exception) {
                    errorText
                }
                Result.failure(Exception(errorMsg))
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
                val msg = json.optString("message", "Alert removed.")
                Result.success(msg)
            } else {
                val errorText = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                val errorMsg = try {
                    val errJson = JSONObject(errorText)
                    errJson.optString("message", errJson.optString("error", errorText))
                } catch (_: Exception) {
                    errorText
                }
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
