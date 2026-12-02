package com.shopassist.mobile

import com.shopassist.mobile.data.models.ProductResearchResponse
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.SourceLink
import com.shopassist.mobile.ui.compare.CompareStatusFormatter
import com.shopassist.mobile.ui.compare.PriceStyle
import com.shopassist.mobile.ui.compare.ProductCardUiMapper
import com.shopassist.mobile.ui.compare.VerificationStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductCardUiMapperTest {

    @Test
    fun `iphone 15 ungrounded AI research card maps all fields cleanly without image space`() {
        val iphone15 = ProductSearchResult(
            title = "Apple iPhone 15",
            price = "Est. launch ~₹79,900 (unverified)",
            store = "AI Research • Unverified Estimate",
            thumbnail = null,
            productUrl = null,
            rating = null,
            reviews = null,
            delivery = "6.1-inch Super Retina XDR OLED display • A16 Bionic chip",
            brand = "Apple",
            model = "iPhone 15",
            category = "Smartphone",
            specs = listOf(
                "6.1-inch Super Retina XDR OLED display",
                "A16 Bionic chip with 5-core GPU",
                "48MP main + 12MP ultra-wide rear cameras",
                "USB Type-C connectivity",
                "Dynamic Island interface"
            ),
            bestFor = "Users looking for a modern, reliable Apple flagship with upgraded cameras and USB-C.",
            priceStatus = "ai_estimate",
            verificationStatus = "ai_estimate_unverified"
        )

        val ui = ProductCardUiMapper.map(iphone15)

        assertEquals("AI Research", ui.sourceBadgeText)
        assertEquals("Unverified Estimate", ui.verificationBadgeText)
        assertEquals(VerificationStyle.UNVERIFIED_ESTIMATE, ui.verificationStyle)
        assertEquals("Apple • iPhone 15 • Smartphone", ui.brandModelSubtitle)
        assertEquals("Apple iPhone 15", ui.title)
        assertEquals("Est. launch ~₹79,900 (unverified)", ui.priceText)
        assertEquals(PriceStyle.AI_ESTIMATE, ui.priceStyle)
        assertEquals("Rating unavailable", ui.ratingText)
        assertFalse(ui.hasRealRating)
        assertEquals(
            "Users looking for a modern, reliable Apple flagship with upgraded cameras and USB-C.",
            ui.descriptionText
        )
        assertEquals(3, ui.specsLines.size)
        assertEquals(
            "• 6.1-inch Super Retina XDR OLED display\n• A16 Bionic chip with 5-core GPU\n• 48MP main + 12MP ultra-wide rear cameras",
            ui.specsFormattedText
        )
        assertFalse(ui.showImage)
        assertEquals("View Details", ui.primaryActionText)
        assertFalse(ui.hasDirectUrl)
    }

    @Test
    fun `missing price and rating render unavailable labels cleanly`() {
        val item = ProductSearchResult(
            title = "Samsung Galaxy S24",
            price = "Live price unavailable",
            store = "AI Research • Unverified Estimate",
            thumbnail = "",
            productUrl = null,
            rating = null,
            brand = "Samsung",
            model = "Galaxy S24",
            priceStatus = "unavailable",
            verificationStatus = "ai_estimate_unverified"
        )

        val ui = ProductCardUiMapper.map(item)

        assertEquals("Live price unavailable", ui.priceText)
        assertEquals(PriceStyle.UNAVAILABLE, ui.priceStyle)
        assertEquals("Rating unavailable", ui.ratingText)
        assertFalse(ui.showImage)
        assertNull(ui.specsFormattedText)
        assertNull(ui.descriptionText)
    }

    @Test
    fun `unlabeled estimated price is tagged as AI Estimate and never shown as verified`() {
        val item = ProductSearchResult(
            title = "Sony WH-1000XM5",
            price = "₹29,990",
            store = "AI Research • Unverified Estimate",
            priceStatus = "ai_estimate",
            verificationStatus = "ai_estimate_unverified"
        )

        val ui = ProductCardUiMapper.map(item)

        assertEquals("₹29,990 (AI Estimate)", ui.priceText)
        assertEquals(PriceStyle.AI_ESTIMATE, ui.priceStyle)
        assertEquals("Unverified Estimate", ui.verificationBadgeText)
    }

    @Test
    fun `verified grounded result uses verified styling, real rating, image, and Visit Source`() {
        val verifiedItem = ProductSearchResult(
            title = "Apple iPhone 15 (128 GB) - Black",
            price = "₹69,900",
            store = "Amazon India",
            thumbnail = "https://example.com/iphone15.jpg",
            productUrl = "https://www.amazon.in/dp/B0CHX1W1XY",
            rating = 4.6,
            reviews = 1840,
            brand = "Apple",
            model = "iPhone 15",
            specs = listOf("128 GB Storage", "A16 Bionic"),
            bestFor = "Verified listing from retailer",
            priceStatus = "verified_from_source",
            verificationStatus = "verified_grounded",
            sourceUrls = listOf(SourceLink("Amazon India", "https://www.amazon.in/dp/B0CHX1W1XY"))
        )

        val ui = ProductCardUiMapper.map(verifiedItem)

        assertEquals("Amazon India", ui.sourceBadgeText)
        assertEquals("Verified Source", ui.verificationBadgeText)
        assertEquals(VerificationStyle.VERIFIED, ui.verificationStyle)
        assertEquals("₹69,900", ui.priceText)
        assertEquals(PriceStyle.VERIFIED, ui.priceStyle)
        assertEquals("★ 4.6 (1840)", ui.ratingText)
        assertTrue(ui.hasRealRating)
        assertTrue(ui.showImage)
        assertEquals("Visit Source", ui.primaryActionText)
        assertTrue(ui.hasDirectUrl)
    }

    @Test
    fun `compare status formatter uses singular and plural AI research wording without offers`() {
        val singleUngrounded = ProductResearchResponse(
            query = "iphone 15",
            queryType = "product_research",
            provider = "gemini",
            model = "gemini-3.5-flash-lite",
            researchMode = "ai_estimate_ungrounded",
            groundingUsed = false,
            comparisonSummary = "",
            disclaimer = "",
            retrievedAt = null,
            cached = false,
            sourceUrls = emptyList(),
            items = listOf(ProductSearchResult("Apple iPhone 15", "Est. ~₹79,900", "AI Research"))
        )

        val status1 = CompareStatusFormatter.formatResultsStatus("iphone 15", singleUngrounded)
        assertEquals("Found 1 AI research result for \"iphone 15\".", status1)
        assertFalse(status1.contains("offers", ignoreCase = true))

        val multiUngrounded = singleUngrounded.copy(
            query = "phones under 50000",
            items = listOf(
                ProductSearchResult("Phone A", "Est. ~₹45,000", "AI Research"),
                ProductSearchResult("Phone B", "Est. ~₹48,000", "AI Research"),
                ProductSearchResult("Phone C", "Est. ~₹42,000", "AI Research")
            )
        )
        val status3 = CompareStatusFormatter.formatResultsStatus("phones under 50000", multiUngrounded)
        assertEquals("Found 3 AI research results for \"phones under 50000\".", status3)
        assertFalse(status3.contains("offers", ignoreCase = true))
    }

    @Test
    fun `compare status formatter separates verified grounded wording and empty results`() {
        val groundedTwo = ProductResearchResponse(
            query = "Galaxy S24",
            queryType = "product_research",
            provider = "gemini",
            model = "gemini-3.5-flash-lite",
            researchMode = "google_search_grounded",
            groundingUsed = true,
            comparisonSummary = "",
            disclaimer = "",
            retrievedAt = null,
            cached = false,
            sourceUrls = emptyList(),
            items = listOf(
                ProductSearchResult("Galaxy S24", "₹74,999", "Amazon India"),
                ProductSearchResult("Galaxy S24", "₹75,999", "Flipkart")
            )
        )
        assertEquals(
            "Found 2 verified grounded results for \"Galaxy S24\".",
            CompareStatusFormatter.formatResultsStatus("Galaxy S24", groundedTwo)
        )

        val empty = groundedTwo.copy(items = emptyList())
        assertTrue(
            CompareStatusFormatter.formatResultsStatus("unknown xyz", empty)
                .startsWith("No research results found for \"unknown xyz\".")
        )
    }

    @Test
    fun `long product titles, duplicate brand-model, and store filter badges are handled cleanly`() {
        val longProduct = ProductSearchResult(
            title = "Sony WH-1000XM5 Wireless Industry Leading Noise Cancelling Headphones with Auto Noise Cancelling Optimizer and Crystal Clear Hands-Free Calling",
            price = "",
            store = "AI Research (Amazon India filter — unverified)",
            brand = "Sony",
            model = "Sony", // duplicate of brand should not repeat
            category = "Headphones",
            specs = listOf("30h battery", "30h battery", "ANC", "Multipoint Bluetooth", "USB-C fast charge"),
            bestFor = null,
            delivery = "30h battery • ANC",
            priceStatus = "unavailable",
            verificationStatus = "ai_estimate_unverified"
        )

        val ui = ProductCardUiMapper.map(longProduct)

        assertEquals("AI Research • Amazon India", ui.sourceBadgeText)
        assertEquals("Unverified Estimate", ui.verificationBadgeText)
        assertEquals("Sony • Headphones", ui.brandModelSubtitle)
        assertEquals("Live price unavailable", ui.priceText)
        assertEquals(3, ui.specsLines.size)
        // Since specs are present, delivery fallback is not duplicated as description
        assertNull(ui.descriptionText)
        assertNotNull(ui.specsFormattedText)
    }
}
