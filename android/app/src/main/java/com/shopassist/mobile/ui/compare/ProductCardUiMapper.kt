package com.shopassist.mobile.ui.compare

import com.shopassist.mobile.UrlValidator
import com.shopassist.mobile.data.models.ProductResearchResponse
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.RetailerOffer
import com.shopassist.mobile.ui.util.TimestampFormatter
import java.util.Locale

enum class VerificationStyle {
    VERIFIED,
    PARTIALLY_VERIFIED,
    UNVERIFIED,
    CONFLICTING,
    UNAVAILABLE
}

enum class PriceStyle {
    VERIFIED,
    AI_ESTIMATE,
    UNAVAILABLE
}

data class ProductCardUiState(
    val sourceBadgeText: String,
    val verificationBadgeText: String,
    val verificationStyle: VerificationStyle,
    val brandModelSubtitle: String?,
    val variantBadgeText: String?,
    val title: String,
    val priceText: String,
    val priceSubtext: String,
    val priceStyle: PriceStyle,
    val sellerAvailabilityText: String?,
    val conditionalDiscountsText: String?,
    val retailerUnavailableSummary: String?,
    val variantComparisonNote: String?,
    val ratingText: String,
    val hasRealRating: Boolean,
    val descriptionText: String?,
    val specsLines: List<String>,
    val specsFormattedText: String?,
    val verifiedOffers: List<RetailerOffer>,
    val partialOffers: List<RetailerOffer>,
    val thirdPartyOffers: List<RetailerOffer>,
    val showImage: Boolean,
    val showVisitRetailer: Boolean,
    val hasDirectUrl: Boolean
)

object CompareStatusFormatter {

    fun formatResultsStatus(
        query: String,
        response: ProductResearchResponse,
        displayedCount: Int = response.items.size,
        selectedStore: String = "All Stores"
    ): String {
        val cleanQuery = query.trim()
        if (displayedCount == 0) {
            return if (!RetailerFilterEngine.isAllStores(selectedStore)) {
                "No verified offers from $selectedStore found for \"$cleanQuery\"."
            } else {
                "No verified results found for \"$cleanQuery\". Try a broader product name."
            }
        }
        val staleTag = if (response.priceStale) " • Stale cache (tap Refresh for live check)" else ""
        val excludedTag = if (response.excludedResultsCount > 0) {
            " • ${response.excludedResultsCount} irrelevant filtered"
        } else {
            ""
        }
        val storeTag = if (!RetailerFilterEngine.isAllStores(selectedStore)) " • Store: $selectedStore" else ""
        val base = if (response.groundingUsed) {
            val noun = if (displayedCount == 1) "verified research result" else "verified research results"
            "Found $displayedCount $noun via ${response.provider} for \"$cleanQuery\"."
        } else {
            val noun = if (displayedCount == 1) "unverified result" else "unverified results"
            "Found $displayedCount $noun for \"$cleanQuery\" (no web sources retrieved)."
        }
        return "$base$storeTag$excludedTag$staleTag"
    }
}

object ProductCardUiMapper {

    fun formatVerificationLabel(status: String?): Pair<String, VerificationStyle> {
        return when (status?.trim()?.uppercase(Locale.US)) {
            "VERIFIED", "VERIFIED_GROUNDED" -> "Verified" to VerificationStyle.VERIFIED
            "PARTIALLY_VERIFIED", "GROUNDED_WITHOUT_PRICE" -> "Partially Verified" to VerificationStyle.PARTIALLY_VERIFIED
            "CONFLICTING" -> "Conflicting" to VerificationStyle.CONFLICTING
            "UNAVAILABLE" -> "Unavailable" to VerificationStyle.UNAVAILABLE
            "UNVERIFIED", "AI_ESTIMATE_UNVERIFIED", null, "" -> "Unverified" to VerificationStyle.UNVERIFIED
            else -> "Unverified" to VerificationStyle.UNVERIFIED
        }
    }

