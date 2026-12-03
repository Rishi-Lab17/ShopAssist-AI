package com.shopassist.mobile.ui.compare

import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.RetailerOffer
import java.net.URI
import java.util.Locale

enum class OfferSortOption(val label: String) {
    LOWEST_PRICE("Lowest Price"),
    HIGHEST_PRICE("Highest Price"),
    RETAILER_NAME("Retailer A-Z"),
    RECENTLY_CHECKED("Recently Checked")
}

object RetailerFilterEngine {

    private val STORE_TO_CANONICAL_ID = mapOf(
        "amazon india" to "amazon_india",
        "amazon.in" to "amazon_india",
        "amazon" to "amazon_india",
        "flipkart" to "flipkart",
        "croma" to "croma",
        "reliance digital" to "reliance_digital",
        "reliance" to "reliance_digital",
        "vijay sales" to "vijay_sales",
        "tata cliq" to "tatacliq",
        "tatacliq" to "tatacliq",
        "myntra" to "myntra",
        "ajio" to "ajio",
        "nykaa" to "nykaa",
        "meesho" to "meesho",
        "jiomart" to "jiomart",
        "jio mart" to "jiomart",
        "snapdeal" to "snapdeal",
        "walmart" to "walmart",
        "best buy" to "best_buy",
        "bestbuy" to "best_buy",
        "target" to "target",
        "ebay" to "ebay",
        "apple official" to "apple_official",
        "samsung official" to "samsung_official",
        "sony official" to "sony_official",
        "boat official" to "boat_official",
        "oneplus official" to "oneplus_official"
    )

    private val DOMAIN_TO_ID = listOf(
        "amazon.in" to "amazon_india",
        "amazon.com" to "amazon",
        "flipkart.com" to "flipkart",
        "croma.com" to "croma",
        "reliancedigital.in" to "reliance_digital",
        "vijaysales.com" to "vijay_sales",
        "tatacliq.com" to "tatacliq",
        "myntra.com" to "myntra",
        "ajio.com" to "ajio",
        "nykaa.com" to "nykaa",
        "meesho.com" to "meesho",
        "jiomart.com" to "jiomart",
        "snapdeal.com" to "snapdeal",
        "walmart.com" to "walmart",
        "bestbuy.com" to "best_buy",
        "target.com" to "target",
        "ebay.com" to "ebay",
        "apple.com" to "apple_official",
        "samsung.com" to "samsung_official",
        "sony.co.in" to "sony_official",
        "sony.com" to "sony_official",
        "boat-lifestyle.com" to "boat_official",
        "oneplus.in" to "oneplus_official"
    )

    fun isAllStores(storeFilter: String?): Boolean {
        if (storeFilter.isNullOrBlank()) return true
        val norm = storeFilter.trim().lowercase(Locale.US)
        return norm == "all stores" || norm == "any store" || norm == "all"
    }

    fun storeFilterToRetailerId(storeFilter: String?): String? {
        if (isAllStores(storeFilter)) return null
        val norm = storeFilter!!.trim().lowercase(Locale.US)
        return STORE_TO_CANONICAL_ID[norm]
            ?: norm.replace(Regex("[^a-z0-9]+"), "_").trim('_').takeIf { it.isNotEmpty() }
    }

    fun inferRetailerId(retailerName: String?, productUrl: String?): String {
        val host = extractHost(productUrl)
        for ((domain, id) in DOMAIN_TO_ID) {
            if (host == domain || host.endsWith(".$domain")) {
                return id
            }
        }
        val clean = (retailerName ?: "").trim().lowercase(Locale.US)
        STORE_TO_CANONICAL_ID[clean]?.let { return it }
        for ((key, id) in STORE_TO_CANONICAL_ID) {
            if (clean.contains(key)) return id
        }
        return clean.replace(Regex("[^a-z0-9]+"), "_").trim('_')
    }

