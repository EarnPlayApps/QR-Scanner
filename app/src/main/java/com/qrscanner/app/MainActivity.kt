package com.qrscanner.app

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.media.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.gms.ads.*
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import com.google.android.gms.ads.nativead.NativeAdView
import com.google.android.gms.ads.rewarded.RewardItem
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat as ZxingFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import android.graphics.Bitmap
import android.graphics.Color
import android.widget.ImageView
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

private object AdMobIds {
    // Use Google's official test inventory in debug builds so ad placement can be
    // verified on-device. Release builds always use the app owner's production units.
    val BANNER: String get() = if (BuildConfig.DEBUG) "ca-app-pub-3940256099942544/6300978111" else "ca-app-pub-9940728659432865/2764564944"
    val INTERSTITIAL: String get() = if (BuildConfig.DEBUG) "ca-app-pub-3940256099942544/1033173712" else "ca-app-pub-9940728659432865/6512238262"
    val REWARDED: String get() = if (BuildConfig.DEBUG) "ca-app-pub-3940256099942544/5224354917" else "ca-app-pub-9940728659432865/7753257039"
    val NATIVE: String get() = if (BuildConfig.DEBUG) "ca-app-pub-3940256099942544/2247696110" else "ca-app-pub-9940728659432865/2572993259"
    val APP_OPEN: String get() = if (BuildConfig.DEBUG) "ca-app-pub-3940256099942544/9257395921" else "ca-app-pub-9940728659432865/9951869956"
}

