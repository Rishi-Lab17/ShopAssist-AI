package com.shopassist.mobile.ui.alerts

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.shopassist.mobile.R
import com.shopassist.mobile.data.models.PriceAlertItem
import java.util.Locale

class AlertsAdapter(
    private var alerts: List<PriceAlertItem> = emptyList(),
    private val onCheckNowClick: (PriceAlertItem) -> Unit,
    private val onDeleteClick: (PriceAlertItem) -> Unit,
    private val onItemClick: (PriceAlertItem) -> Unit
) : RecyclerView.Adapter<AlertsAdapter.AlertViewHolder>() {

    companion object {
        fun formatCurrency(amount: Double): String {
            return String.format(Locale("en", "IN"), "₹%,.2f", amount)
        }

        fun formatDisplayTimestamp(isoString: String?): String {
            if (isoString.isNullOrBlank() || isoString.equals("null", ignoreCase = true)) {
                return "Not checked yet"
            }
            return try {
                isoString.replace("T", " ").substringBefore(".")
            } catch (_: Exception) {
                isoString
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AlertViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_price_alert, parent, false)
        return AlertViewHolder(view)
    }

    override fun onBindViewHolder(holder: AlertViewHolder, position: Int) {
        val alert = alerts[position]
        holder.tvAlertId.text = "#${alert.id}"
        holder.tvAlertProduct.text = alert.product
        holder.tvAlertStore.text = alert.store
        holder.tvTargetPrice.text = formatCurrency(alert.targetPrice)

        if (alert.currentPrice != null && alert.currentPrice > 0.0) {
            holder.tvCurrentPrice.text = formatCurrency(alert.currentPrice)
        } else {
            holder.tvCurrentPrice.text = "Pending check"
        }

        if (!alert.productUrl.isNullOrBlank() && !alert.productUrl.equals("null", ignoreCase = true)) {
            holder.tvAlertUrl.visibility = View.VISIBLE
            holder.tvAlertUrl.text = alert.productUrl
        } else {
            holder.tvAlertUrl.visibility = View.GONE
        }

        val statusKey = alert.status.lowercase()
        when {
            statusKey == "target_reached" || alert.alerted -> {
                holder.tvStatus.text = "TARGET REACHED"
                holder.tvStatus.setBackgroundColor(Color.parseColor("#E7F7ED"))
                holder.tvStatus.setTextColor(Color.parseColor("#28B77A"))
            }
            statusKey == "check_failed" -> {
                holder.tvStatus.text = "CHECK NOTICE"
                holder.tvStatus.setBackgroundColor(Color.parseColor("#FFF3E0"))
                holder.tvStatus.setTextColor(Color.parseColor("#E65100"))
            }
            statusKey == "checking" -> {
                holder.tvStatus.text = "CHECKING…"
                holder.tvStatus.setBackgroundColor(Color.parseColor("#EAF0FE"))
                holder.tvStatus.setTextColor(Color.parseColor("#315EEA"))
            }
            else -> {
                holder.tvStatus.text = "MONITORING"
                holder.tvStatus.setBackgroundColor(Color.parseColor("#EAF0FE"))
                holder.tvStatus.setTextColor(Color.parseColor("#315EEA"))
            }
        }

        if (!alert.lastError.isNullOrBlank() && !alert.lastError.equals("null", ignoreCase = true) && statusKey == "check_failed") {
            holder.tvAlertError.visibility = View.VISIBLE
            holder.tvAlertError.text = "Notice: ${alert.lastError}"
        } else {
            holder.tvAlertError.visibility = View.GONE
        }

        if (!alert.lastChecked.isNullOrBlank() && !alert.lastChecked.equals("null", ignoreCase = true)) {
            holder.tvLastChecked.text = "Checked: ${formatDisplayTimestamp(alert.lastChecked)}"
        } else {
            holder.tvLastChecked.text = "Checked: Not checked yet"
        }

        holder.btnCheckNow.setOnClickListener {
            onCheckNowClick(alert)
        }

        holder.btnDelete.setOnClickListener {
            onDeleteClick(alert)
        }

        holder.itemView.setOnClickListener {
            onItemClick(alert)
        }
    }

    override fun getItemCount(): Int = alerts.size

    fun submitList(newAlerts: List<PriceAlertItem>) {
        alerts = newAlerts
        notifyDataSetChanged()
    }

    fun updateAlert(updated: PriceAlertItem) {
        val list = alerts.toMutableList()
        val index = list.indexOfFirst { it.id == updated.id }
        if (index != -1) {
            list[index] = updated
            alerts = list
            notifyItemChanged(index)
        } else {
            submitList(listOf(updated) + alerts)
        }
    }

    class AlertViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val tvStatus: TextView = itemView.findViewById(R.id.tvAlertStatus)
        val tvAlertStore: TextView = itemView.findViewById(R.id.tvAlertStore)
        val tvAlertId: TextView = itemView.findViewById(R.id.tvAlertId)
        val tvAlertProduct: TextView = itemView.findViewById(R.id.tvAlertProduct)
        val tvAlertUrl: TextView = itemView.findViewById(R.id.tvAlertUrl)
        val tvAlertError: TextView = itemView.findViewById(R.id.tvAlertError)
        val tvTargetPrice: TextView = itemView.findViewById(R.id.tvTargetPrice)
        val tvCurrentPrice: TextView = itemView.findViewById(R.id.tvCurrentPrice)
        val tvLastChecked: TextView = itemView.findViewById(R.id.tvLastChecked)
        val btnDelete: ImageButton = itemView.findViewById(R.id.btnDeleteAlert)
        val btnCheckNow: MaterialButton = itemView.findViewById(R.id.btnCheckNow)
    }
}
