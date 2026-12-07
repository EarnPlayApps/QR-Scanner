package com.qrscanner.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Bitmap
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.EncodeHintType
import android.net.Uri
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.FocusMeteringAction
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.gms.ads.*
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.android.billingclient.api.*
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences("qr_preferences", MODE_PRIVATE) }
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: androidx.camera.core.Camera? = null
    private var interstitial: InterstitialAd? = null
    private var rewarded: RewardedAd? = null
    private var nativeAd: NativeAd? = null
    private var nativeAdLoading = false
    private var pendingNativeParent: LinearLayout? = null
    private var appOpenAd: AppOpenAd? = null
    private var billingClient: BillingClient? = null
    private var lifetimeProduct: ProductDetails? = null
    private var billingReady = false
    private lateinit var consentInformation: ConsentInformation
    private var adsInitialized = false
    private val pendingBannerAds = mutableListOf<AdView>()
    private var appOpenCount = 0
    private var lastAppOpenAt = 0L
    private var firstResume = true
    private var homeVisible = false
    private var currentPage = "home"
    private var lastScannedValue = ""
    private var lastScannedFormatCode = Barcode.FORMAT_UNKNOWN
    private var currentGeneratorType = "URL"
    private var currentGeneratorInput = ""
    private var scans = 0
    private var lastHomeBackAt = 0L
    private var handling = false
    private var torch = false
    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { decodeGallery(it) }
    }
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { handling = false; openScanner() } else toast("Kebenaran kamera diperlukan untuk mengimbas.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupBilling()
        showHome()
        requestAdConsent()
    }

    private fun requestAdConsent() {
        consentInformation = UserMessagingPlatform.getConsentInformation(this)
        val params = ConsentRequestParameters.Builder().build()
        consentInformation.requestConsentInfoUpdate(
            this,
            params,
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(this) {
                    if (consentInformation.canRequestAds()) initializeAds()
                    if (homeVisible) showHome()
                }
            },
            {
                if (consentInformation.canRequestAds()) initializeAds()
                if (homeVisible) showHome()
            }
        )
    }

    private fun initializeAds() {
        if (adsInitialized || !consentInformation.canRequestAds()) return
        adsInitialized = true
        MobileAds.initialize(this) {
            runOnUiThread {
                loadInterstitial()
                loadRewarded()
                loadNativeAd()
                loadAppOpenAd()
                pendingBannerAds.toList().forEach { it.loadAd(AdRequest.Builder().build()) }
                pendingBannerAds.clear()
                if (homeVisible) showHome()
            }
        }
    }

    private fun openPrivacyPolicy() {
        val uri = Uri.parse("https://github.com/EarnPlayApps/QR-Scanner/blob/main/PRIVACY_POLICY.md")
        try { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        catch (_: Exception) { toast(tr("Tidak dapat membuka Dasar Privasi.", "Unable to open Privacy Policy.")) }
    }

    private fun showAdPrivacyOptions() {
        if (!::consentInformation.isInitialized ||
            consentInformation.privacyOptionsRequirementStatus != ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED) {
            toast(tr("Tiada pilihan privasi iklan tambahan diperlukan buat masa ini.", "No additional ad privacy options are required right now."))
            return
        }
        UserMessagingPlatform.showPrivacyOptionsForm(this) { error ->
            if (error != null) toast(error.message ?: tr("Tidak dapat membuka pilihan privasi.", "Unable to open privacy options."))
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun text(value: String, size: Float = 15f, color: Int = INK, bold: Boolean = false): TextView =
        TextView(this).apply { text = value; textSize = size; setTextColor(color); if (bold) setTypeface(null, 1) }
    private fun tr(ms: String, en: String) = if (isMalay()) ms else en
    private fun buttonIcon(label: String): Int {
        val s = label.lowercase()
        return when {
            s.contains("imbas") || s.contains("scan") || s.contains("kamera") -> android.R.drawable.ic_menu_camera
            s.contains("generator") || s.contains("jana") || s.contains("qr") -> android.R.drawable.ic_menu_edit
            s.contains("galeri") || s.contains("gallery") -> android.R.drawable.ic_menu_gallery
            s.contains("sejarah") || s.contains("history") -> android.R.drawable.ic_menu_recent_history
            s.contains("tetapan") || s.contains("settings") || s.contains("bahasa") || s.contains("theme") -> android.R.drawable.ic_menu_preferences
            s.contains("salin") || s.contains("copy") -> android.R.drawable.ic_menu_set_as
            s.contains("kongsi") || s.contains("share") -> android.R.drawable.ic_menu_share
            s.contains("pautan") || s.contains("link") || s.contains("buka") -> android.R.drawable.ic_menu_view
            s.contains("padam") || s.contains("clear") -> android.R.drawable.ic_menu_delete
            s.contains("simpan") || s.contains("save") -> android.R.drawable.ic_menu_save
            s.contains("maklumat") || s.contains("detail") -> android.R.drawable.ic_menu_info_details
            s.contains("peta") || s.contains("location") -> android.R.drawable.ic_menu_mylocation
            s.contains("lampu") || s.contains("flash") -> android.R.drawable.ic_menu_day
            s.contains("bonus") || s.contains("iklan") || s.contains("pro") -> android.R.drawable.btn_star_big_on
            s.contains("kembali") || s.contains("back") || s.contains("utama") || s.contains("home") -> android.R.drawable.ic_menu_revert
            else -> android.R.drawable.ic_media_play
        }
    }
    private fun button(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label; isAllCaps = false; textSize = 14f
            setTextColor(0xFF202938.toInt())
            val icon = ContextCompat.getDrawable(this@MainActivity, buttonIcon(label))
            icon?.setTint(0xFFB58A45.toInt())
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
            compoundDrawablePadding = dp(10)
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xF7FFFFFF.toInt(), 0xF7F7F9FC.toInt(), 0xFFEDF1F7.toInt())
            ).apply {
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x66B58A45.toInt())
            }
            elevation = dp(2).toFloat()
            setPadding(dp(9), dp(4), dp(9), dp(4))
            textSize = 12f
            minHeight = dp(36)
            setOnClickListener { action() }
        }
    private fun base(title: String) {
        currentPage = "page"
        homeVisible = false
        window.statusBarColor = BG
        window.navigationBarColor = BG
        if (Build.VERSION.SDK_INT >= 23) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(12))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFF4F6FA.toInt(), 0xFFFFFFFF.toInt(), 0xFFEEF2F7.toInt())
            )
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(0, 0, 0, dp(18))
            addView(root, FrameLayout.LayoutParams(-1, -2))
        }
        setContentView(scroll)
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        brand.addView(ImageView(this).apply { setImageResource(R.drawable.ic_qr_logo); contentDescription = "QR Scanner logo"; scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(dp(34), dp(34)))
        val brandText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0) }
        brandText.addView(text("QR SCANNER", 15f, INK, true))
        brandText.addView(text("EARNPLAYAPPS", 9f, ORANGE, true))
        brand.addView(brandText)
        header.addView(brand)
        val languageGroup = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(3), dp(3), dp(3), dp(3)); background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFF0F2F6.toInt()); cornerRadius = dp(24).toFloat(); setStroke(dp(1), 0x55B58A45) } }
        fun languageChip(label: String, english: Boolean) {
            val selected = prefs.getBoolean("english", false) == english
            val chip = TextView(this).apply {
                text = label; gravity = Gravity.CENTER; textSize = 10f; setTypeface(null, 1); setTextColor(if (selected) Color.WHITE else INK)
                background = android.graphics.drawable.GradientDrawable().apply { setColor(if (selected) ORANGE else Color.TRANSPARENT); cornerRadius = dp(18).toFloat() }
                setPadding(dp(9), dp(7), dp(9), dp(7)); minWidth = dp(34)
                setOnClickListener {
                    if (prefs.getBoolean("english", false) != english) {
                        prefs.edit().putBoolean("english", english).apply()
                        when (currentPage) {
                            "scanner" -> {
                                cameraProvider?.unbindAll()
                                handling = false
                                showScanner()
                            }
                            "pro" -> showPro()
                            "settings" -> showSettings()
                            "history" -> showHistory()
                            "qr_types" -> showQrTypes()
                            "result" -> showResult(lastScannedValue, lastScannedFormatCode)
                            "details" -> showDetails(lastScannedValue, lastScannedFormatCode)
                            "generator" -> showGenerator(currentGeneratorType)
                            else -> showHome()
                        }
                    }
                }
            }
            languageGroup.addView(chip)
        }
        languageChip("BM", false); languageChip("EN", true)
        header.addView(languageGroup)
        root.addView(header)
        root.addView(text(title, 25f, INK, true).apply { setPadding(0, dp(8), 0, dp(14)) })
    }
    private fun showHome() {
        currentPage = "home"
        base(if (isMalay()) "Pengimbas QR & Barcode" else "QR & Barcode Scanner")
        currentPage = "home"
        homeVisible = true
        val hero = panel().apply {
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFFFFFF.toInt(), 0xFFF7F9FC.toInt(), 0xFFEEF2F7.toInt())
            ).apply { cornerRadius = dp(28).toFloat(); setStroke(dp(1), 0xFFFFFFFF.toInt()) }
        }
        hero.addView(text(if (isMalay()) "Imbas. Kenal pasti. Selesai." else "Scan. Identify. Done.", 20f, INK, true))
        hero.addView(text(if (isMalay()) "Pengimbas pintar QR & barcode dalam satu ruang." else "Your smart QR & barcode scanner in one place.", 13f, MUTED).apply { setPadding(0, dp(6), 0, dp(16)) })
        hero.addView(button(if (isMalay()) "MULA IMBAS SEKARANG" else "START SCANNING") { openScanner() })
        root.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        if (!isPro()) {
            val proCard = panel().apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(13), dp(11), dp(13), dp(11)) }
            val proCopy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
            proCopy.addView(text(if (isMalay()) "Nikmati tanpa iklan" else "Enjoy ad-free", 14f, INK, true))
            proCopy.addView(text(if (isMalay()) "Bayaran sekali sahaja • Kekal bebas iklan" else "One-time payment • Ad-free for life", 10f, MUTED))
            proCard.addView(proCopy)
            // Premium ad-free CTA: intentionally distinct from the app's standard buttons.
            proCard.addView(TextView(this).apply {
                text = if (isMalay()) "NIKMATI\nTANPA IKLAN" else "ENJOY\nAD-FREE"
                textSize = 9f
                setTypeface(null, 1)
                letterSpacing = 0.06f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                minWidth = dp(112)
                minHeight = dp(46)
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    intArrayOf(0xFFD8B66F.toInt(), 0xFFB58A45.toInt(), 0xFF8D682F.toInt())
                ).apply {
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), 0xFFFFE7B0.toInt())
                }
                elevation = dp(4).toFloat()
                setPadding(dp(10), dp(7), dp(10), dp(7))
                setOnClickListener { showPro() }
            })
            root.addView(proCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(15) })
        }
        root.addView(text(if (isMalay()) "AKSES PANTAS" else "QUICK ACCESS", 11f, ORANGE, true).apply { setPadding(dp(4), 0, 0, dp(9)) })
        fun tileRow(left: Pair<String, Int>, right: Pair<String, Int>, leftAction: () -> Unit, rightAction: () -> Unit) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(homeTile(left.first, left.second, leftAction), LinearLayout.LayoutParams(0, dp(82), 1f).apply { marginEnd = dp(7) })
            row.addView(homeTile(right.first, right.second, rightAction), LinearLayout.LayoutParams(0, dp(82), 1f).apply { marginStart = dp(7) })
            root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
        }
        tileRow((if (isMalay()) "Jana QR" else "QR Generator") to android.R.drawable.ic_menu_edit,
            (if (isMalay()) "Galeri" else "Gallery") to android.R.drawable.ic_menu_gallery,
            { openQrGenerator() }, { picker.launch("image/*") })
        tileRow((if (isMalay()) "Sejarah" else "History") to android.R.drawable.ic_menu_recent_history,
            (if (isMalay()) "Tetapan" else "Settings") to android.R.drawable.ic_menu_preferences,
            { showHistory() }, { showSettings() })
        root.addView(text(tr("DIBANGUNKAN OLEH EARNPLAYAPPS", "POWERED BY EARNPLAYAPPS"), 10f, MUTED, true).apply { gravity = Gravity.CENTER; setPadding(0, dp(5), 0, dp(10)) })
        root.addView(text(if (isMalay()) "Pengalaman imbasan yang ringkas dan lancar." else "A clean, smooth scanning experience.", 11f, MUTED).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(8)) })
        addNativeSlot(root)
    }
    private fun homeTile(label: String, iconRes: Int, action: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFFFFFF.toInt(), 0xFFF5F7FB.toInt(), 0xFFE9EEF5.toInt())
            ).apply { cornerRadius = dp(17).toFloat(); setStroke(dp(1), 0x66B58A45.toInt()) }
            elevation = dp(3).toFloat()
            addView(ImageView(this@MainActivity).apply {
                setImageResource(iconRes); setColorFilter(ORANGE); contentDescription = label
            }, LinearLayout.LayoutParams(dp(27), dp(27)).apply { bottomMargin = dp(5) })
            addView(text(label, 10f, INK, true).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; maxLines = 1 })
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun panel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xF7FFFFFF.toInt(), 0xF7F7F9FC.toInt(), 0xFFEDF1F7.toInt())
        ).apply {
            cornerRadius = dp(25).toFloat()
            setStroke(dp(1), 0x66B58A45.toInt())
        }
        elevation = dp(8).toFloat()
    }
    // Interstitials are shown only at deliberate screen transitions, never during an active scan.
    // Frequency cap: at most one interstitial per two qualifying actions, with a 2-minute cooldown.
    private fun showTransitionAdThen(continueAction: () -> Unit) {
        if (isPro()) { continueAction(); return }
        val actionCount = prefs.getInt("transition_action_count", 0) + 1
        prefs.edit().putInt("transition_action_count", actionCount).apply()
        val lastShownAt = prefs.getLong("last_transition_ad_at", 0L)
        val now = System.currentTimeMillis()
        val eligible = actionCount % 2 == 0 && now - lastShownAt >= 120_000L
        val ad = if (eligible) interstitial else null
        if (ad == null) {
            if (interstitial == null) loadInterstitial()
            continueAction()
            return
        }
        interstitial = null
        var continued = false
        fun continueOnce() {
            if (continued) return
            continued = true
            continueAction()
        }
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                prefs.edit().putLong("last_transition_ad_at", System.currentTimeMillis()).apply()
                loadInterstitial()
                continueOnce()
            }
            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                loadInterstitial()
                continueOnce()
            }
        }
        try {
            ad.show(this)
        } catch (_: Exception) {
            loadInterstitial()
            continueOnce()
        }
    }

    private fun openQrGenerator() {
        showTransitionAdThen { showQrTypes() }
    }

    private fun openScanner() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermission.launch(Manifest.permission.CAMERA)
            return
        }
        showTransitionAdThen { showScanner() }
    }

    private inner class ScanFrameView(context: Context) : View(context) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = dp(5).toFloat()
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val side = minOf(width * 0.78f, height * 0.72f)
            val left = (width - side) / 2f
            val top = (height - side) / 2f
            val corner = side * 0.16f
            val p = dp(8).toFloat()
            val path = android.graphics.Path().apply {
                moveTo(left, top + corner); lineTo(left, top); lineTo(left + corner, top)
                moveTo(left + side - corner, top); lineTo(left + side, top); lineTo(left + side, top + corner)
                moveTo(left + side, top + side - corner); lineTo(left + side, top + side); lineTo(left + side - corner, top + side)
                moveTo(left + corner, top + side); lineTo(left, top + side); lineTo(left, top + side - corner)
            }
            canvas.drawPath(path, paint)
            paint.style = android.graphics.Paint.Style.FILL
            paint.color = 0xFFFFA34D.toInt()
            canvas.drawRoundRect(left + p, top + side / 2f - dp(1), left + side - p, top + side / 2f + dp(1), dp(2).toFloat(), dp(2).toFloat(), paint)
            paint.style = android.graphics.Paint.Style.STROKE
            paint.color = Color.WHITE
        }
    }
    private fun scannerIconButton(iconRes: Int, description: String, action: () -> Unit): FrameLayout =
        FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFFFFFFF.toInt())
                cornerRadius = dp(15).toFloat()
                setStroke(dp(1), 0x88B58A45.toInt())
            }
            elevation = dp(2).toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = description
            val icon = ImageView(this@MainActivity).apply {
                setImageResource(iconRes)
                setColorFilter(0xFF9A7134.toInt())
                contentDescription = description
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            addView(icon, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
            setOnClickListener { action() }
        }

    private fun showScanner() {
        base(if (isMalay()) "Imbas kod" else "Scan code")
        currentPage = "scanner"
        preview = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            setOnTouchListener { _, event ->
                if (event.action == android.view.MotionEvent.ACTION_UP) {
                    activeCamera?.let { camera ->
                        try {
                            val point = meteringPointFactory.createPoint(event.x, event.y)
                            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                                .setAutoCancelDuration(3, TimeUnit.SECONDS).build()
                            camera.cameraControl.startFocusAndMetering(action)
                        } catch (_: Exception) { }
                    }
                }
                true
            }
        }
        val frame = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = dp(22).toFloat() }
            clipToOutline = true
            addView(preview, FrameLayout.LayoutParams(-1, dp(310)))
            val overlay = ScanFrameView(this@MainActivity)
            addView(overlay, FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(frame, LinearLayout.LayoutParams(-1, dp(310)))
        status = text(if (isMalay()) "Letakkan kod dalam kotak" else "Place code inside the frame", 14f, 0xFF596579.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(7))
        }
        root.addView(status)
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(8))
        }
        controls.addView(scannerIconButton(android.R.drawable.ic_menu_day, tr("Lampu suluh", "Flashlight")) { toggleTorch() },
            LinearLayout.LayoutParams(dp(52), dp(48)).apply { marginStart = dp(8); marginEnd = dp(8) })
        controls.addView(scannerIconButton(android.R.drawable.ic_menu_gallery, tr("Galeri", "Gallery")) { picker.launch("image/*") },
            LinearLayout.LayoutParams(dp(52), dp(48)).apply { marginStart = dp(8); marginEnd = dp(8) })
        controls.addView(scannerIconButton(android.R.drawable.ic_menu_revert, tr("Kembali", "Back")) {
            cameraProvider?.unbindAll()
            showHome()
        }, LinearLayout.LayoutParams(dp(52), dp(48)).apply { marginStart = dp(8); marginEnd = dp(8) })
        root.addView(controls, LinearLayout.LayoutParams(-1, dp(52)))
        // Reserve a real layout slot so the Native ad always stays above the banner,
        // even when the ad finishes loading asynchronously.
        val scannerNativeSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(scannerNativeSlot, LinearLayout.LayoutParams(-1, -2))
        addNativeSlot(scannerNativeSlot)
        addBanner()
        startCamera()
    }
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get(); cameraProvider = provider
            val previewUseCase = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                if (media == null || handling) { proxy.close(); return@setAnalyzer }
                val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                BarcodeScanning.getClient().process(image)
                    .addOnSuccessListener { codes ->
                        val code = codes.firstOrNull { !it.rawValue.isNullOrBlank() }
                        val value = code?.rawValue
                        val format = code?.format ?: Barcode.FORMAT_UNKNOWN
                        if (!value.isNullOrBlank() && !handling) {
                            handling = true
                            runOnUiThread { onScanned(value, format) }
                        }
                    }.addOnCompleteListener { proxy.close() }
            }
            try {
                provider.unbindAll()
                activeCamera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUseCase, analysis)
                preview.post {
                    try {
                        val point = preview.meteringPointFactory.createPoint(preview.width / 2f, preview.height / 2f)
                        val focus = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                            .setAutoCancelDuration(5, TimeUnit.SECONDS).build()
                        activeCamera?.cameraControl?.startFocusAndMetering(focus)
                    } catch (_: Exception) { }
                }
            } catch (_: Exception) { toast("Kamera tidak dapat dimulakan.") }
        }, ContextCompat.getMainExecutor(this))
    }
    private fun onScanned(value: String, format: Int = Barcode.FORMAT_UNKNOWN) {
        lastScannedFormatCode = format
        scans++
        prefs.edit().putInt("scan_count", prefs.getInt("scan_count", 0) + 1).apply()
        if (prefs.getBoolean("vibration", true)) {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (android.os.Build.VERSION.SDK_INT >= 26) vib.vibrate(VibrationEffect.createOneShot(90, VibrationEffect.DEFAULT_AMPLITUDE)) else @Suppress("DEPRECATION") vib.vibrate(90)
        }
        if (prefs.getBoolean("sound", true)) try { android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 70).startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 120) } catch (_: Exception) {}
        val history = prefs.getString("history", "").orEmpty().split("\n").filter { it.isNotBlank() }.toMutableList()
        history.add(0, value); prefs.edit().putString("history", history.distinct().take(100).joinToString("\n")).apply()
        cameraProvider?.unbindAll()
        showResult(value, format)
    }
    private fun showResult(value: String, format: Int = lastScannedFormatCode) {
        lastScannedValue = value
        lastScannedFormatCode = format
        base(if (isMalay()) "Hasil imbasan" else "Scan result")
        currentPage = "result"
        val card = panel()
        val detected = detectType(value)
        val logoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        logoRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_qr_logo)
            contentDescription = "QR Scanner logo"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) })
        val detectedText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        detectedText.addView(text(detected.first, 15f, INK, true))
        detectedText.addView(text("Format: " + detected.second, 12f, MUTED))
        detectedText.addView(text(tr("Jenis kod: ", "Code format: ") + barcodeFormatName(format), 11f, MUTED))
        logoRow.addView(detectedText)
        card.addView(logoRow)
        card.addView(text(value, 14f, INK, true).apply { setPadding(0, dp(12), 0, dp(4)) })
        card.addView(button("Maklumat terperinci") { showDetails(value, format) })
        card.addView(button(if (isMalay()) "Salin" else "Copy") { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("QR result", value)); toast("Disalin") })
        card.addView(button(if (isMalay()) "Kongsi" else "Share") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value), "Share")) })
        if (value.startsWith("https://", true) || value.startsWith("http://", true)) {
            card.addView(button(if (isMalay()) "Buka pautan" else "Open link") { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value))) })
        }
        addBanner()
        card.addView(button(if (isMalay()) "Imbas lagi" else "Scan again") { handling = false; openScanner() })
        card.addView(button(if (isMalay()) "Utama" else "Home") { handling = false; showHome() })
        root.addView(card)
        if (prefs.getBoolean("auto_open", false) && (value.startsWith("https://", true) || value.startsWith("http://", true))) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value))) }
                .onFailure { toast(tr("Pautan tidak dapat dibuka.", "Unable to open this link.")) }
        }
    }
    private fun decodeGallery(uri: Uri) {
        try {
            val image = InputImage.fromFilePath(this, uri)
            BarcodeScanning.getClient().process(image)
                .addOnSuccessListener { list -> val code = list.firstOrNull { !it.rawValue.isNullOrBlank() }; val v = code?.rawValue; if (v != null) onScanned(v, code.format) else toast("Kod tidak ditemui.") }
                .addOnFailureListener { toast("Gagal membaca imej.") }
        } catch (_: Exception) { toast("Imej tidak dapat dibuka.") }
    }
    private fun showHistory() {
        base(if (isMalay()) "Sejarah imbasan" else "Scan history")
        currentPage = "history"
        val values = prefs.getString("history", "").orEmpty().split("\n").filter { it.isNotBlank() }
        if (values.isEmpty()) root.addView(text(if (isMalay()) "Belum ada rekod." else "No history yet.", 15f, MUTED))
        values.forEachIndexed { index, value ->
            root.addView(text(value, 14f, INK).apply { setPadding(dp(8), dp(10), dp(8), dp(10)); setOnClickListener { showResult(value) } })
            if ((index + 1) % 5 == 0 && index < values.lastIndex) addNativeSlot(root)
        }
        if (values.size < 5) addNativeSlot(root)
        root.addView(button(if (isMalay()) "Padam sejarah" else "Clear history") { prefs.edit().remove("history").apply(); showHistory() })
        root.addView(button(tr("Kembali", "Back")) { showHome() })
        addBanner()
    }
    private fun showSettings() {
        base(if (isMalay()) "Tetapan" else "Settings")
        currentPage = "settings"
        val language = button(if (isMalay()) "Bahasa: BM / English" else "Language: English / BM") { prefs.edit().putBoolean("english", isMalay()).apply(); showSettings() }
        root.addView(language)
        val vibration = Switch(this).apply { text = if (isMalay()) "Getaran" else "Vibration"; isChecked = prefs.getBoolean("vibration", true); setOnCheckedChangeListener { _, b -> prefs.edit().putBoolean("vibration", b).apply() } }
        root.addView(vibration)
        root.addView(Switch(this).apply { text = if (isMalay()) "Bunyi imbasan" else "Scan sound"; isChecked = prefs.getBoolean("sound", true); setOnCheckedChangeListener { _, b -> prefs.edit().putBoolean("sound", b).apply() } })
        root.addView(Switch(this).apply { text = "Buka pautan automatik"; isChecked = prefs.getBoolean("auto_open", false); setOnCheckedChangeListener { _, b -> prefs.edit().putBoolean("auto_open", b).apply() } })
        root.addView(button(if (isMalay()) "Dapatkan 1 imbasan percuma" else "Get 1 free scan") { showRewarded() })
        val adFreeCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(13), dp(15), dp(13))
            isClickable = true
            isFocusable = true
            contentDescription = tr("Bebas iklan selamanya. Bayaran sekali sahaja. Buka QR Scanner Pro.", "Ad-free for life. One-time payment. Open QR Scanner Pro.")
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFFF8E8.toInt(), 0xFFFFFFFF.toInt(), 0xFFF2E5C9.toInt())
            ).apply {
                cornerRadius = dp(19).toFloat()
                setStroke(dp(1), 0xFFBE9A55.toInt())
            }
            elevation = dp(4).toFloat()
            setOnClickListener { showPro() }
        }
        adFreeCard.addView(FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x22B58A45)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x66B58A45)
            }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(android.R.drawable.btn_star_big_on)
                setColorFilter(0xFF9A742F.toInt())
                contentDescription = null
            }, FrameLayout.LayoutParams(dp(27), dp(27), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) })
        val adFreeCopy = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        adFreeCopy.addView(text(tr("BEBAS IKLAN SELAMANYA", "AD-FREE FOR LIFE"), 13f, 0xFF765522.toInt(), true))
        adFreeCopy.addView(text(tr("Bayaran sekali sahaja • Tiada langganan", "One-time payment • No subscription"), 10f, MUTED).apply {
            setPadding(0, dp(4), 0, dp(5))
        })
        adFreeCopy.addView(TextView(this).apply {
            text = "LIFETIME PRO"
            textSize = 9f
            setTypeface(null, 1)
            letterSpacing = 0.12f
            setTextColor(0xFF805F2B.toInt())
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x22B58A45)
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), 0x66B58A45)
            }
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2) })
        adFreeCard.addView(adFreeCopy)
        adFreeCard.addView(ImageView(this).apply {
            setImageResource(android.R.drawable.ic_media_next)
            setColorFilter(0xFF9A742F.toInt())
            contentDescription = tr("Buka QR Scanner Pro", "Open QR Scanner Pro")
        }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(7) })
        root.addView(adFreeCard, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(5)
            bottomMargin = dp(7)
        })
        root.addView(button(if (isMalay()) "Dasar Privasi" else "Privacy Policy") { openPrivacyPolicy() })
        if (::consentInformation.isInitialized && consentInformation.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED) {
            root.addView(button(if (isMalay()) "Pilihan privasi iklan" else "Ad privacy choices") { showAdPrivacyOptions() })
        }
        addNativeSlot(root)
        root.addView(button(tr("Kembali", "Back")) { showHome() })
        addBanner()
    }
    private fun showPro() {
        base(tr("QR SCANNER PRO", "QR SCANNER PRO"))
        currentPage = "pro"

        val owned = isPro()
        val hero = panel().apply {
            setPadding(dp(20), dp(22), dp(20), dp(22))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFFF8E8.toInt(), 0xFFFFFFFF.toInt(), 0xFFF4E8CE.toInt())
            ).apply {
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), 0xFFCFAD68.toInt())
            }
            elevation = dp(5).toFloat()
        }
        val badge = TextView(this).apply {
            text = if (owned) "PRO ACTIVE" else "PRO ACCESS"
            textSize = 10f
            setTypeface(null, 1)
            letterSpacing = 0.16f
            setTextColor(0xFF8A6428.toInt())
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x22B58A45)
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), 0x66B58A45)
            }
            setPadding(dp(14), dp(7), dp(14), dp(7))
        }
        hero.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        hero.addView(text("QR SCANNER PRO", 25f, INK, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(13), 0, dp(5))
        })
        hero.addView(text(
            if (owned) tr("Akaun anda menikmati akses Pro.", "Your account has Pro access.")
            else tr("Pengalaman imbasan tanpa gangguan iklan.", "A cleaner, uninterrupted scanning experience."),
            13f, MUTED
        ).apply { gravity = Gravity.CENTER })
        val divider = View(this).apply { setBackgroundColor(0x55B58A45) }
        hero.addView(divider, LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(18); bottomMargin = dp(15)
        })
        hero.addView(text(
            if (owned) tr("STATUS: AKTIF SEUMUR HIDUP", "STATUS: ACTIVE FOR LIFE")
            else tr("BEBAS IKLAN. SELAMANYA.", "AD-FREE. FOR LIFE."),
            12f, 0xFF8A6428.toInt(), true
        ).apply { gravity = Gravity.CENTER })
        root.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(15) })

        root.addView(text(tr("Apa yang anda dapat", "What you get"), 17f, INK, true).apply {
            setPadding(dp(3), dp(2), 0, dp(10))
        })
        val benefits = panel().apply { setPadding(dp(17), dp(8), dp(17), dp(8)) }
        val items = if (isMalay()) listOf(
            "Semua fungsi QR & barcode kekal percuma",
            "Buang iklan banner dan iklan paparan",
            "Imbas tanpa gangguan iklan",
            "Akses Pro kekal pada akaun Google Play anda"
        ) else listOf(
            "All QR & barcode features remain free",
            "Remove banner and display ads",
            "Scan without ad interruptions",
            "Pro access remains with your Google Play account"
        )
        items.forEachIndexed { index, item ->
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            line.addView(text("✓", 17f, 0xFF9A742F.toInt(), true).apply {
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(dp(28), -2))
            line.addView(text(item, 13f, INK, index == 3), LinearLayout.LayoutParams(0, -2, 1f))
            benefits.addView(line)
            if (index != items.lastIndex) benefits.addView(View(this).apply {
                setBackgroundColor(0xFFE9EDF2.toInt())
            }, LinearLayout.LayoutParams(-1, dp(1)))
        }
        root.addView(benefits, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(15) })

        root.addView(text(tr("Perbandingan akses", "Access comparison"), 17f, INK, true).apply {
            setPadding(dp(3), 0, 0, dp(9))
        })
        val comparison = panel().apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }
        val rows = listOf(
            Triple(tr("Imbas QR & barcode", "QR & barcode scanning"), "✓", "✓"),
            Triple(tr("Jana kod QR", "Generate QR codes"), "✓", "✓"),
            Triple(tr("Sejarah & tetapan", "History & settings"), "✓", "✓"),
            Triple(tr("Iklan dalam aplikasi", "In-app advertisements"), tr("Ada", "Shown"), tr("Tiada", "None"))
        )
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(text(tr("Fungsi", "Feature"), 11f, MUTED, true), LinearLayout.LayoutParams(0, -2, 1.6f))
        header.addView(text("FREE", 10f, MUTED, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 0.8f))
        header.addView(text("PRO", 10f, 0xFF9A742F.toInt(), true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 0.8f))
        comparison.addView(header)
        rows.forEach { row ->
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(11), 0, dp(11))
            }
            line.addView(text(row.first, 12f, INK), LinearLayout.LayoutParams(0, -2, 1.6f))
            line.addView(text(row.second, 12f, MUTED, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 0.8f))
            line.addView(text(row.third, 12f, 0xFF9A742F.toInt(), true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 0.8f))
            comparison.addView(View(this).apply { setBackgroundColor(0xFFE9EDF2.toInt()) },
                LinearLayout.LayoutParams(-1, dp(1)))
            comparison.addView(line)
        }
        root.addView(comparison, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(15) })

        if (!owned) {
            val price = lifetimeProduct?.oneTimePurchaseOfferDetails?.formattedPrice
            val buy = button(
                if (price != null) tr("BUANG IKLAN • $price", "REMOVE ADS • $price")
                else tr("MEMUATKAN HARGA…", "LOADING PRICE…")
            ) { startLifetimePurchase() }
            buy.textSize = 14f
            buy.minHeight = dp(52)
            buy.background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFD5B36E.toInt(), 0xFFB58A45.toInt(), 0xFF967039.toInt())
            ).apply {
                cornerRadius = dp(17).toFloat()
                setStroke(dp(1), 0xFF9A742F.toInt())
            }
            buy.setTextColor(Color.WHITE)
            root.addView(buy, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
            root.addView(text(
                tr("Pembelian sekali sahaja. Tiada langganan mingguan, bulanan atau tahunan.",
                    "One-time purchase. No weekly, monthly or yearly subscriptions."),
                11f, MUTED
            ).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(3), dp(8), dp(10)) })
        } else {
            root.addView(text(tr("Terima kasih kerana menyokong QR Scanner.", "Thank you for supporting QR Scanner."),
                13f, 0xFF8A6428.toInt(), true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(12))
            })
        }

        val restore = button(tr("Pulihkan pembelian", "Restore purchase")) { restorePurchases() }
        root.addView(restore, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        root.addView(text(
            tr("Jika pernah membeli, gunakan akaun Google Play yang sama untuk memulihkan akses.",
                "If you have purchased before, use the same Google Play account to restore access."),
            11f, MUTED
        ).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(2), dp(8), dp(12)) })

        root.addView(text(tr("Soalan lazim", "Frequently asked questions"), 17f, INK, true).apply {
            setPadding(dp(3), dp(2), 0, dp(9))
        })
        val faq = panel().apply { setPadding(dp(14), dp(4), dp(14), dp(4)) }
        val questions = if (isMalay()) listOf(
            "Adakah semua fungsi scanner percuma?" to "Ya. Imbas QR, barcode, jana QR, galeri dan sejarah boleh digunakan tanpa membeli Pro.",
            "Adakah Pro mengenakan bayaran berulang?" to "Tidak. Pro ialah pembelian sekali sahaja melalui Google Play. Tiada pelan mingguan, bulanan atau tahunan.",
            "Bila iklan akan dibuang?" to "Akses bebas iklan diaktifkan selepas Google Play mengesahkan pembelian. Pembelian tertangguh belum membuka Pro.",
            "Bagaimana jika tukar telefon?" to "Pasang aplikasi menggunakan akaun Google Play yang sama, kemudian tekan Pulihkan pembelian."
        ) else listOf(
            "Are all scanner features free?" to "Yes. Scanning, QR generation, gallery and history remain available without Pro.",
            "Is Pro a recurring payment?" to "No. Pro is a one-time Google Play purchase with no weekly, monthly or yearly plan.",
            "When are ads removed?" to "Ad-free access activates after Google Play confirms the purchase. Pending purchases do not unlock Pro.",
            "What if I change phones?" to "Install the app with the same Google Play account, then tap Restore purchase."
        )
        questions.forEachIndexed { index, qa ->
            val question = TextView(this).apply {
                text = "＋  " + qa.first
                textSize = 13f
                setTypeface(null, 1)
                setTextColor(INK)
                setPadding(dp(3), dp(13), dp(3), dp(13))
                isClickable = true
                isFocusable = true
            }
            val answer = text(qa.second, 12f, MUTED).apply {
                visibility = View.GONE
                setPadding(dp(3), 0, dp(3), dp(13))
            }
            question.setOnClickListener {
                val show = answer.visibility != View.VISIBLE
                answer.visibility = if (show) View.VISIBLE else View.GONE
                question.text = (if (show) "－  " else "＋  ") + qa.first
            }
            faq.addView(question)
            faq.addView(answer)
            if (index != questions.lastIndex) faq.addView(View(this).apply {
                setBackgroundColor(0xFFE9EDF2.toInt())
            }, LinearLayout.LayoutParams(-1, dp(1)))
        }
        root.addView(faq, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        val help = panel().apply { setPadding(dp(15), dp(13), dp(15), dp(13)) }
        help.addView(text(tr("Perlukan bantuan?", "Need help?"), 14f, INK, true))
        help.addView(text(
            tr("Untuk isu bayaran atau pemulihan, pastikan Google Play menggunakan akaun yang membuat pembelian. Status transaksi boleh disemak dalam sejarah pesanan Google Play.",
                "For payment or restore issues, make sure Google Play is using the purchasing account. You can check transaction status in your Google Play order history."),
            11f, MUTED
        ).apply { setPadding(0, dp(5), 0, 0) })
        root.addView(help, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        root.addView(button(tr("Kembali", "Back")) { showHome() })
    }

    private fun setupBilling() {
        billingClient = BillingClient.newBuilder(this)
            .setListener { result, purchases ->
                if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
                    purchases.forEach { handlePurchase(it) }
                } else if (result.responseCode != BillingClient.BillingResponseCode.USER_CANCELED) {
                    toast(tr("Pembelian tidak berjaya. Cuba lagi.", "Purchase failed. Please try again."))
                }
            }
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder().enableOneTimeProducts().build()
            )
            .build()
        billingClient?.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                billingReady = result.responseCode == BillingClient.BillingResponseCode.OK
                if (billingReady) {
                    queryLifetimeProduct()
                    restorePurchases()
                }
            }
            override fun onBillingServiceDisconnected() { billingReady = false }
        })
    }

    private fun queryLifetimeProduct() {
        val client = billingClient ?: return
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(LIFETIME_PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        client.queryProductDetailsAsync(params) { result, query ->
            runOnUiThread {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    lifetimeProduct = query.firstOrNull()
                    if (currentPage == "pro") showPro()
                    // Keep the screen quiet when the Play Console product is not configured yet.
                    // The purchase button will explain the issue only if the user taps it.
                } else {
                    lifetimeProduct = null
                    if (currentPage == "pro") showPro()
                    toast(tr("Harga Pro tidak dapat dimuatkan. Cuba lagi sebentar.", "Unable to load Pro price. Please try again shortly."))
                }
            }
        }
    }

    private fun startLifetimePurchase() {
        val client = billingClient
        val product = lifetimeProduct
        if (client == null || !billingReady || product == null) {
            toast(tr("Produk belum tersedia. Cuba lagi selepas Google Play memuatkan harga.", "Product is not available yet. Try again after Google Play loads its price."))
            if (billingReady) queryLifetimeProduct()
            return
        }
        val details = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(product)
            .build()
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(details))
            .build()
        client.launchBillingFlow(this, params)
    }

    private fun restorePurchases() {
        val client = billingClient ?: return
        if (!client.isReady) return
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                val owned = purchases.any { it.products.contains(LIFETIME_PRODUCT_ID) && it.purchaseState == Purchase.PurchaseState.PURCHASED }
                if (owned) {
                    prefs.edit().putBoolean("pro_entitled", true).apply()
                    runOnUiThread { toast(tr("Pembelian dipulihkan. Iklan dimatikan.", "Purchase restored. Ads are disabled.")); showSettings() }
                }
            }
        }
    }

    private fun handlePurchase(purchase: Purchase) {
        if (!purchase.products.contains(LIFETIME_PRODUCT_ID)) return
        if (purchase.purchaseState == Purchase.PurchaseState.PENDING) {
            toast(tr("Pembelian masih diproses. Iklan belum dimatikan.", "Purchase is pending. Ads remain enabled."))
            return
        }
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED) return
        val client = billingClient ?: return
        val activate = {
            prefs.edit().putBoolean("pro_entitled", true).apply()
            runOnUiThread { toast(tr("Berjaya! Iklan telah dimatikan seumur hidup.", "Success! Ads are now disabled for life.")); showHome() }
        }
        if (purchase.isAcknowledged) {
            activate()
        } else {
            val params = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(purchase.purchaseToken)
                .build()
            client.acknowledgePurchase(params) { result ->
                if (result.responseCode == BillingClient.BillingResponseCode.OK) activate()
                else runOnUiThread { toast(tr("Pembelian diterima tetapi pengesahan Google Play belum selesai. Tekan Pulihkan pembelian.", "Purchase received but Google Play acknowledgement is incomplete. Tap Restore purchase.")) }
            }
        }
    }

    private fun detectType(raw: String): Pair<String, String> {
        val v = raw.trim().removePrefix("\uFEFF").trim()
        return when {
            v.startsWith("WIFI:", true) -> "Rangkaian Wi-Fi" to "Wi-Fi QR"
            v.startsWith("BEGIN:VCARD", true) -> "Kad Kenalan" to "vCard"
            v.startsWith("BEGIN:VEVENT", true) -> "Acara Kalendar" to "iCalendar"
            v.startsWith("https://", true) || v.startsWith("http://", true) -> "Pautan Laman Web" to "URL"
            v.startsWith("mailto:", true) || (v.contains("@") && !v.contains(" ")) -> "Alamat E-mel" to "E-mel"
            v.startsWith("tel:", true) || v.matches(Regex("^\\+?[0-9][0-9() .-]{6,}$")) -> "Nombor Telefon" to "Telefon"
            v.startsWith("smsto:", true) || v.startsWith("sms:", true) -> "Mesej SMS" to "SMS"
            v.startsWith("geo:", true) -> "Lokasi / Koordinat" to "Geo URI"
            v.startsWith("bitcoin:", true) || v.startsWith("upi:", true) || v.startsWith("payto:", true) || v.startsWith("000201") || v.startsWith("000202") -> "Malaysia National QR / DuitNow" to "DuitNow QR"
            v.matches(Regex("^[0-9]{13}$")) -> "Kod Produk" to "EAN-13"
            v.matches(Regex("^[0-9]{8}$")) -> "Kod Produk" to "EAN-8"
            v.matches(Regex("^[0-9]{12}$")) -> "Kod Produk" to "UPC-A"
            else -> "Teks / Data Barcode" to "Teks atau Barcode"
        }
    }
    private fun parseEmvTlv(data: String): List<Pair<String, String>> {
        val fields = mutableListOf<Pair<String, String>>()
        var i = 0
        while (i + 4 <= data.length) {
            val tag = data.substring(i, i + 2)
            val length = data.substring(i + 2, i + 4).toIntOrNull() ?: break
            val valueStart = i + 4
            val valueEnd = valueStart + length
            if (length < 0 || valueEnd > data.length) break
            fields.add(tag to data.substring(valueStart, valueEnd))
            i = valueEnd
            if (tag == "63") break
        }
        return fields
    }

    private fun paymentFields(raw: String): List<String> {
        val result = mutableListOf<String>()
        val top = parseEmvTlv(raw.trim())
        if (top.isEmpty()) return listOf("Data pembayaran: $raw")
        top.forEach { (tag, value) ->
            when (tag) {
                "00" -> result.add("Versi format: $value")
                "01" -> result.add("Jenis QR: " + when (value) {
                    "11" -> "Statik (jumlah dimasukkan oleh pembayar)"
                    "12" -> "Dinamik"
                    else -> value
                })
                in "26".."51" -> {
                    result.add("Maklumat akaun DuitNow: ")
                    parseEmvTlv(value).forEach { (subTag, subValue) ->
                        val label = when (subTag) {
                            "00" -> "Pengenal rangkaian pembayaran (AID)"
                            "01" -> "Kod penyedia / akaun pembayaran"
                            "02" -> "Rujukan akaun penerima"
                            else -> "Data akaun tambahan ($subTag)"
                        }
                        result.add("$label: $subValue")
                    }
                }
                "52" -> result.add("Kod kategori peniaga: $value")
                "53" -> result.add("Mata wang: " + when (value) {
                    "458" -> "MYR – Ringgit Malaysia"
                    else -> value
                })
                "54" -> result.add("Jumlah bayaran: RM $value")
                "55" -> result.add("Jenis caj: $value")
                "56" -> result.add("Kadar caj: $value")
                "57" -> result.add("Jumlah caj: $value")
                "58" -> result.add("Negara: " + if (value == "MY") "Malaysia" else value)
                "59" -> result.add("Nama penerima / peniaga: $value")
                "60" -> result.add("Bandar: $value")
                "62" -> {
                    parseEmvTlv(value).forEach { (subTag, subValue) ->
                        val label = when (subTag) {
                            "01" -> "Rujukan bil"
                            "05" -> "Rujukan penerima"
                            "07" -> "Maklumat terminal"
                            "08" -> "Tujuan transaksi"
                            "09" -> "Rujukan akaun"
                            else -> "Maklumat rujukan tambahan ($subTag)"
                        }
                        result.add("$label: $subValue")
                    }
                }
                "63" -> result.add("CRC / Semakan data: $value")
                else -> result.add("Data tambahan ($tag): $value")
            }
        }
        return result.filter { it.isNotBlank() }
    }
    private fun barcodeFormatName(format: Int): String = when (format) {
        Barcode.FORMAT_QR_CODE -> "QR Code"
        Barcode.FORMAT_AZTEC -> "Aztec"
        Barcode.FORMAT_CODABAR -> "Codabar"
        Barcode.FORMAT_CODE_39 -> "Code 39"
        Barcode.FORMAT_CODE_93 -> "Code 93"
        Barcode.FORMAT_CODE_128 -> "Code 128 / GS1-128"
        Barcode.FORMAT_DATA_MATRIX -> "Data Matrix"
        Barcode.FORMAT_EAN_8 -> "EAN-8"
        Barcode.FORMAT_EAN_13 -> "EAN-13"
        Barcode.FORMAT_ITF -> "ITF"
        Barcode.FORMAT_PDF417 -> "PDF417"
        Barcode.FORMAT_UPC_A -> "UPC-A"
        Barcode.FORMAT_UPC_E -> "UPC-E"
        else -> tr("Format tidak diketahui / rekod lama", "Unknown format / history record")
    }

    private fun showDetails(raw: String, format: Int = lastScannedFormatCode) {
        lastScannedValue = raw
        lastScannedFormatCode = format
        base(tr("Maklumat Terperinci", "Detailed Information"))
        currentPage = "details"
        val card = panel()
        val info = detectType(raw)
        card.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_qr_logo)
            contentDescription = "QR Scanner logo"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { bottomMargin = dp(8) })
        card.addView(text(tr("JENIS KANDUNGAN DIKESAN", "DETECTED CONTENT TYPE"), 11f, ORANGE, true))
        card.addView(text(info.first, 21f, INK, true))
        card.addView(text(tr("Format: ", "Format: ") + info.second, 13f, MUTED, true))
        card.addView(text(tr("Jenis kod: ", "Code format: ") + barcodeFormatName(format), 12f, MUTED, true))
        card.addView(text(tr("BUTIRAN MAKLUMAT", "INFORMATION DETAILS"), 12f, ORANGE, true).apply { setPadding(0, dp(14), 0, dp(6)) })
        val fields = when {
            raw.startsWith("WIFI:", true) -> raw.removePrefix("WIFI:").split(";").filter { it.contains(":") }.map {
                val key = it.substringBefore(":")
                val label = when (key) { "S" -> "Nama Wi-Fi (SSID)"; "T" -> "Keselamatan"; "P" -> "Kata laluan"; "H" -> "Rangkaian tersembunyi"; else -> key }
                "$label: " + it.substringAfter(":")
            }
            raw.startsWith("BEGIN:VCARD", true) -> raw.lines().filter { it.contains(":") && !it.startsWith("BEGIN") && !it.startsWith("END") }.map {
                val key = it.substringBefore(":").substringBefore(";")
                val label = when (key) { "FN", "N" -> "Nama"; "TEL" -> "Nombor telefon"; "EMAIL" -> "E-mel"; "ORG" -> "Organisasi"; "ADR" -> "Alamat"; "URL" -> "Laman web"; else -> key }
                "$label: " + it.substringAfter(":")
            }
            raw.startsWith("BEGIN:VEVENT", true) -> raw.lines().filter { it.contains(":") && !it.startsWith("BEGIN") && !it.startsWith("END") }.map {
                val key = it.substringBefore(":").substringBefore(";")
                val label = when (key) { "SUMMARY" -> "Tajuk acara"; "DTSTART" -> "Mula"; "DTEND" -> "Tamat"; "LOCATION" -> "Lokasi"; "DESCRIPTION" -> "Penerangan"; else -> key }
                "$label: " + it.substringAfter(":")
            }
            raw.startsWith("geo:", true) -> listOf("Koordinat: " + raw.removePrefix("geo:"))
            raw.startsWith("mailto:", true) -> listOf("Alamat e-mel: " + raw.removePrefix("mailto:"))
            raw.startsWith("tel:", true) -> listOf("Nombor telefon: " + raw.removePrefix("tel:"))
            raw.startsWith("smsto:", true) || raw.startsWith("sms:", true) -> listOf("Kandungan SMS: " + raw)
            raw.startsWith("https://", true) || raw.startsWith("http://", true) -> listOf("Pautan penuh: $raw", "Domain: " + Uri.parse(raw).host.orEmpty())
            raw.trim().removePrefix("\uFEFF").startsWith("000201") || raw.trim().removePrefix("\uFEFF").startsWith("000202") -> paymentFields(raw.trim().removePrefix("\uFEFF")).ifEmpty { listOf("Data pembayaran: $raw") }
            else -> listOf("Nilai yang diimbas: $raw")
        }.toMutableList()
        fields.add("Panjang data: ${raw.length} aksara")
        if (raw.all { it.isDigit() }) fields.add("Data angka: Ya")
        fields.forEach { field ->
            val row = panel().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
            row.addView(text(field.substringBefore(":").ifBlank { tr("Maklumat", "Information") }, 11f, MUTED, true))
            row.addView(text(field.substringAfter(":", field), 14f, INK, true))
            card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        }
        card.addView(button(tr("Salin semua maklumat", "Copy all details")) { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("QR details", raw)); toast(tr("Disalin", "Copied")) })
        if (raw.startsWith("geo:", true)) card.addView(button(tr("Buka peta", "Open map")) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(raw))) })
        card.addView(button(tr("Kembali", "Back")) { showResult(raw, format) })
        root.addView(card)
        addBanner()
    }
    private fun showQrTypes() {
        base(tr("QR Generator", "QR Generator"))
        currentPage = "qr_types"
        root.addView(text(tr("Pilih jenis kandungan untuk menjana kod QR.", "Choose the content type to generate a QR code."), 13f, MUTED))
        val types = listOf(
            Triple("Pautan / URL", "URL", android.R.drawable.ic_menu_view),
            Triple("Teks", "Text", android.R.drawable.ic_menu_edit),
            Triple("Wi-Fi", "Wi-Fi", android.R.drawable.ic_menu_manage),
            Triple("Telefon", "Phone", android.R.drawable.ic_menu_call),
            Triple("E-mel", "Email", android.R.drawable.ic_dialog_email),
            Triple("Kad kenalan", "vCard", android.R.drawable.ic_menu_myplaces),
            Triple("Lokasi", "Location", android.R.drawable.ic_menu_mylocation),
            Triple("SMS", "SMS", android.R.drawable.ic_dialog_email)
        )
        types.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { item ->
                row.addView(homeTile(item.first, item.third) { showGenerator(item.second) },
                    LinearLayout.LayoutParams(0, dp(88), 1f).apply { marginEnd = dp(7); marginStart = dp(7) })
            }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, dp(88), 1f))
            root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        root.addView(button(tr("Kembali", "Back")) { showHome() })
        addNativeSlot(root)
        addBanner()
    }
    private fun showGenerator(type: String) {
        currentGeneratorType = type
        base(tr("QR Generator", "QR Generator"))
        currentPage = "generator"
        root.addView(text(tr("Jenis: ", "Type: ") + type, 15f, ORANGE, true))
        val input = EditText(this).apply {
            hint = tr("Masukkan kandungan. Untuk vCard/Wi-Fi gunakan nilai dipisahkan ;", "Enter content. For vCard/Wi-Fi, separate values with ;")
            minLines = 3; gravity = Gravity.TOP; setPadding(dp(12), dp(12), dp(12), dp(12))
            setText(currentGeneratorInput)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { currentGeneratorInput = s?.toString().orEmpty() }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        root.addView(input, LinearLayout.LayoutParams(-1, dp(110)))
        val image = ImageView(this).apply { adjustViewBounds = true; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        root.addView(image, LinearLayout.LayoutParams(-1, dp(250)))
        var generated: Bitmap? = null
        root.addView(button("JANA QR") {
            val payload = makePayload(type, input.text.toString())
            if (payload.isBlank()) { toast(tr("Sila isi kandungan.", "Please enter content.")); return@button }
            try {
                val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 600, 600, mapOf(EncodeHintType.MARGIN to 1))
                val bmp = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
                for (x in 0 until 600) for (y in 0 until 600) bmp.setPixel(x, y, if (matrix[x,y]) ORANGE else Color.WHITE)
                generated = bmp
                image.setImageBitmap(bmp)
            } catch (_: Exception) { toast(tr("Gagal menjana QR.", "Failed to generate QR.")) }
        })
        root.addView(button("SIMPAN KE GALERI") { generated?.let { saveQr(it) } ?: toast("Jana QR dahulu.") })
        root.addView(button(tr("Kembali", "Back")) { showQrTypes() })
        addBanner()
    }
    private fun makePayload(type: String, input: String): String {
        val p = input.trim()
        if (p.isBlank()) return ""
        val a = p.split(";")
        return when(type) {
            "vCard" -> "BEGIN:VCARD\nVERSION:3.0\nFN:" + a.getOrElse(0){""} + "\nTEL:" + a.getOrElse(1){""} + "\nEMAIL:" + a.getOrElse(2){""} + "\nORG:" + a.getOrElse(3){""} + "\nEND:VCARD"
            "Wi-Fi" -> "WIFI:T:" + a.getOrElse(2){"WPA"} + ";S:" + a.getOrElse(0){""} + ";P:" + a.getOrElse(1){""} + ";;"
            "Email" -> "mailto:" + a.getOrElse(0){""} + "?subject=" + Uri.encode(a.getOrElse(1){""}) + "&body=" + Uri.encode(a.getOrElse(2){""})
            "Phone" -> "tel:" + p
            "SMS" -> "SMSTO:" + a.getOrElse(0){""} + ":" + a.getOrElse(1){""}
            "Location" -> "geo:" + p
            "Calendar" -> "BEGIN:VEVENT\nSUMMARY:" + a.getOrElse(0){""} + "\nDTSTART:" + a.getOrElse(1){""} + "\nDTEND:" + a.getOrElse(2){""} + "\nLOCATION:" + a.getOrElse(3){""} + "\nEND:VEVENT"
            else -> p
        }
    }
    private fun saveQr(bitmap: Bitmap) {
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "EarnPlayApps-QR-" + System.currentTimeMillis() + ".png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/QR Scanner")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw Exception("URI")
            contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            toast(tr("QR disimpan ke galeri.", "QR saved to gallery."))
        } catch (_: Exception) { toast(tr("Gagal menyimpan QR.", "Failed to save QR.")) }
    }

    private fun addBanner() {
        if (isPro()) return
        // Use an anchored adaptive banner sized to the actual content width.
        // A fixed 320x50 banner can fail to fit on narrower devices or padded layouts.
        val widthDp = ((resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt() - 40).coerceAtLeast(320)
        val adSize = AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(this, widthDp)
        val ad = AdView(this).apply {
            adUnitId = AdsConfig.BANNER
            setAdSize(adSize)
            setBackgroundColor(0xFFF7F9FC.toInt())
            adListener = object : AdListener() {
                override fun onAdLoaded() {
                    android.util.Log.d("QRScannerAds", "Scanner banner loaded")
                    visibility = View.VISIBLE
                }
                override fun onAdFailedToLoad(error: LoadAdError) {
                    android.util.Log.e("QRScannerAds", "Scanner banner failed: code=${error.code}, domain=${error.domain}, message=${error.message}")
                    android.os.Handler(mainLooper).postDelayed({
                        if (!isFinishing && !isDestroyed && adsInitialized && !isPro()) {
                            android.util.Log.d("QRScannerAds", "Retrying scanner banner")
                            loadAd(AdRequest.Builder().build())
                        }
                    }, 30_000L)
                }
            }
        }
        val bannerHeight = adSize.getHeightInPixels(this)
        val slot = FrameLayout(this).apply {
            setBackgroundColor(0xFFF7F9FC.toInt())
            minimumHeight = bannerHeight
            addView(ad, FrameLayout.LayoutParams(-1, bannerHeight, Gravity.CENTER))
        }
        root.addView(slot, LinearLayout.LayoutParams(-1, bannerHeight).apply {
            topMargin = dp(8)
            gravity = Gravity.CENTER_HORIZONTAL
        })
        if (adsInitialized) ad.loadAd(AdRequest.Builder().build()) else pendingBannerAds.add(ad)
    }
    private fun loadInterstitial() {
        if (isPro()) return
        InterstitialAd.load(this, AdsConfig.INTERSTITIAL, AdRequest.Builder().build(), object : InterstitialAdLoadCallback() {
            override fun onAdLoaded(ad: InterstitialAd) {
                interstitial = ad
                android.util.Log.d("QRScannerAds", "Interstitial loaded")
            }
            override fun onAdFailedToLoad(error: LoadAdError) {
                interstitial = null
                android.util.Log.e("QRScannerAds", "Interstitial failed: code=${error.code}, domain=${error.domain}, message=${error.message}")
                android.os.Handler(mainLooper).postDelayed({
                    if (!isFinishing && !isDestroyed && adsInitialized && !isPro()) loadInterstitial()
                }, 30_000L)
            }
        })
    }
    private fun loadNativeAd() {
        if (isPro() || nativeAdLoading || nativeAd != null) return
        nativeAdLoading = true
        val loader = AdLoader.Builder(this, AdsConfig.NATIVE)
            .forNativeAd { ad ->
                nativeAd?.destroy()
                nativeAd = ad
                nativeAdLoading = false
                runOnUiThread {
                    val target = pendingNativeParent ?: if (homeVisible) root else null
                    pendingNativeParent = null
                    target?.let { addNativeAd(it) }
                }
            }
            .withAdListener(object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) {
                    nativeAd = null
                    nativeAdLoading = false
                    pendingNativeParent = null
                    android.util.Log.e("QRScannerAds", "Native failed: code=${error.code}, domain=${error.domain}, message=${error.message}")
                    android.os.Handler(mainLooper).postDelayed({
                        if (!isFinishing && !isDestroyed && adsInitialized && !isPro()) loadNativeAd()
                    }, 30_000L)
                }
            })
            .build()
        loader.loadAd(AdRequest.Builder().build())
    }
    private fun addNativeSlot(parent: LinearLayout) {
        if (isPro()) return
        if (nativeAd != null) addNativeAd(parent) else { pendingNativeParent = parent; loadNativeAd() }
    }
    private fun addNativeAd(parent: LinearLayout) {
        if (isPro()) return
        val ad = nativeAd ?: return
        val view = NativeAdView(this)
        val card = panel()
        val media = com.google.android.gms.ads.nativead.MediaView(this).apply {
            setImageScaleType(ImageView.ScaleType.CENTER_CROP)
        }
        card.addView(text(tr("IKLAN PILIHAN", "SPONSORED"), 10f, ORANGE, true))
        card.addView(media, LinearLayout.LayoutParams(dp(148), dp(148)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(6)
            bottomMargin = dp(8)
        })
        val headline = text(ad.headline ?: tr("Cadangan untuk anda", "Recommended for you"), 15f, INK, true)
        val body = text(ad.body.orEmpty(), 12f, MUTED)
        val cta = text(ad.callToAction ?: tr("Ketahui lanjut", "Learn more"), 13f, ORANGE, true)
        card.addView(headline); card.addView(body); card.addView(cta)
        view.addView(card)
        view.mediaView = media
        view.headlineView = headline; view.bodyView = body; view.callToActionView = cta
        view.setNativeAd(ad)
        parent.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        nativeAd = null
    }
    private fun loadAppOpenAd() {
        if (isPro()) return
        AppOpenAd.load(this, AdsConfig.APP_OPEN, AdRequest.Builder().build(),
            object : AppOpenAd.AppOpenAdLoadCallback() {
                override fun onAdLoaded(ad: AppOpenAd) {
                    appOpenAd = ad
                    android.util.Log.d("QRScannerAds", "App Open loaded")
                }
                override fun onAdFailedToLoad(error: LoadAdError) {
                    appOpenAd = null
                    android.util.Log.e("QRScannerAds", "App Open failed: code=${error.code}, domain=${error.domain}, message=${error.message}")
                    android.os.Handler(mainLooper).postDelayed({
                        if (!isFinishing && !isDestroyed && adsInitialized && !isPro()) loadAppOpenAd()
                    }, 30_000L)
                }
            })
    }
    private fun showAppOpenIfReady() {
        if (isPro() || firstResume) { firstResume = false; return }
        val now = System.currentTimeMillis()
        if (appOpenCount >= 3 || now - lastAppOpenAt < 30_000L) return
        val ad = appOpenAd ?: run { loadAppOpenAd(); return }
        appOpenAd = null
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() { loadAppOpenAd() }
            override fun onAdFailedToShowFullScreenContent(error: AdError) { loadAppOpenAd() }
        }
        lastAppOpenAt = now; appOpenCount++
        ad.show(this)
    }
    override fun onResume() { super.onResume(); showAppOpenIfReady() }
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (currentPage == "home") {
            val now = System.currentTimeMillis()
            if (now - lastHomeBackAt < 2000L) finish()
            else {
                lastHomeBackAt = now
                toast(tr("Tekan sekali lagi untuk keluar", "Press back again to exit"))
            }
            return
        }
        lastHomeBackAt = 0L
        // Back navigation must never be delayed or blocked by an advertisement.
        navigateBack()
    }
    private fun navigateBack() {
        when (currentPage) {
            "scanner" -> { cameraProvider?.unbindAll(); handling = false; showHome() }
            "result" -> { handling = false; showHome() }
            "settings", "history", "qr_types", "details" -> showHome()
            "pro" -> showSettings()
            "generator" -> showQrTypes()
            else -> showHome()
        }
    }
    private fun loadRewarded() {
        if (isPro()) return
        RewardedAd.load(this, AdsConfig.REWARDED, AdRequest.Builder().build(), object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) {
                rewarded = ad
                android.util.Log.d("QRScannerAds", "Rewarded loaded")
            }
            override fun onAdFailedToLoad(error: LoadAdError) {
                rewarded = null
                android.util.Log.e("QRScannerAds", "Rewarded failed: code=${error.code}, domain=${error.domain}, message=${error.message}")
                android.os.Handler(mainLooper).postDelayed({
                    if (!isFinishing && !isDestroyed && adsInitialized && !isPro()) loadRewarded()
                }, 30_000L)
            }
        })
    }
    private fun showRewarded() {
        if (isPro()) { toast(tr("Anda sudah bebas iklan.", "You already have ad-free access.")); return }
        val ad = rewarded
        if (ad == null) { toast(tr("Iklan ganjaran belum tersedia. Cuba sebentar lagi.", "Rewarded ad is not ready yet. Try again shortly.")); loadRewarded(); return }
        rewarded = null
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() { loadRewarded() }
            override fun onAdFailedToShowFullScreenContent(error: AdError) { loadRewarded() }
        }
        ad.show(this) {
            prefs.edit().putInt("bonus_scans", prefs.getInt("bonus_scans", 0) + 1).apply()
            toast(tr("1 imbasan percuma telah ditambah.", "1 free scan has been added."))
        }
    }
    private fun toggleTorch() {
        torch = !torch
        activeCamera?.cameraControl?.enableTorch(torch)
    }
    private fun isMalay() = !prefs.getBoolean("english", false)
    private fun isPro() = prefs.getBoolean("pro_entitled", false)
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    override fun onDestroy() { cameraProvider?.unbindAll(); nativeAd?.destroy(); billingClient?.endConnection(); executor.shutdown(); super.onDestroy() }

    companion object {
        private const val LIFETIME_PRODUCT_ID = "qr_scanner_lifetime_ad_free"
        private const val ORANGE = 0xFFB58A45.toInt()
        private const val INK = 0xFF202938.toInt()
        private const val MUTED = 0xFF687386.toInt()
        private const val BG = 0xFFF4F6FA.toInt()
    }
}