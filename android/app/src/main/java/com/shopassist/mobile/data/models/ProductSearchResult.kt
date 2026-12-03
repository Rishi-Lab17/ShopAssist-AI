package com.shopassist.mobile.data.models

data class SourceLink(
    val title: String,
    val url: String
)

data class SourceEvidence(
    val name: String,
    val title: String,
    val url: String,
    val tier: String = "web",
    val supportedInfo: String = "General product reference",
    val retrievedAt: String? = null
)

data class RetailerStatusInfo(
    val retailerId: String,
    val retailerName: String,
    val tier: String = "tier1_direct",
    val status: String = "unavailable",
    val errorReason: String? = null,
    val retrievedAt: String? = null,
    val checkedUrl: String? = null,
    val httpStatus: Int? = null
)

data class RetailerOffer(
    val retailer: String,
    val model: String,
    val variant: String = "Standard",
    val price: Double,
    val priceDisplay: String,
    val currency: String = "INR",
    val discount: String? = null,
    val availability: String? = null,
    val productUrl: String? = null,
    val sourceName: String? = null,
    val sourceUrl: String? = null,
    val retrievedAt: String? = null,
    val verificationStatus: String = "PARTIALLY_VERIFIED",
    val retailerId: String = "",
    val productTitle: String? = null,
    val exactModel: String? = null,
    val variantKey: String? = null,
    val storage: String? = null,
    val ram: String? = null,
    val colour: String? = null,
    val condition: String? = null,
    val modelNumber: String? = null,
    val directRetailer: Boolean = true,
    val originalPrice: Double? = null,
    val originalPriceDisplay: String? = null,
    val rating: Double? = null,
    val reviews: Int? = null,
    val variantSpecified: Boolean = false,
    val sellerName: String? = null,
    val sourceType: String? = null,
    val sourceTitle: String? = null,
    val extractionMethod: String? = null,
    val freshnessStatus: String? = null,
    val variantMatchStatus: String? = null,
    val unavailableReason: String? = null,
    val conditionalDiscounts: List<String> = emptyList(),
    val inStock: Boolean = true,
    val mentionedRetailer: String? = null
)

data class VerifiedFact(
    val fact: String,
    val label: String,
    val value: String?,
    val status: String,
    val sourceName: String? = null,
    val sourceUrl: String? = null,
    val retrievedAt: String? = null
)

data class ProductSearchResult(
    val title: String,
    val price: String,
    val store: String,
    val thumbnail: String? = null,
    val productUrl: String? = null,
    val rating: Double? = null,
    val reviews: Int? = null,
    val delivery: String? = null,
    val brand: String? = null,
    val model: String? = null,
    val category: String? = null,
    val specs: List<String> = emptyList(),
    val pros: List<String> = emptyList(),
    val cons: List<String> = emptyList(),
    val bestFor: String? = null,
    val priceStatus: String? = null,
    val verificationStatus: String? = null,
    val retrievedAt: String? = null,
    val sourceUrls: List<SourceLink> = emptyList(),
    val sources: List<SourceEvidence> = emptyList(),
    val retailerOffers: List<RetailerOffer> = emptyList(),
    val verifiedFacts: List<VerifiedFact> = emptyList(),
    val estimateBasis: String? = null,
    val estimateReferenceDate: String? = null,
    val estimateReasonUnverified: String? = null,
    val currency: String = "INR",
    val excludedResultsCount: Int = 0,
    val excludedReasons: List<String> = emptyList(),
    val productId: String? = null,
    val exactModel: String? = null,
    val variant: String? = null,
    val variantKey: String? = null,
    val storage: String? = null,
    val ram: String? = null,
    val colour: String? = null,
    val condition: String? = null,
    val modelNumber: String? = null,
    val lowestVerifiedPrice: Double? = null,
    val highestVerifiedPrice: Double? = null,
    val variantComparisonNote: String? = null,
    val sellerName: String? = null,
    val conditionalDiscounts: List<String> = emptyList(),
    val availability: String? = null,
    val freshnessStatus: String? = null,
    val sourceType: String? = null,
    val extractionMethod: String? = null,
    val thirdPartyOffers: List<RetailerOffer> = emptyList(),
    val retailerStatuses: Map<String, RetailerStatusInfo> = emptyMap()
)

data class ProductResearchResponse(
    val query: String,
    val queryType: String,
    val provider: String,
    val model: String,
    val researchMode: String,
    val groundingUsed: Boolean,
    val comparisonSummary: String,
    val disclaimer: String,
    val retrievedAt: String?,
    val cached: Boolean,
    val sourceUrls: List<SourceLink>,
    val items: List<ProductSearchResult>,
    val priceStale: Boolean = false,
    val excludedResultsCount: Int = 0,
    val excludedReasons: List<String> = emptyList(),
    val storeFilterApplied: String? = null
)
