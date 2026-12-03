package com.shopassist.mobile.ui.compare

import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.shopassist.mobile.R
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.RetailerOffer
import com.shopassist.mobile.ui.util.ImageLoader
import com.shopassist.mobile.ui.util.TimestampFormatter
import kotlinx.coroutines.CoroutineScope

class ProductAdapter(
    private val scope: CoroutineScope,
    private var products: List<ProductSearchResult> = emptyList(),
    private val onVisitStoreClick: (ProductSearchResult) -> Unit,
    private val onSetAlertClick: (ProductSearchResult) -> Unit,
    private val onDetailsClick: (ProductSearchResult) -> Unit = onVisitStoreClick,
    private val onOfferUrlClick: (RetailerOffer) -> Unit = {}
) : RecyclerView.Adapter<ProductAdapter.ProductViewHolder>() {

    private val expandedCardKeys = HashSet<String>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProductViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_product_card, parent, false)
        return ProductViewHolder(view)
    }

    override fun onBindViewHolder(holder: ProductViewHolder, position: Int) {
        val product = products[position]
        val ui = ProductCardUiMapper.map(product)
        val cardKey = product.productId?.takeIf { it.isNotBlank() } ?: "${product.title}#${position}"

        holder.tvStore.text = ui.sourceBadgeText
        if (ui.priceStyle == PriceStyle.VERIFIED) {
            holder.tvStore.setBackgroundResource(R.drawable.bg_badge_green)
            holder.tvStore.setTextColor(Color.parseColor("#1B8A5A"))
        } else {
            holder.tvStore.setBackgroundResource(R.drawable.bg_badge_blue)
            holder.tvStore.setTextColor(Color.parseColor("#315EEA"))
        }

        holder.tvVerificationBadge.text = ui.verificationBadgeText
        when (ui.verificationStyle) {
            VerificationStyle.VERIFIED -> {
                holder.tvVerificationBadge.setBackgroundResource(R.drawable.bg_badge_green)
                holder.tvVerificationBadge.setTextColor(Color.parseColor("#1B8A5A"))
            }
            VerificationStyle.PARTIALLY_VERIFIED -> {
                holder.tvVerificationBadge.setBackgroundResource(R.drawable.bg_badge_blue)
                holder.tvVerificationBadge.setTextColor(Color.parseColor("#315EEA"))
            }
            VerificationStyle.UNVERIFIED -> {
                holder.tvVerificationBadge.setBackgroundResource(R.drawable.bg_badge_amber)
                holder.tvVerificationBadge.setTextColor(Color.parseColor("#B45309"))
            }
            VerificationStyle.CONFLICTING -> {
                holder.tvVerificationBadge.setBackgroundResource(R.drawable.bg_badge_red)
                holder.tvVerificationBadge.setTextColor(Color.parseColor("#B91C1C"))
            }
            VerificationStyle.UNAVAILABLE -> {
                holder.tvVerificationBadge.setBackgroundResource(R.drawable.bg_badge_neutral)
                holder.tvVerificationBadge.setTextColor(Color.parseColor("#475569"))
            }
        }

        if (ui.showImage) {
            ImageLoader.load(scope, product.thumbnail, holder.ivThumbnail, hideWhenUnavailable = true)
        } else {
            holder.ivThumbnail.tag = null
            holder.ivThumbnail.setImageDrawable(null)
            holder.ivThumbnail.visibility = View.GONE
        }

        if (ui.brandModelSubtitle != null) {
            holder.tvBrandModel.visibility = View.VISIBLE
            holder.tvBrandModel.text = ui.brandModelSubtitle
        } else {
            holder.tvBrandModel.visibility = View.GONE
        }

        holder.tvTitle.text = ui.title

        if (ui.variantBadgeText != null) {
            holder.tvVariantBadge.visibility = View.VISIBLE
            holder.tvVariantBadge.text = ui.variantBadgeText
        } else {
            holder.tvVariantBadge.visibility = View.GONE
        }

        holder.tvPrice.text = ui.priceText
        holder.tvPriceSubtext.text = ui.priceSubtext
        when (ui.priceStyle) {
            PriceStyle.VERIFIED -> {
                holder.tvPrice.setTextColor(Color.parseColor("#1B8A5A"))
                holder.tvPrice.setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    if (ui.priceText.length > 18) 15f else 18f
                )
            }
            PriceStyle.AI_ESTIMATE -> {
                holder.tvPrice.setTextColor(Color.parseColor("#C2410C"))
                holder.tvPrice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            }
            PriceStyle.UNAVAILABLE -> {
                holder.tvPrice.setTextColor(Color.parseColor("#475569"))
                holder.tvPrice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            }
        }

        if (ui.sellerAvailabilityText != null) {
            holder.tvSellerAvailability.visibility = View.VISIBLE
            holder.tvSellerAvailability.text = ui.sellerAvailabilityText
        } else {
            holder.tvSellerAvailability.visibility = View.GONE
        }

        if (ui.conditionalDiscountsText != null) {
            holder.tvConditionalDiscounts.visibility = View.VISIBLE
            holder.tvConditionalDiscounts.text = ui.conditionalDiscountsText
        } else {
            holder.tvConditionalDiscounts.visibility = View.GONE
        }

        if (ui.retailerUnavailableSummary != null) {
            holder.tvRetailerUnavailableNote.visibility = View.VISIBLE
            holder.tvRetailerUnavailableNote.text = ui.retailerUnavailableSummary
        } else {
            holder.tvRetailerUnavailableNote.visibility = View.GONE
        }

        if (ui.variantComparisonNote != null) {
            holder.tvVariantComparisonNote.visibility = View.VISIBLE
            holder.tvVariantComparisonNote.text = ui.variantComparisonNote
        } else {
            holder.tvVariantComparisonNote.visibility = View.GONE
        }

        holder.tvRating.text = ui.ratingText
        holder.tvRating.setTextColor(
            if (ui.hasRealRating) Color.parseColor("#19233A") else Color.parseColor("#6F7B91")
        )

        // Expandable retailer offers + Tier-3 third-party comparison references
        val totalOffers = ui.verifiedOffers.size + ui.partialOffers.size + ui.thirdPartyOffers.size
        if (totalOffers > 0) {
            holder.llOffersWrapper.visibility = View.VISIBLE
            val isExpanded = expandedCardKeys.contains(cardKey)
            holder.btnToggleOffers.text = if (isExpanded) {
                "▲ Hide offers & references ($totalOffers)"
            } else {
                "▼ View offers & references ($totalOffers)"
            }
            holder.llExpandedOffersContainer.visibility = if (isExpanded) View.VISIBLE else View.GONE
            if (isExpanded) {
                populateOfferRows(
                    holder.llExpandedOffersContainer,
                    ui.verifiedOffers,
                    ui.partialOffers,
                    ui.thirdPartyOffers
                )
            } else {
                holder.llExpandedOffersContainer.removeAllViews()
            }
            holder.btnToggleOffers.setOnClickListener {
                if (expandedCardKeys.contains(cardKey)) {
                    expandedCardKeys.remove(cardKey)
                } else {
                    expandedCardKeys.add(cardKey)
                }
                val pos = holder.adapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    notifyItemChanged(pos)
                }
            }
        } else {
            holder.llOffersWrapper.visibility = View.GONE
            holder.llExpandedOffersContainer.removeAllViews()
        }

        if (ui.descriptionText != null) {
            holder.tvDescription.visibility = View.VISIBLE
            holder.tvDescription.text = ui.descriptionText
        } else {
            holder.tvDescription.visibility = View.GONE
        }

        if (ui.specsFormattedText != null) {
            holder.llSpecsSection.visibility = View.VISIBLE
            holder.tvSpecs.text = ui.specsFormattedText
        } else {
            holder.llSpecsSection.visibility = View.GONE
        }

        holder.btnAlert.setOnClickListener {
            onSetAlertClick(product)
        }
        holder.btnViewDetails.setOnClickListener {
            onDetailsClick(product)
        }
        if (ui.showVisitRetailer) {
            holder.btnBuy.visibility = View.VISIBLE
            holder.btnBuy.text = "Open retailer listing"
            holder.btnBuy.setOnClickListener {
                onVisitStoreClick(product)
            }
        } else {
            holder.btnBuy.visibility = View.GONE
            holder.btnBuy.setOnClickListener(null)
        }
        holder.itemView.setOnClickListener {
            onDetailsClick(product)
        }
    }

    private fun populateOfferRows(
        container: LinearLayout,
        verifiedOffers: List<RetailerOffer>,
        partialOffers: List<RetailerOffer>,
        thirdPartyOffers: List<RetailerOffer>
    ) {
        container.removeAllViews()
        val ctx = container.context
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        if (verifiedOffers.isNotEmpty()) {
            val header = TextView(ctx).apply {
                text = "VERIFIED RETAILER OFFERS (${verifiedOffers.size})"
                setTextColor(Color.parseColor("#1B8A5A"))
                textSize = 10.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            container.addView(header)
            verifiedOffers.forEach { offer ->
                container.addView(createOfferRowView(container, offer, isPartial = false, isThirdParty = false))
            }
        }

        if (partialOffers.isNotEmpty()) {
            val header = TextView(ctx).apply {
                text = "OTHER / UNAVAILABLE OFFERS (${partialOffers.size})"
                setTextColor(Color.parseColor("#B45309"))
                textSize = 10.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(dp(4), dp(8), dp(4), dp(4))
            }
            container.addView(header)
            partialOffers.forEach { offer ->
                container.addView(createOfferRowView(container, offer, isPartial = true, isThirdParty = false))
            }
        }

        if (thirdPartyOffers.isNotEmpty()) {
            val header = TextView(ctx).apply {
                text = "THIRD-PARTY REFERENCE PRICES (UNVERIFIED) (${thirdPartyOffers.size})"
                setTextColor(Color.parseColor("#475569"))
                textSize = 10.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(dp(4), dp(8), dp(4), dp(4))
            }
            container.addView(header)
            thirdPartyOffers.forEach { offer ->
                container.addView(createOfferRowView(container, offer, isPartial = true, isThirdParty = true))
            }
        }
    }

    private fun createOfferRowView(
        parent: ViewGroup,
        offer: RetailerOffer,
        isPartial: Boolean,
        isThirdParty: Boolean
    ): View {
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_price_box)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
        }

        val infoCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val variantPart = offer.variant.takeIf { it.isNotBlank() && !it.equals("Standard", ignoreCase = true) }
            ?.let { " • $it" } ?: ""
        val displayTitle = if (isThirdParty) {
            val refSite = offer.sourceName ?: offer.retailer
            val mentioned = offer.mentionedRetailer?.let { " (mentions $it)" } ?: ""
            "$refSite$mentioned$variantPart"
        } else {
            "${offer.retailer}$variantPart"
        }
        val titleTv = TextView(ctx).apply {
            text = displayTitle
            setTextColor(Color.parseColor("#19233A"))
            textSize = 12.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        infoCol.addView(titleTv)

        val metaParts = ArrayList<String>()
        if (isThirdParty) {
            metaParts.add("Third-party reference price (unverified)")
        } else {
            offer.sellerName?.takeIf { it.isNotBlank() }?.let { metaParts.add("Seller: $it") }
            if (!offer.inStock) {
                metaParts.add("Out of stock")
            } else if (!offer.availability.isNullOrBlank()) {
                metaParts.add(offer.availability)
            }
            if (!offer.unavailableReason.isNullOrBlank()) {
                metaParts.add(offer.unavailableReason)
            }
            if (!offer.discount.isNullOrBlank()) metaParts.add(offer.discount)
        }
        TimestampFormatter.formatToIst(offer.retrievedAt)?.let { metaParts.add(it) }
        if (metaParts.isNotEmpty()) {
            val metaTv = TextView(ctx).apply {
                text = metaParts.joinToString(" • ")
                setTextColor(Color.parseColor("#6F7B91"))
                textSize = 11f
            }
            infoCol.addView(metaTv)
        }
        if (!isThirdParty && offer.conditionalDiscounts.isNotEmpty()) {
            val discTv = TextView(ctx).apply {
                text = "Conditional: ${offer.conditionalDiscounts.take(2).joinToString("; ")}"
                setTextColor(Color.parseColor("#B45309"))
                textSize = 10.5f
            }
            infoCol.addView(discTv)
        }

        val priceTv = TextView(ctx).apply {
            text = offer.priceDisplay
            setTextColor(
                when {
                    isThirdParty -> Color.parseColor("#475569")
                    isPartial -> Color.parseColor("#B45309")
                    else -> Color.parseColor("#1B8A5A")
                }
            )
            textSize = 13.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(8), 0, dp(8), 0)
        }

        row.addView(infoCol)
        row.addView(priceTv)

        val safeUrl = if (!isThirdParty && offer.directRetailer) {
            offer.productUrl?.takeIf { ProductCardUiMapper.isSafeHttpUrl(it) }
        } else {
            null
        }
        if (safeUrl != null) {
            val openBtn = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Open"
                textSize = 11f
                minimumHeight = dp(36)
                minHeight = dp(36)
                setPadding(dp(10), 0, dp(10), 0)
                setOnClickListener { onOfferUrlClick(offer) }
            }
            row.addView(openBtn)
        }
        return row
    }

    override fun getItemCount(): Int = products.size

    fun submitList(newProducts: List<ProductSearchResult>) {
        products = newProducts
        notifyDataSetChanged()
    }

    class ProductViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val ivThumbnail: ImageView = itemView.findViewById(R.id.ivProductThumbnail)
        val tvStore: TextView = itemView.findViewById(R.id.tvProductStore)
        val tvVerificationBadge: TextView = itemView.findViewById(R.id.tvProductVerificationBadge)
        val tvBrandModel: TextView = itemView.findViewById(R.id.tvProductBrandModel)
        val tvTitle: TextView = itemView.findViewById(R.id.tvProductTitle)
        val tvVariantBadge: TextView = itemView.findViewById(R.id.tvProductVariantBadge)
        val tvPrice: TextView = itemView.findViewById(R.id.tvProductPrice)
        val tvPriceSubtext: TextView = itemView.findViewById(R.id.tvProductPriceSubtext)
        val tvSellerAvailability: TextView = itemView.findViewById(R.id.tvProductSellerAvailability)
        val tvConditionalDiscounts: TextView = itemView.findViewById(R.id.tvProductConditionalDiscounts)
        val tvRetailerUnavailableNote: TextView = itemView.findViewById(R.id.tvRetailerUnavailableNote)
        val tvVariantComparisonNote: TextView = itemView.findViewById(R.id.tvVariantComparisonNote)
        val tvRating: TextView = itemView.findViewById(R.id.tvProductRating)
        val llOffersWrapper: LinearLayout = itemView.findViewById(R.id.llOffersWrapper)
        val btnToggleOffers: MaterialButton = itemView.findViewById(R.id.btnToggleOffers)
        val llExpandedOffersContainer: LinearLayout = itemView.findViewById(R.id.llExpandedOffersContainer)
        val tvDescription: TextView = itemView.findViewById(R.id.tvProductDescription)
        val llSpecsSection: LinearLayout = itemView.findViewById(R.id.llProductSpecsSection)
        val tvSpecs: TextView = itemView.findViewById(R.id.tvProductSpecs)
        val btnAlert: MaterialButton = itemView.findViewById(R.id.btnSetAlert)
        val btnViewDetails: MaterialButton = itemView.findViewById(R.id.btnViewDetails)
        val btnBuy: MaterialButton = itemView.findViewById(R.id.btnBuyStore)
    }
}
