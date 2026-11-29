package com.shopassist.mobile.data.models

data class ProductSearchResult(
    val title: String,
    val price: String,
    val store: String,
    val thumbnail: String? = null,
    val productUrl: String? = null,
    val rating: Double? = null,
    val reviews: Int? = null,
    val delivery: String? = null
)
