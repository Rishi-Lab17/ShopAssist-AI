package com.shopassist.mobile

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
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
import com.shopassist.mobile.data.api.ApiHttpException
import com.shopassist.mobile.data.models.ChatMessage
import com.shopassist.mobile.data.models.MessageSender
import com.shopassist.mobile.data.models.PriceAlertItem
import com.shopassist.mobile.data.models.ProductSearchResult
import com.shopassist.mobile.data.repository.ShopAssistRepository
import com.shopassist.mobile.ui.alerts.AlertsAdapter
import com.shopassist.mobile.ui.chat.ChatAdapter
import com.shopassist.mobile.ui.compare.CompareErrorClassifier
import com.shopassist.mobile.ui.compare.CompareStatusFormatter
import com.shopassist.mobile.ui.compare.ProductAdapter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
    private lateinit var pbCompareLoading: ProgressBar
    private lateinit var tvCompareStatus: TextView
    private lateinit var cardCompareSummary: MaterialCardView
    private lateinit var tvCompareSummary: TextView
    private lateinit var rvCompareProducts: RecyclerView
    private lateinit var llCompareEmptyState: LinearLayout
    private lateinit var llCompareErrorState: LinearLayout
    private lateinit var tvCompareErrorTitle: TextView
    private lateinit var tvCompareErrorMessage: TextView
    private lateinit var btnCompareRetry: MaterialButton
    private lateinit var btnCompareConfigure: MaterialButton
    private lateinit var productAdapter: ProductAdapter
    private var selectedStore: String = "All Stores"
    private var lastResearchSummary: String = ""
    private var lastResearchDisclaimer: String = ""

    // Alerts UI
    private lateinit var tvAlertsHeaderTitle: TextView
    private lateinit var btnCreateAlert: MaterialButton
    private lateinit var srlAlerts: SwipeRefreshLayout
    private lateinit var llAlertsEmptyState: LinearLayout
    private lateinit var llAlertsErrorState: LinearLayout
    private lateinit var tvAlertsErrorTitle: TextView
    private lateinit var tvAlertsErrorMessage: TextView
    private lateinit var btnAlertsRetry: MaterialButton
    private lateinit var btnAlertsConfigure: MaterialButton
    private lateinit var rvPriceAlerts: RecyclerView
    private lateinit var alertsAdapter: AlertsAdapter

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
        // Switch from splash theme to active app theme before view inflation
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

        // Start health monitor and check backend
        startHealthPolling()
        loadPriceAlerts(silent = true)
    }

    private fun setupEdgeToEdgeInsets() {
        // Enforce dark status bar and navigation bar icons for legibility against white/light bars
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

            // Ensure the top app bar starts below the system status bar and display cutout
            appBar.setPadding(
                appBar.paddingLeft,
                statusBarInsets.top,
                appBar.paddingRight,
                appBar.paddingBottom
            )

            // Ensure the bottom navigation bar is not obscured by the system navigation bar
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
        // Top Bar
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

        // Navigation
        viewFlipper = findViewById(R.id.viewFlipper)
        bottomNavigation = findViewById(R.id.bottom_navigation)
        errorContainer = findViewById(R.id.error_container)
        tvCurrentServer = findViewById(R.id.tv_current_server)
        btnErrorRetry = findViewById(R.id.btn_error_retry)
        btnErrorSettings = findViewById(R.id.btn_error_settings)

        // Dashboard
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
        pbCompareLoading = findViewById(R.id.pbCompareLoading)
        tvCompareStatus = findViewById(R.id.tvCompareStatus)
        cardCompareSummary = findViewById(R.id.cardCompareSummary)
        tvCompareSummary = findViewById(R.id.tvCompareSummary)
        rvCompareProducts = findViewById(R.id.rvCompareProducts)
        llCompareEmptyState = findViewById(R.id.llCompareEmptyState)
        llCompareErrorState = findViewById(R.id.llCompareErrorState)
        tvCompareErrorTitle = findViewById(R.id.tvCompareErrorTitle)
        tvCompareErrorMessage = findViewById(R.id.tvCompareErrorMessage)
        btnCompareRetry = findViewById(R.id.btnCompareRetry)
        btnCompareConfigure = findViewById(R.id.btnCompareConfigure)

        // Alerts
        tvAlertsHeaderTitle = findViewById(R.id.tvAlertsHeaderTitle)
        btnCreateAlert = findViewById(R.id.btnCreateAlert)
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
                            performProductSearch()
                        }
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
                    loadPriceAlerts()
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

    private fun setupDashboard() {
        tvDashboardServerUrl.text = repository.serverUrl
        btnDashboardConfigure.setOnClickListener { showServerConfigDialog() }

        cardActionChat.setOnClickListener {
            bottomNavigation.selectedItemId = R.id.navigation_chat
        }

        cardActionCompare.setOnClickListener {
            bottomNavigation.selectedItemId = R.id.navigation_compare
        }

        cardActionAlerts.setOnClickListener {
            bottomNavigation.selectedItemId = R.id.navigation_alerts
        }
    }

    private fun setupChat() {
        chatAdapter = ChatAdapter()
        val layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        rvChatMessages.layoutManager = layoutManager
        rvChatMessages.adapter = chatAdapter

        // Initial welcome message
        chatAdapter.addMessage(
            ChatMessage(
                sender = MessageSender.ASSISTANT,
                text = "Hello! I'm ShopAssist AI, your shopping assistant. How can I help you find products, compare prices, or track deals today?"
            )
        )

        btnSendChat.setOnClickListener {
            sendUserChatMessage()
        }

        etChatMessage.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEND || (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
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

        // Disable input to prevent duplicate submission
        btnSendChat.isEnabled = false
        etChatMessage.isEnabled = false

        // Add typing indicator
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
                        "Connection notice: 10.0.2.2 is only accessible inside an emulator. Please open Settings and select 'PC Wi-Fi (LAN)' with your PC's IP address (e.g. http://192.168.31.5:5000)."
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

    private fun setupCompare() {
        productAdapter = ProductAdapter(
            scope = lifecycleScope,
            onVisitStoreClick = { product ->
                if (!product.productUrl.isNullOrBlank()) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(product.productUrl))
                        startActivity(intent)
                    } catch (e: Exception) {
                        Toast.makeText(this, "Could not open browser: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    showProductResearchDetailsDialog(product)
                }
            },
            onSetAlertClick = { product ->
                showCreateAlertDialog(
                    prefillProduct = product.title,
                    prefillPrice = product.price,
                    prefillStore = product.store,
                    prefillUrl = product.productUrl ?: ""
                )
            },
            onDetailsClick = { product ->
                showProductResearchDetailsDialog(product)
            }
        )
        rvCompareProducts.layoutManager = LinearLayoutManager(this)
        rvCompareProducts.adapter = productAdapter

        cardCompareSummary.setOnClickListener {
            val isCollapsed = tvCompareSummary.maxLines <= 2
            tvCompareSummary.maxLines = if (isCollapsed) 20 else 2
        }

        btnCompareSearch.setOnClickListener {
            performProductSearch()
        }

        etCompareQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performProductSearch()
                true
            } else {
                false
            }
        }

        btnCompareRetry.setOnClickListener {
            performProductSearch()
        }

        btnCompareConfigure.setOnClickListener {
            showServerConfigDialog()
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
            if (etCompareQuery.text.isNotBlank()) {
                performProductSearch()
            }
        }
    }

    private fun performProductSearch() {
        val query = etCompareQuery.text.toString().trim()
        if (query.isEmpty()) {
            Toast.makeText(this, "Please enter a product name to search.", Toast.LENGTH_SHORT).show()
            return
        }

        hideKeyboard()
        pbCompareLoading.visibility = View.VISIBLE
        llCompareEmptyState.visibility = View.GONE
        llCompareErrorState.visibility = View.GONE
        cardCompareSummary.visibility = View.GONE
        tvCompareStatus.text = "Researching \"$query\" with Gemini AI..."

        lifecycleScope.launch {
            try {
                val result = repository.researchProducts(query, selectedStore)
                result.onSuccess { res ->
                    lastResearchSummary = res.comparisonSummary
                    lastResearchDisclaimer = res.disclaimer
                    productAdapter.submitList(res.items)
                    tvCompareStatus.text = CompareStatusFormatter.formatResultsStatus(query, res)
                    if (res.items.isEmpty()) {
                        rvCompareProducts.visibility = View.GONE
                        llCompareEmptyState.visibility = View.VISIBLE
                        cardCompareSummary.visibility = View.GONE
                    } else {
                        rvCompareProducts.visibility = View.VISIBLE
                        llCompareEmptyState.visibility = View.GONE
                        if (res.comparisonSummary.isNotBlank()) {
                            tvCompareSummary.maxLines = 2
                            tvCompareSummary.text = res.comparisonSummary
                            cardCompareSummary.visibility = View.VISIBLE
                        } else {
                            cardCompareSummary.visibility = View.GONE
                        }
                    }
                }.onFailure { error ->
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
                rvCompareProducts.visibility = View.GONE
                llCompareEmptyState.visibility = View.GONE
                cardCompareSummary.visibility = View.GONE
                llCompareErrorState.visibility = View.VISIBLE
                tvCompareErrorTitle.text = "Product Research Error"
                tvCompareErrorMessage.text = "Unexpected error: ${e.message}"
                tvCompareStatus.text = "Research error: ${e.message}"
            } finally {
                pbCompareLoading.visibility = View.GONE
            }
        }
    }

    private fun showProductResearchDetailsDialog(product: ProductSearchResult) {
        val body = buildString {
            if (!product.brand.isNullOrBlank() || !product.model.isNullOrBlank()) {
                append("Brand / Model: ${listOfNotNull(product.brand, product.model).joinToString(" ")}\n")
            }
            if (!product.category.isNullOrBlank()) {
                append("Category: ${product.category}\n")
            }
            append("Price Info: ${product.price}\n")
            val verificationDesc = when (product.verificationStatus) {
                "verified_grounded" -> "Verified from retrieved Google Search source"
                "grounded_without_price" -> "Grounded source found (no live price extracted)"
                else -> "Unverified AI estimate (live Google Search grounding unavailable)"
            }
            append("Verification: $verificationDesc\n")
            if (!product.retrievedAt.isNullOrBlank()) {
                append("Retrieved: ${product.retrievedAt}\n")
            }
            if (product.specs.isNotEmpty()) {
                append("\nSpecifications:\n")
                product.specs.forEach { append("• $it\n") }
            }
            if (product.pros.isNotEmpty()) {
                append("\nStrengths:\n")
                product.pros.forEach { append("+ $it\n") }
            }
            if (product.cons.isNotEmpty()) {
                append("\nTrade-offs:\n")
                product.cons.forEach { append("- $it\n") }
            }
            if (!product.bestFor.isNullOrBlank()) {
                append("\nBest For: ${product.bestFor}\n")
            }
            if (lastResearchSummary.isNotBlank()) {
                append("\nComparison / Verdict:\n$lastResearchSummary\n")
            }
            if (product.sourceUrls.isNotEmpty()) {
                append("\nSources:\n")
                product.sourceUrls.forEach { append("• ${it.title}: ${it.url}\n") }
            } else {
                append("\nSources: None (live web grounding unavailable on free tier)\n")
            }
            if (lastResearchDisclaimer.isNotBlank()) {
                append("\nNote: $lastResearchDisclaimer")
            }
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(product.title)
            .setMessage(body.trim())
            .setPositiveButton("Close", null)

        val firstUrl = product.sourceUrls.firstOrNull()?.url
        if (!firstUrl.isNullOrBlank()) {
            builder.setNeutralButton("Open Source") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(firstUrl)))
                } catch (e: Exception) {
                    Toast.makeText(this, "Could not open source link: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
        builder.show()
    }

    private fun setupAlerts() {
        alertsAdapter = AlertsAdapter(
            onCheckNowClick = { alert ->
                checkSingleAlert(alert)
            },
            onDeleteClick = { alert ->
                confirmDeleteAlert(alert)
            },
            onItemClick = { alert ->
                showAlertDetailsDialog(alert)
            }
        )
        rvPriceAlerts.layoutManager = LinearLayoutManager(this)
        rvPriceAlerts.adapter = alertsAdapter

        srlAlerts.setColorSchemeColors(Color.parseColor("#315EEA"))
        srlAlerts.setOnRefreshListener {
            loadPriceAlerts(silent = false)
        }

        btnCreateAlert.setOnClickListener {
            showCreateAlertDialog()
        }

        btnAlertsRetry.setOnClickListener {
            loadPriceAlerts(silent = false)
        }

        btnAlertsConfigure.setOnClickListener {
            showServerConfigDialog()
        }
    }

    private fun loadPriceAlerts(silent: Boolean = false) {
        if (!silent) srlAlerts.isRefreshing = true

        lifecycleScope.launch {
            try {
                val result = repository.getPriceAlerts()
                result.onSuccess { alerts ->
                    llAlertsErrorState.visibility = View.GONE
                    alertsAdapter.submitList(alerts)
                    tvAlertsHeaderTitle.text = "Active Alerts (${alerts.size}/7)"
                    if (alerts.isEmpty()) {
                        llAlertsEmptyState.visibility = View.VISIBLE
                        rvPriceAlerts.visibility = View.GONE
                    } else {
                        llAlertsEmptyState.visibility = View.GONE
                        rvPriceAlerts.visibility = View.VISIBLE
                    }
                }.onFailure { error ->
                    val errorMsg = error.message ?: "Connection failed"
                    if (alertsAdapter.itemCount == 0) {
                        llAlertsEmptyState.visibility = View.GONE
                        rvPriceAlerts.visibility = View.GONE
                        llAlertsErrorState.visibility = View.VISIBLE
                        if (errorMsg.contains("10.0.2.2") && !repository.isRunningOnEmulator()) {
                            tvAlertsErrorTitle.text = "Physical Device Server Setup"
                            tvAlertsErrorMessage.text = "The app is configured to use 10.0.2.2 which only works on emulators.\n\nTap Settings below to select your PC's Wi-Fi IP (e.g. http://192.168.31.5:5000)."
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
                    loadPriceAlerts(silent = true)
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
        prefillPrice: String = "",
        prefillStore: String = "Any store",
        prefillUrl: String = ""
    ) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_create_alert, null)
        val etProduct = dialogView.findViewById<TextInputEditText>(R.id.etAlertProduct)
        val etPrice = dialogView.findViewById<TextInputEditText>(R.id.etAlertPrice)
        val actvStore = dialogView.findViewById<AutoCompleteTextView>(R.id.actvAlertStore)
        val etUrl = dialogView.findViewById<TextInputEditText>(R.id.etAlertUrl)
        val etEmail = dialogView.findViewById<TextInputEditText>(R.id.etAlertEmail)

        val storeAdapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, STORE_OPTIONS)
        actvStore.setAdapter(storeAdapter)

        if (prefillProduct.isNotBlank()) etProduct.setText(prefillProduct)
        if (prefillUrl.isNotBlank()) etUrl.setText(prefillUrl)
        if (prefillStore.isNotBlank()) actvStore.setText(prefillStore, false)
        etEmail.setText(repository.savedEmail)

        if (prefillPrice.isNotBlank()) {
            val cleanPrice = prefillPrice.replace(Regex("[^0-9.]"), "")
            if (cleanPrice.isNotBlank()) {
                val parsed = cleanPrice.toDoubleOrNull()
                if (parsed != null && parsed > 0) {
                    val suggestedTarget = String.format("%.2f", parsed * 0.95) // Suggest 5% lower target price
                    etPrice.setText(suggestedTarget)
                }
            }
        }

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Create Alert", null) // Handle manually for validation
            .setNegativeButton("Cancel", null)
            .create()
            .apply {
                show()
                getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val product = etProduct.text.toString().trim()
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
                                email = email.takeIf { it.isNotBlank() }
                            )
                            result.onSuccess { created ->
                                Toast.makeText(this@MainActivity, "Alert #${created.id} for '${created.product}' created!", Toast.LENGTH_LONG).show()
                                loadPriceAlerts(silent = true)
                                bottomNavigation.selectedItemId = R.id.navigation_alerts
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

    private fun showAlertDetailsDialog(alert: PriceAlertItem) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_alert_details, null)
        dialogView.findViewById<TextView>(R.id.tvDetailsTitle).text = "Alert #${alert.id} Details"
        dialogView.findViewById<TextView>(R.id.tvDetailsProduct).text = "Product: ${alert.product}"
        dialogView.findViewById<TextView>(R.id.tvDetailsStore).text = "Store: ${alert.store}"
        dialogView.findViewById<TextView>(R.id.tvDetailsTargetPrice).text = "Target Price: ${AlertsAdapter.formatCurrency(alert.targetPrice)}"
        dialogView.findViewById<TextView>(R.id.tvDetailsCurrentPrice).text = if (alert.currentPrice != null && alert.currentPrice > 0.0) {
            "Current Price: ${AlertsAdapter.formatCurrency(alert.currentPrice)}"
        } else {
            "Current Price: Pending check"
        }
        dialogView.findViewById<TextView>(R.id.tvDetailsStatus).text = "Status: ${alert.status}"
        dialogView.findViewById<TextView>(R.id.tvDetailsEmail).text = "Notification Email: ${alert.email ?: "None set"}"
        dialogView.findViewById<TextView>(R.id.tvDetailsUrl).text = "Product Link: ${alert.productUrl ?: "None set"}"
        dialogView.findViewById<TextView>(R.id.tvDetailsLastChecked).text = "Last Checked: ${AlertsAdapter.formatDisplayTimestamp(alert.lastChecked)}"
        dialogView.findViewById<TextView>(R.id.tvDetailsNextCheck).text = "Next Check: ${AlertsAdapter.formatDisplayTimestamp(alert.nextCheck)}"
        dialogView.findViewById<TextView>(R.id.tvDetailsCreatedAt).text = "Created: ${AlertsAdapter.formatDisplayTimestamp(alert.createdAt)}"

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton("Open Link") { _, _ ->
                if (!alert.productUrl.isNullOrBlank()) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(alert.productUrl))
                        startActivity(intent)
                    } catch (e: Exception) {
                        Toast.makeText(this, "Could not open browser: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(this, "No external product link configured for this alert.", Toast.LENGTH_SHORT).show()
                }
            }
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

        etUrl.setText(repository.serverUrl)

        btnPresetCloud?.setOnClickListener {
            etUrl.setText(ShopAssistRepository.DEFAULT_PRODUCTION_URL)
        }
        btnPresetLan.setOnClickListener {
            etUrl.setText(ShopAssistRepository.DEFAULT_LAN_URL)
        }
        btnPresetEmulator.setOnClickListener {
            etUrl.setText(ShopAssistRepository.DEFAULT_EMULATOR_URL)
        }
        btnPresetLocalhost.setOnClickListener {
            etUrl.setText(ShopAssistRepository.DEFAULT_LOCALHOST_URL)
        }

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        btnTest.setOnClickListener {
            val testUrl = etUrl.text.toString().trim()
            if (!UrlValidator.isValidHttpUrl(testUrl)) {
                tvTestStatus.visibility = View.VISIBLE
                tvTestStatus.setTextColor(Color.parseColor("#E53935"))
                tvTestStatus.text = "Invalid URL format. Example: http://192.168.31.5:5000"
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
                        "AI Research Mode"
                    } else {
                        "Disabled"
                    }
                    tvTestStatus.text = "✓ Connected (${latency}ms): ${health.service} (Gemini: ${if (health.geminiConfigured) "Active" else "Missing Key"}, Research: $researchLabel)"
                } else {
                    val err = healthResult.exceptionOrNull()?.message ?: "Unreachable"
                    tvTestStatus.setTextColor(Color.parseColor("#E53935"))
                    if (err.contains("10.0.2.2") && !repository.isRunningOnEmulator()) {
                        tvTestStatus.text = "✗ 10.0.2.2 is only accessible inside an emulator.\nOn a real phone, tap 'PC Wi-Fi (LAN)' or enter your PC's IP."
                    } else if (err.contains("timed out", ignoreCase = true)) {
                        tvTestStatus.text = "✗ Connection timed out. Make sure PC and phone are on the same Wi-Fi and port 5000 is open in Windows Firewall."
                    } else if (err.contains("refused", ignoreCase = true)) {
                        tvTestStatus.text = "✗ Connection refused. Make sure 'python backend.py' is running on your host computer."
                    } else {
                        tvTestStatus.text = "✗ Connection failed: $err"
                    }
                }
            }
        }

        btnSave.setOnClickListener {
            val newUrl = etUrl.text.toString().trim()
            if (!UrlValidator.isValidHttpUrl(newUrl)) {
                Toast.makeText(this, "Please enter a valid HTTP/HTTPS URL.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            repository.serverUrl = newUrl
            tvDashboardServerUrl.text = newUrl
            dialog.dismiss()
            startHealthPolling()
            loadPriceAlerts(silent = true)
            Toast.makeText(this, "Server URL saved: $newUrl", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
    }

    private fun setupErrorHandling() {
        btnErrorRetry.setOnClickListener {
            startHealthPolling()
        }

        btnErrorSettings.setOnClickListener {
            showServerConfigDialog()
        }
    }

    private fun startHealthPolling() {
        healthCheckJob?.cancel()
        healthCheckJob = lifecycleScope.launch {
            while (isActive) {
                try {
                    checkHealth()
                } catch (_: Exception) {
                    // Prevent any unhandled network exception from disrupting coroutine
                }
                delay(30000) // Poll health every 30 seconds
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
        super.onDestroy()
        healthCheckJob?.cancel()
    }
}
