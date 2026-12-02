package com.shopassist.mobile.ui.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

object ImageLoader {

    private val maxMemory = (Runtime.getRuntime().maxMemory() / 1024).toInt()
    private val cacheSize = maxMemory / 8

    private val memoryCache = object : LruCache<String, Bitmap>(cacheSize) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int {
            return bitmap.byteCount / 1024
        }
    }

    fun isValidImageUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        return trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
    }

    fun load(
        scope: CoroutineScope,
        url: String?,
        imageView: ImageView,
        placeholderResId: Int = com.shopassist.mobile.R.drawable.ic_shopassist_logo,
        hideWhenUnavailable: Boolean = true
    ) {
        if (!isValidImageUrl(url)) {
            imageView.tag = null
            if (hideWhenUnavailable) {
                imageView.setImageDrawable(null)
                imageView.visibility = View.GONE
            } else {
                imageView.setImageResource(placeholderResId)
                imageView.visibility = View.VISIBLE
            }
            return
        }

        val cleanUrl = url!!.trim()
        val cached = memoryCache.get(cleanUrl)
        if (cached != null) {
            imageView.tag = cleanUrl
            imageView.setImageBitmap(cached)
            imageView.visibility = View.VISIBLE
            return
        }

        imageView.tag = cleanUrl
        if (hideWhenUnavailable) {
            // Do not reserve empty placeholder space while loading or if download fails
            imageView.setImageDrawable(null)
            imageView.visibility = View.GONE
        } else {
            imageView.setImageResource(placeholderResId)
            imageView.visibility = View.VISIBLE
        }

        scope.launch {
            val bitmap = fetchBitmap(cleanUrl)
            if (imageView.tag == cleanUrl) {
                if (bitmap != null) {
                    memoryCache.put(cleanUrl, bitmap)
                    imageView.setImageBitmap(bitmap)
                    imageView.visibility = View.VISIBLE
                } else if (hideWhenUnavailable) {
                    imageView.setImageDrawable(null)
                    imageView.visibility = View.GONE
                }
            }
        }
    }

    private suspend fun fetchBitmap(urlString: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                doInput = true
            }
            conn.inputStream.use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        } catch (_: Exception) {
            null
        }
    }
}
