package com.shopassist.mobile

import com.shopassist.mobile.data.models.ProductResearchResponse
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.RetailerOffer
import com.shopassist.mobile.ui.compare.CompareStatusFormatter
import com.shopassist.mobile.ui.compare.OfferSortOption
import com.shopassist.mobile.ui.compare.ProductCardUiMapper
import com.shopassist.mobile.ui.compare.RetailerFilterEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetailerFilterEngineTest {

    private fun sampleMultiStoreProduct(): ProductSearchResult {
        val offers = listOf(
            RetailerOffer(
                retailer = "Amazon India",
                retailerId = "amazon_india",
                model = "Apple iPhone 15",
                variant = "128 GB",
                variantKey = "128gb",
                price = 59900.0,
                priceDisplay = "₹59,900",
                productUrl = "https://www.amazon.in/dp/B0CHX1W1XY",
                retrievedAt = "2026-12-02T10:00:00+00:00",
                verificationStatus = "VERIFIED",
                directRetailer = true
            ),
            RetailerOffer(
                retailer = "Flipkart",
                retailerId = "flipkart",
                model = "Apple iPhone 15",
                variant = "128 GB",
                variantKey = "128gb",
                price = 54999.0,
                priceDisplay = "₹54,999",
                productUrl = "https://www.flipkart.com/apple-iphone-15-black-128-gb/p/itm123",
                retrievedAt = "2026-12-02T11:00:00+00:00",
                verificationStatus = "VERIFIED",
                directRetailer = true
            ),
            RetailerOffer(
                retailer = "Croma",
                retailerId = "croma",
                model = "Apple iPhone 15",
                variant = "128 GB",
                variantKey = "128gb",
                price = 61900.0,
                priceDisplay = "₹61,900",
                productUrl = "https://www.croma.com/apple-iphone-15-128gb/p/123",
                retrievedAt = "2026-12-02T09:00:00+00:00",
                verificationStatus = "VERIFIED",
                directRetailer = true
            ),
            RetailerOffer(
                retailer = "Reliance Digital",
                retailerId = "reliance_digital",
                model = "Apple iPhone 15",
                variant = "128 GB",
                variantKey = "128gb",
                price = 60900.0,
                priceDisplay = "₹60,900",
                productUrl = "https://www.reliancedigital.in/apple-iphone-15/p/123",
                retrievedAt = "2026-12-02T08:00:00+00:00",
                verificationStatus = "VERIFIED",
                directRetailer = true
            ),
            RetailerOffer(
                retailer = "Flipkart (via 91mobiles)",
                retailerId = "reported_flipkart",
                model = "Apple iPhone 15",
                variant = "128 GB",
                variantKey = "128gb",
                price = 52999.0,
                priceDisplay = "₹52,999",
                productUrl = "https://www.91mobiles.com/apple-iphone-15-price-in-india",
                retrievedAt = "2026-12-02T07:00:00+00:00",
                verificationStatus = "PARTIALLY_VERIFIED",
                directRetailer = false
            )
        )
        return ProductSearchResult(
            title = "Apple iPhone 15 (128 GB)",
            price = "₹54,999 – ₹61,900",
            store = "Flipkart (5 offers)",
            productUrl = "https://www.flipkart.com/apple-iphone-15-black-128-gb/p/itm123",
            brand = "Apple",
            model = "iPhone 15",
            variant = "128 GB",
            variantKey = "128gb",
            priceStatus = "verified_from_source",
            verificationStatus = "VERIFIED",
            retailerOffers = offers,
            lowestVerifiedPrice = 54999.0,
            highestVerifiedPrice = 61900.0,
            variantComparisonNote = "Comparing 128 GB variant offers only."
        )
    }

    @Test
    fun `strict store filter returns only matching canonical direct retailer with zero leakage`() {
        val base = listOf(sampleMultiStoreProduct())

        val stores = listOf("Amazon India", "Flipkart", "Croma", "Reliance Digital")
        for (store in stores) {
            val filtered = RetailerFilterEngine.filterAndSortItems(base, store, OfferSortOption.LOWEST_PRICE)
            assertEquals("Expected 1 result for $store", 1, filtered.size)
            val offers = filtered.first().retailerOffers
            assertEquals("Expected 1 direct offer for $store", 1, offers.size)
            assertTrue("Expected direct retailer flag", offers.first().directRetailer)
            assertFalse("Must never leak reported publication offer", offers.first().retailerId.startsWith("reported_"))
        }

        // Vijay Sales is NOT in sample offers -> must return empty (zero leakage)
        val vijay = RetailerFilterEngine.filterAndSortItems(base, "Vijay Sales", OfferSortOption.LOWEST_PRICE)
        assertTrue(vijay.isEmpty())
    }

    @Test
    fun `offer sorting orders offers by lowest price, highest price, retailer name, and recency`() {
        val base = listOf(sampleMultiStoreProduct())

        val allSorted = RetailerFilterEngine.filterAndSortItems(base, "All Stores", OfferSortOption.LOWEST_PRICE)
        val lowest = allSorted.first().retailerOffers
        assertEquals(52999.0, lowest.first().price, 0.01)
        assertTrue(allSorted.first().store.contains("(5 offers)"))
        assertFalse(allSorted.first().store.contains("(+"))

        val highest = RetailerFilterEngine.filterAndSortItems(base, "All Stores", OfferSortOption.HIGHEST_PRICE).first().retailerOffers
        assertEquals(61900.0, highest.first().price, 0.01)

        val alpha = RetailerFilterEngine.filterAndSortItems(base, "All Stores", OfferSortOption.RETAILER_NAME).first().retailerOffers
        assertEquals("Amazon India", alpha.first().retailer)

        val recent = RetailerFilterEngine.filterAndSortItems(base, "All Stores", OfferSortOption.RECENTLY_CHECKED).first().retailerOffers
        assertEquals("Flipkart", recent.first().retailer)
    }

    @Test
    fun `same variant offers prevent blending 128gb and 512gb prices into one range`() {
        val mixedOffers = listOf(
            RetailerOffer(
                retailer = "Flipkart",
                retailerId = "flipkart",
                model = "Apple iPhone 15",
                variant = "128 GB",
                variantKey = "128gb",
                price = 54999.0,
                priceDisplay = "₹54,999",
                productUrl = "https://www.flipkart.com/iphone-15-128",
                verificationStatus = "VERIFIED",
                directRetailer = true
            ),
            RetailerOffer(
                retailer = "Amazon India",
                retailerId = "amazon_india",
                model = "Apple iPhone 15",
                variant = "512 GB",
                variantKey = "512gb",
                price = 89900.0,
                priceDisplay = "₹89,900",
                productUrl = "https://www.amazon.in/dp/IPHONE15_512",
                verificationStatus = "VERIFIED",
                directRetailer = true
            )
        )
        val item = ProductSearchResult(
            title = "Apple iPhone 15",
            price = "₹54,999",
            store = "Flipkart",
            variant = "128 GB",
            variantKey = "128gb",
            priceStatus = "verified_from_source",
            verificationStatus = "VERIFIED",
            retailerOffers = mixedOffers
        )
        val filtered = RetailerFilterEngine.filterAndSortItems(listOf(item), "All Stores", OfferSortOption.LOWEST_PRICE)
        assertEquals(1, filtered.size)
        // Recomputed price must stay ₹54,999 (NOT ₹54,999 – ₹89,900)
        assertEquals("₹54,999", filtered.first().price)
    }

    @Test
    fun `mapper splits verified and partial offers and formats variant badge cleanly`() {
        val ui = ProductCardUiMapper.map(sampleMultiStoreProduct())
        assertEquals("Variant: 128 GB", ui.variantBadgeText)
        assertEquals(4, ui.verifiedOffers.size)
        assertEquals(1, ui.partialOffers.size)
        assertEquals("Comparing 128 GB variant offers only.", ui.variantComparisonNote)
    }

    @Test
    fun `compare status formatter handles empty filtered store clearly`() {
        val response = ProductResearchResponse(
            query = "iPhone 15",
            queryType = "product_research",
            provider = "tavily_keyless",
            model = "gemini-3.5-flash-lite",
            researchMode = "evidence_verified",
            groundingUsed = true,
            comparisonSummary = "",
            disclaimer = "",
            retrievedAt = null,
            cached = false,
            sourceUrls = emptyList(),
            items = listOf(sampleMultiStoreProduct())
        )
        val status = CompareStatusFormatter.formatResultsStatus("iPhone 15", response, displayedCount = 0, selectedStore = "Vijay Sales")
        assertTrue(status.contains("No verified offers from Vijay Sales"))
    }

    @Test
    fun `all stores offers equals exact union of individual retailer filters and updates store label`() {
        val base = listOf(sampleMultiStoreProduct())
        val allItems = RetailerFilterEngine.filterAndSortItems(base, "All Stores", OfferSortOption.RETAILER_NAME)
        assertEquals(1, allItems.size)
        val allOffers = allItems.first().retailerOffers
        assertEquals(5, allOffers.size)
        assertEquals("Amazon India (5 offers)", allItems.first().store)

        val stores = listOf("Amazon India", "Flipkart", "Croma", "Reliance Digital", "Vijay Sales")
        var totalDirectFromFilters = 0
        for (store in stores) {
            val filtered = RetailerFilterEngine.filterAndSortItems(base, store, OfferSortOption.LOWEST_PRICE)
            val storeOffers = filtered.flatMap { it.retailerOffers }
            totalDirectFromFilters += storeOffers.size
            for (o in storeOffers) {
                assertTrue("Store offer must be subset of All Stores", allOffers.contains(o))
            }
        }
        val directInAll = allOffers.count { it.directRetailer }
        assertEquals(directInAll, totalDirectFromFilters)
    }

    @Test
    fun `currency formatter preserves USD symbol without overwriting with INR`() {
        val usdOffer = RetailerOffer(
            retailer = "Amazon",
            retailerId = "amazon",
            model = "Apple iPhone 15",
            variant = "128 GB",
            variantKey = "128gb",
            price = 799.0,
            priceDisplay = "$799",
            currency = "USD",
            productUrl = "https://www.amazon.com/dp/B0CHX1",
            verificationStatus = "VERIFIED",
            directRetailer = true
        )
        val item = ProductSearchResult(
            title = "Apple iPhone 15",
            price = "$799",
            store = "Amazon",
            currency = "USD",
            priceStatus = "verified_from_source",
            verificationStatus = "VERIFIED",
            retailerOffers = listOf(usdOffer)
        )
        val filtered = RetailerFilterEngine.filterAndSortItems(listOf(item), "All Stores", OfferSortOption.LOWEST_PRICE)
        assertEquals("$799", filtered.first().price)
    }

    @Test
    fun `out of stock and stale offers are excluded from verified price range`() {
        val oosOffer = RetailerOffer(
            retailer = "Flipkart",
            retailerId = "flipkart",
            model = "Samsung Galaxy S26 Ultra",
            variant = "256 GB",
            variantKey = "256gb",
            price = 124999.0,
            priceDisplay = "₹1,24,999",
            inStock = false,
            availability = "Out of stock",
            productUrl = "https://www.flipkart.com/s26-ultra",
            verificationStatus = "UNAVAILABLE",
            directRetailer = true
        )
        val staleOffer = RetailerOffer(
            retailer = "Amazon India",
            retailerId = "amazon_india",
            model = "Samsung Galaxy S26 Ultra",
            variant = "256 GB",
            variantKey = "256gb",
            price = 129999.0,
            priceDisplay = "₹1,29,999",
            inStock = true,
            freshnessStatus = "stale",
            productUrl = "https://www.amazon.in/dp/B0S26ULTRA",
            verificationStatus = "VERIFIED",
            directRetailer = true
        )
        val item = ProductSearchResult(
            title = "Samsung Galaxy S26 Ultra",
            price = "₹1,24,999",
            store = "Flipkart",
            priceStatus = "verified_from_source",
            verificationStatus = "VERIFIED",
            retailerOffers = listOf(oosOffer, staleOffer)
        )
        val filteredAll = RetailerFilterEngine.filterAndSortItems(listOf(item), "All Stores", OfferSortOption.LOWEST_PRICE)
        assertEquals(1, filteredAll.size)
        assertEquals(RetailerFilterEngine.UNAVAILABLE_PRICE_MESSAGE, filteredAll.first().price)
        assertEquals("unavailable", filteredAll.first().priceStatus)
        assertEquals(null, filteredAll.first().productUrl)

        val filteredFk = RetailerFilterEngine.filterAndSortItems(listOf(item), "Flipkart", OfferSortOption.LOWEST_PRICE)
        assertEquals(1, filteredFk.size)
        assertEquals(RetailerFilterEngine.UNAVAILABLE_PRICE_MESSAGE, filteredFk.first().price)
        assertEquals("unavailable", filteredFk.first().priceStatus)
        assertEquals(null, filteredFk.first().productUrl)
    }
}