    fun formatFreshnessLabel(freshnessStatus: String?): String? {
        return when (freshnessStatus?.trim()?.lowercase(Locale.US)) {
            "fresh" -> "Fresh check"
            "aging" -> "Aging (<24h)"
            "stale" -> "Stale (>24h)"
            else -> null
        }
    }

    fun isSafeHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        return (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)) &&
            UrlValidator.isValidHttpUrl(trimmed)
    }

    fun map(product: ProductSearchResult): ProductCardUiState {
        val (verifiedOffers, partialOffers) = RetailerFilterEngine.splitVerifiedAndPartialOffers(
            product.retailerOffers
        )
        val hasDirectUrl = isSafeHttpUrl(product.productUrl)
        val hasVerifiedOffer = verifiedOffers.isNotEmpty() ||
            (product.priceStatus == "verified_from_source" && !product.freshnessStatus.equals("stale", ignoreCase = true))

        val (verificationBadgeText, verificationStyle) = formatVerificationLabel(product.verificationStatus)

        val sourceBadgeText = when {
            hasVerifiedOffer && product.store.isNotBlank() -> product.store.trim()
            product.store.contains("filter", ignoreCase = true) -> {
                val filteredStore = product.store.substringAfter("(")
                    .substringBefore(" filter")
                    .trim()
                if (filteredStore.isNotBlank()) filteredStore else "No verified retailer"
            }
            product.sources.isNotEmpty() -> product.sources.first().name
            product.store.isNotBlank() -> product.store.trim()
            else -> "No verified retailer"
        }

        val brandPart = product.brand?.trim()?.takeIf { it.isNotBlank() }
        val modelPart = product.model?.trim()?.takeIf {
            it.isNotBlank() && !it.equals(brandPart, ignoreCase = true)
        }
        val categoryPart = product.category?.trim()?.takeIf { it.isNotBlank() }
        val brandModelList = listOfNotNull(brandPart, modelPart, categoryPart)
        val brandModelSubtitle = if (brandModelList.isNotEmpty()) {
            brandModelList.joinToString(" • ")
        } else {
            null
        }

        val variantParts = listOfNotNull(
            product.variant?.trim()?.takeIf { it.isNotBlank() && !it.equals("Standard", ignoreCase = true) },
            product.condition?.trim()?.takeIf { it.isNotBlank() && !it.equals("new", ignoreCase = true) }
        )
        val variantBadgeText = if (variantParts.isNotEmpty()) {
            "Variant: ${variantParts.joinToString(" • ")}"
        } else {
            null
        }

        val title = product.title.trim().ifBlank {
            listOfNotNull(brandPart, modelPart).joinToString(" ").ifBlank { "Untitled Product" }
        }

        val rawPrice = product.price.trim()
        val isNotAnnounced = rawPrice.equals("Price not officially announced", ignoreCase = true)
        val isStalePrice = product.freshnessStatus.equals("stale", ignoreCase = true)
        val isMissingPrice = rawPrice.isEmpty() ||
            rawPrice.equals("null", ignoreCase = true) ||
            rawPrice.equals("Live price unavailable", ignoreCase = true) ||
            rawPrice.equals("Live retailer prices could not be verified.", ignoreCase = true) ||
            rawPrice.equals("Price unavailable", ignoreCase = true) ||
            rawPrice.equals("Live price not in retrieved sources", ignoreCase = true) ||
            isNotAnnounced ||
            isStalePrice ||
            product.priceStatus == "unavailable"

        val isVerifiedPrice = product.priceStatus == "verified_from_source" &&
            hasDirectUrl &&
            !isStalePrice

        val istTime = TimestampFormatter.formatToIst(product.retrievedAt)

        val (priceText, priceSubtext, priceStyle) = when {
            isNotAnnounced -> Triple(
                "Price not officially announced",
                "Product is unreleased or unannounced — no verified retailer price",
                PriceStyle.UNAVAILABLE
            )
            isMissingPrice -> {
                val displayMsg = if (rawPrice.contains("could not be verified", ignoreCase = true)) {
                    rawPrice
                } else {
                    RetailerFilterEngine.UNAVAILABLE_PRICE_MESSAGE
                }
                val reason = product.estimateReasonUnverified?.takeIf { it.isNotBlank() }
                    ?: if (isStalePrice) {
                        "Cached price is older than 24 hours — tap Refresh to recheck live stores"
                    } else {
                        "No live in-stock Tier-1/Tier-2 retailer price retrieved"
                    }
                val sub = if (istTime != null) "$reason • Checked $istTime" else reason
                Triple(displayMsg, sub, PriceStyle.UNAVAILABLE)
            }
            isVerifiedPrice -> {
                val offerCount = verifiedOffers.size.takeIf { it > 0 } ?: product.retailerOffers.size
                val freshnessTag = formatFreshnessLabel(product.freshnessStatus)
                val sub = buildString {
                    append("Retailer price verified")
                    if (offerCount > 1) append(" ($offerCount offers)")
                    if (freshnessTag != null) append(" • $freshnessTag")
                    if (istTime != null) append(" • $istTime")
                }
                Triple(rawPrice, sub, PriceStyle.VERIFIED)
            }
            else -> {
                val alreadyLabeledEstimate = rawPrice.contains("est", ignoreCase = true) ||
                    rawPrice.contains("unverified", ignoreCase = true) ||
                    rawPrice.contains("approx", ignoreCase = true)
                val safeEstimateText = if (alreadyLabeledEstimate) {
                    rawPrice
                } else {
                    "Est. $rawPrice (Unverified Estimate)"
                }
                val basisNote = buildString {
                    append("Unverified Estimate")
                    if (!product.estimateBasis.isNullOrBlank()) {
                        append(" • Basis: ").append(product.estimateBasis)
                    }
                    if (!product.estimateReferenceDate.isNullOrBlank()) {
                        append(" (").append(product.estimateReferenceDate).append(")")
                    }
                    if (istTime != null) {
                        append(" • ").append(istTime)
                    }
                }
                Triple(safeEstimateText, basisNote, PriceStyle.AI_ESTIMATE)
            }
        }

        val leadVerified = verifiedOffers.firstOrNull()
        val sellerText = (leadVerified?.sellerName ?: product.sellerName)?.trim()?.takeIf { it.isNotBlank() }
            ?.let { "Seller: $it" }
        val availText = (leadVerified?.availability ?: product.availability)?.trim()?.takeIf { it.isNotBlank() }
        val sellerAvailabilityText = listOfNotNull(sellerText, availText)
            .takeIf { it.isNotEmpty() }
            ?.joinToString(" • ")

        val discountsList = if (leadVerified != null && leadVerified.conditionalDiscounts.isNotEmpty()) {
            leadVerified.conditionalDiscounts
        } else {
            product.conditionalDiscounts
        }
        val conditionalDiscountsText = discountsList
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(2)
            .takeIf { it.isNotEmpty() }
            ?.joinToString("; ")
            ?.let { "Conditional offers (excluded from base price): $it" }

        val unavailableLines = product.retailerStatuses.values
            .filter { it.tier == "tier1_direct" && (it.status == "blocked" || it.status == "unavailable") }
            .mapNotNull { st ->
                val reason = st.errorReason?.trim()?.takeIf { it.isNotBlank() } ?: st.status
                "${st.retailerName}: $reason"
            }
            .take(3)
        val retailerUnavailableSummary = if (!isVerifiedPrice && unavailableLines.isNotEmpty()) {
            unavailableLines.joinToString("\n")
        } else {
            null
        }

        val hasRealRating = product.rating != null && !product.rating.isNaN() && product.rating > 0.0
        val ratingText = if (hasRealRating) {
            buildString {
                append("★ ").append(String.format(Locale.US, "%.1f", product.rating))
                if (product.reviews != null && product.reviews > 0) {
                    append(" (").append(product.reviews).append(" reviews)")
                }
            }
        } else {
            "Rating unavailable"
        }

        val cleanSpecs = product.specs
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(4)

        val specsFormattedText = if (cleanSpecs.isNotEmpty()) {
            cleanSpecs.joinToString("\n") { "• $it" }
        } else {
            null
        }

        val descriptionText = product.bestFor?.trim()?.takeIf { it.isNotBlank() }
            ?: if (cleanSpecs.isEmpty()) {
                product.delivery?.trim()?.takeIf { it.isNotBlank() }
            } else {
                null
            }

        val showImage = isSafeHttpUrl(product.thumbnail)
        val showOpenListing = isVerifiedPrice && hasDirectUrl

        return ProductCardUiState(
            sourceBadgeText = sourceBadgeText,
            verificationBadgeText = verificationBadgeText,
            verificationStyle = verificationStyle,
            brandModelSubtitle = brandModelSubtitle,
            variantBadgeText = variantBadgeText,
            title = title,
            priceText = priceText,
            priceSubtext = priceSubtext,
            priceStyle = priceStyle,
            sellerAvailabilityText = sellerAvailabilityText,
            conditionalDiscountsText = conditionalDiscountsText,
            retailerUnavailableSummary = retailerUnavailableSummary,
            variantComparisonNote = product.variantComparisonNote?.trim()?.takeIf { it.isNotBlank() },
            ratingText = ratingText,
            hasRealRating = hasRealRating,
            descriptionText = descriptionText,
            specsLines = cleanSpecs,
            specsFormattedText = specsFormattedText,
            verifiedOffers = verifiedOffers,
            partialOffers = partialOffers,
            thirdPartyOffers = product.thirdPartyOffers,
            showImage = showImage,
            showVisitRetailer = showOpenListing,
            hasDirectUrl = hasDirectUrl
        )
    }
}

