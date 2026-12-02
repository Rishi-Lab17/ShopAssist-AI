package com.shopassist.mobile.ui.compare

import com.shopassist.mobile.data.models.ProductResearchResponse
import com.shopassist.mobile.data.models.ProductSearchResult
import java.util.Locale

enum class VerificationStyle {
    VERIFIED,
    GROUNDED_NO_PRICE,
    UNVERIFIED_ESTIMATE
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
    val title: String,
    val priceText: String,
    val priceSubtext: String,
    val priceStyle: PriceStyle,
    val ratingText: String,
    val hasRealRating: Boolean,
    val descriptionText: String?,
    val specsLines: List<String>,
    val specsFormattedText: String?,
    val showImage: Boolean,
    val primaryActionText: String,
    val hasDirectUrl: Boolean
)

object CompareStatusFormatter {

    fun formatResultsStatus(query: String, response: ProductResearchResponse): String {
        val cleanQuery = query.trim()
        val count = response.items.size
        if (count == 0) {
            return "No research results found for \"$cleanQuery\". Try a broader product name."
        }
        return if (response.groundingUsed) {
            if (count == 1) {
                "Found 1 verified grounded result for \"$cleanQuery\"."
            } else {
                "Found $count verified grounded results for \"$cleanQuery\"."
            }
        } else {
            if (count == 1) {
                "Found 1 AI research result for \"$cleanQuery\"."
            } else {
                "Found $count AI research results for \"$cleanQuery\"."
            }
        }
    }
}

object ProductCardUiMapper {

    fun map(product: ProductSearchResult): ProductCardUiState {
        val hasDirectUrl = !product.productUrl.isNullOrBlank()
        val isVerifiedGrounded = product.verificationStatus == "verified_grounded"
        val isGroundedNoPrice = product.verificationStatus == "grounded_without_price"

        val sourceBadgeText = when {
            isVerifiedGrounded || isGroundedNoPrice -> {
                product.store.trim().takeIf { it.isNotBlank() } ?: "Verified Source"
            }
            product.store.contains("filter", ignoreCase = true) -> {
                val filteredStore = product.store.substringAfter("(")
                    .substringBefore(" filter")
                    .trim()
                if (filteredStore.isNotBlank()) "AI Research • $filteredStore" else "AI Research"
            }
            hasDirectUrl && product.store.isNotBlank() &&
                !product.store.contains("AI Research", ignoreCase = true) -> {
                product.store.trim()
            }
            else -> "AI Research"
        }

        val (verificationBadgeText, verificationStyle) = when {
            isVerifiedGrounded -> "Verified Source" to VerificationStyle.VERIFIED
            isGroundedNoPrice -> "Grounded Source" to VerificationStyle.GROUNDED_NO_PRICE
            hasDirectUrl && product.priceStatus == "verified_from_source" -> {
                "Verified Source" to VerificationStyle.VERIFIED
            }
            else -> "Unverified Estimate" to VerificationStyle.UNVERIFIED_ESTIMATE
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

        val title = product.title.trim().ifBlank {
            listOfNotNull(brandPart, modelPart).joinToString(" ").ifBlank { "Untitled Product" }
        }

        val rawPrice = product.price.trim()
        val isMissingPrice = rawPrice.isEmpty() ||
            rawPrice.equals("null", ignoreCase = true) ||
            rawPrice.equals("Live price unavailable", ignoreCase = true) ||
            rawPrice.equals("Price unavailable", ignoreCase = true) ||
            rawPrice.equals("Live price not in retrieved sources", ignoreCase = true) ||
            product.priceStatus == "unavailable"

        val isVerifiedPrice = product.priceStatus == "verified_from_source" ||
            (product.priceStatus == null && hasDirectUrl && isVerifiedGrounded)

        val (priceText, priceSubtext, priceStyle) = when {
            isMissingPrice -> Triple(
                "Live price unavailable",
                "Live retailer pricing unavailable in AI research mode",
                PriceStyle.UNAVAILABLE
            )
            isVerifiedPrice -> Triple(
                rawPrice,
                "Verified from retrieved source",
                PriceStyle.VERIFIED
            )
            else -> {
                val alreadyLabeledEstimate = rawPrice.contains("est", ignoreCase = true) ||
                    rawPrice.contains("unverified", ignoreCase = true) ||
                    rawPrice.contains("approx", ignoreCase = true)
                val safeEstimateText = if (alreadyLabeledEstimate) {
                    rawPrice
                } else {
                    "$rawPrice (AI Estimate)"
                }
                Triple(
                    safeEstimateText,
                    "Unverified AI estimate — check retailer for live price",
                    PriceStyle.AI_ESTIMATE
                )
            }
        }

        val hasRealRating = product.rating != null && !product.rating.isNaN() && product.rating > 0.0
        val ratingText = if (hasRealRating) {
            buildString {
                append("★ ").append(String.format(Locale.US, "%.1f", product.rating))
                if (product.reviews != null && product.reviews > 0) {
                    append(" (").append(product.reviews).append(")")
                }
            }
        } else {
            "Rating unavailable"
        }

        val cleanSpecs = product.specs
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(3)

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

        val showImage = !product.thumbnail.isNullOrBlank() &&
            (product.thumbnail.trim().startsWith("https://", ignoreCase = true) ||
                product.thumbnail.trim().startsWith("http://", ignoreCase = true))

        val primaryActionText = if (hasDirectUrl) "Visit Source" else "View Details"

        return ProductCardUiState(
            sourceBadgeText = sourceBadgeText,
            verificationBadgeText = verificationBadgeText,
            verificationStyle = verificationStyle,
            brandModelSubtitle = brandModelSubtitle,
            title = title,
            priceText = priceText,
            priceSubtext = priceSubtext,
            priceStyle = priceStyle,
            ratingText = ratingText,
            hasRealRating = hasRealRating,
            descriptionText = descriptionText,
            specsLines = cleanSpecs,
            specsFormattedText = specsFormattedText,
            showImage = showImage,
            primaryActionText = primaryActionText,
            hasDirectUrl = hasDirectUrl
        )
    }
}
