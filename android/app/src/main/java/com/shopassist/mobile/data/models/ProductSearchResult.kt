package com.shopassist.mobile.data.models

data class SourceLink(
    val title: String,
    val url: String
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
    val sourceUrls: List<SourceLink> = emptyList()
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
    val items: List<ProductSearchResult>
)