object ProductDetailsFormatter {

    fun formatDetailsBody(
        product: ProductSearchResult,
        comparisonSummary: String = "",
        disclaimer: String = ""
    ): String {
        val ui = ProductCardUiMapper.map(product)
        return buildString {
            if (!product.brand.isNullOrBlank() || !product.model.isNullOrBlank()) {
                append("Brand & Model: ${listOfNotNull(product.brand, product.model).joinToString(" • ")}\n")
            }
            if (!product.variant.isNullOrBlank() && !product.variant.equals("Standard", ignoreCase = true)) {
                append("Exact Variant: ${product.variant}\n")
            }
            if (!product.category.isNullOrBlank()) {
                append("Category: ${product.category}\n")
            }
            append("Overall Verification: ${ui.verificationBadgeText}\n")
            append("Price: ${ui.priceText} (${ui.priceSubtext})\n")
            if (!ui.sellerAvailabilityText.isNullOrBlank()) {
                append("${ui.sellerAvailabilityText}\n")
            }
            if (!ui.conditionalDiscountsText.isNullOrBlank()) {
                append("${ui.conditionalDiscountsText}\n")
            }
            if (!ui.variantComparisonNote.isNullOrBlank()) {
                append("Variant Note: ${ui.variantComparisonNote}\n")
            }

            if (product.priceStatus == "ai_estimate") {
                if (!product.estimateBasis.isNullOrBlank()) {
                    append("Estimate Basis: ${product.estimateBasis}\n")
                }
                if (!product.estimateReferenceDate.isNullOrBlank()) {
                    append("Reference Date: ${product.estimateReferenceDate}\n")
                }
                if (!product.estimateReasonUnverified.isNullOrBlank()) {
                    append("Why Unverified: ${product.estimateReasonUnverified}\n")
                }
            }
            val retrievedIst = TimestampFormatter.formatToIst(product.retrievedAt)
            if (!retrievedIst.isNullOrBlank()) {
                append("Retrieved At: $retrievedIst\n")
            }

            if (product.retailerOffers.isNotEmpty()) {
                append("\nRETAILER PRICE COMPARISON (${product.retailerOffers.size})\n")
                product.retailerOffers.forEach { offer ->
                    val discountStr = offer.discount?.let { " • $it" } ?: ""
                    val variantStr = offer.variant.takeIf { it.isNotBlank() && it != "Standard" }?.let { " ($it)" } ?: ""
                    val (statusLabel, _) = ProductCardUiMapper.formatVerificationLabel(offer.verificationStatus)
                    val sellerPart = offer.sellerName?.takeIf { it.isNotBlank() }?.let { " • Seller: $it" } ?: ""
                    val stockPart = if (!offer.inStock) " [Out of stock]" else ""
                    append("• ${offer.retailer}$variantStr: ${offer.priceDisplay}$discountStr$sellerPart [$statusLabel]$stockPart\n")
                    if (offer.conditionalDiscounts.isNotEmpty()) {
                        append("  Conditional Offers: ${offer.conditionalDiscounts.joinToString("; ")}\n")
                    }
                    val offerIst = TimestampFormatter.formatToIst(offer.retrievedAt)
                    if (!offerIst.isNullOrBlank()) {
                        append("  Checked: $offerIst\n")
                    }
                }
            }

            if (product.thirdPartyOffers.isNotEmpty()) {
                append("\nTHIRD-PARTY COMPARISON REFERENCES (UNVERIFIED) (${product.thirdPartyOffers.size})\n")
                product.thirdPartyOffers.forEach { t ->
                    val refSite = t.sourceName ?: t.retailer
                    val mentioned = t.mentionedRetailer?.let { " (mentions $it)" } ?: ""
                    append("• $refSite$mentioned: ${t.priceDisplay} [Unverified reference]\n")
                }
            }

            if (product.retailerStatuses.isNotEmpty()) {
                val unavailableStores = product.retailerStatuses.values
                    .filter { it.tier == "tier1_direct" && it.status != "available" }
                if (unavailableStores.isNotEmpty()) {
                    append("\nRETAILER CHECK STATUS\n")
                    unavailableStores.forEach { st ->
                        append("• ${st.retailerName}: ${st.errorReason ?: st.status}\n")
                    }
                }
            }

            if (product.verifiedFacts.isNotEmpty()) {
                append("\nFACT-LEVEL VERIFICATION\n")
                product.verifiedFacts.forEach { fact ->
                    val (statusLabel, _) = ProductCardUiMapper.formatVerificationLabel(fact.status)
                    val valDisplay = fact.value?.takeIf { it.isNotBlank() } ?: "Unavailable"
                    val srcInfo = fact.sourceName?.let { " • Source: $it" } ?: ""
                    append("• ${fact.label}: $valDisplay [$statusLabel]$srcInfo\n")
                }
            } else if (product.specs.isNotEmpty()) {
                append("\nSPECIFICATIONS\n")
                product.specs.forEach { append("• $it\n") }
            }

            if (product.pros.isNotEmpty()) {
                append("\nSTRENGTHS\n")
                product.pros.forEach { append("+ $it\n") }
            }
            if (product.cons.isNotEmpty()) {
                append("\nTRADE-OFFS\n")
                product.cons.forEach { append("- $it\n") }
            }
            if (!product.bestFor.isNullOrBlank()) {
                append("\nBest For: ${product.bestFor}\n")
            }
            if (comparisonSummary.isNotBlank()) {
                append("\nCOMPARISON / VERDICT\n$comparisonSummary\n")
            }

            append("\nSOURCES\n")
            if (product.sources.isNotEmpty()) {
                product.sources.forEach { src ->
                    append("• ${src.name}\n")
                    append("  URL: ${src.url}\n")
                    append("  Supports: ${src.supportedInfo}\n")
                    val srcIst = TimestampFormatter.formatToIst(src.retrievedAt)
                    if (!srcIst.isNullOrBlank()) {
                        append("  Retrieved: $srcIst\n")
                    }
                }
            } else if (product.sourceUrls.isNotEmpty()) {
                product.sourceUrls.forEach { src ->
                    append("• ${src.title}: ${src.url}\n")
                }
            } else {
                append("No retrieved web sources available.\n")
            }

            if (product.excludedResultsCount > 0) {
                append("\nFiltered Out (${product.excludedResultsCount} irrelevant/mismatched results)\n")
            }
            if (disclaimer.isNotBlank()) {
                append("\nNote: $disclaimer")
            }
        }.trim()
    }
}
