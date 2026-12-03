package com.shopassist.mobile

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.widget.ViewFlipper
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.shopassist.mobile.data.api.ApiHttpException
import com.shopassist.mobile.data.models.ChatMessage
import com.shopassist.mobile.data.models.DailyPriceSummary
import com.shopassist.mobile.data.models.MessageSender
import com.shopassist.mobile.data.models.PriceAlertItem
import com.shopassist.mobile.data.models.PriceUpdateEvent
import com.shopassist.mobile.data.models.ProductResearchResponse
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.models.RetailerOffer
import com.shopassist.mobile.data.repository.ShopAssistRepository
import com.shopassist.mobile.ui.alerts.AlertsAdapter
import com.shopassist.mobile.ui.chat.ChatAdapter
import com.shopassist.mobile.ui.compare.CompareErrorClassifier
import com.shopassist.mobile.ui.compare.CompareStatusFormatter
import com.shopassist.mobile.ui.compare.OfferSortOption
import com.shopassist.mobile.ui.compare.PriceStyle
import com.shopassist.mobile.ui.compare.ProductAdapter
import com.shopassist.mobile.ui.compare.ProductCardUiMapper
import com.shopassist.mobile.ui.compare.RetailerFilterEngine
import com.shopassist.mobile.ui.compare.VerificationStyle
import com.shopassist.mobile.ui.util.TimestampFormatter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var repository: ShopAssistRepository

    // Top Bar UI
    private lateinit var appBar: View
    private lateinit var imgStatusDot: ImageView
    private lateinit var tvConnectionStatus: TextView
    private lateinit var btnRefresh: ImageButton
    private lateinit var btnAbout: ImageButton
    private lateinit var btnSettings: ImageButton
    private lateinit var progressBar: ProgressBar

    // Navigation & Container
    private lateinit var viewFlipper: ViewFlipper
    private lateinit var bottomNavigation: BottomNavigationView
    private lateinit var errorContainer: View
    private lateinit var tvCurrentServer: TextView
    private lateinit var btnErrorRetry: Button
    private lateinit var btnErrorSettings: Button

    // Dashboard UI
    private lateinit var etDashboardSearch: EditText
    private lateinit var btnDashboardSearch: MaterialButton
    private lateinit var chipCatSmartphones: Chip
    private lateinit var chipCatHeadphones: Chip
    private lateinit var chipCatLaptops: Chip
    private lateinit var chipCatAudio: Chip
    private lateinit var tvDashboardAlertsCount: TextView
    private lateinit var tvDashboardLatestPriceChange: TextView
    private lateinit var btnDashboardViewAlerts: MaterialButton
    private lateinit var llDashboardRecentSection: LinearLayout
    private lateinit var llDashboardRecentContainer: LinearLayout
    private lateinit var ivDashboardStatusDot: ImageView
    private lateinit var tvDashboardStatusTitle: TextView
    private lateinit var tvDashboardServerUrl: TextView
    private lateinit var btnDashboardConfigure: MaterialButton
    private lateinit var cardActionChat: MaterialCardView
    private lateinit var cardActionCompare: MaterialCardView
    private lateinit var cardActionAlerts: MaterialCardView

    // Chat UI
    private lateinit var rvChatMessages: RecyclerView
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var etChatMessage: EditText
    private lateinit var btnSendChat: ImageButton
    private lateinit var chipPrompt1: Chip
    private lateinit var chipPrompt2: Chip
    private lateinit var chipPrompt3: Chip
    private lateinit var chipPrompt4: Chip

    // Compare UI
    private lateinit var etCompareQuery: EditText
    private lateinit var btnCompareSearch: MaterialButton
    private lateinit var cgStoreFilter: ChipGroup
    private lateinit var cgOfferSort: ChipGroup
    private lateinit var pbCompareLoading: ProgressBar
    private lateinit var tvCompareStatus: TextView
    private lateinit var cardCompareSummary: MaterialCardView
    private lateinit var tvCompareSummary: TextView
    private lateinit var rvCompareProducts: RecyclerView
    private lateinit var llCompareEmptyState: LinearLayout
    private lateinit var tvCompareEmptyTitle: TextView
    private lateinit var tvCompareEmptyMessage: TextView
    private lateinit var btnCompareResetFilter: MaterialButton
    private lateinit var llCompareErrorState: LinearLayout
    private lateinit var tvCompareErrorTitle: TextView
    private lateinit var tvCompareErrorMessage: TextView
    private lateinit var btnCompareRetry: MaterialButton
    private lateinit var btnCompareConfigure: MaterialButton
    private lateinit var productAdapter: ProductAdapter
    private var selectedStore: String = "All Stores"
    private var selectedSortOption: OfferSortOption = OfferSortOption.LOWEST_PRICE
    private var unfilteredResearchResponse: ProductResearchResponse? = null
    private var activeSearchGeneration: Long = 0L
    private var lastResearchSummary: String = ""
    private var lastResearchDisclaimer: String = ""

    // Alerts UI
    private lateinit var tvAlertsHeaderTitle: TextView
    private lateinit var btnCreateAlert: MaterialButton
    private lateinit var btnCheckAllAlerts: MaterialButton
    private lateinit var btnViewPriceUpdates: MaterialButton
    private lateinit var srlAlerts: SwipeRefreshLayout
    private lateinit var llAlertsEmptyState: LinearLayout
    private lateinit var llAlertsErrorState: LinearLayout
    private lateinit var tvAlertsErrorTitle: TextView
    private lateinit var tvAlertsErrorMessage: TextView
    private lateinit var btnAlertsRetry: MaterialButton
    private lateinit var btnAlertsConfigure: MaterialButton
    private lateinit var rvPriceAlerts: RecyclerView
    private lateinit var alertsAdapter: AlertsAdapter

    // In-App Tracking / Reopen Check State
    private var cachedAlerts: List<PriceAlertItem> = emptyList()
    private var lastDailySummary: DailyPriceSummary? = null
    private var isAutoCheckInProgress = false
    private var activeUpdatesDialog: AlertDialog? = null

    // Polling & Back Press
    private var healthCheckJob: Job? = null
    private var lastBackPressTime = 0L

    companion object {
        private const val SCREEN_DASHBOARD = 0
        private const val SCREEN_CHAT = 1
        private const val SCREEN_COMPARE = 2
        private const val SCREEN_ALERTS = 3

        private val STORE_OPTIONS = arrayOf(
            "Any store", "All Stores", "Amazon India", "Flipkart", "Croma",
            "Reliance Digital", "Vijay Sales", "Tata CLiQ", "Myntra", "AJIO",
            "Nykaa", "Meesho", "JioMart", "Snapdeal", "Walmart", "Best Buy", "Target", "eBay"
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_ShopAssist)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        repository = ShopAssistRepository(this)

        initViews()
        setupEdgeToEdgeInsets()
        setupBottomNavigation()
        setupDashboard()
        setupChat()
        setupCompare()
        setupAlerts()
        setupErrorHandling()
        setupBackNavigation()

        startHealthPolling()
        loadPriceAlerts(silent = true, checkPendingPopup = false)
    }

    override fun onStart() {
        super.onStart()
        runReopenPriceCheckIfDue()
    }

    private fun setupEdgeToEdgeInsets() {
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        val rootLayout = findViewById<View>(R.id.root_layout)
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { _, insets ->
            val statusBarInsets = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val navBarInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars())

            appBar.setPadding(
                appBar.paddingLeft,
                statusBarInsets.top,
                appBar.paddingRight,
                appBar.paddingBottom
            )

            bottomNavigation.setPadding(
                bottomNavigation.paddingLeft,
                bottomNavigation.paddingTop,
                bottomNavigation.paddingRight,
                navBarInsets.bottom
            )

            insets
        }
    }

    private fun initViews() {
        appBar = findViewById(R.id.app_bar)
        imgStatusDot = findViewById(R.id.img_status_dot)
        tvConnectionStatus = findViewById(R.id.tv_connection_status)
        btnRefresh = findViewById(R.id.btn_refresh)
        btnAbout = findViewById(R.id.btn_about)
        btnSettings = findViewById(R.id.btn_settings)
        progressBar = findViewById(R.id.progress_bar)

        btnRefresh.setOnClickListener { handleGlobalRefresh() }
        btnAbout.setOnClickListener { showAboutDialog() }
        btnSettings.setOnClickListener { showServerConfigDialog() }

        viewFlipper = findViewById(R.id.viewFlipper)
        bottomNavigation = findViewById(R.id.bottom_navigation)
        errorContainer = findViewById(R.id.error_container)
        tvCurrentServer = findViewById(R.id.tv_current_server)
        btnErrorRetry = findViewById(R.id.btn_error_retry)
        btnErrorSettings = findViewById(R.id.btn_error_settings)

        // Dashboard
        etDashboardSearch = findViewById(R.id.etDashboardSearch)
        btnDashboardSearch = findViewById(R.id.btnDashboardSearch)
        chipCatSmartphones = findViewById(R.id.chipCatSmartphones)
        chipCatHeadphones = findViewById(R.id.chipCatHeadphones)
        chipCatLaptops = findViewById(R.id.chipCatLaptops)
        chipCatAudio = findViewById(R.id.chipCatAudio)
        tvDashboardAlertsCount = findViewById(R.id.tvDashboardAlertsCount)
        tvDashboardLatestPriceChange = findViewById(R.id.tvDashboardLatestPriceChange)
        btnDashboardViewAlerts = findViewById(R.id.btnDashboardViewAlerts)
        llDashboardRecentSection = findViewById(R.id.llDashboardRecentSection)
        llDashboardRecentContainer = findViewById(R.id.llDashboardRecentContainer)
        ivDashboardStatusDot = findViewById(R.id.ivDashboardStatusDot)
        tvDashboardStatusTitle = findViewById(R.id.tvDashboardStatusTitle)
        tvDashboardServerUrl = findViewById(R.id.tvDashboardServerUrl)
        btnDashboardConfigure = findViewById(R.id.btnDashboardConfigure)
        cardActionChat = findViewById(R.id.cardActionChat)
        cardActionCompare = findViewById(R.id.cardActionCompare)
        cardActionAlerts = findViewById(R.id.cardActionAlerts)

        // Chat
        rvChatMessages = findViewById(R.id.rvChatMessages)
        etChatMessage = findViewById(R.id.etChatMessage)
        btnSendChat = findViewById(R.id.btnSendChat)
        chipPrompt1 = findViewById(R.id.chipPrompt1)
        chipPrompt2 = findViewById(R.id.chipPrompt2)
        chipPrompt3 = findViewById(R.id.chipPrompt3)
        chipPrompt4 = findViewById(R.id.chipPrompt4)

        // Compare
        etCompareQuery = findViewById(R.id.etCompareQuery)
        btnCompareSearch = findViewById(R.id.btnCompareSearch)
        cgStoreFilter = findViewById(R.id.cgStoreFilter)
        cgOfferSort = findViewById(R.id.cgOfferSort)
        pbCompareLoading = findViewById(R.id.pbCompareLoading)
        tvCompareStatus = findViewById(R.id.tvCompareStatus)
        cardCompareSummary = findViewById(R.id.cardCompareSummary)
        tvCompareSummary = findViewById(R.id.tvCompareSummary)
        rvCompareProducts = findViewById(R.id.rvCompareProducts)
        llCompareEmptyState = findViewById(R.id.llCompareEmptyState)
        tvCompareEmptyTitle = findViewById(R.id.tvCompareEmptyTitle)
        tvCompareEmptyMessage = findViewById(R.id.tvCompareEmptyMessage)
        btnCompareResetFilter = findViewById(R.id.btnCompareResetFilter)
        llCompareErrorState = findViewById(R.id.llCompareErrorState)
        tvCompareErrorTitle = findViewById(R.id.tvCompareErrorTitle)
        tvCompareErrorMessage = findViewById(R.id.tvCompareErrorMessage)
        btnCompareRetry = findViewById(R.id.btnCompareRetry)
        btnCompareConfigure = findViewById(R.id.btnCompareConfigure)

        // Alerts
        tvAlertsHeaderTitle = findViewById(R.id.tvAlertsHeaderTitle)
        btnCreateAlert = findViewById(R.id.btnCreateAlert)
        btnCheckAllAlerts = findViewById(R.id.btnCheckAllAlerts)
        btnViewPriceUpdates = findViewById(R.id.btnViewPriceUpdates)
        srlAlerts = findViewById(R.id.srlAlerts)
        llAlertsEmptyState = findViewById(R.id.llAlertsEmptyState)
        llAlertsErrorState = findViewById(R.id.llAlertsErrorState)
        tvAlertsErrorTitle = findViewById(R.id.tvAlertsErrorTitle)
        tvAlertsErrorMessage = findViewById(R.id.tvAlertsErrorMessage)
        btnAlertsRetry = findViewById(R.id.btnAlertsRetry)
        btnAlertsConfigure = findViewById(R.id.btnAlertsConfigure)
        rvPriceAlerts = findViewById(R.id.rvPriceAlerts)
    }

    private fun handleGlobalRefresh() {
        progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                checkHealth()
                when (viewFlipper.displayedChild) {
                    SCREEN_ALERTS -> loadPriceAlerts(silent = false)
                    SCREEN_COMPARE -> {
                        if (etCompareQuery.text.isNotBlank()) {
                            performProductSearch(forceRefresh = true)
                        }
                    }
                    SCREEN_DASHBOARD -> {
                        loadPriceAlerts(silent = true)
                        renderRecentResearch()
                    }
                }
                Toast.makeText(this@MainActivity, "ShopAssist connection refreshed.", Toast.LENGTH_SHORT).show()
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun setupBottomNavigation() {
        bottomNavigation.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.navigation_home -> {
                    switchScreen(SCREEN_DASHBOARD)
                    renderRecentResearch()
                    true
                }
                R.id.navigation_chat -> {
                    switchScreen(SCREEN_CHAT)
                    true
                }
                R.id.navigation_compare -> {
                    switchScreen(SCREEN_COMPARE)
                    true
                }
                R.id.navigation_alerts -> {
                    switchScreen(SCREEN_ALERTS)
                    loadPriceAlerts(silent = true, checkPendingPopup = false)
                    true
                }
                else -> false
            }
        }
    }

    private fun switchScreen(screenIndex: Int) {
        errorContainer.visibility = View.GONE
        viewFlipper.visibility = View.VISIBLE
        viewFlipper.displayedChild = screenIndex
        hideKeyboard()
    }

    private fun launchSearchFromHome(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        etDashboardSearch.setText("")
        etCompareQuery.setText(clean)
        bottomNavigation.selectedItemId = R.id.navigation_compare
        performProductSearch(forceRefresh = false)
    }

    private fun setupDashboard() {
        tvDashboardServerUrl.text = repository.serverUrl
        btnDashboardConfigure.setOnClickListener { showServerConfigDialog() }

        btnDashboardSearch.setOnClickListener {
            val q = etDashboardSearch.text.toString().trim()
            if (q.isEmpty()) {
                Toast.makeText(this, "Enter a product name to search.", Toast.LENGTH_SHORT).show()
            } else {
                launchSearchFromHome(q)
            }
        }

        etDashboardSearch.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                val q = etDashboardSearch.text.toString().trim()
                if (q.isNotEmpty()) launchSearchFromHome(q)
                true
            } else {
                false
            }
        }

        chipCatSmartphones.setOnClickListener { launchSearchFromHome("Best smartphones under ₹30,000") }
        chipCatHeadphones.setOnClickListener { launchSearchFromHome("Best wireless headphones under ₹5,000") }
        chipCatLaptops.setOnClickListener { launchSearchFromHome("Best laptops under ₹60,000") }
        chipCatAudio.setOnClickListener { launchSearchFromHome("Sony WH-1000XM5") }

        btnDashboardViewAlerts.setOnClickListener {
            bottomNavigation.selectedItemId = R.id.navigation_alerts
        }

        cardActionChat.setOnClickListener {
            bottomNavigation.selectedItemId = R.id.navigation_chat
        }
        cardActionCompare.setOnClickListener {
            bottomNavigation.selectedItemId = R.id.navigation_compare
        }
        cardActionAlerts.setOnClickListener {
            bottomNavigation.selectedItemId = R.id.navigation_alerts
        }

        renderRecentResearch()
    }

    private fun updateDashboardAlertsSummary(alerts: List<PriceAlertItem>) {
        tvDashboardAlertsCount.text = "Saved Price Alerts (${alerts.size}/7)"
        if (alerts.isEmpty()) {
            tvDashboardLatestPriceChange.text = "No active price alerts yet. Track any product to monitor drops."
            return
        }
        val targetHits = alerts.count { it.alerted || it.status.equals("target_reached", ignoreCase = true) }
        val droppedAlert = alerts.firstOrNull {
            val initP = it.initialVerifiedPrice
            val curP = it.lastVerifiedPrice ?: it.currentPrice
            initP != null && curP != null && curP < initP - 1.0
        }
        tvDashboardLatestPriceChange.text = when {
            targetHits > 0 -> "$targetHits alert(s) have reached your target price!"
            droppedAlert != null -> {
                val diff = (droppedAlert.initialVerifiedPrice ?: 0.0) - (droppedAlert.lastVerifiedPrice ?: droppedAlert.currentPrice ?: 0.0)
                String.format(
                    Locale("en", "IN"),
                    "Recent drop: %s down ₹%,.0f",
                    droppedAlert.product,
                    diff
                )
            }
            else -> "Monitoring ${alerts.size} item(s). Tap Alerts to view history or check prices."
        }
    }

    private fun renderRecentResearch() {
        val recent = repository.getRecentResearch()
        llDashboardRecentContainer.removeAllViews()
        if (recent.isEmpty()) {
            llDashboardRecentSection.visibility = View.GONE
            return
        }
        llDashboardRecentSection.visibility = View.VISIBLE
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        recent.take(4).forEach { item ->
            val row = MaterialCardView(this).apply {
                radius = dp(12).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1)
                strokeColor = Color.parseColor("#DCE2ED")
                setCardBackgroundColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                isClickable = true
                isFocusable = true
                setOnClickListener { launchSearchFromHome(item.query) }
            }

            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(this).apply {
                text = item.title
                setTextColor(Color.parseColor("#19233A"))
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
            })
            textCol.addView(TextView(this).apply {
                text = "${item.store} • ${item.priceDisplay}"
                setTextColor(Color.parseColor("#6F7B91"))
                textSize = 12f
                maxLines = 1
            })

            val actionLabel = TextView(this).apply {
                text = "Search →"
                setTextColor(Color.parseColor("#315EEA"))
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(8), 0, 0, 0)
            }

            inner.addView(textCol)
            inner.addView(actionLabel)
            row.addView(inner)
            llDashboardRecentContainer.addView(row)
        }
    }

    private fun setupChat() {
        chatAdapter = ChatAdapter()
        val layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        rvChatMessages.layoutManager = layoutManager
        rvChatMessages.adapter = chatAdapter

        chatAdapter.addMessage(
            ChatMessage(
                sender = MessageSender.ASSISTANT,
                text = "Hello! I'm ShopAssist AI, your shopping assistant. How can I help you find products, compare prices, or track deals today?"
            )
        )

        btnSendChat.setOnClickListener { sendUserChatMessage() }

        etChatMessage.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEND ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                sendUserChatMessage()
                true
            } else {
                false
            }
        }

        val chipClickListener = View.OnClickListener { v ->
            if (v is Chip) {
                etChatMessage.setText(v.text)
                sendUserChatMessage()
            }
        }
        chipPrompt1.setOnClickListener(chipClickListener)
        chipPrompt2.setOnClickListener(chipClickListener)
        chipPrompt3.setOnClickListener(chipClickListener)
        chipPrompt4.setOnClickListener(chipClickListener)
    }

    private fun sendUserChatMessage() {
        val text = etChatMessage.text.toString().trim()
        if (text.isEmpty()) return

        etChatMessage.setText("")
        chatAdapter.addMessage(ChatMessage(sender = MessageSender.USER, text = text))

        btnSendChat.isEnabled = false
        etChatMessage.isEnabled = false

        chatAdapter.addMessage(
            ChatMessage(
                sender = MessageSender.ASSISTANT,
                text = "Thinking…",
                isTyping = true
            )
        )
        rvChatMessages.smoothScrollToPosition(chatAdapter.itemCount - 1)

        val history = chatAdapter.getMessages()

        lifecycleScope.launch {
            try {
                val result = repository.sendChatMessage(text, history)
                result.onSuccess { reply ->
                    chatAdapter.addMessage(ChatMessage(sender = MessageSender.ASSISTANT, text = reply))
                }.onFailure { error ->
                    val errorMsg = error.message ?: "Connection error"
                    val formattedMsg = if (errorMsg.contains("10.0.2.2") && !repository.isRunningOnEmulator()) {
                        "Connection notice: 10.0.2.2 is only accessible inside an emulator. Please open Settings and select 'PC Wi-Fi (LAN)'."
                    } else if (error is ApiHttpException) {
                        "ShopAssist AI notice: $errorMsg"
                    } else {
                        "Unable to reach ShopAssist AI: $errorMsg. Please check your server connection."
                    }
                    chatAdapter.addMessage(
                        ChatMessage(
                            sender = MessageSender.ASSISTANT,
                            text = formattedMsg,
                            isError = true
                        )
                    )
                }
            } catch (e: Exception) {
                chatAdapter.addMessage(
                    ChatMessage(
                        sender = MessageSender.ASSISTANT,
                        text = "Connection failure: ${e.message ?: "Network unreachable"}. Please verify backend server.",
                        isError = true
                    )
                )
            } finally {
                chatAdapter.removeTypingIndicator()
                btnSendChat.isEnabled = true
                etChatMessage.isEnabled = true
                rvChatMessages.smoothScrollToPosition(chatAdapter.itemCount - 1)
            }
        }
    }

    private fun openExternalUrl(url: String?) {
        if (!ProductCardUiMapper.isSafeHttpUrl(url) || url.isNullOrBlank()) {
            Toast.makeText(this, "No valid retailer URL available.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open browser: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupCompare() {
        productAdapter = ProductAdapter(
            scope = lifecycleScope,
            onVisitStoreClick = { product ->
                if (ProductCardUiMapper.isSafeHttpUrl(product.productUrl)) {
                    openExternalUrl(product.productUrl)
                } else {
                    showProductResearchDetailsDialog(product)
                }
            },
            onSetAlertClick = { product ->
                val leadOffer = product.retailerOffers.firstOrNull {
                    RetailerFilterEngine.isOfferVerifiedAndComparable(it)
                }
                val prefillPrice = product.lowestVerifiedPrice?.let { String.format(Locale.US, "%.0f", it) }
                    ?: leadOffer?.price?.let { String.format(Locale.US, "%.0f", it) }
                    ?: ""
                showCreateAlertDialog(
                    prefillProduct = product.exactModel ?: product.title,
                    prefillVariant = product.variant?.takeIf { !it.equals("Standard", ignoreCase = true) } ?: "",
                    prefillPrice = prefillPrice,
                    prefillStore = leadOffer?.retailer ?: "Any store",
                    prefillUrl = leadOffer?.productUrl ?: product.productUrl ?: "",
                    prefillCurrentPrice = product.lowestVerifiedPrice ?: leadOffer?.price,
                    prefillCurrentSource = leadOffer?.retailer
                )
            },
            onDetailsClick = { product ->
                showProductResearchDetailsDialog(product)
            },
            onOfferUrlClick = { offer ->
                openExternalUrl(offer.productUrl)
            }
        )
        rvCompareProducts.layoutManager = LinearLayoutManager(this)
        rvCompareProducts.adapter = productAdapter

        cardCompareSummary.setOnClickListener {
            val isCollapsed = tvCompareSummary.maxLines <= 2
            tvCompareSummary.maxLines = if (isCollapsed) 20 else 2
        }

        btnCompareSearch.setOnClickListener { performProductSearch(forceRefresh = false) }

        etCompareQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performProductSearch(forceRefresh = false)
                true
            } else {
                false
            }
        }

        btnCompareRetry.setOnClickListener { performProductSearch(forceRefresh = true) }
        btnCompareConfigure.setOnClickListener { showServerConfigDialog() }
        btnCompareResetFilter.setOnClickListener {
            cgStoreFilter.check(R.id.chipStoreAll)
        }

        cgStoreFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedStore = when {
                checkedIds.contains(R.id.chipStoreAmazon) -> "Amazon India"
                checkedIds.contains(R.id.chipStoreFlipkart) -> "Flipkart"
                checkedIds.contains(R.id.chipStoreCroma) -> "Croma"
                checkedIds.contains(R.id.chipStoreReliance) -> "Reliance Digital"
                checkedIds.contains(R.id.chipStoreVijaySales) -> "Vijay Sales"
                checkedIds.contains(R.id.chipStoreTataCliq) -> "Tata CLiQ"
                checkedIds.contains(R.id.chipStoreMyntra) -> "Myntra"
                checkedIds.contains(R.id.chipStoreAjio) -> "AJIO"
                checkedIds.contains(R.id.chipStoreNykaa) -> "Nykaa"
                checkedIds.contains(R.id.chipStoreMeesho) -> "Meesho"
                checkedIds.contains(R.id.chipStoreJioMart) -> "JioMart"
                checkedIds.contains(R.id.chipStoreSnapdeal) -> "Snapdeal"
                checkedIds.contains(R.id.chipStoreWalmart) -> "Walmart"
                checkedIds.contains(R.id.chipStoreBestBuy) -> "Best Buy"
                else -> "All Stores"
            }

            val query = etCompareQuery.text.toString().trim()
            val cachedBase = unfilteredResearchResponse
            if (query.isNotBlank() && cachedBase != null && cachedBase.query.equals(query, ignoreCase = true)) {
                val filteredLocal = RetailerFilterEngine.filterAndSortItems(
                    cachedBase.items,
                    selectedStore,
                    selectedSortOption
                )
                renderCompareResults(query, cachedBase, filteredLocal)
            } else if (query.isNotBlank()) {
                performProductSearch(forceRefresh = false)
            }
        }

        cgOfferSort.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedSortOption = when {
                checkedIds.contains(R.id.chipSortHighestPrice) -> OfferSortOption.HIGHEST_PRICE
                checkedIds.contains(R.id.chipSortRetailerName) -> OfferSortOption.RETAILER_NAME
                checkedIds.contains(R.id.chipSortRecent) -> OfferSortOption.RECENTLY_CHECKED
                else -> OfferSortOption.LOWEST_PRICE
            }
            val query = etCompareQuery.text.toString().trim()
            val base = unfilteredResearchResponse
            if (base != null && query.isNotBlank()) {
                val sorted = RetailerFilterEngine.filterAndSortItems(base.items, selectedStore, selectedSortOption)
                renderCompareResults(query, base, sorted)
            }
        }
    }

    private fun performProductSearch(forceRefresh: Boolean = false) {
        val query = etCompareQuery.text.toString().trim()
        if (query.isEmpty()) {
            Toast.makeText(this, "Please enter a product name to search.", Toast.LENGTH_SHORT).show()
            return
        }

        val requestGen = ++activeSearchGeneration
        hideKeyboard()
        pbCompareLoading.visibility = View.VISIBLE
        llCompareEmptyState.visibility = View.GONE
        llCompareErrorState.visibility = View.GONE
        cardCompareSummary.visibility = View.GONE
        tvCompareStatus.text = if (forceRefresh) {
            "Rechecking live sources for \"$query\"..."
        } else if (!RetailerFilterEngine.isAllStores(selectedStore)) {
            "Verifying \"$query\" and filtering $selectedStore offers..."
        } else {
            "Verifying \"$query\" across retailer & official sources..."
        }

        lifecycleScope.launch {
            try {
                // Always fetch the single normalized "All Stores" dataset so every retailer filter is an exact subset
                val result = repository.researchProducts(query, "All Stores", refresh = forceRefresh)
                if (requestGen != activeSearchGeneration) return@launch
                result.onSuccess { res ->
                    unfilteredResearchResponse = res
                    lastResearchSummary = res.comparisonSummary
                    lastResearchDisclaimer = res.disclaimer

                    if (res.items.isNotEmpty()) {
                        repository.recordRecentResearch(query, res.items.first())
                        renderRecentResearch()
                    }

                    val filtered = RetailerFilterEngine.filterAndSortItems(
                        res.items,
                        selectedStore,
                        selectedSortOption
                    )
                    renderCompareResults(query, res, filtered)
                }.onFailure { error ->
                    if (requestGen != activeSearchGeneration) return@launch
                    rvCompareProducts.visibility = View.GONE
                    llCompareEmptyState.visibility = View.GONE
                    cardCompareSummary.visibility = View.GONE
                    llCompareErrorState.visibility = View.VISIBLE
                    val errorUi = CompareErrorClassifier.classify(
                        error = error,
                        serverUrl = repository.serverUrl,
                        isEmulator = repository.isRunningOnEmulator()
                    )
                    tvCompareErrorTitle.text = errorUi.title
                    tvCompareErrorMessage.text = errorUi.message
                    tvCompareStatus.text = errorUi.statusText
                }
            } catch (e: Exception) {
                if (requestGen != activeSearchGeneration) return@launch
                rvCompareProducts.visibility = View.GONE
                llCompareEmptyState.visibility = View.GONE
                cardCompareSummary.visibility = View.GONE
                llCompareErrorState.visibility = View.VISIBLE
                tvCompareErrorTitle.text = "Product Research Error"
                tvCompareErrorMessage.text = "Unexpected error: ${e.message}"
                tvCompareStatus.text = "Research error: ${e.message}"
            } finally {
                if (requestGen == activeSearchGeneration) {
                    pbCompareLoading.visibility = View.GONE
                }
            }
        }
    }

    private fun renderCompareResults(
        query: String,
        response: ProductResearchResponse,
        displayedItems: List<ProductSearchResult>
    ) {
        productAdapter.submitList(displayedItems)
        tvCompareStatus.text = CompareStatusFormatter.formatResultsStatus(
            query = query,
            response = response,
            displayedCount = displayedItems.size,
            selectedStore = selectedStore
        )

        if (displayedItems.isEmpty()) {
            rvCompareProducts.visibility = View.GONE
            llCompareEmptyState.visibility = View.VISIBLE
            cardCompareSummary.visibility = View.GONE
            if (!RetailerFilterEngine.isAllStores(selectedStore)) {
                tvCompareEmptyTitle.text = "No $selectedStore Offers Found"
                tvCompareEmptyMessage.text = "No verified offers from $selectedStore matched \"$query\"."
                btnCompareResetFilter.visibility = View.VISIBLE
            } else {
                tvCompareEmptyTitle.text = "No Products Found"
                tvCompareEmptyMessage.text = "Try searching with a broader product name or check spelling."
                btnCompareResetFilter.visibility = View.GONE
            }
        } else {
            rvCompareProducts.visibility = View.VISIBLE
            llCompareEmptyState.visibility = View.GONE
            if (response.comparisonSummary.isNotBlank()) {
                tvCompareSummary.maxLines = 2
                tvCompareSummary.text = response.comparisonSummary
                cardCompareSummary.visibility = View.VISIBLE
            } else {
                cardCompareSummary.visibility = View.GONE
            }
        }
    }

    private fun showProductResearchDetailsDialog(product: ProductSearchResult) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_product_details, null)
        val ui = ProductCardUiMapper.map(product)
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val tvBadge = dialogView.findViewById<TextView>(R.id.tvPdVerificationBadge)
        tvBadge.text = ui.verificationBadgeText
        when (ui.verificationStyle) {
            VerificationStyle.VERIFIED -> {
                tvBadge.setBackgroundResource(R.drawable.bg_badge_green)
                tvBadge.setTextColor(Color.parseColor("#1B8A5A"))
            }
            VerificationStyle.PARTIALLY_VERIFIED -> {
                tvBadge.setBackgroundResource(R.drawable.bg_badge_blue)
                tvBadge.setTextColor(Color.parseColor("#315EEA"))
            }
            VerificationStyle.UNVERIFIED -> {
                tvBadge.setBackgroundResource(R.drawable.bg_badge_amber)
                tvBadge.setTextColor(Color.parseColor("#B45309"))
            }
            VerificationStyle.CONFLICTING -> {
                tvBadge.setBackgroundResource(R.drawable.bg_badge_red)
                tvBadge.setTextColor(Color.parseColor("#B91C1C"))
            }
            VerificationStyle.UNAVAILABLE -> {
                tvBadge.setBackgroundResource(R.drawable.bg_badge_neutral)
                tvBadge.setTextColor(Color.parseColor("#475569"))
            }
        }

        val tvVariantBadge = dialogView.findViewById<TextView>(R.id.tvPdVariantBadge)
        if (ui.variantBadgeText != null) {
            tvVariantBadge.visibility = View.VISIBLE
            tvVariantBadge.text = ui.variantBadgeText
        }

        dialogView.findViewById<TextView>(R.id.tvPdBrandModel).apply {
            if (ui.brandModelSubtitle != null) {
                visibility = View.VISIBLE
                text = ui.brandModelSubtitle
            } else {
                visibility = View.GONE
            }
        }
        dialogView.findViewById<TextView>(R.id.tvPdTitle).text = ui.title
        dialogView.findViewById<TextView>(R.id.tvPdPrice).text = ui.priceText
        dialogView.findViewById<TextView>(R.id.tvPdPriceNote).text = buildString {
            append(ui.priceSubtext)
            if (!ui.sellerAvailabilityText.isNullOrBlank()) {
                append("\n${ui.sellerAvailabilityText}")
            }
            if (!ui.conditionalDiscountsText.isNullOrBlank()) {
                append("\n${ui.conditionalDiscountsText}")
            }
            if (product.lowestVerifiedPrice != null && product.highestVerifiedPrice != null &&
                product.highestVerifiedPrice > product.lowestVerifiedPrice + 1.0
            ) {
                val delta = product.highestVerifiedPrice - product.lowestVerifiedPrice
                append("\nRetailer spread: ${RetailerFilterEngine.formatInrAmount(delta)} difference across matching offers")
            }
        }
        val tvVarNote = dialogView.findViewById<TextView>(R.id.tvPdVariantNote)
        if (ui.variantComparisonNote != null) {
            tvVarNote.visibility = View.VISIBLE
            tvVarNote.text = ui.variantComparisonNote
        }

        // Verified Offers
        val llVerified = dialogView.findViewById<LinearLayout>(R.id.llPdVerifiedOffers)
        val tvVerifiedHeader = dialogView.findViewById<TextView>(R.id.tvPdOffersHeader)
        if (ui.verifiedOffers.isNotEmpty()) {
            tvVerifiedHeader.visibility = View.VISIBLE
            tvVerifiedHeader.text = "VERIFIED RETAILER OFFERS (${ui.verifiedOffers.size})"
            llVerified.visibility = View.VISIBLE
            ui.verifiedOffers.forEach { offer ->
                llVerified.addView(buildDetailOfferRow(offer, isPartial = false, isThirdParty = false, dp = ::dp))
            }
        }

        // Partially Verified / Other Offers + Third-Party Reference Offers
        val llPartial = dialogView.findViewById<LinearLayout>(R.id.llPdPartialOffers)
        val tvPartialHeader = dialogView.findViewById<TextView>(R.id.tvPdPartialHeader)
        val combinedOtherCount = ui.partialOffers.size + ui.thirdPartyOffers.size
        if (combinedOtherCount > 0) {
            tvPartialHeader.visibility = View.VISIBLE
            tvPartialHeader.text = "OTHER OFFERS & THIRD-PARTY REFERENCES ($combinedOtherCount)"
            llPartial.visibility = View.VISIBLE
            ui.partialOffers.forEach { offer ->
                llPartial.addView(buildDetailOfferRow(offer, isPartial = true, isThirdParty = false, dp = ::dp))
            }
            ui.thirdPartyOffers.forEach { offer ->
                llPartial.addView(buildDetailOfferRow(offer, isPartial = true, isThirdParty = true, dp = ::dp))
            }
        }

        // Verified Facts / Specs
        val llFacts = dialogView.findViewById<LinearLayout>(R.id.llPdFacts)
        if (product.verifiedFacts.isNotEmpty()) {
            product.verifiedFacts.forEach { fact ->
                val (statusLbl, _) = ProductCardUiMapper.formatVerificationLabel(fact.status)
                val valText = fact.value?.takeIf { it.isNotBlank() } ?: "Unavailable"
                val srcText = fact.sourceName?.let { " ($it)" } ?: ""
                val rowTv = TextView(this).apply {
                    text = "• ${fact.label}: $valText [$statusLbl]$srcText"
                    setTextColor(Color.parseColor("#19233A"))
                    textSize = 12.5f
                    setPadding(0, dp(3), 0, dp(3))
                    if (ProductCardUiMapper.isSafeHttpUrl(fact.sourceUrl)) {
                        setTextColor(Color.parseColor("#315EEA"))
                        setOnClickListener { openExternalUrl(fact.sourceUrl) }
                    }
                }
                llFacts.addView(rowTv)
            }
        } else if (product.specs.isNotEmpty()) {
            product.specs.forEach { s ->
                llFacts.addView(TextView(this).apply {
                    text = "• $s"
                    setTextColor(Color.parseColor("#19233A"))
                    textSize = 12.5f
                    setPadding(0, dp(2), 0, dp(2))
                })
            }
        } else {
            llFacts.addView(TextView(this).apply {
                text = "Detailed specs not retrieved for this item."
                setTextColor(Color.parseColor("#6F7B91"))
                textSize = 12.5f
            })
        }

        // Insights
        val insightsText = buildString {
            if (product.pros.isNotEmpty()) {
                append("STRENGTHS\n")
                product.pros.forEach { append("+ $it\n") }
            }
            if (product.cons.isNotEmpty()) {
                append("\nTRADE-OFFS\n")
                product.cons.forEach { append("- $it\n") }
            }
            if (!product.bestFor.isNullOrBlank()) {
                append("\nBest For: ${product.bestFor}\n")
            }
            if (lastResearchSummary.isNotBlank()) {
                append("\nVERDICT\n$lastResearchSummary")
            }
        }.trim()
        val tvInsights = dialogView.findViewById<TextView>(R.id.tvPdInsights)
        if (insightsText.isNotEmpty()) {
            tvInsights.visibility = View.VISIBLE
            tvInsights.text = insightsText
        }

        // Clickable Sources
        val llSources = dialogView.findViewById<LinearLayout>(R.id.llPdSources)
        if (product.sources.isNotEmpty()) {
            product.sources.forEach { src ->
                llSources.addView(TextView(this).apply {
                    text = "↗ ${src.name} — ${src.supportedInfo}"
                    setTextColor(Color.parseColor("#315EEA"))
                    textSize = 12.5f
                    setPadding(0, dp(4), 0, dp(4))
                    setOnClickListener { openExternalUrl(src.url) }
                })
            }
        } else if (product.sourceUrls.isNotEmpty()) {
            product.sourceUrls.forEach { src ->
                llSources.addView(TextView(this).apply {
                    text = "↗ ${src.title}"
                    setTextColor(Color.parseColor("#315EEA"))
                    textSize = 12.5f
                    setPadding(0, dp(4), 0, dp(4))
                    setOnClickListener { openExternalUrl(src.url) }
                })
            }
        } else {
            llSources.addView(TextView(this).apply {
                text = "No external sources retrieved."
                setTextColor(Color.parseColor("#6F7B91"))
                textSize = 12f
            })
        }

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        dialogView.findViewById<MaterialButton>(R.id.btnPdSetAlert).setOnClickListener {
            dialog.dismiss()
            val leadOffer = product.retailerOffers.firstOrNull {
                RetailerFilterEngine.isOfferVerifiedAndComparable(it)
            }
            val prefillPrice = product.lowestVerifiedPrice?.let { String.format(Locale.US, "%.0f", it) }
                ?: leadOffer?.price?.let { String.format(Locale.US, "%.0f", it) }
                ?: ""
            showCreateAlertDialog(
                prefillProduct = product.exactModel ?: product.title,
                prefillVariant = product.variant?.takeIf { !it.equals("Standard", ignoreCase = true) } ?: "",
                prefillPrice = prefillPrice,
                prefillStore = leadOffer?.retailer ?: "Any store",
                prefillUrl = leadOffer?.productUrl ?: product.productUrl ?: "",
                prefillCurrentPrice = product.lowestVerifiedPrice ?: leadOffer?.price,
                prefillCurrentSource = leadOffer?.retailer
            )
        }

        dialogView.findViewById<MaterialButton>(R.id.btnPdCompare).setOnClickListener {
            dialog.dismiss()
            val baseModel = product.exactModel ?: product.model ?: product.title
            etCompareQuery.setText("$baseModel vs ")
            etCompareQuery.setSelection(etCompareQuery.text.length)
            etCompareQuery.requestFocus()
            bottomNavigation.selectedItemId = R.id.navigation_compare
            Toast.makeText(this, "Enter the second product to compare.", Toast.LENGTH_SHORT).show()
        }

        dialogView.findViewById<MaterialButton>(R.id.btnPdClose).setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun buildDetailOfferRow(
        offer: RetailerOffer,
        isPartial: Boolean,
        isThirdParty: Boolean = false,
        dp: (Int) -> Int
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_price_box)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val varLabel = offer.variant.takeIf { it.isNotBlank() && !it.equals("Standard", ignoreCase = true) }
            ?.let { " ($it)" } ?: ""
        val offerTitle = if (isThirdParty) {
            val refSite = offer.sourceName ?: offer.retailer
            val mentioned = offer.mentionedRetailer?.let { " (mentions $it)" } ?: ""
            "$refSite$mentioned$varLabel"
        } else {
            "${offer.retailer}$varLabel"
        }
        left.addView(TextView(this).apply {
            text = offerTitle
            setTextColor(Color.parseColor("#19233A"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        })
        val sub = if (isThirdParty) {
            listOfNotNull(
                "Third-party reference price (unverified)",
                TimestampFormatter.formatToIst(offer.retrievedAt)
            ).joinToString(" • ")
        } else {
            listOfNotNull(
                offer.sellerName?.takeIf { it.isNotBlank() }?.let { "Seller: $it" },
                offer.discount,
                if (!offer.inStock) "Out of stock" else offer.availability,
                offer.unavailableReason,
                TimestampFormatter.formatToIst(offer.retrievedAt)
            ).joinToString(" • ")
        }
        if (sub.isNotBlank()) {
            left.addView(TextView(this).apply {
                text = sub
                setTextColor(Color.parseColor("#6F7B91"))
                textSize = 11f
            })
        }
        if (!isThirdParty && offer.conditionalDiscounts.isNotEmpty()) {
            left.addView(TextView(this).apply {
                text = "Conditional: ${offer.conditionalDiscounts.take(2).joinToString("; ")}"
                setTextColor(Color.parseColor("#B45309"))
                textSize = 10.5f
            })
        }
        val priceTv = TextView(this).apply {
            text = offer.priceDisplay
            setTextColor(
                when {
                    isThirdParty -> Color.parseColor("#475569")
                    isPartial -> Color.parseColor("#B45309")
                    else -> Color.parseColor("#1B8A5A")
                }
            )
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(8), 0, dp(8), 0)
        }
        row.addView(left)
        row.addView(priceTv)

        val safeUrl = if (!isThirdParty && offer.directRetailer) {
            offer.productUrl?.takeIf { ProductCardUiMapper.isSafeHttpUrl(it) }
        } else {
            null
        }
        if (safeUrl != null) {
            row.addView(
                MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "Open"
                    textSize = 11f
                    setPadding(dp(8), 0, dp(8), 0)
                    setOnClickListener { openExternalUrl(safeUrl) }
                }
            )
        }
        return row
    }

    private fun setupAlerts() {
        alertsAdapter = AlertsAdapter(
            onCheckNowClick = { alert -> checkSingleAlert(alert) },
            onDeleteClick = { alert -> confirmDeleteAlert(alert) },
            onItemClick = { alert -> showAlertDetailsDialog(alert) },
            onEditClick = { alert -> showEditAlertDialog(alert) },
            onHistoryClick = { alert -> showPriceHistoryDialog(alert) }
        )
        rvPriceAlerts.layoutManager = LinearLayoutManager(this)
        rvPriceAlerts.adapter = alertsAdapter

        srlAlerts.setColorSchemeColors(Color.parseColor("#315EEA"))
        srlAlerts.setOnRefreshListener {
            loadPriceAlerts(silent = false, checkPendingPopup = true)
        }

        btnCreateAlert.setOnClickListener { showCreateAlertDialog() }
        btnCheckAllAlerts.setOnClickListener { runCheckDuePriceAlerts(force = true, showDialogAlways = true) }
        btnViewPriceUpdates.setOnClickListener {
            showUpdatesOrSummaryDialog(emptyList(), lastDailySummary, forceShowSummary = true)
        }

        btnAlertsRetry.setOnClickListener { loadPriceAlerts(silent = false) }
        btnAlertsConfigure.setOnClickListener { showServerConfigDialog() }
    }

    private fun loadPriceAlerts(silent: Boolean = false, checkPendingPopup: Boolean = false) {
        if (!silent) srlAlerts.isRefreshing = true

        lifecycleScope.launch {
            try {
                val result = repository.getPriceAlertsWithUpdates()
                result.onSuccess { res ->
                    cachedAlerts = res.alerts
                    llAlertsErrorState.visibility = View.GONE
                    alertsAdapter.submitList(res.alerts)
                    tvAlertsHeaderTitle.text = "Active Alerts (${res.alerts.size}/${res.maxAlerts})"
                    updateDashboardAlertsSummary(res.alerts)

                    if (res.alerts.isEmpty()) {
                        llAlertsEmptyState.visibility = View.VISIBLE
                        rvPriceAlerts.visibility = View.GONE
                    } else {
                        llAlertsEmptyState.visibility = View.GONE
                        rvPriceAlerts.visibility = View.VISIBLE
                    }

                    if (checkPendingPopup) {
                        val unseen = res.pendingUpdates.filterNot { repository.isEventDismissedLocally(it.id, it.checkedAt) }
                        if (unseen.isNotEmpty()) {
                            showUpdatesOrSummaryDialog(unseen, lastDailySummary, forceShowSummary = false)
                        }
                    }
                }.onFailure { error ->
                    val errorMsg = error.message ?: "Connection failed"
                    if (alertsAdapter.itemCount == 0) {
                        llAlertsEmptyState.visibility = View.GONE
                        rvPriceAlerts.visibility = View.GONE
                        llAlertsErrorState.visibility = View.VISIBLE
                        if (errorMsg.contains("10.0.2.2") && !repository.isRunningOnEmulator()) {
                            tvAlertsErrorTitle.text = "Physical Device Server Setup"
                            tvAlertsErrorMessage.text = "The app is configured to use 10.0.2.2 which only works on emulators.\n\nTap Settings below to select Render Cloud or your PC IP."
                        } else {
                            tvAlertsErrorTitle.text = "Backend Unavailable"
                            tvAlertsErrorMessage.text = "Could not retrieve price alerts from ${repository.serverUrl}:\n$errorMsg"
                        }
                    } else if (!silent) {
                        Toast.makeText(this@MainActivity, "Failed to load alerts: $errorMsg", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                if (alertsAdapter.itemCount == 0) {
                    llAlertsEmptyState.visibility = View.GONE
                    rvPriceAlerts.visibility = View.GONE
                    llAlertsErrorState.visibility = View.VISIBLE
                    tvAlertsErrorTitle.text = "Backend Error"
                    tvAlertsErrorMessage.text = "Error connecting to server: ${e.message}"
                } else if (!silent) {
                    Toast.makeText(this@MainActivity, "Failed to load alerts: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                srlAlerts.isRefreshing = false
            }
        }
    }

    private fun runReopenPriceCheckIfDue() {
        if (isAutoCheckInProgress) return
        if (!repository.shouldRunAutoCheckNow()) return
        runCheckDuePriceAlerts(force = false, showDialogAlways = false)
    }

    private fun runCheckDuePriceAlerts(force: Boolean, showDialogAlways: Boolean) {
        if (isAutoCheckInProgress) return
        isAutoCheckInProgress = true
        if (force) progressBar.visibility = View.VISIBLE

        lifecycleScope.launch {
            try {
                // Ensure any locally backed-up alerts exist on Render SQLite first
                if (cachedAlerts.isEmpty()) {
                    repository.getPriceAlertsWithUpdates().onSuccess {
                        cachedAlerts = it.alerts
                    }
                }
                val res = repository.checkDuePriceAlerts(force = force)
                res.onSuccess { due ->
                    cachedAlerts = due.alerts
                    lastDailySummary = due.dailySummary
                    alertsAdapter.submitList(due.alerts)
                    tvAlertsHeaderTitle.text = "Active Alerts (${due.alerts.size}/7)"
                    updateDashboardAlertsSummary(due.alerts)

                    if (due.alerts.isEmpty()) {
                        llAlertsEmptyState.visibility = View.VISIBLE
                        rvPriceAlerts.visibility = View.GONE
                    } else {
                        llAlertsEmptyState.visibility = View.GONE
                        rvPriceAlerts.visibility = View.VISIBLE
                    }

                    val unseenUpdates = due.pendingUpdates.filterNot { repository.isEventDismissedLocally(it.id, it.checkedAt) }
                    val today = due.dailySummary?.date ?: ""
                    val isNewDaySummary = today.isNotBlank() &&
                        today != repository.lastDailySummaryDate &&
                        (due.dailySummary?.totalMonitored ?: 0) > 0

                    if (unseenUpdates.isNotEmpty() || isNewDaySummary || showDialogAlways) {
                        if (isNewDaySummary) {
                            repository.lastDailySummaryDate = today
                        }
                        showUpdatesOrSummaryDialog(unseenUpdates, due.dailySummary, forceShowSummary = showDialogAlways || isNewDaySummary)
                    } else if (force && due.checkedCount == 0 && due.alerts.isEmpty()) {
                        Toast.makeText(this@MainActivity, "No active alerts to check.", Toast.LENGTH_SHORT).show()
                    }
                }.onFailure { err ->
                    if (force) {
                        Toast.makeText(this@MainActivity, "Price check notice: ${err.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                isAutoCheckInProgress = false
                if (force) progressBar.visibility = View.GONE
            }
        }
    }

    private fun showUpdatesOrSummaryDialog(
        updates: List<PriceUpdateEvent>,
        summary: DailyPriceSummary?,
        forceShowSummary: Boolean
    ) {
        if (isFinishing || isDestroyed) return
        activeUpdatesDialog?.dismiss()

        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_price_updates, null)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tvUpdatesDialogTitle)
        val tvSubtitle = dialogView.findViewById<TextView>(R.id.tvUpdatesDialogSubtitle)
        val tvSummaryBanner = dialogView.findViewById<TextView>(R.id.tvDailySummaryBanner)
        val llContainer = dialogView.findViewById<LinearLayout>(R.id.llPriceUpdatesContainer)

        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        tvTitle.text = if (updates.isNotEmpty()) "Your Price Updates" else "Your Daily Price Summary"
        tvSubtitle.text = if (updates.isNotEmpty()) {
            "${updates.size} verified price update(s) found for your tracked products."
        } else {
            "Summary of your monitored products and latest verified checks."
        }

        if (summary != null && (forceShowSummary || summary.totalMonitored > 0)) {
            tvSummaryBanner.visibility = View.VISIBLE
            tvSummaryBanner.text = buildString {
                append("YOUR DAILY PRICE SUMMARY (${summary.date})\n")
                append("• Monitored: ${summary.totalMonitored}  • Drops: ${summary.dropsCount}  • Increases: ${summary.increasesCount}\n")
                append("• Unchanged: ${summary.unchangedCount}  • Unavailable: ${summary.unavailableCount}  • Targets Hit: ${summary.targetReachedCount}")
                if (!summary.bestDropProduct.isNullOrBlank() && summary.bestDropDifference != null) {
                    append(
                        String.format(
                            Locale("en", "IN"),
                            "\n• Best drop: %s (₹%,.0f off on %s)",
                            summary.bestDropProduct,
                            kotlin.math.abs(summary.bestDropDifference),
                            summary.bestDropRetailer ?: "retailer"
                        )
                    )
                }
            }
        }

        if (updates.isEmpty()) {
            llContainer.addView(TextView(this).apply {
                text = if (cachedAlerts.isEmpty()) {
                    "You have no active price alerts yet. Track any product to receive in-app price drop summaries."
                } else {
                    "No new price changes since your last dismissed update."
                }
                setTextColor(Color.parseColor("#6F7B91"))
                textSize = 13f
                setPadding(0, dp(4), 0, dp(4))
            })
        } else {
            updates.forEach { ev ->
                val card = MaterialCardView(this).apply {
                    radius = dp(12).toFloat()
                    cardElevation = 0f
                    strokeWidth = dp(1)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                    when {
                        ev.outcome == "decreased" || ev.targetReached -> {
                            strokeColor = Color.parseColor("#1B8A5A")
                            setCardBackgroundColor(Color.parseColor("#E7F7ED"))
                        }
                        ev.outcome == "increased" -> {
                            strokeColor = Color.parseColor("#B91C1C")
                            setCardBackgroundColor(Color.parseColor("#FFF2F0"))
                        }
                        ev.outcome == "unavailable" -> {
                            strokeColor = Color.parseColor("#B45309")
                            setCardBackgroundColor(Color.parseColor("#FFFBEB"))
                        }
                        else -> {
                            strokeColor = Color.parseColor("#DCE2ED")
                            setCardBackgroundColor(Color.parseColor("#F8FAFC"))
                        }
                    }
                }

                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }

                val variantSuffix = ev.variant?.takeIf { it.isNotBlank() && !it.equals("Standard", ignoreCase = true) }
                    ?.let { " ($it)" } ?: ""
                col.addView(TextView(this).apply {
                    text = "${ev.product}$variantSuffix"
                    setTextColor(Color.parseColor("#19233A"))
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                })

                val outcomeDesc = when {
                    ev.targetReached && ev.currentPrice != null ->
                        "TARGET REACHED: ${AlertsAdapter.formatCurrency(ev.currentPrice)} (Target ${AlertsAdapter.formatCurrency(ev.targetPrice)})"
                    ev.outcome == "decreased" && ev.currentPrice != null -> {
                        val diffStr = ev.difference?.let { String.format(Locale("en", "IN"), "▼ ₹%,.0f", kotlin.math.abs(it)) } ?: "Dropped"
                        "$diffStr • Now ${AlertsAdapter.formatCurrency(ev.currentPrice)}"
                    }
                    ev.outcome == "increased" && ev.currentPrice != null -> {
                        val diffStr = ev.difference?.let { String.format(Locale("en", "IN"), "▲ ₹%,.0f", kotlin.math.abs(it)) } ?: "Increased"
                        "$diffStr • Now ${AlertsAdapter.formatCurrency(ev.currentPrice)}"
                    }
                    ev.outcome == "unavailable" -> "Current verified price unavailable (not marked unchanged)"
                    else -> "Unchanged at ${ev.currentPrice?.let { AlertsAdapter.formatCurrency(it) } ?: "N/A"}"
                }
                col.addView(TextView(this).apply {
                    text = outcomeDesc
                    setTextColor(
                        when {
                            ev.outcome == "decreased" || ev.targetReached -> Color.parseColor("#1B8A5A")
                            ev.outcome == "increased" -> Color.parseColor("#B91C1C")
                            ev.outcome == "unavailable" -> Color.parseColor("#B45309")
                            else -> Color.parseColor("#475569")
                        }
                    )
                    textSize = 12.5f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, dp(3), 0, dp(2))
                })

                val prevStr = ev.previousPrice?.let { "Previous: ${AlertsAdapter.formatCurrency(it)}" } ?: ""
                val retailerStr = ev.retailer ?: ev.sourceName ?: ""
                val metaLine = listOf(retailerStr, prevStr).filter { it.isNotBlank() }.joinToString(" • ")
                if (metaLine.isNotBlank()) {
                    col.addView(TextView(this).apply {
                        text = metaLine
                        setTextColor(Color.parseColor("#6F7B91"))
                        textSize = 11.5f
                    })
                }

                val btnRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6) }
                }
                val btnDetails = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "View Details"
                    textSize = 11f
                    setOnClickListener {
                        cachedAlerts.firstOrNull { it.id == ev.alertId }?.let { alert ->
                            showPriceHistoryDialog(alert)
                        }
                    }
                }
                btnRow.addView(btnDetails)

                val safeUrl = ev.sourceUrl?.takeIf { ProductCardUiMapper.isSafeHttpUrl(it) }
                if (safeUrl != null) {
                    val btnRetailer = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonStyle).apply {
                        text = "View Retailer"
                        textSize = 11f
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = dp(8) }
                        setOnClickListener { openExternalUrl(safeUrl) }
                    }
                    btnRow.addView(btnRetailer)
                }

                col.addView(btnRow)
                card.addView(col)
                llContainer.addView(card)
            }
        }

        val builder = AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Dismiss") { _, _ ->
                if (updates.isNotEmpty()) {
                    lifecycleScope.launch { repository.acknowledgePriceUpdateEvents(updates, "dismissed") }
                }
            }
            .setNeutralButton("Open Alerts") { _, _ ->
                if (updates.isNotEmpty()) {
                    lifecycleScope.launch { repository.acknowledgePriceUpdateEvents(updates, "dismissed") }
                }
                bottomNavigation.selectedItemId = R.id.navigation_alerts
            }
            .setOnCancelListener {
                if (updates.isNotEmpty()) {
                    lifecycleScope.launch { repository.acknowledgePriceUpdateEvents(updates, "dismissed") }
                }
            }

        activeUpdatesDialog = builder.create().also { it.show() }
    }

    private fun checkSingleAlert(alert: PriceAlertItem) {
        progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val result = repository.checkPriceAlert(alert.id)
                result.onSuccess { (msg, updatedAlert) ->
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    if (updatedAlert != null) {
                        alertsAdapter.updateAlert(updatedAlert)
                    }
                    loadPriceAlerts(silent = true, checkPendingPopup = true)
                }.onFailure { error ->
                    Toast.makeText(this@MainActivity, "Price check notice: ${error.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun confirmDeleteAlert(alert: PriceAlertItem) {
        AlertDialog.Builder(this)
            .setTitle("Delete Price Alert")
            .setMessage("Are you sure you want to remove price tracking for ${alert.product} (Alert #${alert.id})?")
            .setPositiveButton("Delete") { _, _ ->
                progressBar.visibility = View.VISIBLE
                lifecycleScope.launch {
                    try {
                        val result = repository.deletePriceAlert(alert.id)
                        result.onSuccess {
                            Toast.makeText(this@MainActivity, "Alert removed successfully.", Toast.LENGTH_SHORT).show()
                            loadPriceAlerts(silent = true)
                        }.onFailure { error ->
                            Toast.makeText(this@MainActivity, "Failed to delete: ${error.message}", Toast.LENGTH_LONG).show()
                        }
                    } finally {
                        progressBar.visibility = View.GONE
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCreateAlertDialog(
        prefillProduct: String = "",
        prefillVariant: String = "",
        prefillPrice: String = "",
        prefillStore: String = "Any store",
        prefillUrl: String = "",
        prefillCurrentPrice: Double? = null,
        prefillCurrentSource: String? = null
    ) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_create_alert, null)
        val etProduct = dialogView.findViewById<TextInputEditText>(R.id.etAlertProduct)
        val etVariant = dialogView.findViewById<TextInputEditText>(R.id.etAlertVariant)
        val etPrice = dialogView.findViewById<TextInputEditText>(R.id.etAlertPrice)
        val actvStore = dialogView.findViewById<AutoCompleteTextView>(R.id.actvAlertStore)
        val etUrl = dialogView.findViewById<TextInputEditText>(R.id.etAlertUrl)
        val etEmail = dialogView.findViewById<TextInputEditText>(R.id.etAlertEmail)

        val storeAdapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, STORE_OPTIONS)
        actvStore.setAdapter(storeAdapter)

        if (prefillProduct.isNotBlank()) etProduct.setText(prefillProduct)
        if (prefillVariant.isNotBlank()) etVariant.setText(prefillVariant)
        if (prefillUrl.isNotBlank()) etUrl.setText(prefillUrl)
        if (prefillStore.isNotBlank()) actvStore.setText(prefillStore, false)
        etEmail.setText(repository.savedEmail)

        if (prefillPrice.isNotBlank()) {
            val cleanPrice = prefillPrice.replace(Regex("[^0-9.]"), "")
            if (cleanPrice.isNotBlank()) {
                val parsed = cleanPrice.toDoubleOrNull()
                if (parsed != null && parsed > 0) {
                    val suggestedTarget = String.format(Locale.US, "%.0f", parsed * 0.95)
                    etPrice.setText(suggestedTarget)
                }
            }
        }

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Create Alert", null)
            .setNegativeButton("Cancel", null)
            .create()
            .apply {
                show()
                getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val product = etProduct.text.toString().trim()
                    val variant = etVariant.text.toString().trim()
                    val priceStr = etPrice.text.toString().trim()
                    val store = actvStore.text.toString().trim().ifBlank { "Any store" }
                    val url = etUrl.text.toString().trim()
                    val email = etEmail.text.toString().trim()

                    if (product.isEmpty()) {
                        etProduct.error = "Please enter a product name."
                        return@setOnClickListener
                    }
                    val targetPrice = priceStr.toDoubleOrNull()
                    if (targetPrice == null || targetPrice <= 0.0) {
                        etPrice.error = "Please enter a valid target price greater than 0."
                        return@setOnClickListener
                    }
                    if (url.isNotEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) {
                        etUrl.error = "Product link must start with http:// or https://"
                        return@setOnClickListener
                    }

                    dismiss()
                    progressBar.visibility = View.VISIBLE
                    lifecycleScope.launch {
                        try {
                            val result = repository.createPriceAlert(
                                product = product,
                                targetPrice = targetPrice,
                                store = store,
                                productUrl = url.takeIf { it.isNotBlank() },
                                email = email.takeIf { it.isNotBlank() },
                                exactVariant = variant.takeIf { it.isNotBlank() },
                                exactModel = product,
                                currentPrice = prefillCurrentPrice,
                                currentSource = prefillCurrentSource
                            )
                            result.onSuccess { created ->
                                loadPriceAlerts(silent = true)
                                showAlertCreationConfirmationDialog(created)
                            }.onFailure { error ->
                                Toast.makeText(this@MainActivity, "Creation failed: ${error.message}", Toast.LENGTH_LONG).show()
                            }
                        } finally {
                            progressBar.visibility = View.GONE
                        }
                    }
                }
            }
    }

    private fun showAlertCreationConfirmationDialog(created: PriceAlertItem) {
        val variantLine = created.exactVariant?.takeIf { it.isNotBlank() }?.let { "\nVariant: $it" } ?: ""
        val currentLine = created.currentPrice?.let {
            "\nInitial Verified Price: ${AlertsAdapter.formatCurrency(it)}"
        } ?: "\nCurrent Price: Pending live verification"

        AlertDialog.Builder(this)
            .setTitle("Price Alert Created (#${created.id})")
            .setMessage(
                "Tracking: ${created.product}$variantLine\n" +
                    "Retailer: ${created.store}\n" +
                    "Target Price: ${AlertsAdapter.formatCurrency(created.targetPrice)}$currentLine\n\n" +
                    "ShopAssist will monitor verified prices in-app when you reopen the app or check manually."
            )
            .setPositiveButton("Open Alerts") { _, _ ->
                bottomNavigation.selectedItemId = R.id.navigation_alerts
            }
            .setNegativeButton("Done", null)
            .show()
    }

    private fun showEditAlertDialog(alert: PriceAlertItem) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_create_alert, null)
        dialogView.findViewById<TextView>(R.id.tvCreateAlertDialogTitle).text = "Edit Price Alert #${alert.id}"
        dialogView.findViewById<TextView>(R.id.tvCreateAlertDialogSubtitle).text =
            "Update your target price, exact variant, or preferred retailer."

        val etProduct = dialogView.findViewById<TextInputEditText>(R.id.etAlertProduct)
        val etVariant = dialogView.findViewById<TextInputEditText>(R.id.etAlertVariant)
        val etPrice = dialogView.findViewById<TextInputEditText>(R.id.etAlertPrice)
        val actvStore = dialogView.findViewById<AutoCompleteTextView>(R.id.actvAlertStore)
        val etUrl = dialogView.findViewById<TextInputEditText>(R.id.etAlertUrl)
        dialogView.findViewById<TextInputLayout>(R.id.tilAlertEmail).visibility = View.GONE

        etProduct.setText(alert.product)
        etProduct.isEnabled = false
        etVariant.setText(alert.exactVariant ?: "")
        etPrice.setText(String.format(Locale.US, "%.0f", alert.targetPrice))
        actvStore.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, STORE_OPTIONS))
        actvStore.setText(alert.store, false)
        etUrl.setText(alert.productUrl ?: "")

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Save Changes", null)
            .setNegativeButton("Cancel", null)
            .create()
            .apply {
                show()
                getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val targetPrice = etPrice.text.toString().trim().toDoubleOrNull()
                    if (targetPrice == null || targetPrice <= 0.0) {
                        etPrice.error = "Enter a valid target price greater than 0."
                        return@setOnClickListener
                    }
                    val store = actvStore.text.toString().trim().ifBlank { "Any store" }
                    val variant = etVariant.text.toString().trim()
                    val url = etUrl.text.toString().trim()
                    if (url.isNotEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) {
                        etUrl.error = "Product link must start with http:// or https://"
                        return@setOnClickListener
                    }

                    dismiss()
                    progressBar.visibility = View.VISIBLE
                    lifecycleScope.launch {
                        try {
                            val res = repository.updatePriceAlert(
                                alertId = alert.id,
                                targetPrice = targetPrice,
                                store = store,
                                exactVariant = variant.takeIf { it.isNotBlank() },
                                productUrl = url.takeIf { it.isNotBlank() }
                            )
                            res.onSuccess { updated ->
                                alertsAdapter.updateAlert(updated)
                                Toast.makeText(this@MainActivity, "Alert #${updated.id} updated.", Toast.LENGTH_SHORT).show()
                                loadPriceAlerts(silent = true)
                            }.onFailure { err ->
                                Toast.makeText(this@MainActivity, "Update failed: ${err.message}", Toast.LENGTH_LONG).show()
                            }
                        } finally {
                            progressBar.visibility = View.GONE
                        }
                    }
                }
            }
    }

    private fun showPriceHistoryDialog(alert: PriceAlertItem) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_price_history, null)
        val tvProduct = dialogView.findViewById<TextView>(R.id.tvHistoryProduct)
        val tvStats = dialogView.findViewById<TextView>(R.id.tvHistoryStats)
        val tvInsufficient = dialogView.findViewById<TextView>(R.id.tvHistoryInsufficient)
        val llEntries = dialogView.findViewById<LinearLayout>(R.id.llHistoryEntriesContainer)

        val variantStr = alert.exactVariant?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
        tvProduct.text = "${alert.product}$variantStr • ${alert.store}"

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Check Now") { _, _ -> checkSingleAlert(alert) }
            .setNegativeButton("Close", null)
            .create()
        dialog.show()

        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        lifecycleScope.launch {
            val res = repository.getPriceAlertHistory(alert.id)
            res.onSuccess { histRes ->
                val stats = histRes.stats
                tvStats.text = buildString {
                    append("Target: ${AlertsAdapter.formatCurrency(histRes.alert.targetPrice)}\n")
                    append("Initial Verified: ${stats.initialPrice?.let { AlertsAdapter.formatCurrency(it) } ?: "Not recorded yet"}\n")
                    append("Latest Verified: ${stats.latestPrice?.let { AlertsAdapter.formatCurrency(it) } ?: "Unavailable"}\n")
                    append("Min / Max Verified: ${stats.minPrice?.let { AlertsAdapter.formatCurrency(it) } ?: "—"} / ${stats.maxPrice?.let { AlertsAdapter.formatCurrency(it) } ?: "—"}\n")
                    append("Verified Checks: ${stats.verifiedObservations} (Total logs: ${stats.totalObservations})")
                }

                if (stats.verifiedObservations < 2) {
                    tvInsufficient.visibility = View.VISIBLE
                } else {
                    tvInsufficient.visibility = View.GONE
                }

                llEntries.removeAllViews()
                if (histRes.history.isEmpty()) {
                    llEntries.addView(TextView(this@MainActivity).apply {
                        text = "No verification checks recorded yet."
                        setTextColor(Color.parseColor("#6F7B91"))
                        textSize = 13f
                    })
                } else {
                    histRes.history.forEach { entry ->
                        val row = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            setBackgroundResource(R.drawable.bg_price_box)
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(6) }
                        }

                        val priceStr = entry.price?.let { AlertsAdapter.formatCurrency(it) } ?: "Price unavailable"
                        val outcomeBadge = when (entry.outcome) {
                            "decreased" -> entry.changePercent?.let { String.format(Locale.US, "▼ %.1f%%", kotlin.math.abs(it)) } ?: "Dropped"
                            "increased" -> entry.changePercent?.let { String.format(Locale.US, "▲ +%.1f%%", kotlin.math.abs(it)) } ?: "Increased"
                            "unavailable" -> "Unavailable"
                            "initial" -> "Initial check"
                            else -> "Unchanged"
                        }
                        row.addView(TextView(this@MainActivity).apply {
                            text = "$priceStr  •  $outcomeBadge"
                            setTextColor(
                                when (entry.outcome) {
                                    "decreased" -> Color.parseColor("#1B8A5A")
                                    "increased" -> Color.parseColor("#B91C1C")
                                    "unavailable" -> Color.parseColor("#B45309")
                                    else -> Color.parseColor("#19233A")
                                }
                            )
                            textSize = 13.5f
                            setTypeface(null, Typeface.BOLD)
                        })

                        val meta = listOfNotNull(
                            entry.retailer,
                            AlertsAdapter.formatDisplayTimestamp(entry.retrievedAt)
                        ).joinToString(" • ")
                        row.addView(TextView(this@MainActivity).apply {
                            text = meta
                            setTextColor(Color.parseColor("#6F7B91"))
                            textSize = 11.5f
                        })

                        if (ProductCardUiMapper.isSafeHttpUrl(entry.sourceUrl)) {
                            row.setOnClickListener { openExternalUrl(entry.sourceUrl) }
                        }
                        llEntries.addView(row)
                    }
                }
            }.onFailure { err ->
                tvStats.text = "Could not load price history: ${err.message}"
            }
        }
    }

    private fun showAlertDetailsDialog(alert: PriceAlertItem) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_alert_details, null)
        dialogView.findViewById<TextView>(R.id.tvDetailsTitle).text = "Alert #${alert.id} Details"
        dialogView.findViewById<TextView>(R.id.tvDetailsProduct).text = "Product: ${alert.product}"
        dialogView.findViewById<TextView>(R.id.tvDetailsVariant).text =
            "Variant: ${alert.exactVariant?.takeIf { it.isNotBlank() } ?: "Standard"}"
        dialogView.findViewById<TextView>(R.id.tvDetailsStore).text = "Store: ${alert.store}"
        dialogView.findViewById<TextView>(R.id.tvDetailsTargetPrice).text =
            "Target Price: ${AlertsAdapter.formatCurrency(alert.targetPrice)}"
        dialogView.findViewById<TextView>(R.id.tvDetailsInitialPrice).text =
            "Initial Verified Price: ${alert.initialVerifiedPrice?.let { AlertsAdapter.formatCurrency(it) } ?: "Pending first verified check"}"
        dialogView.findViewById<TextView>(R.id.tvDetailsCurrentPrice).text =
            if (alert.currentPrice != null && alert.currentPrice > 0.0) {
                "Current Verified Price: ${AlertsAdapter.formatCurrency(alert.currentPrice)}"
            } else {
                "Current Verified Price: Pending check"
            }

        val initP = alert.initialVerifiedPrice
        val curP = alert.lastVerifiedPrice ?: alert.currentPrice
        val changeSummary = when {
            alert.lastCheckStatus == "unavailable" -> "Latest check unavailable (not marked unchanged)"
            initP != null && curP != null && initP > 0.0 -> {
                val diff = curP - initP
                val pct = (diff / initP) * 100.0
                when {
                    diff <= -1.0 -> String.format(Locale("en", "IN"), "Dropped ₹%,.0f (%.1f%%)", kotlin.math.abs(diff), kotlin.math.abs(pct))
                    diff >= 1.0 -> String.format(Locale("en", "IN"), "Increased ₹%,.0f (+%.1f%%)", diff, pct)
                    else -> "No change since initial check"
                }
            }
            else -> "Not enough checks yet"
        }
        dialogView.findViewById<TextView>(R.id.tvDetailsPriceChange).text = "Price Change: $changeSummary"
        dialogView.findViewById<TextView>(R.id.tvDetailsStatus).text = "Status: ${alert.status}"
        dialogView.findViewById<TextView>(R.id.tvDetailsEmail).text = "Reference Email: ${alert.email ?: "None set"}"
        dialogView.findViewById<TextView>(R.id.tvDetailsUrl).text = "Product Link: ${alert.productUrl ?: "None set"}"
        dialogView.findViewById<TextView>(R.id.tvDetailsLastChecked).text =
            "Last Checked: ${AlertsAdapter.formatDisplayTimestamp(alert.lastChecked)}"
        dialogView.findViewById<TextView>(R.id.tvDetailsNextCheck).text =
            "Next Check: ${AlertsAdapter.formatDisplayTimestamp(alert.nextCheck)}"
        dialogView.findViewById<TextView>(R.id.tvDetailsCreatedAt).text =
            "Created: ${AlertsAdapter.formatDisplayTimestamp(alert.createdAt)}"

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Open Link") { _, _ -> openExternalUrl(alert.productUrl) }
            .setNeutralButton("Price History") { _, _ -> showPriceHistoryDialog(alert) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAboutDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_about, null)
        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showServerConfigDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_server_config, null)
        val etUrl = dialogView.findViewById<TextInputEditText>(R.id.et_server_url)
        val btnPresetCloud = dialogView.findViewById<Button>(R.id.btn_preset_cloud)
        val btnPresetLan = dialogView.findViewById<Button>(R.id.btn_preset_lan)
        val btnPresetEmulator = dialogView.findViewById<Button>(R.id.btn_preset_emulator)
        val btnPresetLocalhost = dialogView.findViewById<Button>(R.id.btn_preset_localhost)
        val tvTestStatus = dialogView.findViewById<TextView>(R.id.tv_test_status)
        val btnTest = dialogView.findViewById<Button>(R.id.btn_test_connection)
        val btnSave = dialogView.findViewById<Button>(R.id.btn_save_connect)
        val btnAboutSettings = dialogView.findViewById<Button>(R.id.btnSettingsAbout)

        val cgFreq = dialogView.findViewById<ChipGroup>(R.id.cgCheckFrequency)
        val cgRetailers = dialogView.findViewById<ChipGroup>(R.id.cgPreferredRetailers)
        val btnRefreshAlerts = dialogView.findViewById<MaterialButton>(R.id.btnSettingsRefreshAlerts)
        val btnClearCache = dialogView.findViewById<MaterialButton>(R.id.btnSettingsClearCache)
        val tvMarketCurrency = dialogView.findViewById<TextView>(R.id.tvSettingsMarketCurrency)

        tvMarketCurrency.text = "Market: ${repository.preferredMarket} • Currency: ${repository.preferredCurrency} (₹)"
        etUrl.setText(repository.serverUrl)

        when (repository.priceCheckFrequencyHours) {
            12 -> cgFreq.check(R.id.chipFreq12h)
            24 -> cgFreq.check(R.id.chipFreq24h)
            else -> cgFreq.check(R.id.chipFreq6h)
        }

        val savedRetailers = repository.preferredRetailers
        dialogView.findViewById<Chip>(R.id.chipPrefAmazon).isChecked = savedRetailers.contains("Amazon India")
        dialogView.findViewById<Chip>(R.id.chipPrefFlipkart).isChecked = savedRetailers.contains("Flipkart")
        dialogView.findViewById<Chip>(R.id.chipPrefCroma).isChecked = savedRetailers.contains("Croma")
        dialogView.findViewById<Chip>(R.id.chipPrefReliance).isChecked = savedRetailers.contains("Reliance Digital")
        dialogView.findViewById<Chip>(R.id.chipPrefVijaySales).isChecked = savedRetailers.contains("Vijay Sales")

        btnPresetCloud.setOnClickListener { etUrl.setText(ShopAssistRepository.DEFAULT_PRODUCTION_URL) }
        btnPresetLan.setOnClickListener { etUrl.setText(ShopAssistRepository.DEFAULT_LAN_URL) }
        btnPresetEmulator.setOnClickListener { etUrl.setText(ShopAssistRepository.DEFAULT_EMULATOR_URL) }
        btnPresetLocalhost.setOnClickListener { etUrl.setText(ShopAssistRepository.DEFAULT_LOCALHOST_URL) }

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        btnAboutSettings.setOnClickListener {
            dialog.dismiss()
            showAboutDialog()
        }

        btnRefreshAlerts.setOnClickListener {
            dialog.dismiss()
            runCheckDuePriceAlerts(force = true, showDialogAlways = true)
        }

        btnClearCache.setOnClickListener {
            lifecycleScope.launch {
                val res = repository.clearCaches()
                renderRecentResearch()
                res.onSuccess { msg ->
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, "Local cache cleared (${err.message})", Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnTest.setOnClickListener {
            val testUrl = etUrl.text.toString().trim()
            if (!UrlValidator.isValidHttpUrl(testUrl)) {
                tvTestStatus.visibility = View.VISIBLE
                tvTestStatus.setTextColor(Color.parseColor("#E53935"))
                tvTestStatus.text = "Invalid URL format. Example: https://shopassist-ai-f6hl.onrender.com"
                return@setOnClickListener
            }

            tvTestStatus.visibility = View.VISIBLE
            tvTestStatus.setTextColor(Color.parseColor("#FB8C00"))
            tvTestStatus.text = "Pinging server health..."

            lifecycleScope.launch {
                val start = System.currentTimeMillis()
                val healthResult = com.shopassist.mobile.data.api.ShopAssistApiClient.getHealth(testUrl)
                val latency = System.currentTimeMillis() - start
                if (healthResult.isSuccess) {
                    val health = healthResult.getOrThrow()
                    tvTestStatus.setTextColor(Color.parseColor("#28B77A"))
                    val researchLabel = if (health.groundingEnabled) {
                        "Grounded Search"
                    } else if (health.researchConfigured) {
                        "Verified Search (${health.provider})"
                    } else {
                        "Disabled"
                    }
                    tvTestStatus.text = "✓ Connected (${latency}ms): ${health.service} (Gemini: ${if (health.geminiConfigured) "Active" else "Missing Key"}, Research: $researchLabel)"
                } else {
                    val err = healthResult.exceptionOrNull()?.message ?: "Unreachable"
                    tvTestStatus.setTextColor(Color.parseColor("#E53935"))
                    tvTestStatus.text = "✗ Connection failed: $err"
                }
            }
        }

        btnSave.setOnClickListener {
            val newUrl = etUrl.text.toString().trim()
            if (!UrlValidator.isValidHttpUrl(newUrl)) {
                Toast.makeText(this, "Please enter a valid HTTP/HTTPS URL.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            repository.priceCheckFrequencyHours = when (cgFreq.checkedChipId) {
                R.id.chipFreq12h -> 12
                R.id.chipFreq24h -> 24
                else -> 6
            }

            val prefsSet = HashSet<String>()
            if (dialogView.findViewById<Chip>(R.id.chipPrefAmazon).isChecked) prefsSet.add("Amazon India")
            if (dialogView.findViewById<Chip>(R.id.chipPrefFlipkart).isChecked) prefsSet.add("Flipkart")
            if (dialogView.findViewById<Chip>(R.id.chipPrefCroma).isChecked) prefsSet.add("Croma")
            if (dialogView.findViewById<Chip>(R.id.chipPrefReliance).isChecked) prefsSet.add("Reliance Digital")
            if (dialogView.findViewById<Chip>(R.id.chipPrefVijaySales).isChecked) prefsSet.add("Vijay Sales")
            repository.preferredRetailers = prefsSet

            repository.serverUrl = newUrl
            tvDashboardServerUrl.text = newUrl
            dialog.dismiss()
            startHealthPolling()
            loadPriceAlerts(silent = true)
            Toast.makeText(this, "Settings saved.", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
    }

    private fun setupErrorHandling() {
        btnErrorRetry.setOnClickListener { startHealthPolling() }
        btnErrorSettings.setOnClickListener { showServerConfigDialog() }
    }

    private fun startHealthPolling() {
        healthCheckJob?.cancel()
        healthCheckJob = lifecycleScope.launch {
            while (isActive) {
                try {
                    checkHealth()
                } catch (_: Exception) {
                }
                delay(30000)
            }
        }
    }

    private suspend fun checkHealth() {
        val start = System.currentTimeMillis()
        val result = repository.checkHealth()
        val latency = System.currentTimeMillis() - start
        result.onSuccess { health ->
            imgStatusDot.setColorFilter(Color.parseColor("#28B77A"))
            tvConnectionStatus.text = getString(R.string.status_connected)
            ivDashboardStatusDot.setColorFilter(Color.parseColor("#28B77A"))
            tvDashboardStatusTitle.text = "Backend Online • ${latency}ms • ${health.service}"
            tvDashboardServerUrl.text = repository.serverUrl
            errorContainer.visibility = View.GONE
        }.onFailure { error ->
            imgStatusDot.setColorFilter(Color.parseColor("#E53935"))
            tvConnectionStatus.text = getString(R.string.status_disconnected)
            ivDashboardStatusDot.setColorFilter(Color.parseColor("#E53935"))
            val errMsg = error.message ?: "Unreachable"
            if (errMsg.contains("10.0.2.2") && !repository.isRunningOnEmulator()) {
                tvDashboardStatusTitle.text = "Backend: 10.0.2.2 (Emulator Only)"
            } else {
                tvDashboardStatusTitle.text = "Backend Offline"
            }
            tvDashboardServerUrl.text = repository.serverUrl
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (viewFlipper.displayedChild != SCREEN_DASHBOARD) {
                    bottomNavigation.selectedItemId = R.id.navigation_home
                } else {
                    val currentTime = System.currentTimeMillis()
                    if (currentTime - lastBackPressTime < 2000) {
                        isEnabled = false
                        finish()
                    } else {
                        lastBackPressTime = currentTime
                        Toast.makeText(this@MainActivity, getString(R.string.exit_prompt), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
    }

    private fun hideKeyboard() {
        val view = currentFocus ?: return
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    override fun onDestroy() {
        activeUpdatesDialog?.dismiss()
        super.onDestroy()
        healthCheckJob?.cancel()
    }
}