    private fun extractHost(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            val host = (URI(url.trim()).host ?: "").lowercase(Locale.US)
            if (host.startsWith("www.")) host.removePrefix("www.") else host
        } catch (_: Exception) {
            ""
        }
    }

    fun offerMatchesStore(offer: RetailerOffer, storeFilter: String?): Boolean {
        if (isAllStores(storeFilter)) return true
        // Never leak indirect publication mentions (e.g. 91mobiles/Smartprix) into direct store filters
        if (!offer.directRetailer) return false
        val rawId = offer.retailerId.trim().lowercase(Locale.US)
        if (rawId.startsWith("reported_")) return false

        val targetId = storeFilterToRetailerId(storeFilter) ?: return true
        val offerId = rawId.ifEmpty { inferRetailerId(offer.retailer, offer.productUrl) }

        if (offerId == targetId) return true
        if (targetId == "amazon_india" && offerId == "amazon") {
            val host = extractHost(offer.productUrl)
            // Keep Amazon.in or generic Amazon when user asked for Amazon, block explicit US amazon.com
            return host.isEmpty() || host.endsWith("amazon.in")
        }
        return false
    }

    fun splitVerifiedAndPartialOffers(offers: List<RetailerOffer>): Pair<List<RetailerOffer>, List<RetailerOffer>> {
        val verified = ArrayList<RetailerOffer>()
        val partial = ArrayList<RetailerOffer>()
        for (offer in offers) {
            if (offer.directRetailer && offer.verificationStatus.equals("VERIFIED", ignoreCase = true)) {
                verified.add(offer)
            } else {
                partial.add(offer)
            }
        }
        return verified to partial
    }

    fun sortOffers(offers: List<RetailerOffer>, sortOption: OfferSortOption): List<RetailerOffer> {
        return when (sortOption) {
            OfferSortOption.LOWEST_PRICE -> offers.sortedWith(
                compareBy<RetailerOffer> { it.price }.thenBy { it.retailer.lowercase(Locale.US) }
            )
            OfferSortOption.HIGHEST_PRICE -> offers.sortedWith(
                compareByDescending<RetailerOffer> { it.price }.thenBy { it.retailer.lowercase(Locale.US) }
            )
            OfferSortOption.RETAILER_NAME -> offers.sortedWith(
                compareBy<RetailerOffer> { it.retailer.lowercase(Locale.US) }.thenBy { it.price }
            )
            OfferSortOption.RECENTLY_CHECKED -> offers.sortedWith(
                compareByDescending<RetailerOffer> { it.retrievedAt ?: "" }.thenBy { it.price }
            )
        }
    }

    fun sameVariantOffers(
        offers: List<RetailerOffer>,
        preferredVariantKey: String? = null
    ): List<RetailerOffer> {
        if (offers.isEmpty()) return emptyList()
        val keyFn: (RetailerOffer) -> String = { o ->
            o.variantKey?.takeIf { it.isNotBlank() }
                ?: o.variant.trim().lowercase(Locale.US).ifBlank { "standard" }
        }
        val targetKey = preferredVariantKey?.takeIf { it.isNotBlank() } ?: keyFn(offers.first())
        val matching = offers.filter { keyFn(it) == targetKey }
        return if (matching.isNotEmpty()) matching else listOf(offers.first())
    }

    fun formatInrAmount(amount: Double): String {
        val rounded = kotlin.math.round(amount).toLong()
        return String.format(Locale("en", "IN"), "₹%,d", rounded)
    }

    fun formatCurrencyAmount(amount: Double, currency: String = "INR"): String {
        val rounded = kotlin.math.round(amount).toLong()
        return if (currency.equals("USD", ignoreCase = true)) {
            String.format(Locale.US, "$%,d", rounded)
        } else {
            String.format(Locale("en", "IN"), "₹%,d", rounded)
        }
    }

    fun filterAndSortItems(
        items: List<ProductSearchResult>,
        storeFilter: String?,
        sortOption: OfferSortOption
    ): List<ProductSearchResult> {
        val allStores = isAllStores(storeFilter)
        val filtered = ArrayList<ProductSearchResult>()

        for (item in items) {
            if (allStores) {
                val sortedOffers = sortOffers(item.retailerOffers, sortOption)
                if (sortedOffers.isEmpty()) {
                    filtered.add(item)
                } else {
                    val primaryOffers = sameVariantOffers(sortedOffers, item.variantKey)
                    val leadCurrency = primaryOffers.firstOrNull()?.currency ?: item.currency
                    val sameCurrOffers = primaryOffers.filter { it.currency.equals(leadCurrency, ignoreCase = true) }
                    val prices = (if (sameCurrOffers.isNotEmpty()) sameCurrOffers else primaryOffers).map { it.price }
                    val minP = prices.minOrNull()
                    val maxP = prices.maxOrNull()
                    val recomputedPrice = when {
                        minP == null -> item.price
                        maxP == null || kotlin.math.abs(maxP - minP) < 1.0 -> formatCurrencyAmount(minP, leadCurrency)
                        else -> "${formatCurrencyAmount(minP, leadCurrency)} – ${formatCurrencyAmount(maxP, leadCurrency)}"
                    }
                    val lead = sortedOffers.first()
                    val recomputedStore = if (sortedOffers.size > 1) {
                        "${lead.retailer} (${sortedOffers.size} offers)"
                    } else {
                        lead.retailer
                    }
                    filtered.add(
                        item.copy(
                            retailerOffers = sortedOffers,
                            price = if (item.priceStatus == "verified_from_source") recomputedPrice else item.price,
                            store = recomputedStore,
                            lowestVerifiedPrice = minP ?: item.lowestVerifiedPrice,
                            highestVerifiedPrice = maxP ?: item.highestVerifiedPrice,
                            productUrl = lead.productUrl ?: item.productUrl
                        )
                    )
                }
            } else {
                val matchingOffers = sortOffers(
                    item.retailerOffers.filter { offerMatchesStore(it, storeFilter) },
                    sortOption
                )
                if (matchingOffers.isNotEmpty()) {
                    val primaryOffers = sameVariantOffers(matchingOffers, item.variantKey)
                    val lead = matchingOffers.first()
                    val leadCurrency = primaryOffers.firstOrNull()?.currency ?: lead.currency
                    val sameCurrOffers = primaryOffers.filter { it.currency.equals(leadCurrency, ignoreCase = true) }
                    val prices = (if (sameCurrOffers.isNotEmpty()) sameCurrOffers else primaryOffers).map { it.price }
                    val minP = prices.minOrNull()
                    val maxP = prices.maxOrNull()
                    val priceText = when {
                        minP == null -> item.price
                        maxP == null || kotlin.math.abs(maxP - minP) < 1.0 -> formatCurrencyAmount(minP, leadCurrency)
                        else -> "${formatCurrencyAmount(minP, leadCurrency)} – ${formatCurrencyAmount(maxP, leadCurrency)}"
                    }
                    val storeLabel = if (matchingOffers.size > 1) {
                        "${lead.retailer} (${matchingOffers.size} offers)"
                    } else {
                        lead.retailer
                    }
                    val hasVerified = matchingOffers.any {
                        it.verificationStatus.equals("VERIFIED", ignoreCase = true)
                    }
                    filtered.add(
                        item.copy(
                            price = priceText,
                            store = storeLabel,
                            productUrl = lead.productUrl ?: item.productUrl,
                            retailerOffers = matchingOffers,
                            priceStatus = "verified_from_source",
                            verificationStatus = if (hasVerified) "VERIFIED" else "PARTIALLY_VERIFIED",
                            lowestVerifiedPrice = minP,
                            highestVerifiedPrice = maxP,
                            currency = leadCurrency,
                            variant = lead.variant.takeIf { it.isNotBlank() && it != "Standard" } ?: item.variant
                        )
                    )
                } else if (item.retailerOffers.isEmpty() && item.priceStatus == "verified_from_source") {
                    // Fallback check only if item had no nested offers list
                    val targetId = storeFilterToRetailerId(storeFilter)
                    val inferred = inferRetailerId(item.store, item.productUrl)
                    if (targetId != null && inferred == targetId) {
                        filtered.add(item)
                    }
                }
            }
        }

        return when (sortOption) {
            OfferSortOption.LOWEST_PRICE -> filtered.sortedWith(
                compareBy<ProductSearchResult> { it.lowestVerifiedPrice ?: Double.MAX_VALUE }
            )
            OfferSortOption.HIGHEST_PRICE -> filtered.sortedWith(
                compareByDescending<ProductSearchResult> { it.lowestVerifiedPrice ?: -1.0 }
            )
            OfferSortOption.RETAILER_NAME -> filtered.sortedWith(
                compareBy<ProductSearchResult> { it.store.lowercase(Locale.US) }
            )
            OfferSortOption.RECENTLY_CHECKED -> filtered
        }
    }
}
