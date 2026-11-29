package com.shopassist.mobile.ui.compare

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

        ImageLoader.load(scope, product.thumbnail, holder.ivThumbnail)

        val ratingText = buildString {
            if (product.rating != null) {
                append("★ ").append(String.format("%.1f", product.rating))
                if (product.reviews != null && product.reviews > 0) {
                    append(" (").append(product.reviews).append(")")
                }
            } else {
                append("Rating unavailable")
            }
        }
        holder.tvRating.text = ratingText

        if (!product.delivery.isNullOrBlank()) {
            holder.tvDelivery.visibility = View.VISIBLE
            holder.tvDelivery.text = product.delivery
        } else {
            holder.tvDelivery.visibility = View.GONE
        }

        holder.btnBuy.text = "Visit Store"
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
