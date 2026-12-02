package com.shopassist.mobile.ui.compare

import android.graphics.Color
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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
    private val onSetAlertClick: (ProductSearchResult) -> Unit
) : RecyclerView.Adapter<ProductAdapter.ProductViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProductViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_product_card, parent, false)
        return ProductViewHolder(view)
    }

    override fun onBindViewHolder(holder: ProductViewHolder, position: Int) {
        val product = products[position]
        holder.tvStore.text = product.store
        holder.tvTitle.text = product.title
        holder.tvPrice.text = product.price

        val isVerifiedPrice = product.priceStatus == "verified_from_source" ||
            (product.priceStatus == null && product.productUrl != null)
        if (product.price.length > 16) {
            holder.tvPrice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        } else {
            holder.tvPrice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        }
        holder.tvPrice.setTextColor(
            if (isVerifiedPrice) Color.parseColor("#28B77A") else Color.parseColor("#E65100")
        )

        ImageLoader.load(scope, product.thumbnail, holder.ivThumbnail)

        val statusOrRatingText = buildString {
            if (product.rating != null) {
                append("★ ").append(String.format("%.1f", product.rating))
                if (product.reviews != null && product.reviews > 0) {
                    append(" (").append(product.reviews).append(")")
                }
            } else if (product.verificationStatus == "verified_grounded") {
                append("Verified Source")
            } else if (product.verificationStatus == "ai_estimate_unverified") {
                append("AI Estimate")
            } else {
                append("Unverified")
            }
        }
        holder.tvRating.text = statusOrRatingText

        val detailsLine = product.delivery?.takeIf { it.isNotBlank() }
            ?: product.bestFor?.takeIf { it.isNotBlank() }
        if (detailsLine != null) {
            holder.tvDelivery.visibility = View.VISIBLE
            holder.tvDelivery.text = detailsLine
        } else {
            holder.tvDelivery.visibility = View.GONE
        }

        holder.btnBuy.text = if (!product.productUrl.isNullOrBlank()) "Visit Source" else "View Details"
        holder.btnBuy.setOnClickListener {
            onVisitStoreClick(product)
        }

        holder.btnAlert.setOnClickListener {
            onSetAlertClick(product)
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
        val tvRating: TextView = itemView.findViewById(R.id.tvProductRating)
        val tvTitle: TextView = itemView.findViewById(R.id.tvProductTitle)
        val tvPrice: TextView = itemView.findViewById(R.id.tvProductPrice)
        val tvDelivery: TextView = itemView.findViewById(R.id.tvProductDelivery)
        val btnAlert: MaterialButton = itemView.findViewById(R.id.btnSetAlert)
        val btnBuy: MaterialButton = itemView.findViewById(R.id.btnBuyStore)
    }
}
