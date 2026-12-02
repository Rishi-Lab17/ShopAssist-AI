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
    val email: String? = null,
    val productId: String? = null,
    val exactModel: String? = null,
    val exactVariant: String? = null,
    val initialVerifiedPrice: Double? = null,
    val lastVerifiedPrice: Double? = null,
    val lastCheckStatus: String? = null,
    val historyCount: Int = 0,
    val updatedAt: String? = null
)

data class PriceHistoryEntry(
    val id: Int,
    val alertId: Int,
    val productId: String? = null,
    val variant: String? = null,
    val retailer: String? = null,
    val previousPrice: Double? = null,
    val price: Double? = null,
    val currency: String = "INR",
    val changeAmount: Double? = null,
    val changePercent: Double? = null,
    val outcome: String = "initial",
    val sourceUrl: String? = null,
    val verificationStatus: String? = null,
    val retrievedAt: String? = null
)

data class PriceHistoryStats(
    val totalObservations: Int = 0,
    val verifiedObservations: Int = 0,
    val initialPrice: Double? = null,
    val latestPrice: Double? = null,
    val minPrice: Double? = null,
    val maxPrice: Double? = null
)

data class PriceHistoryResponse(
    val alert: PriceAlertItem,
    val history: List<PriceHistoryEntry>,
    val stats: PriceHistoryStats
)

data class PriceUpdateEvent(
    val id: Int,
    val alertId: Int,
    val product: String,
    val variant: String? = null,
    val retailer: String? = null,
    val previousPrice: Double? = null,
    val currentPrice: Double? = null,
    val difference: Double? = null,
    val targetPrice: Double = 0.0,
    val targetReached: Boolean = false,
    val outcome: String = "unchanged",
    val sourceName: String? = null,
    val sourceUrl: String? = null,
    val checkedAt: String? = null,
    val displayedAt: String? = null,
    val dismissedAt: String? = null
)

data class DailyPriceSummary(
    val date: String,
    val totalMonitored: Int = 0,
    val checkedNowCount: Int = 0,
    val dropsCount: Int = 0,
    val increasesCount: Int = 0,
    val unchangedCount: Int = 0,
    val unavailableCount: Int = 0,
    val targetReachedCount: Int = 0,
    val bestDropProduct: String? = null,
    val bestDropRetailer: String? = null,
    val bestDropDifference: Double? = null,
    val lastCheckedAt: String? = null
)

data class DueCheckResponse(
    val status: String,
    val checkedCount: Int,
    val skippedCount: Int,
    val minIntervalHours: Int,
    val lastCheckedAt: String?,
    val alerts: List<PriceAlertItem>,
    val pendingUpdates: List<PriceUpdateEvent>,
    val dailySummary: DailyPriceSummary?
)

data class AlertsListResponse(
    val alerts: List<PriceAlertItem>,
    val pendingUpdates: List<PriceUpdateEvent>,
    val maxAlerts: Int = 7
)

data class RecentResearchItem(
    val query: String,
    val title: String,
    val priceDisplay: String,
    val store: String,
    val verificationStatus: String,
    val timestampMs: Long
)
