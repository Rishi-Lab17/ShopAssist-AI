package com.shopassist.mobile.ui.compare

import android.graphics.Color
import android.util.TypedValue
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
import com.shopassist.mobile.ui.util.ImageLoader
import kotlinx.coroutines.CoroutineScope

class ProductAdapter(
    private val scope: CoroutineScope,
    private var products: List<ProductSearchResult> = emptyList(),
    private val onVisitStoreClick: (ProductSearchResult) -> Unit,
    private val onSetAlertClick: (ProductSearchResult) -> Unit,
    private val onDetailsClick: (ProductSearchResult) -> Unit = onVisitStoreClick
) : RecyclerView.Adapter<ProductAdapter.ProductViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProductViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_product_card, parent, false)
        return ProductViewHolder(view)
    }

    override fun onBindViewHolder(holder: ProductViewHolder, position: Int) {
        val product = products[position]
        val ui = ProductCardUiMapper.map(product)

        // Source badge (e.g. "AI Research" or verified retailer name)
        holder.tvStore.text = ui.sourceBadgeText
        if (ui.verificationStyle == VerificationStyle.VERIFIED) {
            holder.tvStore.setBackgroundResource(R.drawable.bg_badge_green)
            holder.tvStore.setTextColor(Color.parseColor("#1B8A5A"))
        } else {
            holder.tvStore.setBackgroundResource(R.drawable.bg_badge_blue)
            holder.tvStore.setTextColor(Color.parseColor("#315EEA"))
        }

        // Verification badge (separate from source badge)
        holder.tvVerificationBadge.text = ui.verificationBadgeText
        when (ui.verificationStyle) {
            VerificationStyle.VERIFIED -> {
                holder.tvVerificationBadge.setBackgroundResource(R.drawable.bg_badge_green)
                holder.tvVerificationBadge.setTextColor(Color.parseColor("#1B8A5A"))
            }
            VerificationStyle.GROUNDED_NO_PRICE -> {
                holder.tvVerificationBadge.setBackgroundResource(R.drawable.bg_badge_blue)
                holder.tvVerificationBadge.setTextColor(Color.parseColor("#315EEA"))
            }
            VerificationStyle.UNVERIFIED_ESTIMATE -> {
                holder.tvVerificationBadge.setBackgroundResource(R.drawable.bg_badge_amber)
                holder.tvVerificationBadge.setTextColor(Color.parseColor("#B45309"))
            }
        }

        // Thumbnail: completely hidden (View.GONE) unless a valid image URL loads
        if (ui.showImage) {
            ImageLoader.load(scope, product.thumbnail, holder.ivThumbnail, hideWhenUnavailable = true)
        } else {
            holder.ivThumbnail.tag = null
            holder.ivThumbnail.setImageDrawable(null)
            holder.ivThumbnail.visibility = View.GONE
        }

        // Brand / Model / Category subtitle
        if (ui.brandModelSubtitle != null) {
            holder.tvBrandModel.visibility = View.VISIBLE
            holder.tvBrandModel.text = ui.brandModelSubtitle
        } else {
            holder.tvBrandModel.visibility = View.GONE
        }

        // Product Title
        holder.tvTitle.text = ui.title

        // Price & helper note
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

        // Rating ("Rating unavailable" when no real rating exists)
        holder.tvRating.text = ui.ratingText
        holder.tvRating.setTextColor(
            if (ui.hasRealRating) Color.parseColor("#19233A") else Color.parseColor("#6F7B91")
        )

        // Short Description
        if (ui.descriptionText != null) {
            holder.tvDescription.visibility = View.VISIBLE
            holder.tvDescription.text = ui.descriptionText
        } else {
            holder.tvDescription.visibility = View.GONE
        }

        // Key Specifications (2-3 bullets)
        if (ui.specsFormattedText != null) {
            holder.llSpecsSection.visibility = View.VISIBLE
            holder.tvSpecs.text = ui.specsFormattedText
        } else {
            holder.llSpecsSection.visibility = View.GONE
        }

        // Action buttons & card tap
        holder.btnBuy.text = ui.primaryActionText
        holder.btnBuy.setIconResource(
            if (ui.hasDirectUrl) R.drawable.ic_open_in_new else R.drawable.ic_info
        )
        holder.btnBuy.setOnClickListener {
            onVisitStoreClick(product)
        }
        holder.btnAlert.setOnClickListener {
            onSetAlertClick(product)
        }
        holder.itemView.setOnClickListener {
            onDetailsClick(product)
        }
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
        val tvPrice: TextView = itemView.findViewById(R.id.tvProductPrice)
        val tvPriceSubtext: TextView = itemView.findViewById(R.id.tvProductPriceSubtext)
        val tvRating: TextView = itemView.findViewById(R.id.tvProductRating)
        val tvDescription: TextView = itemView.findViewById(R.id.tvProductDescription)
        val llSpecsSection: LinearLayout = itemView.findViewById(R.id.llProductSpecsSection)
        val tvSpecs: TextView = itemView.findViewById(R.id.tvProductSpecs)
        val btnAlert: MaterialButton = itemView.findViewById(R.id.btnSetAlert)
        val btnBuy: MaterialButton = itemView.findViewById(R.id.btnBuyStore)
    }
}
