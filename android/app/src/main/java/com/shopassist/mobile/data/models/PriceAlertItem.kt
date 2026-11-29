package com.shopassist.mobile.data.models

data class PriceAlertItem(
    val id: Int,
    val product: String,
    val targetPrice: Double,
    val store: String = "Any store",
    val currentPrice: Double? = null,
    val currentSource: String? = null,
    val currentTitle: String? = null,
    val productUrl: String? = null,
    val status: String = "waiting",
    val lastChecked: String? = null,
    val nextCheck: String? = null,
    val alerted: Boolean = false,
    val lastError: String? = null,
    val createdAt: String? = null,
    val email: String? = null
)
