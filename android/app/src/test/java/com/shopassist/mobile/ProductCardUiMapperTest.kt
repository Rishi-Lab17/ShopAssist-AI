package com.shopassist.mobile

import com.shopassist.mobile.data.models.PriceAlertItem
import com.shopassist.mobile.data.models.ProductResearchResponse
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.RetailerOffer
import com.shopassist.mobile.data.models.SourceEvidence
import com.shopassist.mobile.data.models.SourceLink
import com.shopassist.mobile.data.models.VerifiedFact
import com.shopassist.mobile.ui.alerts.AlertsAdapter
import com.shopassist.mobile.ui.compare.CompareStatusFormatter
import com.shopassist.mobile.ui.compare.PriceStyle
import com.shopassist.mobile.ui.compare.ProductCardUiMapper
import com.shopassist.mobile.ui.compare.ProductDetailsFormatter
import com.shopassist.mobile.ui.compare.VerificationStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductCardUiMapperTest {

    @Test
    fun `verified price display uses verified style, retailer, rating, image, and Visit Retailer`() {
        val verifiedItem = ProductSearchResult(
            title = "Apple iPhone 15 (128 GB) - Black",
            price = "₹54,999 – ₹69,900",
            store = "Flipkart (2 offers)",
            thumbnail = "https://example.com/iphone15.jpg",
            productUrl = "https://www.flipkart.com/apple-iphone-15-black-128-gb/p/itm123",
            rating = 4.6,
            reviews = 250480,
            brand = "Apple",
            model = "iPhone 15",
            category = "Smartphone",
            specs = listOf(
                "Display: 6.1-inch Super Retina XDR OLED",
                "Processor: A16 Bionic",
                "Camera: 48MP Main"
            ),
            bestFor = "Verified listing from Flipkart & Apple India",
            priceStatus = "verified_from_source",
            verificationStatus = "VERIFIED",
            retrievedAt = "2026-12-02T05:30:00+00:00",
            retailerOffers = listOf(
                RetailerOffer(
                    retailer = "Flipkart",
                    model = "Apple iPhone 15",
                    variant = "128 GB",
                    price = 54999.0,
                    priceDisplay = "₹54,999",
                    productUrl = "https://www.flipkart.com/apple-iphone-15-black-128-gb/p/itm123",
                    retrievedAt = "2026-12-02T05:30:00+00:00",
                    verificationStatus = "VERIFIED"
                ),
                RetailerOffer(
                    retailer = "Apple Official",
                    model = "Apple iPhone 15",
                    variant = "128 GB",
                    price = 69900.0,
                    priceDisplay = "₹69,900",
                    productUrl = "https://www.apple.com/in/iphone-15/",
                    retrievedAt = "2026-12-02T05:30:00+00:00",
                    verificationStatus = "VERIFIED"
                )
            )
        )

        val ui = ProductCardUiMapper.map(verifiedItem)

        assertEquals("Flipkart (2 offers)", ui.sourceBadgeText)
        assertEquals("Verified", ui.verificationBadgeText)
        assertEquals(VerificationStyle.VERIFIED, ui.verificationStyle)
        assertEquals("Apple • iPhone 15 • Smartphone", ui.brandModelSubtitle)
        assertEquals("₹54,999 – ₹69,900", ui.priceText)
        assertTrue(ui.priceSubtext.startsWith("Retailer price verified (2 offers)"))
        assertTrue(ui.priceSubtext.contains("IST"))
        assertFalse(ui.priceSubtext.contains("UTC"))
        assertEquals(PriceStyle.VERIFIED, ui.priceStyle)
        assertEquals("★ 4.6 (250480 reviews)", ui.ratingText)
        assertTrue(ui.hasRealRating)
        assertTrue(ui.showImage)
        assertTrue(ui.showVisitRetailer)
        assertTrue(ui.hasDirectUrl)
    }

    @Test
    fun `unverified estimate display includes estimate basis and never claims Verified Price`() {
        val estimatedItem = ProductSearchResult(
            title = "Sony WH-1000XM5",
            price = "₹26,000–₹29,990",
            store = "Sony India Official",
            thumbnail = null,
            productUrl = "https://www.sony.co.in/electronics/headband-headphones/wh-1000xm5",
            rating = null,
            brand = "Sony",
            model = "WH-1000XM5",
            category = "Headphones",
            priceStatus = "ai_estimate",
            verificationStatus = "PARTIALLY_VERIFIED",
            estimateBasis = "Sony India launch MSRP reference",
            estimateReferenceDate = "2026-09",
            estimateReasonUnverified = "Live retailer checkout listing not retrieved"
        )

        val ui = ProductCardUiMapper.map(estimatedItem)

        assertEquals("Partially Verified", ui.verificationBadgeText)
        assertEquals(VerificationStyle.PARTIALLY_VERIFIED, ui.verificationStyle)
        assertEquals(PriceStyle.AI_ESTIMATE, ui.priceStyle)
        assertEquals("Est. ₹26,000–₹29,990 (Unverified Estimate)", ui.priceText)
        assertFalse(ui.priceSubtext.contains("Retailer price verified"))
        assertTrue(ui.priceSubtext.contains("Basis: Sony India launch MSRP reference"))
        assertTrue(ui.priceSubtext.contains("2026-09"))
        assertFalse(ui.showVisitRetailer)
    }

    @Test
    fun `price unavailable and unreleased product display honest unavailable labels`() {
        val unavailableItem = ProductSearchResult(
            title = "Samsung Galaxy S24",
            price = "Live retailer prices could not be verified.",
            store = "No verified retailer",
            thumbnail = "",
            productUrl = null,
            rating = null,
            brand = "Samsung",
            model = "Galaxy S24",
            priceStatus = "unavailable",
            verificationStatus = "UNAVAILABLE"
        )
        val ui1 = ProductCardUiMapper.map(unavailableItem)
        assertEquals("Unavailable", ui1.verificationBadgeText)
        assertEquals(VerificationStyle.UNAVAILABLE, ui1.verificationStyle)
        assertEquals("Live retailer prices could not be verified.", ui1.priceText)
        assertEquals(PriceStyle.UNAVAILABLE, ui1.priceStyle)
        assertEquals("Rating unavailable", ui1.ratingText)
        assertFalse(ui1.showImage)
        assertFalse(ui1.showVisitRetailer)

        val unreleasedItem = ProductSearchResult(
            title = "Apple iPhone 20 Ultra",
            price = "Price not officially announced",
            store = "MacRumors",
            priceStatus = "unavailable",
            verificationStatus = "UNVERIFIED"
        )
        val ui2 = ProductCardUiMapper.map(unreleasedItem)
        assertEquals("Unverified", ui2.verificationBadgeText)
        assertEquals(VerificationStyle.UNVERIFIED, ui2.verificationStyle)
        assertEquals("Price not officially announced", ui2.priceText)
        assertEquals(PriceStyle.UNAVAILABLE, ui2.priceStyle)
    }

    @Test
    fun `source url validation blocks unsafe schemes and hides Open retailer listing`() {
        assertFalse(ProductCardUiMapper.isSafeHttpUrl("javascript:alert(1)"))
        assertFalse(ProductCardUiMapper.isSafeHttpUrl("ftp://example.com/file"))
        assertFalse(ProductCardUiMapper.isSafeHttpUrl(""))
        assertFalse(ProductCardUiMapper.isSafeHttpUrl(null))
        assertTrue(ProductCardUiMapper.isSafeHttpUrl("https://www.amazon.in/dp/B0CHX1W1XY"))

        val unsafeItem = ProductSearchResult(
            title = "Test Product",
            price = "₹50,000",
            store = "Flipkart",
            thumbnail = "javascript:alert(1)",
            productUrl = "javascript:alert(1)",
            priceStatus = "verified_from_source",
            verificationStatus = "VERIFIED"
        )
        val ui = ProductCardUiMapper.map(unsafeItem)
        assertFalse(ui.showImage)
        assertFalse(ui.showVisitRetailer)
        assertFalse(ui.hasDirectUrl)
    }

    @Test
    fun `missing image and long specifications collapse cleanly without blank space`() {
        val longProduct = ProductSearchResult(
            title = "Sony WH-1000XM5 Wireless Noise Cancelling Headphones",
            price = "Live price unavailable",
            store = "Amazon India",
            thumbnail = null,
            brand = "Sony",
            model = "WH-1000XM5",
            category = "Headphones",
            specs = listOf(
                "30h battery",
                "30h battery",
                "Multi-point Bluetooth 5.2",
                "8-microphone beamforming array",
                "USB-C PD fast charging",
                "Carry case included"
            ),
            bestFor = null,
            delivery = "30h battery • ANC",
            priceStatus = "unavailable",
            verificationStatus = "PARTIALLY_VERIFIED"
        )

        val ui = ProductCardUiMapper.map(longProduct)

        assertFalse(ui.showImage)
        assertEquals(4, ui.specsLines.size)
        assertNull(ui.descriptionText)
        assertNotNull(ui.specsFormattedText)
    }

    @Test
    fun `comparison details formatter renders multi-retailer offers, 5 verification labels, and sources`() {
        val product = ProductSearchResult(
            title = "Apple iPhone 15",
            price = "₹54,999 – ₹79,900",
            store = "Flipkart (2 offers)",
            brand = "Apple",
            model = "iPhone 15",
            category = "Smartphone",
            priceStatus = "verified_from_source",
            verificationStatus = "CONFLICTING",
            retrievedAt = "2026-12-02T05:30:00+00:00",
            excludedResultsCount = 3,
            retailerOffers = listOf(
                RetailerOffer(
                    retailer = "Flipkart",
                    model = "Apple iPhone 15",
                    variant = "128 GB",
                    price = 54999.0,
                    priceDisplay = "₹54,999",
                    discount = "18% off",
                    sellerName = "SuperComNet",
                    conditionalDiscounts = listOf("₹4,000 Instant Discount on HDFC Credit Card"),
                    retrievedAt = "2026-12-02T05:30:00+00:00",
                    verificationStatus = "VERIFIED"
                ),
                RetailerOffer(
                    retailer = "Croma",
                    model = "Apple iPhone 15",
                    variant = "128 GB",
                    price = 79900.0,
                    priceDisplay = "₹79,900",
                    retrievedAt = "2026-12-02T05:30:00+00:00",
                    verificationStatus = "PARTIALLY_VERIFIED"
                )
            ),
            thirdPartyOffers = listOf(
                RetailerOffer(
                    retailer = "91mobiles",
                    model = "Apple iPhone 15",
                    variant = "128 GB",
                    price = 52999.0,
                    priceDisplay = "₹52,999",
                    sourceName = "91mobiles",
                    mentionedRetailer = "Flipkart",
                    directRetailer = false,
                    verificationStatus = "UNVERIFIED",
                    productUrl = null
                )
            ),
            verifiedFacts = listOf(
                VerifiedFact("brand", "Brand", "Apple", "VERIFIED", "Apple Official", "https://apple.com/in/iphone-15/"),
                VerifiedFact("processor", "Processor", "A16 Bionic", "VERIFIED", "Apple Official", "https://apple.com/in/iphone-15/"),
                VerifiedFact("battery", "Battery", "3349 mAh", "UNVERIFIED", null, null),
                VerifiedFact("price", "Price", "₹54,999 – ₹79,900", "CONFLICTING", "Flipkart", "https://flipkart.com/iphone-15"),
                VerifiedFact("rating", "Rating", null, "UNAVAILABLE", null, null)
            ),
            sources = listOf(
                SourceEvidence(
                    name = "Apple Official",
                    title = "iPhone 15 Specs",
                    url = "https://www.apple.com/in/iphone-15/",
                    tier = "official",
                    supportedInfo = "Brand: Apple, Processor: A16 Bionic",
                    retrievedAt = "2026-12-02T05:30:00+00:00"
                )
            )
        )

        val ui = ProductCardUiMapper.map(product)
        assertEquals("Conflicting", ui.verificationBadgeText)
        assertEquals(VerificationStyle.CONFLICTING, ui.verificationStyle)
        assertTrue(ui.conditionalDiscountsText?.contains("HDFC") == true)
        assertEquals(1, ui.thirdPartyOffers.size)

        val details = ProductDetailsFormatter.formatDetailsBody(
            product,
            comparisonSummary = "Flipkart lists a lower promotional price than Croma.",
            disclaimer = "Verified against retrieved sources."
        )
        assertTrue(details.contains("RETAILER PRICE COMPARISON (2)"))
        assertTrue(details.contains("Flipkart (128 GB): ₹54,999 • 18% off • Seller: SuperComNet [Verified]"))
        assertTrue(details.contains("Conditional Offers: ₹4,000 Instant Discount on HDFC Credit Card"))
        assertTrue(details.contains("Croma (128 GB): ₹79,900 [Partially Verified]"))
        assertTrue(details.contains("THIRD-PARTY COMPARISON REFERENCES (UNVERIFIED) (1)"))
        assertTrue(details.contains("91mobiles (mentions Flipkart): ₹52,999 [Unverified reference]"))
        assertTrue(details.contains("FACT-LEVEL VERIFICATION"))
        assertTrue(details.contains("Processor: A16 Bionic [Verified]"))
        assertTrue(details.contains("Battery: 3349 mAh [Unverified]"))
        assertTrue(details.contains("Price: ₹54,999 – ₹79,900 [Conflicting]"))
        assertTrue(details.contains("Rating: Unavailable [Unavailable]"))
        assertTrue(details.contains("SOURCES"))
        assertTrue(details.contains("https://www.apple.com/in/iphone-15/"))
        assertTrue(details.contains("Supports: Brand: Apple, Processor: A16 Bionic"))
        assertTrue(details.contains("Filtered Out (3 irrelevant/mismatched results)"))
        assertTrue(details.contains("IST"))
    }

    @Test
    fun `compare status formatter reflects verified provider, filtered count, and stale cache`() {
        val response = ProductResearchResponse(
            query = "Samsung Galaxy S24",
            queryType = "product_research",
            provider = "serper",
            model = "gemini-3.5-flash-lite",
            researchMode = "evidence_verified",
            groundingUsed = true,
            comparisonSummary = "",
            disclaimer = "",
            retrievedAt = "2026-12-02T05:30:00+00:00",
            cached = true,
            sourceUrls = listOf(SourceLink("Samsung", "https://samsung.com/in/s24")),
            items = listOf(ProductSearchResult("Samsung Galaxy S24", "₹74,999", "Samsung Official")),
            priceStale = true,
            excludedResultsCount = 2
        )

        val status = CompareStatusFormatter.formatResultsStatus("Samsung Galaxy S24", response)
        assertTrue(status.contains("Found 1 verified research result via serper"))
        assertTrue(status.contains("2 irrelevant filtered"))
        assertTrue(status.contains("Stale cache"))
    }

    @Test
    fun `price alert item formatting converts UTC timestamps to IST`() {
        val alert = PriceAlertItem(
            id = 7,
            product = "Sony WH-1000XM5",
            targetPrice = 28000.0,
            store = "Flipkart",
            currentPrice = 26990.0,
            status = "target_reached",
            lastChecked = "2026-12-02T05:35:00+00:00",
            alerted = true
        )
        assertEquals("₹28,000.00", AlertsAdapter.formatCurrency(alert.targetPrice))
        assertEquals("02 Dec 2026, 11:05 AM IST", AlertsAdapter.formatDisplayTimestamp(alert.lastChecked))
        assertEquals("02 Dec 2026, 11:05 AM IST", AlertsAdapter.formatDisplayTimestamp("2026-12-02T05:35:00.123456+00:00"))
        assertEquals("Not checked yet", AlertsAdapter.formatDisplayTimestamp(null))
    }

    @Test
    fun `stale freshness status hides verified price and Open retailer listing button`() {
        val staleProduct = ProductSearchResult(
            title = "Apple MacBook Air M4 (16GB, 256GB)",
            price = "₹99,900",
            store = "Amazon India",
            productUrl = "https://www.amazon.in/dp/B0MACAIRM4",
            priceStatus = "verified_from_source",
            verificationStatus = "VERIFIED",
            freshnessStatus = "stale",
            retrievedAt = "2026-12-01T05:30:00+00:00"
        )
        val ui = ProductCardUiMapper.map(staleProduct)
        assertEquals(PriceStyle.UNAVAILABLE, ui.priceStyle)
        assertEquals("Live retailer prices could not be verified.", ui.priceText)
        assertFalse(ui.showVisitRetailer)
    }
}