class MainActivity : AppCompatActivity() {
    private lateinit var preview: PreviewView
    private lateinit var permissionButton: Button
    private lateinit var cameraMessage: TextView
    private lateinit var statusText: TextView
    private lateinit var scanAgainButton: Button
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val scannerDelegate = lazy {
        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(
                Barcode.FORMAT_QR_CODE,
                Barcode.FORMAT_AZTEC,
                Barcode.FORMAT_CODE_128,
                Barcode.FORMAT_CODE_39,
                Barcode.FORMAT_CODE_93,
                Barcode.FORMAT_CODABAR,
                Barcode.FORMAT_DATA_MATRIX,
                Barcode.FORMAT_EAN_13,
                Barcode.FORMAT_EAN_8,
                Barcode.FORMAT_ITF,
                Barcode.FORMAT_PDF417,
                Barcode.FORMAT_UPC_A,
                Barcode.FORMAT_UPC_E
            )
            .build()
        BarcodeScanning.getClient(options)
    }
    private val scanner by scannerDelegate
    private val prefs by lazy { getSharedPreferences("qr_scanner", MODE_PRIVATE) }
    private var locked = false
    private var torchOn = false
    private var soundEnabled = true
    private var vibrationEnabled = true
    private var autoOpenEnabled = false
    private var autoScanEnabled = true
    private var saveHistoryEnabled = true
    private var useFrontCamera = false
    private var scanCount = 0
    private var languageMs = true
    private var interstitialAd: InterstitialAd? = null
    private var appOpenAd: AppOpenAd? = null
    private var appOpenLoading = false
    private var appOpenShowing = false
    private var rewardedAd: RewardedAd? = null
    private var rewardedLoading = false
    private var pendingRewardedShow = false
    private var nativeAdLoaded = false
    private var scannerBannerLoaded = false
    private var welcomeBannerLoaded = false
    private var resultBannerLoaded = false
    private var freeScanCredits = 0
    private var firstLaunch = true
    private var backgroundAt = 0L
    private var appOpenReturnCount = 0
    private var lastAppOpenShownAt = 0L
    private var scansSinceInterstitial = 0
    private var adsInitializationStarted = false
    private var scanningStarted = false
    private var autoZoomApplied = false
    private var currentResultValue = ""
    private var currentResultFormat = ""
    private val history = mutableListOf<HistoryItem>()
    data class HistoryItem(val value: String, val meta: String)

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) {
            permissionButton.visibility = View.GONE
            preview.post { startCamera() }
        } else {
            permissionButton.visibility = View.VISIBLE
            statusText.text = t("Kebenaran kamera diperlukan untuk scan melalui kamera.", "Camera permission is required to scan.")
            Toast.makeText(this, t("Benarkan akses kamera untuk mula mengimbas.", "Allow camera access to start scanning."), Toast.LENGTH_LONG).show()
        }
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { scanImage(it) }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_main)
        applyLayoutButtonIcons()
        adaptScannerLayout()
        preview = findViewById(R.id.preview)
        permissionButton = findViewById(R.id.permissionButton)
        cameraMessage = findViewById(R.id.cameraMessage)
        statusText = findViewById(R.id.statusText)
        scanAgainButton = findViewById(R.id.scanAgainButton)
        val cameraStage = findViewById<FrameLayout>(R.id.cameraStage)
        cameraStage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateScanArea() }
        cameraStage.post { updateScanArea() }
        loadSettings()
        loadHistory()
        scanCount = prefs.getInt("scan_count", 0)
        freeScanCredits = prefs.getInt("free_scan_credits", 0)
        scansSinceInterstitial = prefs.getInt("scans_since_interstitial", 0)
        lastAppOpenShownAt = prefs.getLong("last_app_open_shown_at", 0L)
        languageMs = prefs.getBoolean("language_ms", true)
        applyLanguage()
        // Let the first screen render before initializing consent/ads SDKs.
        // An SDK initialization problem must never close the scanner on launch.
        window.decorView.post {
            if (!isFinishing && !isDestroyed) runCatching { setupAds() }
        }

        findViewById<Button>(R.id.startScanButton).setOnClickListener { enterScannerWithAd() }
        playIntroAnimation()
        findViewById<Button>(R.id.settingsButton).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { showQuickMenu() }
        }
        findViewById<Button>(R.id.flashButton).setOnClickListener { toggleFlash() }
        findViewById<Button>(R.id.flashHeaderButton).setOnClickListener { toggleLanguage() }
        findViewById<Button>(R.id.promoButton).setOnClickListener { showProPage() }
        findViewById<Button>(R.id.saveHistoryButton).setOnClickListener {
            if (currentResultValue.isBlank()) {
                Toast.makeText(this, t("Tiada keputusan untuk disimpan.", "No result to save."), Toast.LENGTH_SHORT).show()
            } else {
                saveHistory(currentResultValue, currentResultFormat)
                Toast.makeText(this, t("Keputusan telah disimpan ke sejarah.", "Result saved to history."), Toast.LENGTH_SHORT).show()
                findViewById<Button>(R.id.saveHistoryButton).visibility = View.GONE
            }
        }
        findViewById<Button>(R.id.galleryButton).setOnClickListener { pickImage.launch("image/*") }
        findViewById<Button>(R.id.resultBackButton).setOnClickListener { beginScanning() }
        findViewById<Button>(R.id.resultScanAgainButton).setOnClickListener { beginScanning() }
        findViewById<Button>(R.id.bottomScanButton).setOnClickListener { beginScanning() }
        findViewById<Button>(R.id.bottomHistoryButton).setOnClickListener { showHistory() }
        findViewById<Button>(R.id.bottomSettingsButton).setOnClickListener { showSettings() }
        findViewById<Button>(R.id.bottomMoreButton).setOnClickListener { showMoreMenu() }
        scanAgainButton.setOnClickListener { startCamera() }
        configureBannerAds()
        permissionButton.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                permissionButton.visibility = View.GONE
                startCamera()
            } else if (!prefs.getBoolean("asked_camera", false) || shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                prefs.edit().putBoolean("asked_camera", true).apply()
                cameraPermission.launch(Manifest.permission.CAMERA)
            } else {
                runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            }
        }
        // Show the designed welcome/front page first. The banner ad is anchored
        // in the reserved bottom area and appears only after AdMob reports it loaded.
        findViewById<View>(R.id.welcomeScreen).visibility = View.VISIBLE
        findViewById<View>(R.id.mainContent).visibility = View.GONE
        findViewById<View>(R.id.resultScreen).visibility = View.GONE
        findViewById<AdView>(R.id.welcomeBannerAd).visibility = View.GONE
        findViewById<View>(R.id.welcomeAdLabel).visibility = View.GONE

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    findViewById<View>(R.id.resultScreen).visibility == View.VISIBLE -> beginScanning()
                    findViewById<View>(R.id.mainContent).visibility == View.VISIBLE -> showWelcomeScreen()
                    else -> finish()
                }
            }
        })
    }

    // Apply vector icons dynamically to dialog actions.
    // One icon system for every XML button: icons are assigned dynamically here.
    private fun applyLayoutButtonIcons() {
        val icons = listOf(
            R.id.startScanButton to R.drawable.ic_scan,
            R.id.settingsButton to R.drawable.ic_settings,
            R.id.flashHeaderButton to R.drawable.ic_language,
            R.id.flashButton to R.drawable.ic_flash,
            R.id.scanAgainButton to R.drawable.ic_scan,
            R.id.galleryButton to R.drawable.ic_gallery,
            R.id.promoButton to R.drawable.ic_info,
            R.id.permissionButton to R.drawable.ic_camera,
            R.id.bottomScanButton to R.drawable.ic_scan,
            R.id.bottomHistoryButton to R.drawable.ic_clock,
            R.id.bottomSettingsButton to R.drawable.ic_settings,
            R.id.bottomMoreButton to R.drawable.ic_more,
            R.id.resultBackButton to R.drawable.ic_back,
            R.id.resultTopShareButton to R.drawable.ic_share,
            R.id.openButton to R.drawable.ic_link,
            R.id.copyButton to R.drawable.ic_copy,
            R.id.shareButton to R.drawable.ic_share,
            R.id.saveHistoryButton to R.drawable.ic_clock,
            R.id.resultScanAgainButton to R.drawable.ic_scan
        )
        icons.forEach { (viewId, drawableId) ->
            findViewById<Button>(viewId)?.let { setVectorIcon(it, drawableId) }
        }
        listOf(
            R.id.flashButton to R.drawable.ic_flash,
            R.id.galleryButton to R.drawable.ic_gallery,
            R.id.bottomHistoryButton to R.drawable.ic_clock,
            R.id.bottomSettingsButton to R.drawable.ic_settings,
            R.id.bottomMoreButton to R.drawable.ic_more
        ).forEach { (viewId, drawableId) ->
            findViewById<Button>(viewId)?.let { setStackedVectorIcon(it, drawableId) }
        }
        findViewById<Button>(R.id.scanAgainButton)?.let { button ->
            val icon = ContextCompat.getDrawable(this, R.drawable.ic_scan)?.mutate()
            icon?.setTint(android.graphics.Color.WHITE)
            val size = (22 * resources.displayMetrics.density).toInt()
            icon?.setBounds(0, 0, size, size)
            button.setCompoundDrawablesRelative(null, icon, null, null)
            button.compoundDrawablePadding = (3 * resources.displayMetrics.density).toInt()
            button.gravity = android.view.Gravity.CENTER
            button.setTextColor(android.graphics.Color.WHITE)
        }
    }

    private fun setStackedVectorIcon(button: Button, drawableId: Int) {
        val icon = ContextCompat.getDrawable(this, drawableId)?.mutate() ?: return
        icon.setTint(android.graphics.Color.parseColor("#25283A"))
        val size = (21 * resources.displayMetrics.density).toInt()
        icon.setBounds(0, 0, size, size)
        button.setCompoundDrawablesRelative(null, icon, null, null)
        button.compoundDrawablePadding = (2 * resources.displayMetrics.density).toInt()
        button.gravity = android.view.Gravity.CENTER
        button.isAllCaps = false
        button.textSize = 10f
        button.setPadding(2, 2, 2, 2)
    }

    private fun applyDialogActionIcons(dialog: AlertDialog) {
        setVectorIcon(dialog.getButton(AlertDialog.BUTTON_POSITIVE), R.drawable.ic_info)
        setVectorIcon(dialog.getButton(AlertDialog.BUTTON_NEGATIVE), R.drawable.ic_back)
        setVectorIcon(dialog.getButton(AlertDialog.BUTTON_NEUTRAL), R.drawable.ic_more)
    }

    private fun setVectorIcon(button: Button, drawableId: Int) {
        val icon = ContextCompat.getDrawable(this, drawableId)?.mutate() ?: return
        icon.setTint(android.graphics.Color.parseColor("#25283A"))
        val size = (18 * resources.displayMetrics.density).toInt()
        icon.setBounds(0, 0, size, size)
        button.compoundDrawablePadding = (9 * resources.displayMetrics.density).toInt()
        button.setCompoundDrawablesRelative(icon, null, null, null)
        button.gravity = android.view.Gravity.CENTER_VERTICAL
    }

    private fun showWelcomeScreen() {
        provider?.unbindAll()
        provider = null
        camera = null
        scanningStarted = false
        torchOn = false
        findViewById<View>(R.id.mainContent).visibility = View.GONE
        findViewById<View>(R.id.resultScreen).visibility = View.GONE
        findViewById<View>(R.id.welcomeScreen).visibility = View.VISIBLE
        findViewById<AdView>(R.id.bannerAd).visibility = View.GONE
        findViewById<View>(R.id.scannerAdLabel).visibility = View.GONE
        findViewById<AdView>(R.id.welcomeBannerAd).visibility = if (welcomeBannerLoaded) View.VISIBLE else View.GONE
        findViewById<View>(R.id.welcomeAdLabel).visibility = if (welcomeBannerLoaded) View.VISIBLE else View.GONE
    }

    private fun adaptScannerLayout() {
        val density = resources.displayMetrics.density
        val dp = { value: Int -> (value * density).toInt() }
        val heightDp = resources.configuration.screenHeightDp
        val widthDp = resources.configuration.screenWidthDp
        val compact = heightDp < 700 || widthDp < 360
        val veryCompact = heightDp < 620
        val stage = findViewById<FrameLayout>(R.id.cameraStage)
        stage.layoutParams = stage.layoutParams.apply {
            height = dp(if (veryCompact) 190 else if (compact) 212 else 238)
        }
        val scanButton = findViewById<Button>(R.id.scanAgainButton)
        scanButton.layoutParams = scanButton.layoutParams.apply {
            height = dp(if (compact) 56 else 62)
        }
        val cameraHint = findViewById<TextView>(R.id.cameraMessage)
        cameraHint.textSize = if (widthDp < 340) 10f else 12f
        cameraHint.setPadding(dp(12), dp(7), dp(12), dp(7))
        findViewById<AdView>(R.id.bannerAd).layoutParams =
            findViewById<AdView>(R.id.bannerAd).layoutParams.apply {
                width = dp(300)
                height = dp(250)
            }
        findViewById<View>(R.id.mainContent).requestLayout()
    }

    private fun updateScanArea() {
        val stage = findViewById<FrameLayout>(R.id.cameraStage)
        val container = findViewById<FrameLayout>(R.id.scanPreviewContainer)
        if (stage.width <= 0 || stage.height <= 0) return
        val density = resources.displayMetrics.density
        val dp = { value: Int -> (value * density).toInt() }
        val compact = resources.configuration.screenHeightDp < 700 || resources.configuration.screenWidthDp < 360
        val verticalReserve = dp(if (compact) 84 else 112)
        val availableWidth = (stage.width - dp(24)).coerceAtLeast(dp(112))
        val availableHeight = (stage.height - verticalReserve).coerceAtLeast(dp(112))
        val size = minOf(availableWidth, availableHeight, dp(320))
        container.layoutParams = (container.layoutParams as FrameLayout.LayoutParams).apply {
            width = size
            height = size
            gravity = android.view.Gravity.CENTER
        }
        preview.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        findViewById<View>(R.id.scanFrame).layoutParams = FrameLayout.LayoutParams(
            (size - dp(16)).coerceAtLeast(dp(96)),
            (size - dp(16)).coerceAtLeast(dp(96)),
            android.view.Gravity.CENTER
        )
    }

    private fun toggleLanguage() = setLanguage(!languageMs)

    private fun setLanguage(useMalay: Boolean) {
        languageMs = useMalay
        prefs.edit().putBoolean("language_ms", languageMs).apply()
        applyLanguage()
        Toast.makeText(this, if (languageMs) "Bahasa Melayu" else "English", Toast.LENGTH_SHORT).show()
    }

    private fun t(ms: String, en: String): String = if (languageMs) ms else en

    private fun applyLanguage() {
        // One global language pass for every fixed label in every screen.
        fun label(id: Int, ms: String, en: String) {
            findViewById<TextView>(id)?.text = t(ms, en)
        }
        fun button(id: Int, ms: String, en: String) {
            findViewById<Button>(id)?.apply { text = t(ms, en); isAllCaps = false }
        }
        button(R.id.flashHeaderButton, "BM", "EN")
        button(R.id.startScanButton, "Mula Imbas", "Start Scanning")
        label(R.id.cameraMessage, "Letak QR atau barcode dalam bingkai", "Place QR or barcode inside the frame")
        button(R.id.bottomScanButton, "Imbas", "Scan")
        button(R.id.bottomHistoryButton, "Sejarah", "History")
        button(R.id.bottomSettingsButton, "Tetapan", "Settings")
        button(R.id.bottomMoreButton, "Lain-lain", "More")
        button(R.id.flashButton, if (torchOn) "Flash: Hidup" else "Lampu Suluh", if (torchOn) "Flash: On" else "Flashlight")
        button(R.id.galleryButton, "Galeri", "Gallery")
        button(R.id.scanAgainButton, "Imbas Sekarang", "Scan Now")
        button(R.id.permissionButton, "Benarkan Kamera", "Allow Camera")
        button(R.id.promoButton, "Info", "Info")
        label(R.id.promoTitle, "Naik Taraf ke Pro", "Upgrade to Pro")
        label(R.id.promoSubtitle, "Imbas tanpa had, tanpa iklan", "Unlimited scans, no ads")
        label(R.id.statusText, "Sedia untuk mengimbas", "Ready to scan")
        label(R.id.welcomeSubtitle, "Pengimbas QR & Barcode Pantas", "Fast QR & Barcode Scanner")
        label(R.id.welcomeTagline, "Imbas dengan lebih bijak", "Scan a Smarter World")
        label(R.id.welcomeFeatureTitle, "Satu imbasan, lebih banyak maklumat", "One scan, more information")
        label(R.id.welcomeFeatureDesc, "Kenal pasti kandungan kod dengan mudah", "Understand scanned codes at a glance")
        label(R.id.welcomeLinkLabel, "Pautan", "Links")
        label(R.id.welcomePhoneLabel, "Telefon", "Phone")
        label(R.id.welcomeProductLabel, "Produk", "Products")
        label(R.id.welcomeFooter, "Pantas  •  Mudah  •  Selamat", "Fast  •  Simple  •  Secure")
        label(R.id.welcomeAdLabel, "Iklan", "Ad")
        label(R.id.scannerAdLabel, "Iklan", "Ad")
        label(R.id.resultAdLabel, "Iklan", "Ad")
        label(R.id.resultTitle, "Hasil Imbasan", "Scan Result")
        label(R.id.resultInfoTitle, "Maklumat Kod", "Code Information")
        button(R.id.openButton, "Buka Pautan", "Open Link")
        button(R.id.copyButton, "Salin", "Copy")
        button(R.id.shareButton, "Kongsi", "Share")
        button(R.id.saveHistoryButton, "Simpan ke Sejarah", "Save to History")
        button(R.id.resultScanAgainButton, "Imbas Lagi", "Scan Again")
        findViewById<Button>(R.id.settingsButton)?.contentDescription = t("Buka menu tetapan", "Open settings menu")
        findViewById<Button>(R.id.promoButton)?.contentDescription = t("Maklumat dan naik taraf Pro", "Pro information and upgrade")
        // Refresh content currently visible so switching language never leaves stale text.
        if (::preview.isInitialized && findViewById<View>(R.id.resultScreen).visibility == View.VISIBLE && currentResultValue.isNotBlank()) {
            val format = currentResultFormat
            val value = currentResultValue
            showResult(value, format)
        }
    }

    private var introAdFlowStarted = false
    private var introAdPending = false

    private fun playIntroAnimation() {
        val logo = findViewById<View>(R.id.welcomeLogo)
        val subtitle = findViewById<View>(R.id.welcomeSubtitle)
        val tagline = findViewById<View>(R.id.welcomeTagline)
        val start = findViewById<View>(R.id.startScanButton)
        val feature = findViewById<View>(R.id.welcomeFeatureTitle).parent as View
        listOf(logo, subtitle, tagline, start, feature).forEach { view ->
            view.alpha = 0f
            view.translationY = 18f
        }
        logo.animate().alpha(1f).translationY(0f).setDuration(650L).start()
        subtitle.animate().alpha(1f).translationY(0f).setStartDelay(160L).setDuration(480L).start()
        tagline.animate().alpha(1f).translationY(0f).setStartDelay(280L).setDuration(480L).start()
        start.animate().alpha(1f).translationY(0f).setStartDelay(420L).setDuration(480L).start()
    }

    private fun enterScannerWithAd() {
        if (introAdFlowStarted || isFinishing || isDestroyed) return
        introAdFlowStarted = true
        val readyAd = interstitialAd
        if (readyAd != null) {
            showIntroInterstitial(readyAd)
            return
        }
        introAdPending = true
        loadInterstitial()
        // Never leave the user stuck on the welcome screen if AdMob is slow or unavailable.
        window.decorView.postDelayed({
            if (introAdPending && !isFinishing && !isDestroyed) {
                introAdPending = false
                beginScanning()
            }
        }, 3500L)
    }

    private fun showIntroInterstitial(ad: InterstitialAd) {
        if (!introAdPending && introAdFlowStarted && interstitialAd !== ad) return
        introAdPending = false
        interstitialAd = null
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                beginScanning()
                loadInterstitial()
            }
            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                beginScanning()
                loadInterstitial()
            }
        }
        runCatching { ad.show(this) }
            .onFailure {
                beginScanning()
                loadInterstitial()
            }
    }

    private fun beginScanning() {
        if (isFinishing || isDestroyed) return
        scanningStarted = true
        autoZoomApplied = false
        findViewById<Button>(R.id.startScanButton).isEnabled = true
        findViewById<Button>(R.id.startScanButton).alpha = 1f
        findViewById<View>(R.id.welcomeScreen).visibility = View.GONE
        findViewById<AdView>(R.id.welcomeBannerAd).visibility = View.GONE
        findViewById<View>(R.id.welcomeAdLabel).visibility = View.GONE
        findViewById<View>(R.id.resultScreen).visibility = View.GONE
        findViewById<View>(R.id.mainContent).visibility = View.VISIBLE
        findViewById<AdView>(R.id.bannerAd).visibility = if (scannerBannerLoaded) View.VISIBLE else View.GONE
        findViewById<View>(R.id.scannerAdLabel).visibility = if (scannerBannerLoaded) View.VISIBLE else View.GONE
        findViewById<View>(R.id.nativeAdContainer).visibility = View.GONE
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            permissionButton.visibility = View.GONE
            preview.post { startCamera() }
        } else {
            prefs.edit().putBoolean("asked_camera", true).apply()
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun setupAds() {
        val consentInformation = UserMessagingPlatform.getConsentInformation(this)
        val consentParameters = ConsentRequestParameters.Builder().build()
        android.util.Log.i("QRScannerAds", "Starting UMP consent update")

        // Always respect Google's consent decision; never bypass UMP to force an ad request.
        consentInformation.requestConsentInfoUpdate(
            this,
            consentParameters,
            {
                android.util.Log.i("QRScannerAds", "UMP update success; canRequestAds=${consentInformation.canRequestAds()}")
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(this) { formError ->
                    if (formError != null) {
                        android.util.Log.w("QRScannerAds", "UMP consent form: ${formError.errorCode} ${formError.message}")
                    }
                    val allowed = consentInformation.canRequestAds()
                    android.util.Log.i("QRScannerAds", "UMP form finished; canRequestAds=$allowed")
                    initializeAdsIfAllowed(allowed)
                }
            },
            { formError ->
                android.util.Log.w("QRScannerAds", "UMP update failed: ${formError.errorCode} ${formError.message}; canRequestAds=${consentInformation.canRequestAds()}")
                initializeAdsIfAllowed(consentInformation.canRequestAds())
            }
        )

        // A previous valid consent choice may already allow ads while the refresh runs.
        if (consentInformation.canRequestAds()) {
            android.util.Log.i("QRScannerAds", "Stored consent allows ad requests")
            initializeAdsIfAllowed(true)
        }
    }

    private fun initializeAdsIfAllowed(canRequestAds: Boolean) {
        if (!canRequestAds) {
            android.util.Log.w("QRScannerAds", "Ads not initialized: UMP says ad requests are not allowed yet")
            return
        }
        if (adsInitializationStarted || isFinishing || isDestroyed) return
        adsInitializationStarted = true
        android.util.Log.i("QRScannerAds", "Initializing Google Mobile Ads SDK")
        MobileAds.initialize(this) { status ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                android.util.Log.i("QRScannerAds", "Mobile Ads initialized: $status")
                // Load the welcome banner as soon as consent permits; it fills the reserved launch-screen ad slot.
                requestBanner(findViewById(R.id.welcomeBannerAd), "welcome")
                requestBanner(findViewById(R.id.bannerAd), "scanner")
                loadInterstitial()
                loadAppOpenAd()
                loadNativeAd()
                loadRewardedAd()
            }
        }
    }

    private fun requestBanner(adView: AdView, slot: String) {
        if (isFinishing || isDestroyed || !adsInitializationStarted) return
        android.util.Log.i("QRScannerAds", "Requesting $slot banner")
        runCatching {
            if (slot == "scanner") {
                // Standard MREC placement: 300 x 250 dp below the primary Scan button.
                adView.setAdSize(AdSize.MEDIUM_RECTANGLE)
            } else {
                val metrics = resources.displayMetrics
                val widthDp = ((metrics.widthPixels / metrics.density).toInt() - 20).coerceAtLeast(1)
                adView.setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(this, widthDp))
            }
            adView.loadAd(AdRequest.Builder().build())
        }.onFailure {
            android.util.Log.e("QRScannerAds", "Could not request $slot banner", it)
            retryAdsLater { requestBanner(adView, slot) }
        }
    }

    private fun retryAdsLater(retry: () -> Unit) {
        // Avoid rapid retry loops during outages/no-fill; retry at most once per minute per failure.
        window.decorView.postDelayed({
            if (!isFinishing && !isDestroyed && adsInitializationStarted) retry()
        }, 60000L)
    }

    private fun configureBannerAds() {
        val welcomeBanner = findViewById<AdView>(R.id.welcomeBannerAd)
        val scannerBanner = findViewById<AdView>(R.id.bannerAd)
        welcomeBanner.adListener = object : AdListener() {
            override fun onAdLoaded() {
                welcomeBannerLoaded = true
                android.util.Log.i("QRScannerAds", "Welcome banner loaded successfully")
                val visible = findViewById<View>(R.id.welcomeScreen).visibility == View.VISIBLE
                welcomeBanner.visibility = if (visible) View.VISIBLE else View.GONE
                findViewById<View>(R.id.welcomeAdLabel).visibility = if (visible) View.VISIBLE else View.GONE
                findViewById<View>(R.id.welcomeScreen).setPadding(0, 0, 0, if (visible) (90 * resources.displayMetrics.density).toInt() else (12 * resources.displayMetrics.density).toInt())
            }
            override fun onAdFailedToLoad(error: LoadAdError) {
                welcomeBannerLoaded = false
                welcomeBanner.visibility = View.GONE
                findViewById<View>(R.id.welcomeAdLabel).visibility = View.GONE
                findViewById<View>(R.id.welcomeScreen).setPadding(0, 0, 0, (12 * resources.displayMetrics.density).toInt())
                android.util.Log.w("QRScannerAds", "Welcome banner failed: code=" + error.code + ", domain=" + error.domain + ", message=" + error.message)
                retryAdsLater { requestBanner(welcomeBanner, "welcome") }
            }
        }
        scannerBanner.adListener = object : AdListener() {
            override fun onAdLoaded() {
                scannerBannerLoaded = true
                android.util.Log.i("QRScannerAds", "Scanner banner loaded successfully")
                val visible = findViewById<View>(R.id.mainContent).visibility == View.VISIBLE
                scannerBanner.visibility = if (visible) View.VISIBLE else View.GONE
                findViewById<View>(R.id.scannerAdLabel).visibility = if (visible) View.VISIBLE else View.GONE
            }
            override fun onAdFailedToLoad(error: LoadAdError) {
                scannerBannerLoaded = false
                scannerBanner.visibility = View.GONE
                findViewById<View>(R.id.scannerAdLabel).visibility = View.GONE
                android.util.Log.w("QRScannerAds", "Scanner banner failed: code=${error.code}, domain=${error.domain}, message=${error.message}, response=${error.responseInfo}")
                retryAdsLater { requestBanner(scannerBanner, "scanner") }
            }
        }

    }

    private fun loadNativeAd() {
        runCatching {
            val adView = findViewById<NativeAdView>(R.id.nativeAdView)
            val loader = AdLoader.Builder(this, AdMobIds.NATIVE)
                .forNativeAd { ad: NativeAd ->
                    if (isFinishing || isDestroyed) {
                        ad.destroy()
                        return@forNativeAd
                    }
                    adView.mediaView = adView.findViewById(R.id.nativeAdMedia)
                    adView.headlineView = adView.findViewById(R.id.nativeAdHeadline)
                    adView.setIconView(adView.findViewById(R.id.nativeAdIcon))
                    adView.setAdvertiserView(adView.findViewById(R.id.nativeAdAdvertiser))
                    adView.setBodyView(adView.findViewById(R.id.nativeAdBody))
                    adView.setCallToActionView(adView.findViewById(R.id.nativeAdCallToAction))

                    (adView.headlineView as TextView).text = ad.headline
                    val icon = adView.findViewById<ImageView>(R.id.nativeAdIcon)
                    if (ad.icon?.drawable != null) { icon.setImageDrawable(ad.icon?.drawable); icon.visibility = View.VISIBLE } else icon.visibility = View.GONE
                    val advertiser = adView.findViewById<TextView>(R.id.nativeAdAdvertiser)
                    if (ad.advertiser.isNullOrBlank()) { advertiser.visibility = View.GONE } else { advertiser.visibility = View.VISIBLE; advertiser.text = ad.advertiser }

                    val body = adView.findViewById<TextView>(R.id.nativeAdBody)
                    if (ad.body.isNullOrBlank()) {
                        body.visibility = View.GONE
                    } else {
                        body.visibility = View.VISIBLE
                        body.text = ad.body
                    }

                    val cta = adView.findViewById<Button>(R.id.nativeAdCallToAction)
                    if (ad.callToAction.isNullOrBlank()) {
                        cta.visibility = View.GONE
                    } else {
                        cta.visibility = View.VISIBLE
                        cta.text = ad.callToAction
                    }

                    adView.setNativeAd(ad)
                    nativeAdLoaded = true
                    // Only reserve space for a native ad after a real ad has loaded.
                    val resultScreen = findViewById<View>(R.id.resultScreen)
                    findViewById<View>(R.id.nativeAdContainer).visibility =
                        if (resultScreen.visibility == View.VISIBLE) View.VISIBLE else View.GONE
                }
                .withNativeAdOptions(
                    NativeAdOptions.Builder()
                        .setMediaAspectRatio(NativeAdOptions.NATIVE_MEDIA_ASPECT_RATIO_LANDSCAPE)
                        .build()
                )
                .withAdListener(object : AdListener() {
                    override fun onAdFailedToLoad(error: LoadAdError) {
                        nativeAdLoaded = false
                        findViewById<View>(R.id.nativeAdContainer).visibility = View.GONE
                        android.util.Log.w("QRScannerAds", "Native ad failed: ${error.code} ${error.message}")
                        retryAdsLater { loadNativeAd() }
                    }
                })
                .build()
            loader.loadAd(AdRequest.Builder().build())
        }.onFailure {
            android.util.Log.e("QRScannerAds", "Native ad request error", it)
            retryAdsLater { loadNativeAd() }
        }
    }

    private fun loadInterstitial() {
        if (isFinishing || isDestroyed || !adsInitializationStarted || interstitialAd != null) return
        runCatching {
            InterstitialAd.load(this, AdMobIds.INTERSTITIAL, AdRequest.Builder().build(),
                object : InterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        interstitialAd = ad
                        android.util.Log.i("QRScannerAds", "Interstitial loaded successfully")
                        if (introAdPending && !isFinishing && !isDestroyed) showIntroInterstitial(ad)
                    }
                    override fun onAdFailedToLoad(e: LoadAdError) {
                        interstitialAd = null
                        android.util.Log.e("QRScannerAds", "Interstitial failed: code=${e.code}, domain=${e.domain}, message=${e.message}, response=${e.responseInfo}")
                        if (introAdPending) {
                            introAdPending = false
                            beginScanning()
                        }
                        retryAdsLater { loadInterstitial() }
                    }
                })
        }.onFailure {
            android.util.Log.e("QRScannerAds", "Interstitial request threw an exception", it)
            retryAdsLater { loadInterstitial() }
        }
    }

    private fun loadAppOpenAd() {
        if (appOpenLoading || appOpenAd != null) return
        appOpenLoading = true
        runCatching {
            AppOpenAd.load(this, AdMobIds.APP_OPEN, AdRequest.Builder().build(),
                object : AppOpenAd.AppOpenAdLoadCallback() {
                    override fun onAdLoaded(ad: AppOpenAd) { appOpenLoading = false; appOpenAd = ad }
                    override fun onAdFailedToLoad(e: LoadAdError) {
                        appOpenLoading = false
                        appOpenAd = null
                        android.util.Log.w("QRScannerAds", "App-open failed: ${e.code} ${e.message}")
                        retryAdsLater { loadAppOpenAd() }
                    }
                })
        }.onFailure { appOpenLoading = false }
    }

    private fun showAppOpenIfReady() {
        val now = System.currentTimeMillis()
        if (firstLaunch || appOpenShowing || isFinishing || isDestroyed) return
        if (appOpenReturnCount < 1) return

        // Keep app-open ads occasional: no more than three per local day and
        // never sooner than 30 seconds after the previous display.
        val dayKey = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now))
        if (prefs.getString("app_open_day", "") != dayKey) {
            prefs.edit().putString("app_open_day", dayKey).putInt("app_open_shown_today", 0).apply()
        }
        if (prefs.getInt("app_open_shown_today", 0) >= 3) return
        if (now - lastAppOpenShownAt < 30000L) return
        if (backgroundAt <= 0L || now - backgroundAt < 30000L) return

        val ad = appOpenAd ?: return
        appOpenShowing = true
        lastAppOpenShownAt = now
        prefs.edit()
            .putLong("last_app_open_shown_at", now)
            .putInt("app_open_shown_today", prefs.getInt("app_open_shown_today", 0) + 1)
            .apply()
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() { appOpenAd = null; appOpenShowing = false; loadAppOpenAd() }
            override fun onAdFailedToShowFullScreenContent(e: AdError) { appOpenAd = null; appOpenShowing = false; loadAppOpenAd() }
        }
        runCatching { ad.show(this) }.onFailure { appOpenAd = null; appOpenShowing = false; loadAppOpenAd() }
    }

    private fun startCamera() {
        if (isFinishing || isDestroyed) return
        if (!::preview.isInitialized) return
        locked = false
        scanAgainButton.visibility = View.GONE
        cameraMessage.text = t("Letak QR atau barcode dalam bingkai", "Place a QR code or barcode inside the frame")
        statusText.text = t("Kamera aktif — sedang mengimbas", "Camera active — scanning")
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@addListener
                val p = future.get()
                provider = p
                val previewUseCase = Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                autoZoomApplied = false
                analysis.setAnalyzer(executor) { proxy ->
                    if (locked || isFinishing || isDestroyed) { runCatching { proxy.close() }; return@setAnalyzer }
                    val image = proxy.image
                    if (image == null) { proxy.close(); return@setAnalyzer }
                    val input = runCatching { InputImage.fromMediaImage(image, proxy.imageInfo.rotationDegrees) }.getOrNull()
                    if (input == null) { proxy.close(); return@setAnalyzer }
                    scanner.process(input)
                        .addOnSuccessListener { codes ->
                            val candidate = codes.firstOrNull { it.boundingBox != null || !it.rawValue.isNullOrBlank() }
                                ?: return@addOnSuccessListener
                            if (locked || isFinishing || isDestroyed) return@addOnSuccessListener
                            val bounds = candidate.boundingBox
                            // If ML Kit sees a small/soft code but cannot decode it yet, zoom once and let the next frames retry.
                            if (candidate.rawValue.isNullOrBlank()) {
                                if (!autoZoomApplied && bounds != null && input.width > 0 && input.height > 0) {
                                    val areaRatio = (bounds.width().toFloat() * bounds.height().toFloat()) /
                                        (input.width.toFloat() * input.height.toFloat())
                                    if (areaRatio in 0.0001f..0.045f) {
                                        val zoomState = camera?.cameraInfo?.zoomState?.value
                                        val targetZoom = minOf(2.0f, zoomState?.maxZoomRatio ?: 1f)
                                        if (targetZoom > 1.05f) {
                                            autoZoomApplied = true
                                            camera?.cameraControl?.setZoomRatio(targetZoom)
                                        }
                                    }
                                }
                                runOnUiThread {
                                    runCatching {
                                        val point = preview.meteringPointFactory.createPoint(preview.width / 2f, preview.height / 2f)
                                        val action = FocusMeteringAction.Builder(point)
                                            .setAutoCancelDuration(2, java.util.concurrent.TimeUnit.SECONDS).build()
                                        camera?.cameraControl?.startFocusAndMetering(action)
                                    }
                                }
                                return@addOnSuccessListener
                            }
                            locked = true
                            val value = candidate.rawValue.orEmpty()
                            val format = formatName(candidate.format)
                            if (isFinishing || isDestroyed) {
                                locked = false
                                return@addOnSuccessListener
                            }
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                                    showScanResult(value, format)
                                } else {
                                    locked = false
                                }
                            }
                        }
                        .addOnCompleteListener { runCatching { proxy.close() } }
                }

                p.unbindAll()
                val selector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                camera = p.bindToLifecycle(this, selector, previewUseCase, analysis)
            } catch (e: Exception) {
                permissionButton.visibility = View.VISIBLE
                statusText.text = t("Kamera gagal dimulakan.", "Unable to start camera.")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun showScanResult(value: String, format: String) {
        if (isFinishing || isDestroyed) return
        runCatching {
            provider?.unbindAll()
            provider = null
            camera = null
            if (saveHistoryEnabled) saveHistory(value, format)
            scanCount++
            scansSinceInterstitial++
            prefs.edit()
                .putInt("scan_count", scanCount)
                .putInt("scans_since_interstitial", scansSinceInterstitial)
                .apply()
            feedback()
            statusText.text = t("Scan berjaya: $format", "Scan successful: $format")
            cameraMessage.text = t("QR/barcode ditemui", "QR/barcode found")
            showResult(value, format)
            // Show a full-screen interstitial only after every fifth completed scan;
            // the result screen is already ready underneath it.
            window.decorView.postDelayed({ maybeShowInterstitial() }, 700L)
        }.onFailure {
            locked = false
            statusText.text = "Keputusan scan tidak dapat dipaparkan."
            Toast.makeText(this, "Keputusan scan tidak dapat dipaparkan.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun feedback() {
        if (soundEnabled) runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 100)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 180)
            window.decorView.postDelayed({ runCatching { tone.release() } }, 220)
        }
        if (vibrationEnabled) runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                val manager = getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager
                val vibrator = manager.defaultVibrator
                if (vibrator.hasVibrator()) {
                    vibrator.vibrate(
                        VibrationEffect.createOneShot(140L, VibrationEffect.DEFAULT_AMPLITUDE)
                    )
                }
            } else {
                @Suppress("DEPRECATION")
                val vibrator = getSystemService(VIBRATOR_SERVICE) as Vibrator
                if (vibrator.hasVibrator()) {
                    if (Build.VERSION.SDK_INT >= 26) {
                        vibrator.vibrate(VibrationEffect.createOneShot(140L, VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        vibrator.vibrate(140L)
                    }
                }
            }
        }
    }

    private fun scanImage(uri: Uri) {
        if (isFinishing || isDestroyed) return
        runCatching { provider?.unbindAll(); provider = null; camera = null }.onFailure { }
        statusText.text = "Mengimbas gambar..."
        val input = runCatching { InputImage.fromFilePath(this, uri) }.getOrNull()
        if (input == null) {
            statusText.text = t("Gambar tidak dapat dibuka.", "Unable to open image.")
            Toast.makeText(this, t("Gambar tidak dapat dibuka.", "Unable to open image."), Toast.LENGTH_SHORT).show()
            resumeCameraAfterGalleryFailure()
            return
        }
        scanner.process(input)
            .addOnSuccessListener { codes ->
                val first = codes.firstOrNull { !it.rawValue.isNullOrBlank() }
                if (first == null) {
                    statusText.text = t("Tiada QR/barcode ditemui.", "No QR/barcode found.")
                    Toast.makeText(this, t("Tiada QR/barcode ditemui dalam gambar.", "No QR/barcode found in image."), Toast.LENGTH_SHORT).show()
                    resumeCameraAfterGalleryFailure()
                } else {
                    runOnUiThread { showScanResult(first.rawValue.orEmpty(), formatName(first.format)) }
                }
            }
            .addOnFailureListener {
                statusText.text = t("Gagal mengimbas gambar.", "Failed to scan image.")
                Toast.makeText(this, t("Gambar tidak dapat diimbas.", "Unable to scan image."), Toast.LENGTH_SHORT).show()
                resumeCameraAfterGalleryFailure()
            }
    }

    private fun resumeCameraAfterGalleryFailure() {
        if (!autoScanEnabled || !scanningStarted || isFinishing || isDestroyed) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        preview.post { if (!isFinishing && !isDestroyed) startCamera() }
    }


    private data class EmvQrData(
        val fields: Map<String, String>,
        val merchantAccount: String
    ) {
        val merchantName: String? get() = fields["59"]?.trim()?.takeIf { it.isNotBlank() }
        val merchantCity: String? get() = fields["60"]?.trim()?.takeIf { it.isNotBlank() }
        val country: String? get() = fields["58"]?.trim()
        val currency: String? get() = fields["53"]?.trim()
        val amount: String? get() = fields["54"]?.trim()?.takeIf { it.isNotBlank() }
        val currencyLabel: String? get() = when (currency) { "458" -> "MYR"; else -> currency }
        val isMalaysiaPaymentQr: Boolean
            get() = country.equals("MY", true) && currency == "458" &&
                merchantName != null && merchantAccount.isNotBlank()
        val isDuitNow: Boolean
            get() = isMalaysiaPaymentQr &&
                (merchantAccount.contains("A0000006150001", true) ||
                 merchantAccount.contains("0000006150001", true))
    }

    private fun parseEmvFields(payload: String): Map<String, String> {
        val fields = linkedMapOf<String, String>()
        var index = 0
        while (index + 4 <= payload.length) {
            val tag = payload.substring(index, index + 2)
            val lengthText = payload.substring(index + 2, index + 4)
            if (!tag.all { it.isDigit() } || !lengthText.all { it.isDigit() }) break
            val length = lengthText.toIntOrNull() ?: break
            val valueStart = index + 4
            val valueEnd = valueStart + length
            if (length < 0 || valueEnd > payload.length) break
            fields[tag] = payload.substring(valueStart, valueEnd)
            index = valueEnd
        }
        return fields
    }

    private fun parseEmvQr(payload: String): EmvQrData? {
        val fields = parseEmvFields(payload.trim())
        if (fields.isEmpty() || fields["00"] != "01") return null
        val accountTemplates = fields.filterKeys { it in "26".."51" }.values
        val accountData = accountTemplates.joinToString("")
        return EmvQrData(fields, accountData)
    }

    private fun showResult(value: String, format: String) {
        if (isFinishing || isDestroyed) return

        findViewById<View>(R.id.mainContent).visibility = View.GONE
        findViewById<View>(R.id.welcomeScreen).visibility = View.GONE
        findViewById<View>(R.id.resultScreen).visibility = View.VISIBLE
        findViewById<Button>(R.id.saveHistoryButton).visibility = if (saveHistoryEnabled) View.GONE else View.VISIBLE
        findViewById<View>(R.id.resultAdLabel).visibility = View.GONE
        findViewById<View>(R.id.nativeAdContainer).visibility = if (nativeAdLoaded) View.VISIBLE else View.GONE // Show only after a native ad has actually loaded.
        findViewById<AdView>(R.id.resultBannerAd).visibility = View.GONE
        findViewById<AdView>(R.id.bannerAd).visibility = View.GONE

        currentResultValue = value
        currentResultFormat = format
        val resultText = findViewById<TextView>(R.id.resultText)
        val resultType = findViewById<TextView>(R.id.resultType)
        val resultInfo = findViewById<TextView>(R.id.resultInfo)
        val open = findViewById<Button>(R.id.openButton)

        val lower = value.trim().lowercase(Locale.ROOT)
        val isEmail = lower.startsWith("mailto:") || Regex("[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}", RegexOption.IGNORE_CASE).containsMatchIn(value)
        val isPhone = lower.startsWith("tel:") || Regex("^\\+?[0-9() .-]{7,}$").matches(value.trim())
        val isSms = lower.startsWith("smsto:") || lower.startsWith("sms:")
        val isDownload = isWebUrl(value) && Regex("\\.(apk|zip|pdf|docx?|xlsx?|pptx?|jpg|png|mp4)(?:[?#].*)?$", RegexOption.IGNORE_CASE).containsMatchIn(value)
        val isVcard = lower.startsWith("begin:vcard")
        val isCalendar = lower.startsWith("begin:vevent")
        val emvQr = if (format == "QR_CODE") parseEmvQr(value) else null
        val isDuitNow = emvQr?.isDuitNow == true
        val isMalaysiaPaymentQr = emvQr?.isMalaysiaPaymentQr == true
        val contentType = when {
            isDuitNow -> t("DuitNow QR • Maklumat peniaga", "DuitNow QR • Merchant details")
            isMalaysiaPaymentQr -> t("QR Pembayaran Malaysia", "Malaysia payment QR")
            isDownload -> t("Pautan muat turun", "Download link")
            isWebUrl(value) -> t("Pautan laman web", "Website link")
            isEmail -> t("Alamat e-mel", "Email address")
            isPhone -> t("Nombor telefon", "Phone number")
            isSms -> t("Mesej SMS", "SMS message")
            lower.startsWith("wifi:") -> t("Maklumat Wi-Fi", "Wi-Fi credentials")
            lower.startsWith("geo:") -> t("Lokasi / koordinat", "Location / coordinates")
            isVcard -> t("Kad kenalan", "Contact card")
            isCalendar -> t("Acara kalendar", "Calendar event")
            format == "EAN_13" || format == "EAN_8" || format.startsWith("UPC") -> t("Kod produk / barcode runcit", "Retail product barcode")
            format == "CODE_128" || format == "CODE_39" || format == "ITF" || format == "CODABAR" -> t("Barcode nombor / inventori", "Number / inventory barcode")
            else -> t("Teks atau data biasa", "Plain text or data")
        }
        val explanation = when {
            isDuitNow -> t("Maklumat QR pembayaran Malaysia dikenal pasti. Semak nama peniaga dan amaun sebelum membuat bayaran. Imbasan ini tidak membuat bayaran.", "Malaysia payment QR data detected. Verify the merchant and amount before paying. Scanning does not make a payment.")
            isMalaysiaPaymentQr -> t("Format QR pembayaran Malaysia dikesan, tetapi rangkaian DuitNow tidak dapat disahkan sepenuhnya.", "A Malaysian payment QR format was detected, but the DuitNow network could not be fully verified.")
            isDownload -> t("Pautan ini mungkin memuat turun fail. Semak sumber sebelum memuat turun.", "This link may download a file. Verify the source before downloading.")
            isWebUrl(value) -> t("Membuka laman web dalam pelayar. Pastikan alamat dipercayai.", "Opens a website in your browser. Check that the address is trusted.")
            isEmail -> t("Alamat untuk menghantar e-mel.", "An address used to send an email.")
            isPhone -> t("Nombor yang boleh dihubungi melalui aplikasi telefon.", "A number you can call using your phone app.")
            isSms -> t("Mengandungi nombor penerima atau teks mesej SMS.", "Contains an SMS recipient number or message.")
            lower.startsWith("wifi:") -> t("Mengandungi nama rangkaian dan mungkin kata laluan Wi-Fi. Jangan kongsi jika sulit.", "Contains a network name and possibly a Wi-Fi password. Keep it private.")
            lower.startsWith("geo:") -> t("Menyimpan koordinat atau lokasi peta.", "Stores map coordinates or a location.")
            isVcard -> t("Mengandungi maklumat untuk menyimpan kenalan.", "Contains details for saving a contact.")
            isCalendar -> t("Mengandungi butiran acara kalendar.", "Contains calendar event details.")
            format == "EAN_13" || format == "EAN_8" || format.startsWith("UPC") -> t("Biasanya digunakan untuk mengenal pasti produk di kedai. Nama produk mungkin memerlukan pangkalan data.", "Usually identifies retail products. A product name may require a product database.")
            format == "QR_CODE" -> t("Kod QR boleh menyimpan pautan, teks, kenalan, Wi-Fi dan pelbagai data.", "A QR code can store links, text, contacts, Wi-Fi and other data.")
            else -> t("Kod ini menyimpan nombor atau teks; maksud khusus bergantung pada sistem yang menggunakannya.", "This code stores a number or text; its exact meaning depends on the system using it.")
        }
        val scannedAt = SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.getDefault()).format(Date())
        resultText.text = if (isDuitNow || isMalaysiaPaymentQr) {
            buildString {
                append(emvQr?.merchantName ?: t("Nama peniaga tidak tersedia", "Merchant name unavailable"))
                emvQr?.amount?.let { append("\\n").append(t("Amaun: ", "Amount: ")).append(it).append(" ").append(emvQr.currencyLabel ?: "") }
                emvQr?.merchantCity?.let { append("\\n").append(it) }
            }
        } else value
        resultType.text = contentType
        resultInfo.text = if (isDuitNow || isMalaysiaPaymentQr) {
            buildString {
                append(t("Format kod: ", "Code format: ")).append(format)
                emvQr?.merchantName?.let { append("\\n").append(t("Peniaga: ", "Merchant: ")).append(it) }
                emvQr?.merchantCity?.let { append("\\n").append(t("Bandar: ", "City: ")).append(it) }
                emvQr?.amount?.let { append("\\n").append(t("Amaun: ", "Amount: ")).append(it).append(" ").append(emvQr.currency ?: "") }
                append("\\n").append(t("Negara: Malaysia", "Country: Malaysia"))
                append("\\n").append(explanation)
                append("\\n").append(t("Diimbas: ", "Scanned: ")).append(scannedAt)
            }
        } else t("Format kod: $format\\nMaksud: $explanation\\nDiimbas: $scannedAt", "Code format: $format\\nWhat it means: $explanation\\nScanned: $scannedAt")
        open.text = when {
            isDownload -> t("Semak pautan muat turun", "Review download link")
            isWebUrl(value) -> t("Buka pautan", "Open link")
            isPhone -> t("Hubungi nombor", "Call number")
            isEmail -> t("Hantar e-mel", "Send email")
            isSms -> t("Hantar SMS", "Send SMS")
            lower.startsWith("geo:") -> t("Buka lokasi", "Open location")
            lower.startsWith("wifi:") -> t("Salin maklumat Wi-Fi", "Copy Wi-Fi details")
            isVcard -> t("Simpan kenalan", "Save contact")
            isCalendar -> t("Tambah ke kalendar", "Add to calendar")
            else -> t("Tiada tindakan tersedia", "No action available")
        }
        open.isEnabled = !isDuitNow && !isMalaysiaPaymentQr && (isWebUrl(value) || isPhone || isEmail || isSms || lower.startsWith("geo:") || lower.startsWith("wifi:") || isVcard || isCalendar)
        open.alpha = if (open.isEnabled) 1f else .45f

        open.setOnClickListener {
            val action = when {
                isWebUrl(value) -> Intent(Intent.ACTION_VIEW, Uri.parse(value))
                isPhone -> Intent(Intent.ACTION_DIAL, Uri.parse(if (lower.startsWith("tel:")) value else "tel:$value"))
                isEmail -> Intent(Intent.ACTION_SENDTO, Uri.parse(if (lower.startsWith("mailto:")) value else "mailto:$value"))
                isSms -> Intent(Intent.ACTION_SENDTO, Uri.parse(value.replaceFirst(Regex("^sms:"), "smsto:")))
                lower.startsWith("geo:") -> Intent(Intent.ACTION_VIEW, Uri.parse(value))
                isVcard -> contactInsertIntent(value)
                isCalendar -> calendarInsertIntent(value)
                else -> null
            }
            if (lower.startsWith("wifi:")) {
                runCatching {
                    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("Wi-Fi QR", value))
                    Toast.makeText(this, t("Maklumat Wi-Fi disalin. Buka Tetapan Wi-Fi untuk sambung.", "Wi-Fi details copied. Open Wi-Fi Settings to connect."), Toast.LENGTH_LONG).show()
                }
            } else if (action != null) runCatching { startActivity(action) }
                .onFailure { Toast.makeText(this, t("Tiada aplikasi sesuai atau tindakan tidak dapat dibuka.", "No compatible app found or action could not be opened."), Toast.LENGTH_SHORT).show() }
        }

        findViewById<Button>(R.id.copyButton).setOnClickListener {
            runCatching {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("QR result", value))
                Toast.makeText(this, t("Keputusan disalin.", "Result copied."), Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.shareButton).setOnClickListener {
            runCatching {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, value)
                }, t("Kongsi keputusan scan", "Share scan result")))
            }
        }
        findViewById<Button>(R.id.resultTopShareButton).setOnClickListener {
            findViewById<Button>(R.id.shareButton).performClick()
        }

        if (autoOpenEnabled && isWebUrl(value))
            window.decorView.postDelayed({
                if (!isFinishing && !isDestroyed && findViewById<View>(R.id.resultScreen).visibility == View.VISIBLE) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value))) }
                }
            }, 350)

    }

    private fun contactInsertIntent(vcard: String): Intent {
        fun field(key: String): String? = Regex("(?im)^${Regex.escape(key)}(?:;[^:]*)?:(.*)$")
            .find(vcard)?.groupValues?.getOrNull(1)?.trim()
            ?.replace("\\n", " ")?.takeIf { it.isNotBlank() }
        return Intent(android.provider.ContactsContract.Intents.Insert.ACTION).apply {
            type = android.provider.ContactsContract.RawContacts.CONTENT_TYPE
            field("FN")?.let { putExtra(android.provider.ContactsContract.Intents.Insert.NAME, it) }
            field("N")?.let { if (!hasExtra(android.provider.ContactsContract.Intents.Insert.NAME)) putExtra(android.provider.ContactsContract.Intents.Insert.NAME, it.replace(";", " ").trim()) }
            field("TEL")?.let { putExtra(android.provider.ContactsContract.Intents.Insert.PHONE, it) }
            field("EMAIL")?.let { putExtra(android.provider.ContactsContract.Intents.Insert.EMAIL, it) }
        }
    }

    private fun calendarInsertIntent(event: String): Intent {
        fun field(key: String): String? = Regex("(?im)^${Regex.escape(key)}(?:;[^:]*)?:(.*)$")
            .find(event)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
        return Intent(Intent.ACTION_INSERT).apply {
            data = android.provider.CalendarContract.Events.CONTENT_URI
            field("SUMMARY")?.let { putExtra(android.provider.CalendarContract.Events.TITLE, it) }
            field("DESCRIPTION")?.let { putExtra(android.provider.CalendarContract.Events.DESCRIPTION, it) }
            field("LOCATION")?.let { putExtra(android.provider.CalendarContract.Events.EVENT_LOCATION, it) }
        }
    }

    private fun maybeShowInterstitial() {
        if (scansSinceInterstitial < 5 || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        // Trigger on every fifth completed scan; do not suppress it with a time cooldown.

        if (freeScanCredits > 0) {
            freeScanCredits--
            scansSinceInterstitial = 0
            prefs.edit()
                .putInt("free_scan_credits", freeScanCredits)
                .putInt("scans_since_interstitial", scansSinceInterstitial)
                .apply()
            return
        }

        val ad = interstitialAd
        if (ad == null) {
            android.util.Log.i("QRScannerAds", "Five-scan threshold reached but interstitial is not ready; requesting another load")
            loadInterstitial()
            return
        }
        interstitialAd = null
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() { loadInterstitial() }
            override fun onAdFailedToShowFullScreenContent(error: AdError) { loadInterstitial() }
        }
        runCatching {
            ad.show(this)
            scansSinceInterstitial = 0
            prefs.edit().putInt("scans_since_interstitial", scansSinceInterstitial).putLong("last_interstitial_at", System.currentTimeMillis()).apply()
        }.onFailure {
            interstitialAd = null
            loadInterstitial()
        }
    }

    private fun loadRewardedAd() {
        if (rewardedLoading || rewardedAd != null) return
        rewardedLoading = true
        runCatching {
            RewardedAd.load(
                this,
                AdMobIds.REWARDED,
                AdRequest.Builder().build(),
                object : RewardedAdLoadCallback() {
                    override fun onAdLoaded(ad: RewardedAd) {
                        rewardedLoading = false
                        rewardedAd = ad
                        android.util.Log.i("QRScannerAds", "Rewarded ad loaded successfully")
                        if (pendingRewardedShow && !isFinishing && !isDestroyed) {
                            pendingRewardedShow = false
                            window.decorView.post { showRewardedAd() }
                        }
                    }
                    override fun onAdFailedToLoad(error: LoadAdError) {
                        rewardedLoading = false
                        rewardedAd = null
                        android.util.Log.w("QRScannerAds", "Rewarded failed: ${error.code} ${error.message}")
                        if (pendingRewardedShow) {
                            pendingRewardedShow = false
                            Toast.makeText(this@MainActivity, t("Iklan belum tersedia. Cuba lagi sebentar nanti.", "Ad isn't available yet. Please try again shortly."), Toast.LENGTH_LONG).show()
                        }
                        retryAdsLater { loadRewardedAd() }
                    }
                }
            )
        }.onFailure {
            rewardedLoading = false
            rewardedAd = null
        }
    }

    private fun showRewardedAd() {
        val ad = rewardedAd
        if (ad == null) {
            pendingRewardedShow = true
            if (!rewardedLoading) {
                loadRewardedAd()
                Toast.makeText(this, t("Sedang menyediakan iklan. Tunggu sebentar…", "Loading a rewarded ad. Please wait…"), Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, t("Iklan sedang dimuatkan. Tunggu sebentar…", "Ad is loading. Please wait…"), Toast.LENGTH_SHORT).show()
            }
            return
        }
        rewardedAd = null
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                loadRewardedAd()
            }
            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                loadRewardedAd()
            }
        }
        runCatching {
            ad.show(this) { _: RewardItem ->
                freeScanCredits += 1
                prefs.edit().putInt("free_scan_credits", freeScanCredits).apply()
                Toast.makeText(
                    this,
                    t("Ganjaran diterima: 1 iklan interstitial seterusnya dilangkau. Baki: $freeScanCredits", "Reward received: next interstitial skipped. Balance: $freeScanCredits"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }.onFailure {
            loadRewardedAd()
        }
    }

    private fun setCameraZoom(level: Float) {
        camera?.cameraControl?.setZoomRatio(level)
    }

    private fun toggleFlash() {
        val c = camera ?: return Toast.makeText(this, t("Mula kamera dahulu.", "Start the camera first."), Toast.LENGTH_SHORT).show()
        if (!c.cameraInfo.hasFlashUnit()) return Toast.makeText(this, t("Telefon ini tiada flashlight kamera.", "This phone has no camera flash."), Toast.LENGTH_SHORT).show()
        torchOn = !torchOn
        runCatching { c.cameraControl.enableTorch(torchOn) }
        findViewById<Button>(R.id.flashButton).text = if (torchOn) "Flash ON" else t("Lampu Suluh", "Flashlight")
    }

    private fun showQuickMenu() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 16, 18, 16)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_aurora)
        }
        val brand = TextView(this).apply {
            text = "QR Scanner"
            textSize = 25f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(4, 8, 4, 18)
        }
        panel.addView(brand)
        fun menuRow(title: String, subtitle: String, action: () -> Unit, accent: Boolean = false) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@MainActivity, if (accent) R.drawable.bg_primary else R.drawable.bg_glass)
                setPadding(16, 13, 16, 13)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, 9) }
                setOnClickListener { action() }
            }
            row.addView(TextView(this).apply {
                text = title
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            })
            row.addView(TextView(this).apply {
                text = subtitle
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                setPadding(0, 3, 0, 0)
            })
            panel.addView(row)
        }
        lateinit var dialog: AlertDialog
        menuRow(t("Utama / Home", "Home"), t("Kembali ke pengimbas QR", "Return to the scanner"), { dialog.dismiss(); maybeShowInterstitial(); beginScanning() })
        menuRow(t("Sejarah / History", "Scan History"), t("Lihat kod yang pernah diimbas", "View previously scanned codes"), { dialog.dismiss(); showHistory() })
        menuRow(t("Tetapan / Settings", "Settings"), t("Bahasa, bunyi, getaran dan pilihan kamera", "Language, sound, vibration and camera options"), { dialog.dismiss(); showSettings() })
        menuRow(t("Naik Taraf Pro", "Upgrade to Pro"), t("Imbas tanpa had dan pengalaman tanpa iklan", "Unlimited scans and an ad-free experience"), { dialog.dismiss(); showProPage() }, true)
        menuRow(t("Bantuan / Help", "Help"), t("Galeri, kamera dan bantuan imbasan", "Gallery, camera and scan help"), { dialog.dismiss(); showMoreMenu() })
        menuRow(t("Privasi / Privacy", "Privacy"), t("Cara data dan iklan dikendalikan", "How data and ads are handled"), { dialog.dismiss(); openPolicyUrl("https://github.com/EarnPlayApps/QR-Scanner/blob/main/PRIVACY_POLICY.md") })
        menuRow(t("Terma Penggunaan", "Terms of Use"), t("Syarat penggunaan aplikasi", "App usage terms"), { dialog.dismiss(); openPolicyUrl("https://github.com/EarnPlayApps/QR-Scanner/blob/main/TERMS_OF_USE.md") })
        menuRow(t("Tentang Aplikasi", "About App"), t("QR Scanner • EarnPlayApps", "QR Scanner • EarnPlayApps"), { dialog.dismiss(); showAboutPage() })
        val scroll = ScrollView(this).apply { addView(panel) }
        dialog = AlertDialog.Builder(this)
            .setTitle(t("Menu QR Scanner", "QR Scanner Menu"))
            .setView(scroll)
            .setNegativeButton(t("Tutup", "Close"), null)
            .create()
        dialog.show()
        applyDialogActionIcons(dialog)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun showMoreMenu() {
        val choices = arrayOf(
            t("Pilih gambar dari galeri", "Choose image from Gallery"),
            t("Lampu suluh", "Flashlight"),
            t("Kamera depan / belakang", "Front / rear camera"),
            t("Tonton iklan untuk langkau 1 iklan penuh skrin", "Watch an ad to skip 1 full-screen ad"),
            t("Imbas semula", "Scan again")
        )
        AlertDialog.Builder(this)
            .setTitle(t("Lain-lain", "More"))
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> pickImage.launch("image/*")
                    1 -> toggleFlash()
                    2 -> {
                        val cameraChoices = arrayOf(t("Kamera belakang", "Rear camera"), t("Kamera depan", "Front camera"))
                        AlertDialog.Builder(this)
                            .setTitle(t("Pilih Kamera", "Choose Camera"))
                            .setSingleChoiceItems(cameraChoices, if (useFrontCamera) 1 else 0) { dialog, selected ->
                                useFrontCamera = selected == 1
                                saveSettings()
                                if (scanningStarted && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
                                dialog.dismiss()
                            }
                            .setNegativeButton(t("Batal", "Cancel"), null).show().also { applyDialogActionIcons(it) }
                    }
                    3 -> showRewardedAd()
                    4 -> { maybeShowInterstitial(); beginScanning() }
                }
            }
            .setNegativeButton(t("Tutup", "Close"), null)
            .show().also { applyDialogActionIcons(it) }
    }

    private fun showProPage() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 16, 18, 18)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_aurora)
        }
        fun heading(value: String, size: Float, color: Int = R.color.ink) {
            panel.addView(TextView(this).apply {
                text = value
                textSize = size
                gravity = android.view.Gravity.CENTER
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, color))
                setPadding(4, 8, 4, 8)
            })
        }
        heading("QR SCANNER PRO", 13f, R.color.orange_dark)
        heading(t("Pilih pelan yang sesuai", "Choose the plan that suits you"), 23f)
        panel.addView(TextView(this).apply {
            text = t(
                "Versi Percuma: imbas QR & barcode, lihat hasil, simpan sejarah asas dan gunakan tetapan utama. Dengan iklan.",
                "Free: scan QR & barcodes, view results, keep basic history and use core settings. Ad-supported."
            )
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
            setPadding(14, 14, 14, 14)
        })
        heading(t("Kelebihan Pro", "Pro benefits"), 16f)
        listOf(
            t("Pengalaman tanpa iklan", "Ad-free experience"),
            t("Sejarah imbasan tanpa had", "Unlimited scan history"),
            t("QR Generator: WhatsApp, website, telefon, SMS, emel, Wi-Fi dan vCard", "QR Generator: WhatsApp, websites, phone, SMS, email, Wi-Fi and vCard"),
            t("Simpan QR ke galeri atau kongsi terus", "Save QR to gallery or share directly")
        ).forEach { benefit ->
            panel.addView(TextView(this).apply {
                text = "✓   $benefit"
                textSize = 13f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
                setPadding(14, 12, 14, 12)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 4, 0, 4) }
            })
        }
        heading(t("Pelan & perbezaan", "Plans & benefits"), 16f)
        val isMalaysia = Locale.getDefault().country.equals("MY", ignoreCase = true)
        val plans = listOf(
            Triple(t("Mingguan", "Weekly"), "RM2.90", t("Akses Pro selama 7 hari", "7 days of Pro access")),
            Triple(t("Bulanan", "Monthly"), "RM4.90", t("Akses Pro selama sebulan", "One month of Pro access")),
            Triple(t("Tahunan", "Yearly"), "RM29.90", t("Jimat berbanding bayaran bulanan", "Save compared with monthly billing")),
            Triple("Lifetime", "RM59.90", t("Bayar sekali, akses seumur hidup", "One payment, lifetime access"))
        )
        plans.forEachIndexed { index, plan ->
            val name = plan.first
            val localPrice = plan.second
            val planDescription = plan.third
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
                setPadding(14, 10, 14, 10)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 4, 0, 4) }
            }
            val planIcon = when (index) {
                0 -> R.drawable.ic_clock
                1 -> R.drawable.ic_scan
                2 -> R.drawable.ic_crown
                else -> R.drawable.ic_qr_small
            }
            card.addView(ImageView(this).apply {
                setImageResource(planIcon)
                contentDescription = name
                layoutParams = LinearLayout.LayoutParams(42, 42).apply { bottomMargin = 6 }
                setPadding(8, 8, 8, 8)
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_icon_soft)
            })
            card.addView(TextView(this).apply {
                text = if (index == 2) "$name  •  " + t("Paling berbaloi", "Best value") else if (index == 3) "$name  •  " + t("Harga pelancaran", "Launch offer") else name
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            })
            card.addView(TextView(this).apply {
                text = if (isMalaysia) (if (index == 3) "RM39.90" else localPrice) else t("Harga tempatan ditetapkan melalui Google Play", "Local pricing is set through Google Play")
                textSize = 19f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.orange_dark))
                setPadding(0, 4, 0, 2)
            })
            card.addView(TextView(this).apply {
                text = planDescription
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                setPadding(0, 2, 0, 5)
            })
            card.addView(TextView(this).apply {
                text = if (index == 3) t("Bayaran sekali sahaja • akses seumur hidup", "One-time payment • lifetime access")
                else t("Langganan berkala • boleh dibatalkan", "Recurring subscription • cancellable")
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
            })
            card.addView(Button(this).apply {
                text = t("Pilih pelan", "Choose plan")
                isAllCaps = false
                setVectorIcon(this, R.drawable.ic_crown)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(t("Pelan belum dibuka untuk pembelian", "Purchases are not enabled yet"))
                        .setMessage(t(
                            "Harga ini ialah harga cadangan. Pembayaran sebenar memerlukan produk langganan dan pembelian sekali bayar didaftarkan dalam Google Play Console serta disambungkan kepada aplikasi. Tiada caj akan dikenakan sekarang.",
                            "These are proposed prices. Real payments require subscription and one-time products to be configured in Google Play Console and connected to the app. You will not be charged now."
                        ))
                        .setPositiveButton(t("Faham", "Got it"), null)
                        .show().also { applyDialogActionIcons(it) }
                }
            })
            panel.addView(card)
        }
        panel.addView(TextView(this).apply {
            text = t(
                if (isMalaysia)
                    "Harga dipaparkan dalam MYR untuk Malaysia. Pembelian belum diaktifkan; harga ini belum boleh dicaj."
                else
                    "Harga negara dan mata wang tempatan akan dipaparkan selepas Google Play Billing diaktifkan. Tiada caj boleh dibuat sekarang.",
                if (isMalaysia)
                    "Prices are shown in MYR for Malaysia. Purchases are not enabled; these prices cannot be charged yet."
                else
                    "Your country's local currency and price will be shown after Google Play Billing is enabled. No charge can be made now."
            )
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
            setPadding(4, 10, 4, 10)
        })
        panel.addView(Button(this).apply {
            text = t("Buka QR Generator (pratonton)", "Open QR Generator (preview)")
            isAllCaps = false
            setVectorIcon(this, R.drawable.ic_qr_small)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
            setOnClickListener { showQrGenerator() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 52).apply { setMargins(0, 10, 0, 8) })
        val dialog = AlertDialog.Builder(this)
            .setTitle("QR Scanner Pro")
            .setView(ScrollView(this).apply { isFillViewport = true; addView(panel) })
            .setPositiveButton(t("Tutup", "Close"), null)
            .setNeutralButton(t("Ganjaran • langkau 1 iklan", "Reward • skip 1 interstitial")) { _, _ -> showRewardedAd() }
            .create()
        dialog.show()
        applyDialogActionIcons(dialog)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun showQrGenerator() {
        val types = listOf(
            t("Website / Pautan", "Website / URL"), "WhatsApp",
            t("Nombor Telefon", "Phone Number"), "SMS",
            t("Emel", "Email"), t("Teks Biasa", "Plain Text"),
            "Wi-Fi", t("Kad Kenalan (vCard)", "Contact Card (vCard)"),
            t("Borang Pesanan / Order", "Order Form"), t("Pautan Pembayaran", "Payment Link")
        )
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 12, 16, 12)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_aurora)
        }
        panel.addView(TextView(this).apply {
            text = t("Pilih jenis QR", "Choose QR type")
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
        })
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, types)
        panel.addView(spinner)
        val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(fields)
        val image = ImageView(this).apply {
            visibility = View.GONE
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(12, 12, 12, 12)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
            contentDescription = t("Pratonton kod QR", "QR code preview")
        }
        panel.addView(image, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 240).apply { setMargins(0, 12, 0, 8) })
        val actions = LinearLayout(this).apply { visibility = View.GONE }
        panel.addView(actions)
        val inputs = mutableListOf<EditText>()
        var qrBitmap: Bitmap? = null

        fun addInput(label: String, hint: String, input: Int = android.text.InputType.TYPE_CLASS_TEXT) {
            fields.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                setPadding(2, 8, 2, 3)
            })
            val edit = EditText(this).apply {
                this.hint = hint
                inputType = input
                textSize = 14f
                setSingleLine(true)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
                setPadding(12, 8, 12, 8)
                minHeight = 48
            }
            fields.addView(edit)
            inputs.add(edit)
        }

        fun renderFields(index: Int) {
            fields.removeAllViews()
            inputs.clear()
            image.visibility = View.GONE
            actions.visibility = View.GONE
            qrBitmap = null
            val phone = android.text.InputType.TYPE_CLASS_PHONE
            val email = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            when (index) {
                0, 8, 9 -> addInput(t("Pautan URL", "URL link"), "https://example.com")
                1 -> {
                    addInput(t("Nombor WhatsApp dengan kod negara", "WhatsApp number with country code"), "60123456789", phone)
                    addInput(t("Mesej automatik (pilihan)", "Prefilled message (optional)"), t("Hai, saya berminat", "Hi, I'm interested"))
                }
                2 -> addInput(t("Nombor telefon", "Phone number"), "+60123456789", phone)
                3 -> {
                    addInput(t("Nombor telefon", "Phone number"), "+60123456789", phone)
                    addInput(t("Mesej SMS (pilihan)", "SMS message (optional)"), "")
                }
                4 -> {
                    addInput(t("Alamat emel", "Email address"), "hello@example.com", email)
                    addInput(t("Subjek (pilihan)", "Subject (optional)"), "")
                    addInput(t("Mesej (pilihan)", "Message (optional)"), "")
                }
                5 -> addInput(t("Teks", "Text"), t("Taip teks di sini", "Type your text"))
                6 -> {
                    addInput("SSID", t("Nama Wi-Fi", "Wi-Fi name"))
                    addInput(t("Kata laluan", "Password"), "")
                    addInput(t("Keselamatan: WPA, WEP atau nopass", "Security: WPA, WEP or nopass"), "WPA")
                }
                7 -> {
                    addInput(t("Nama penuh", "Full name"), "")
                    addInput(t("Nombor telefon (pilihan)", "Phone number (optional)"), "", phone)
                    addInput(t("Alamat emel (pilihan)", "Email (optional)"), "", email)
                    addInput(t("Organisasi (pilihan)", "Organization (optional)"), "")
                }
            }
        }

        fun value(i: Int) = inputs.getOrNull(i)?.text?.toString()?.trim().orEmpty()
        fun wifiEscape(v: String) = v.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:")
        fun vcardEscape(v: String) = v.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", "\\n")
        fun validUrl(raw: String): String? {
            val candidate = raw.trim().let { if (it.startsWith("https://", true) || it.startsWith("http://", true)) it else "https://$it" }
            val uri = Uri.parse(candidate)
            return if ((uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrBlank() && uri.host!!.contains(".")) candidate else null
        }

        val generate = Button(this).apply {
            text = t("Jana QR", "Generate QR")
            isAllCaps = false
            setVectorIcon(this, R.drawable.ic_qr_small)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
        }
        panel.addView(generate, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 50).apply { setMargins(0, 12, 0, 4) })

        fun shareQr() {
            val bitmap = qrBitmap ?: return
            runCatching {
                val file = File(cacheDir, "qr-generator-share-${System.currentTimeMillis()}.png")
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                val uri = FileProvider.getUriForFile(this, packageName + ".fileprovider", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, t("Kongsi QR", "Share QR")))
            }.onFailure { Toast.makeText(this, t("Tidak dapat berkongsi QR.", "Unable to share QR."), Toast.LENGTH_LONG).show() }
        }

        fun saveQrToGallery() {
            val bitmap = qrBitmap ?: return
            var uri: Uri? = null
            runCatching {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "QR-${System.currentTimeMillis()}.png")
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/QR Scanner")
                    put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                }
                uri = contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("Unable to create image")
                contentResolver.openOutputStream(uri!!)?.use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) error("Unable to encode image")
                } ?: error("Unable to open image output")
                val ready = android.content.ContentValues().apply { put(android.provider.MediaStore.Images.Media.IS_PENDING, 0) }
                contentResolver.update(uri!!, ready, null, null)
                Toast.makeText(this, t("QR disimpan dalam Galeri > Pictures/QR Scanner.", "QR saved to Gallery > Pictures/QR Scanner."), Toast.LENGTH_LONG).show()
            }.onFailure {
                uri?.let { runCatching { contentResolver.delete(it, null, null) } }
                Toast.makeText(this, t("Gagal menyimpan QR ke galeri.", "Could not save QR to gallery."), Toast.LENGTH_LONG).show()
            }
        }

        actions.addView(Button(this).apply {
            text = t("Simpan ke Galeri", "Save to Gallery")
            isAllCaps = false
            setVectorIcon(this, R.drawable.ic_gallery)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
            setOnClickListener { saveQrToGallery() }
        }, LinearLayout.LayoutParams(0, 48, 1f).apply { setMargins(4, 4, 4, 4) })
        actions.addView(Button(this).apply {
            text = t("Kongsi", "Share")
            isAllCaps = false
            setVectorIcon(this, R.drawable.ic_share)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
            setOnClickListener { shareQr() }
        }, LinearLayout.LayoutParams(0, 48, 1f).apply { setMargins(4, 4, 4, 4) })

        generate.setOnClickListener {
            val index = spinner.selectedItemPosition
            val payload = when (index) {
                0, 8, 9 -> validUrl(value(0)) ?: ""
                1 -> {
                    val number = value(0).filter { it.isDigit() }
                    if (number.length < 8 || number.length > 15) "" else
                        "https://wa.me/$number" + if (value(1).isNotBlank()) "?text=" + Uri.encode(value(1)) else ""
                }
                2 -> {
                    val number = value(0).filter { it.isDigit() }
                    if (number.length < 7 || number.length > 15) "" else "tel:" + value(0)
                }
                3 -> {
                    val number = value(0).filter { it.isDigit() }
                    if (number.length < 7 || number.length > 15) "" else "SMSTO:" + number + ":" + value(1)
                }
                4 -> if (android.util.Patterns.EMAIL_ADDRESS.matcher(value(0)).matches())
                    "mailto:" + value(0) + "?subject=" + Uri.encode(value(1)) + "&body=" + Uri.encode(value(2)) else ""
                5 -> value(0)
                6 -> {
                    val ssid = value(0)
                    val security = value(2).uppercase().ifBlank { "WPA" }
                    if (ssid.isBlank() || security !in setOf("WPA", "WEP", "NOPASS") || (security != "NOPASS" && value(1).isBlank())) ""
                    else "WIFI:T:$security;S:${wifiEscape(ssid)};P:${wifiEscape(value(1))};;"
                }
                7 -> {
                    val name = value(0)
                    if (name.isBlank()) "" else "BEGIN:VCARD\nVERSION:3.0\nFN:${vcardEscape(name)}\n" +
                        (if (value(1).isNotBlank()) "TEL:${vcardEscape(value(1))}\n" else "") +
                        (if (value(2).isNotBlank()) "EMAIL:${vcardEscape(value(2))}\n" else "") +
                        (if (value(3).isNotBlank()) "ORG:${vcardEscape(value(3))}\n" else "") + "END:VCARD"
                }
                else -> ""
            }
            if (payload.isBlank()) {
                Toast.makeText(this, t("Maklumat tidak lengkap atau format tidak sah. Sila semak semula.", "Missing or invalid details. Please check your entries."), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            runCatching {
                val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2)
                val size = 720
                val matrix = QRCodeWriter().encode(payload, ZxingFormat.QR_CODE, size, size, hints)
                val pixels = IntArray(size * size)
                for (y in 0 until size) for (x in 0 until size) {
                    pixels[y * size + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
                }
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
                qrBitmap = bitmap
                image.setImageBitmap(bitmap)
                image.visibility = View.VISIBLE
                actions.visibility = View.VISIBLE
                Toast.makeText(this, t("QR berjaya dijana.", "QR generated successfully."), Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, t("Gagal menjana QR. Semak maklumat atau pendekkan teks.", "Could not generate QR. Check the details or shorten the text."), Toast.LENGTH_LONG).show()
            }
        }

        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) { renderFields(position) }
        }
        renderFields(0)
        val dialog = AlertDialog.Builder(this)
            .setTitle(t("QR Generator Pro", "QR Generator Pro"))
            .setView(ScrollView(this).apply { addView(panel); isFillViewport = true })
            .setNegativeButton(t("Tutup", "Close"), null)
            .create()
        dialog.show()
        applyDialogActionIcons(dialog)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun showAboutPage() {
        AlertDialog.Builder(this)
            .setTitle(t("Tentang QR Scanner", "About QR Scanner"))
            .setMessage("QR Scanner\\nEarnPlayApps\\n\\n" + t("Pengimbas QR dan barcode untuk kegunaan harian.", "A QR and barcode scanner for everyday use."))
            .setPositiveButton("OK", null)
            .show().also { applyDialogActionIcons(it) }
    }

    private fun showHistory() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 18, 20, 18)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_aurora)
        }
        val heading = TextView(this).apply {
            text = t("Rekod imbasan terkini", "Recent scan history")
            textSize = 18f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(2, 4, 2, 14)
        }
        panel.addView(heading)
        if (history.isEmpty()) {
            panel.addView(TextView(this).apply {
                text = t("Belum ada QR atau barcode yang diimbas.", "No QR or barcode has been scanned yet.")
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                setPadding(8, 24, 8, 24)
            })
        } else {
            history.forEach { item ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
                    setPadding(16, 12, 16, 12)
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 0, 0, 10) }
                    setOnClickListener {
                        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .setPrimaryClip(ClipData.newPlainText("QR result", item.value))
                        Toast.makeText(this@MainActivity, t("Rekod disalin.", "Record copied."), Toast.LENGTH_SHORT).show()
                    }
                }
                card.addView(TextView(this).apply {
                    text = item.value
                    textSize = 14f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                    setTypeface(null, android.graphics.Typeface.BOLD)
                })
                card.addView(TextView(this).apply {
                    text = item.meta + "  •  " + t("Tekan untuk salin", "Tap to copy")
                    textSize = 11f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                    setPadding(0, 5, 0, 0)
                })
                panel.addView(card)
            }
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(panel, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(t("Sejarah Imbasan", "Scan History"))
            .setView(scroll)
            .setNegativeButton(t("Tutup", "Close"), null)
            .setNeutralButton(t("Padam Semua", "Clear All")) { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle(t("Padam Sejarah", "Clear History"))
                    .setMessage(t("Padam semua rekod imbasan?", "Delete all scan records?"))
                    .setNegativeButton(t("Batal", "Cancel"), null)
                    .setPositiveButton(t("Padam", "Delete")) { _, _ ->
                        history.clear()
                        saveHistoryToPrefs()
                        Toast.makeText(this, t("Sejarah dipadam.", "History cleared."), Toast.LENGTH_SHORT).show()
                    }.show().also { applyDialogActionIcons(it) }
            }
            .create()
        dialog.show()
        applyDialogActionIcons(dialog)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun showSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 8, 18, 14)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_aurora)
        }

        fun addSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            box.addView(Switch(this).apply {
                text = title
                isChecked = checked
                setOnCheckedChangeListener { _, value -> onChange(value); saveSettings() }
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
                setPadding(14, 12, 14, 12)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 4, 0, 4) }
            })
        }

        val languageButton = Button(this).apply {
            text = if (languageMs) "Bahasa / Language     BM" else "Language / Bahasa     EN"
            setVectorIcon(this, R.drawable.ic_language)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            isAllCaps = false
            minHeight = 52
            setPadding(16, 8, 16, 8)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 52).apply { setMargins(0, 4, 0, 8) }
            setOnClickListener {
                setLanguage(!languageMs)
                text = if (languageMs) "◎  Bahasa / Language     BM" else "◎  Language / Bahasa     EN"
            }
        }
        box.addView(languageButton)

        addSwitch(t("Bunyi selepas scan", "Sound after scan"), soundEnabled) { soundEnabled = it }
        addSwitch(t("Getaran selepas scan", "Vibration after scan"), vibrationEnabled) { vibrationEnabled = it }
        addSwitch(t("Buka link automatik", "Open links automatically"), autoOpenEnabled) { autoOpenEnabled = it }
        addSwitch(t("Scan semula automatik", "Auto rescan"), autoScanEnabled) { autoScanEnabled = it }
        addSwitch(t("Simpan sejarah scan", "Save scan history"), saveHistoryEnabled) { saveHistoryEnabled = it }

        box.addView(Button(this).apply {
            text = t("Tema Warna  •  Oren (Free)", "Color Theme  •  Orange (Free)")
            setVectorIcon(this, R.drawable.ic_info)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            isAllCaps = false
            minHeight = 52
            setPadding(16, 8, 16, 8)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 52).apply { setMargins(0, 8, 0, 8) }
            setOnClickListener { showThemeOptions() }
        })

        val cameraButton = Button(this).apply {
            text = if (useFrontCamera) t("Kamera: Depan", "Camera: Front") else t("Kamera: Belakang", "Camera: Rear")
            setVectorIcon(this, R.drawable.ic_camera)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            isAllCaps = false
            minHeight = 48
            isAllCaps = false
            setPadding(18, 8, 18, 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                48
            ).apply { setMargins(0, 4, 0, 4) }
            setOnClickListener {
                val choices = arrayOf(t("Kamera belakang", "Rear camera"), t("Kamera depan", "Front camera"))
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(t("Pilih Kamera", "Choose Camera"))
                    .setSingleChoiceItems(choices, if (useFrontCamera) 1 else 0) { dialog, which ->
                        useFrontCamera = which == 1
                        saveSettings()
                        text = if (useFrontCamera) t("Kamera: Depan", "Camera: Front") else t("Kamera: Belakang", "Camera: Rear")
                        if (scanningStarted && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            startCamera()
                        }
                        dialog.dismiss()
                    }
                    .setNegativeButton(t("Batal", "Cancel"), null)
                    .show().also { applyDialogActionIcons(it) }
            }
        }
        val cameraSpace = Space(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                10
            )
        }
        box.addView(cameraButton)
        box.addView(cameraSpace)

        val historyButton = Button(this).apply {
            text = t("Padam Semua Sejarah", "Clear All History")
            setVectorIcon(this, R.drawable.ic_clock)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            isAllCaps = false
            minHeight = 48
            isAllCaps = false
            setPadding(18, 8, 18, 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                48
            ).apply { setMargins(0, 4, 0, 4) }
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(t("Padam Sejarah", "Clear History"))
                    .setMessage(t("Padam semua rekod scan yang disimpan?", "Clear all saved scan records?"))
                    .setNegativeButton(t("Batal", "Cancel"), null)
                    .setPositiveButton(t("Padam", "Clear")) { _, _ ->
                        history.clear()
                        saveHistoryToPrefs()
                        Toast.makeText(this@MainActivity, "Sejarah scan telah dipadam.", Toast.LENGTH_SHORT).show()
                    }.show().also { applyDialogActionIcons(it) }
            }
        }
        box.addView(historyButton)

        val adPrivacyButton = Button(this).apply {
            text = t("Pilihan Privasi Iklan", "Ad Privacy Options")
            setVectorIcon(this, R.drawable.ic_info)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_glass)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            isAllCaps = false
            minHeight = 48
            setPadding(18, 8, 18, 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                48
            ).apply { setMargins(0, 4, 0, 4) }
            setOnClickListener { showAdPrivacyOptions() }
        }
        box.addView(adPrivacyButton)

        val settingsScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(box, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val settingsDialog = AlertDialog.Builder(this)
            .setTitle(t("Tetapan Scanner", "Scanner Settings"))
            .setView(settingsScroll)
            .setPositiveButton(t("Selesai", "Done"), null)
            .setNeutralButton(t("Privasi & Tentang", "Privacy & About")) { _, _ -> showPrivacyPolicy() }
            .create()
        settingsDialog.show()
        applyDialogActionIcons(settingsDialog)
        settingsDialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun showThemeOptions() {
        val choices = arrayOf(
            "Oren + Putih  •  Free",
            "Merah + Putih  •  PRO",
            "Ungu + Putih  •  PRO",
            "Hijau + Putih  •  PRO",
            "Biru + Putih  •  PRO"
        )
        AlertDialog.Builder(this)
            .setTitle(t("Pilih Tema Warna", "Choose Color Theme"))
            .setSingleChoiceItems(choices, 0) { dialog, which ->
                dialog.dismiss()
                if (which == 0) {
                    Toast.makeText(this, t("Tema Oren sedang digunakan.", "Orange theme is active."), Toast.LENGTH_SHORT).show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle(t("Tema PRO dikunci", "PRO theme locked"))
                        .setMessage(t(
                            "Tema merah, ungu, hijau dan biru ialah ciri PRO. Pembelian dalam aplikasi belum diaktifkan lagi.",
                            "Red, purple, green and blue themes are PRO features. In-app purchases are not enabled yet."
                        ))
                        .setPositiveButton(t("Lihat Pelan PRO", "View PRO Plans")) { _, _ -> showProPage() }
                        .setNegativeButton(t("Batal", "Cancel"), null)
                        .show().also { applyDialogActionIcons(it) }
                }
            }
            .setNegativeButton(t("Tutup", "Close"), null)
            .show().also { applyDialogActionIcons(it) }
    }

    private fun showPrivacyPolicy() {
        AlertDialog.Builder(this)
            .setTitle(t("Privasi & Polisi", "Privacy & Policy"))
            .setMessage(t(
                "KAMERA & GALERI: digunakan untuk mengimbas kandungan yang anda pilih.\n\nSEJARAH: disimpan pada peranti dan boleh dipadam melalui Tetapan.\n\nIKLAN: QR Scanner menggunakan Google AdMob termasuk banner, native, pengantara, iklan pembukaan dan iklan ganjaran. Google dan rakan iklan mungkin memproses pengecam peranti, data diagnostik dan interaksi iklan mengikut polisi serta tetapan yang berkenaan. Iklan hanya diminta apabila status persetujuan membenarkan.\n\nPAUTAN: anda memilih sama ada mahu membuka pautan hasil imbasan. Berhati-hati dengan laman yang tidak dikenali. Jangan imbas atau kongsi maklumat sulit. Dasar penuh dan terma tersedia di bawah.",
                "CAMERA & GALLERY: used to scan content you choose.\n\nHISTORY: stored on your device and can be cleared in Settings.\n\nADS: QR Scanner uses Google AdMob, including banner, native, interstitial, app-open and rewarded ads. Google and advertising partners may process device identifiers, diagnostics and ad interactions under applicable policies and settings. Ads are requested only when consent status allows it.\n\nLINKS: you choose whether to open scanned links. Be careful with unfamiliar websites. Do not scan or share sensitive information. The full policy and terms are available below."
            ))
            .setNegativeButton(t("Tutup", "Close"), null)
            .setPositiveButton(t("Dasar Privasi", "Privacy Policy")) { _, _ ->
                openPolicyUrl("https://github.com/EarnPlayApps/QR-Scanner/blob/main/PRIVACY_POLICY.md")
            }
            .setNeutralButton(t("Terma Penggunaan", "Terms of Use")) { _, _ ->
                openPolicyUrl("https://github.com/EarnPlayApps/QR-Scanner/blob/main/TERMS_OF_USE.md")
            }
            .show().also { applyDialogActionIcons(it) }
    }

    private fun openPolicyUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, t("Tidak dapat membuka pautan. Cuba semula.", "Could not open the link. Please try again."), Toast.LENGTH_LONG).show() }
    }

    private fun showAdPrivacyOptions() {
        val consentInformation = UserMessagingPlatform.getConsentInformation(this)
        if (consentInformation.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED) {
            UserMessagingPlatform.showPrivacyOptionsForm(this) { formError ->
                if (formError != null) Toast.makeText(this, t("Pilihan privasi belum tersedia.", "Privacy choices are not available right now."), Toast.LENGTH_SHORT).show()
            }
        } else {
            AlertDialog.Builder(this)
                .setTitle(t("Privasi iklan", "Ad privacy"))
                .setMessage(t("Google tidak memerlukan borang pilihan privasi tambahan pada masa ini. Tetapan iklan mungkin masih boleh diurus melalui tetapan Google pada peranti anda.", "Google does not currently require an additional privacy-options form for this app. You may still manage ad settings through Google settings on your device."))
                .setPositiveButton("OK", null)
                .show().also { applyDialogActionIcons(it) }
        }
    }

    private fun saveSettings() {
        prefs.edit().putBoolean("sound", soundEnabled).putBoolean("vibration", vibrationEnabled).putBoolean("auto_open", autoOpenEnabled).putBoolean("auto_scan", autoScanEnabled).putBoolean("save_history", saveHistoryEnabled).putBoolean("front_camera", useFrontCamera).apply()
    }
    private fun loadSettings() {
        soundEnabled = prefs.getBoolean("sound", true)
        vibrationEnabled = prefs.getBoolean("vibration", true)
        autoOpenEnabled = prefs.getBoolean("auto_open", false)
        autoScanEnabled = prefs.getBoolean("auto_scan", true)
        saveHistoryEnabled = prefs.getBoolean("save_history", true)
        useFrontCamera = prefs.getBoolean("front_camera", false)
    }
    private fun saveHistory(value: String, format: String) {
        val time = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date())
        history.removeAll { it.value == value }
        history.add(0, HistoryItem(value, "$time • $format"))
        while (history.size > 50) history.removeLast()
        saveHistoryToPrefs()
    }
    private fun saveHistoryToPrefs() {
        prefs.edit().putString("history", history.joinToString("\n|||") { it.value + "|||" + it.meta }).apply()
    }
    private fun loadHistory() {
        val data = prefs.getString("history", "") ?: return
        if (data.isBlank()) return
        data.split("\n|||").forEach {
            val p = it.split("|||", limit = 2)
            if (p.size == 2) history.add(HistoryItem(p[0], p[1]))
        }
    }
    private fun formatName(f: Int) = when (f) {
        Barcode.FORMAT_AZTEC -> "AZTEC"; Barcode.FORMAT_CODE_128 -> "CODE_128"; Barcode.FORMAT_CODE_39 -> "CODE_39"
        Barcode.FORMAT_CODE_93 -> "CODE_93"; Barcode.FORMAT_CODABAR -> "CODABAR"; Barcode.FORMAT_DATA_MATRIX -> "DATA_MATRIX"
        Barcode.FORMAT_EAN_13 -> "EAN_13"; Barcode.FORMAT_EAN_8 -> "EAN_8"; Barcode.FORMAT_ITF -> "ITF"
        Barcode.FORMAT_PDF417 -> "PDF417"; Barcode.FORMAT_QR_CODE -> "QR_CODE"; Barcode.FORMAT_UPC_A -> "UPC_A"; Barcode.FORMAT_UPC_E -> "UPC_E"
        else -> "BARCODE"
    }
    private fun isWebUrl(value: String) = runCatching { Uri.parse(value).scheme in setOf("http", "https") }.getOrDefault(false)

    override fun onResume() {
        super.onResume()
        val returningFromBackground = !firstLaunch && backgroundAt > 0L
        if (returningFromBackground) {
            appOpenReturnCount++
            showAppOpenIfReady()
        }
        firstLaunch = false
        if (::preview.isInitialized &&
            findViewById<View>(R.id.resultScreen).visibility != View.VISIBLE &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            scanningStarted && autoScanEnabled && provider == null) {
            preview.post { startCamera() }
        }
    }
    override fun onPause() {
        super.onPause()
        backgroundAt = System.currentTimeMillis()
        runCatching { provider?.unbindAll() }
        provider = null
        camera = null
        locked = false
        torchOn = false
    }
    override fun onDestroy() {
        runCatching { provider?.unbindAll() }
        if (scannerDelegate.isInitialized()) runCatching { scanner.close() }
        executor.shutdown()
        super.onDestroy()
    }
}
