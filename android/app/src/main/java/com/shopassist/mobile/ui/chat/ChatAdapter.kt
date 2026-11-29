package com.shopassist.mobile.ui.chat

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.shopassist.mobile.R
import com.shopassist.mobile.data.models.ChatMessage
import com.shopassist.mobile.data.models.MessageSender
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatAdapter(
    private val messages: MutableList<ChatMessage> = mutableListOf()
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_USER = 1
        private const val VIEW_TYPE_ASSISTANT = 2
    }

    private val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())

    override fun getItemViewType(position: Int): Int {
        return if (messages[position].sender == MessageSender.USER) {
            VIEW_TYPE_USER
        } else {
            VIEW_TYPE_ASSISTANT
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_USER) {
            val view = inflater.inflate(R.layout.item_chat_message_user, parent, false)
            UserMessageViewHolder(view)
        } else {
            val view = inflater.inflate(R.layout.item_chat_message_assistant, parent, false)
            AssistantMessageViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val message = messages[position]
        val formattedTime = timeFormat.format(Date(message.timestamp))

        if (holder is UserMessageViewHolder) {
            holder.tvMessageText.text = message.text
            holder.tvTimestamp.text = formattedTime
        } else if (holder is AssistantMessageViewHolder) {
            holder.tvMessageText.text = message.text
            holder.tvTimestamp.text = formattedTime
            if (message.isError) {
                holder.tvSenderLabel.text = "ShopAssist AI (Error)"
                holder.tvSenderLabel.setTextColor(0xFFE53935.toInt())
            } else if (message.isTyping) {
                holder.tvSenderLabel.text = "ShopAssist AI is thinking…"
                holder.tvSenderLabel.setTextColor(0xFF315EEA.toInt())
            } else {
                holder.tvSenderLabel.text = "ShopAssist AI"
                holder.tvSenderLabel.setTextColor(0xFF315EEA.toInt())
            }
        }
    }

    override fun getItemCount(): Int = messages.size

    fun addMessage(message: ChatMessage) {
        messages.add(message)
        notifyItemInserted(messages.size - 1)
    }

    fun updateLastMessage(text: String, isError: Boolean = false, isTyping: Boolean = false) {
        if (messages.isNotEmpty()) {
            val lastIndex = messages.size - 1
            val last = messages[lastIndex]
            messages[lastIndex] = last.copy(text = text, isError = isError, isTyping = isTyping)
            notifyItemChanged(lastIndex)
        }
    }

    fun removeTypingIndicator() {
        if (messages.isNotEmpty() && messages.last().isTyping) {
            val index = messages.size - 1
            messages.removeAt(index)
            notifyItemRemoved(index)
        }
    }

    fun getMessages(): List<ChatMessage> = messages.toList()

    class UserMessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val tvMessageText: TextView = itemView.findViewById(R.id.tvMessageText)
        val tvTimestamp: TextView = itemView.findViewById(R.id.tvTimestamp)
    }

    class AssistantMessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val tvSenderLabel: TextView = itemView.findViewById(R.id.tvSenderLabel)
        val tvMessageText: TextView = itemView.findViewById(R.id.tvMessageText)
        val tvTimestamp: TextView = itemView.findViewById(R.id.tvTimestamp)
    }
}
