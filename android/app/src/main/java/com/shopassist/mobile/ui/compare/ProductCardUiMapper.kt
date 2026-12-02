package com.shopassist.mobile.ui.compare

import com.shopassist.mobile.UrlValidator
import com.shopassist.mobile.data.models.ProductResearchResponse
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.RetailerOffer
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
    val variantComparisonNote: String?,
    val ratingText: String,
    val hasRealRating: Boolean,
    val descriptionText: String?,
    val specsLines: List<String>,
    val specsFormattedText: String?,
    val verifiedOffers: List<RetailerOffer>,
    val partialOffers: List<RetailerOffer>,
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

    fun isSafeHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        return (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)) &&
            UrlValidator.isValidHttpUrl(trimmed)
    }

    fun map(product: ProductSearchResult): ProductCardUiState {
        val hasDirectUrl = isSafeHttpUrl(product.productUrl)
        val hasVerifiedOffer = product.retailerOffers.isNotEmpty() || product.priceStatus == "verified_from_source"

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
        val isMissingPrice = rawPrice.isEmpty() ||
            rawPrice.equals("null", ignoreCase = true) ||
            rawPrice.equals("Live price unavailable", ignoreCase = true) ||
            rawPrice.equals("Price unavailable", ignoreCase = true) ||
            rawPrice.equals("Live price not in retrieved sources", ignoreCase = true) ||
            isNotAnnounced ||
            product.priceStatus == "unavailable"

        val isVerifiedPrice = product.priceStatus == "verified_from_source" && hasDirectUrl

        val shortTime = product.retrievedAt?.takeIf { it.isNotBlank() }
            ?.replace("T", " ")
            ?.substringBefore("+")
            ?.substringBefore(".")

        val (priceText, priceSubtext, priceStyle) = when {
            isNotAnnounced -> Triple(
                "Price not officially announced",
                "Product is unreleased or unannounced — no verified retailer price",
                PriceStyle.UNAVAILABLE
            )
            isMissingPrice -> Triple(
                "Live price unavailable",
                "No reliable live retailer price was retrieved from sources",
                PriceStyle.UNAVAILABLE
            )
            isVerifiedPrice -> {
                val offerCount = product.retailerOffers.size
                val sub = buildString {
                    append("Verified Price")
                    if (offerCount > 1) append(" ($offerCount offers)")
                    if (shortTime != null) append(" • $shortTime UTC")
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
                }
                Triple(safeEstimateText, basisNote, PriceStyle.AI_ESTIMATE)
            }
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

        val (verifiedOffers, partialOffers) = RetailerFilterEngine.splitVerifiedAndPartialOffers(
            product.retailerOffers
        )

        val showImage = isSafeHttpUrl(product.thumbnail)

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
            variantComparisonNote = product.variantComparisonNote?.trim()?.takeIf { it.isNotBlank() },
            ratingText = ratingText,
            hasRealRating = hasRealRating,
            descriptionText = descriptionText,
            specsLines = cleanSpecs,
            specsFormattedText = specsFormattedText,
            verifiedOffers = verifiedOffers,
            partialOffers = partialOffers,
            showImage = showImage,
            showVisitRetailer = hasDirectUrl,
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
            if (!product.retrievedAt.isNullOrBlank()) {
                append("Retrieved At: ${product.retrievedAt}\n")
            }

            if (product.retailerOffers.isNotEmpty()) {
                append("\nRETAILER PRICE COMPARISON (${product.retailerOffers.size})\n")
                product.retailerOffers.forEach { offer ->
                    val discountStr = offer.discount?.let { " • $it" } ?: ""
                    val variantStr = offer.variant.takeIf { it.isNotBlank() && it != "Standard" }?.let { " ($it)" } ?: ""
                    val (statusLabel, _) = ProductCardUiMapper.formatVerificationLabel(offer.verificationStatus)
                    append("• ${offer.retailer}$variantStr: ${offer.priceDisplay}$discountStr [$statusLabel]\n")
                    if (!offer.retrievedAt.isNullOrBlank()) {
                        append("  Checked: ${offer.retrievedAt}\n")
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
                    if (!src.retrievedAt.isNullOrBlank()) {
                        append("  Retrieved: ${src.retrievedAt}\n")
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
