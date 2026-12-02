package com.qrscanner.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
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
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.gms.ads.*
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors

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
    private var scans = 0
    private var handling = false
    private var torch = false
    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { decodeGallery(it) }
    }
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else toast("Kebenaran kamera diperlukan untuk mengimbas.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MobileAds.initialize(this) {}
        loadInterstitial()
        loadRewarded()
        showHome()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun text(value: String, size: Float = 15f, color: Int = INK, bold: Boolean = false): TextView =
        TextView(this).apply { text = value; textSize = size; setTextColor(color); if (bold) setTypeface(null, 1) }
    private fun button(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label; isAllCaps = false; textSize = 14f
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(ORANGE); cornerRadius = dp(15).toFloat()
            }
            elevation = dp(2).toFloat()
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setOnClickListener { action() }
        }
    private fun base(title: String) {
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(18), dp(20), dp(12)); setBackgroundColor(BG) }
        setContentView(root)
        root.addView(text("QR SCANNER", 12f, ORANGE, true))
        root.addView(text(title, 27f, INK, true).apply { setPadding(0, dp(5), 0, dp(14)) })
    }
    private fun showHome() {
        base(if (isMalay()) "Pengimbas QR & Barcode" else "QR & Barcode Scanner")
        val card = panel()
        card.addView(text(if (isMalay()) "Imbas dengan pantas" else "Scan instantly", 19f, INK, true))
        card.addView(text(if (isMalay()) "Halakan kamera pada kod QR atau barcode." else "Point your camera at a QR code or barcode.", 14f, MUTED).apply { setPadding(0, dp(8), 0, dp(16)) })
        card.addView(button(if (isMalay()) "MULA IMBAS" else "START SCANNING") { openScanner() })
        card.addView(button(if (isMalay()) "Pilih daripada Galeri" else "Choose from Gallery") { picker.launch("image/*") })
        card.addView(button(if (isMalay()) "Sejarah Imbasan" else "Scan History") { showHistory() })
        card.addView(button(if (isMalay()) "Tetapan" else "Settings") { showSettings() })
        root.addView(card, LinearLayout.LayoutParams(-1, -2))\n        root.addView(text(if (isMalay()) "Semua fungsi dalam satu aplikasi" else "Everything you need in one scanner", 12f, MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(8)) })
        addBanner()
    }
    private fun panel() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(18)); background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(22).toFloat(); setStroke(dp(1), 0xFFFFE2D0.toInt()) }; elevation = dp(3).toFloat() }
    private fun openScanner() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermission.launch(Manifest.permission.CAMERA); return
        }
        val launch = { showScanner() }
        if (!isPro() && scans > 0 && scans % 5 == 0 && interstitial != null) {
            interstitial?.show(this); interstitial = null; loadInterstitial(); launch()
        } else launch()
    }
    private fun showScanner() {
        base(if (isMalay()) "Imbas kod" else "Scan code")
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        val frame = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = dp(22).toFloat() }
            clipToOutline = true
            addView(preview, FrameLayout.LayoutParams(-1, dp(310)))
            val overlay = TextView(this@MainActivity).apply { text = "▢"; textSize = 190f; gravity = Gravity.CENTER; setTextColor(0xCCFFFFFF.toInt()) }
            addView(overlay, FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(frame, LinearLayout.LayoutParams(-1, dp(310)))
        status = text(if (isMalay()) "Letakkan kod dalam kotak" else "Place code inside the frame", 14f, MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(8)) }
        root.addView(status)
        root.addView(button(if (isMalay()) "Lampu suluh" else "Flashlight") { toggleTorch() })
        root.addView(button(if (isMalay()) "Imbas dari galeri" else "Scan from gallery") { picker.launch("image/*") })
        root.addView(button(if (isMalay()) "Kembali" else "Back") { cameraProvider?.unbindAll(); showHome() })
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
                        val value = codes.firstOrNull()?.rawValue
                        if (!value.isNullOrBlank() && !handling) {
                            handling = true
                            runOnUiThread { onScanned(value) }
                        }
                    }.addOnCompleteListener { proxy.close() }
            }
            try { provider.unbindAll(); activeCamera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUseCase, analysis) }
            catch (_: Exception) { toast("Kamera tidak dapat dimulakan.") }
        }, ContextCompat.getMainExecutor(this))
    }
    private fun onScanned(value: String) {
        scans++
        if (prefs.getBoolean("vibration", true)) {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (android.os.Build.VERSION.SDK_INT >= 26) vib.vibrate(VibrationEffect.createOneShot(90, VibrationEffect.DEFAULT_AMPLITUDE)) else @Suppress("DEPRECATION") vib.vibrate(90)
        }
        val history = prefs.getString("history", "").orEmpty().split("\n").filter { it.isNotBlank() }.toMutableList()
        history.add(0, value); prefs.edit().putString("history", history.distinct().take(100).joinToString("\n")).apply()
        cameraProvider?.unbindAll()
        showResult(value)
    }
    private fun showResult(value: String) {
        base(if (isMalay()) "Hasil imbasan" else "Scan result")
        val card = panel()
        card.addView(text(value, 16f, INK, true))
        card.addView(button(if (isMalay()) "Salin" else "Copy") { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("QR result", value)); toast("Disalin") })
        card.addView(button(if (isMalay()) "Kongsi" else "Share") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value), "Share")) })
        if (value.startsWith("https://") || value.startsWith("http://")) card.addView(button(if (isMalay()) "Buka pautan" else "Open link") { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value))) })
        card.addView(button(if (isMalay()) "Imbas lagi" else "Scan again") { handling = false; openScanner() })
        card.addView(button(if (isMalay()) "Utama" else "Home") { handling = false; showHome() })
        root.addView(card)
    }
    private fun decodeGallery(uri: Uri) {
        try {
            val image = InputImage.fromFilePath(this, uri)
            BarcodeScanning.getClient().process(image)
                .addOnSuccessListener { list -> val v = list.firstOrNull()?.rawValue; if (v != null) onScanned(v) else toast("Kod tidak ditemui.") }
                .addOnFailureListener { toast("Gagal membaca imej.") }
        } catch (_: Exception) { toast("Imej tidak dapat dibuka.") }
    }
    private fun showHistory() {
        base(if (isMalay()) "Sejarah imbasan" else "Scan history")
        val values = prefs.getString("history", "").orEmpty().split("\n").filter { it.isNotBlank() }
        if (values.isEmpty()) root.addView(text(if (isMalay()) "Belum ada rekod." else "No history yet.", 15f, MUTED))
        values.forEach { value -> root.addView(text(value, 14f, INK).apply { setPadding(dp(8), dp(10), dp(8), dp(10)); setOnClickListener { showResult(value) } }) }
        root.addView(button(if (isMalay()) "Padam sejarah" else "Clear history") { prefs.edit().remove("history").apply(); showHistory() })
        root.addView(button("Kembali") { showHome() })
    }
    private fun showSettings() {
        base(if (isMalay()) "Tetapan" else "Settings")
        val language = button(if (isMalay()) "Bahasa: BM / English" else "Language: English / BM") { prefs.edit().putBoolean("english", isMalay()).apply(); showSettings() }
        root.addView(language)
        val vibration = Switch(this).apply { text = if (isMalay()) "Getaran" else "Vibration"; isChecked = prefs.getBoolean("vibration", true); setOnCheckedChangeListener { _, b -> prefs.edit().putBoolean("vibration", b).apply() } }
        root.addView(vibration)
        root.addView(text(if (isMalay()) "Tema" else "Theme", 18f, INK, true).apply { setPadding(0, dp(16), 0, dp(6)) })
        listOf("Orange", "Red", "Purple", "Green", "Blue").forEach { name ->
            root.addView(button(name + if (prefs.getString("theme", "Orange") == name) " ✓" else "") {
                if (name != "Orange" && !isPro()) { showPro(); return@button }
                prefs.edit().putString("theme", name).apply(); showSettings()
            })
        }
        root.addView(button("QR Scanner PRO") { showPro() })
        root.addView(button("Kembali") { showHome() })
    }
    private fun showPro() {
        base("QR Scanner PRO")
        root.addView(text("Tema premium dan pengalaman tanpa iklan.", 16f, INK))
        root.addView(text("Status PRO hanya aktif selepas pengesahan langganan sebenar.", 13f, MUTED))
        root.addView(button("Tonton iklan untuk 1 imbasan bonus") {
            if (rewarded == null) { toast("Iklan belum tersedia."); loadRewarded() }
            else { rewarded?.show(this) { toast("Imbasan bonus diberikan.") }; rewarded = null; loadRewarded() }
        })
        root.addView(button("Kembali") { showSettings() })
    }
    private fun addBanner() {
        if (isPro()) return
        val ad = AdView(this).apply { adUnitId = AdsConfig.BANNER; setAdSize(AdSize.BANNER) }
        root.addView(ad, LinearLayout.LayoutParams(-1, -2))
        ad.loadAd(AdRequest.Builder().build())
    }
    private fun loadInterstitial() {
        if (isPro()) return
        InterstitialAd.load(this, AdsConfig.INTERSTITIAL, AdRequest.Builder().build(), object : InterstitialAdLoadCallback() {
            override fun onAdLoaded(ad: InterstitialAd) { interstitial = ad }
        })
    }
    private fun loadRewarded() {
        if (isPro()) return
        RewardedAd.load(this, AdsConfig.REWARDED, AdRequest.Builder().build(), object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) { rewarded = ad }
        })
    }
    private fun toggleTorch() {
        torch = !torch
        activeCamera?.cameraControl?.enableTorch(torch)
    }
    private fun isMalay() = !prefs.getBoolean("english", false)
    private fun isPro() = prefs.getBoolean("pro_entitled", false)
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    override fun onDestroy() { cameraProvider?.unbindAll(); executor.shutdown(); super.onDestroy() }

    companion object {
        private const val ORANGE = 0xFFF07824.toInt()
        private const val INK = 0xFF20242B.toInt()
        private const val MUTED = 0xFF737B86.toInt()
        private const val BG = 0xFFF7F8FA.toInt()
    }
}