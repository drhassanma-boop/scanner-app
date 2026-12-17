package com.scanpro.app

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val prefs by lazy {
        getSharedPreferences("scan_pro_prefs", MODE_PRIVATE)
    }

    private val scansDir by lazy {
        File(filesDir, "scans").apply { mkdirs() }
    }

    private var pdfUri: Uri? = null
    private var savedUri: Uri? = null
    private var isSaving: Boolean = false
    private var isDarkMode: Boolean = false

    private lateinit var rootLayout: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var themeButton: Button
    private lateinit var scanButton: Button
    private lateinit var saveButton: Button
    private lateinit var shareButton: Button
    private lateinit var libraryButton: Button
    private lateinit var statusView: TextView
    private lateinit var footerView: TextView

    private val scanner by lazy {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(100)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()

        GmsDocumentScanning.getClient(options)
    }

        private val scanLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val document = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
                val pdf = document?.pdf

                if (pdf != null) {
                    statusView.text = "جارٍ تجهيز المستند..."
                    updateButtonsState()

                    ioExecutor.execute {
                        var preparedUri: Uri? = null
                        try {
                            val tempFile = File(scansDir, "Temp_Scan_${System.currentTimeMillis()}.pdf")
                            contentResolver.openInputStream(pdf.uri)?.use { input ->
                                tempFile.outputStream().use { output ->
                                    input.copyTo(output)
                                    output.flush()
                                }
                            }
                            if (tempFile.exists() && tempFile.length() > 0L) {
                                preparedUri = uriForFile(tempFile)
                            }
                        } catch (_: Exception) {
                            preparedUri = null
                        }

                        runOnUiThread {
                            pdfUri = preparedUri ?: pdf.uri
                            savedUri = null
                            statusView.text = "تم المسح بنجاح ✓\nعدد الصفحات: ${pdf.pageCount}"
                            updateButtonsState()
                        }
                    }
                } else {
                    statusView.text = "تعذر إنشاء ملف PDF"
                    updateButtonsState()
                }
            } else {
                statusView.text = "تم إلغاء المسح"
                updateButtonsState()
            }
        }

    private val saveLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { destination ->
            val source = pdfUri
            if (destination == null || source == null) {
                isSaving = false
                updateButtonsState()
                return@registerForActivityResult
            }

            isSaving = true
            statusView.text = "جارٍ حفظ المستند..."
            updateButtonsState()

            ioExecutor.execute {
                var success = false
                var internalFile: File? = null
                try {
                    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val targetInternal = File(scansDir, "ScanPro_$timestamp.pdf")

                    contentResolver.openInputStream(source)?.use { input ->
                        contentResolver.openOutputStream(destination)?.use { output ->
                            input.copyTo(output)
                            output.flush()
                        }
                        contentResolver.openInputStream(source)?.use { inputForLib ->
                            targetInternal.outputStream().use { libOut ->
                                inputForLib.copyTo(libOut)
                                libOut.flush()
                            }
                        }
                        internalFile = targetInternal
                        success = true
                    }
                } catch (_: Exception) {
                    success = false
                }

                runOnUiThread {
                    isSaving = false
                    if (pdfUri == source) {
                        if (success) {
                            savedUri = destination
                            internalFile?.let { file ->
                                pdfUri = uriForFile(file)
                            }
                            statusView.text = "تم حفظ ملف PDF وإضافته للمكتبة ✓"
                        } else {
                            statusView.text = "تعذر حفظ الملف"
                        }
                    }
                    updateButtonsState()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        supportActionBar?.hide()
        isDarkMode = prefs.getBoolean("dark_mode", false)

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(24), dp(40), dp(24), dp(40))
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(rootLayout)
        }

        setContentView(scroll)

        val logo = TextView(this).apply {
            text = "📄"
            textSize = 66f
            gravity = Gravity.CENTER
        }
        rootLayout.addView(logo)

        titleView = TextView(this).apply {
            text = "Scan Pro"
            textSize = 34f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
        }
        rootLayout.addView(titleView)

        subtitleView = TextView(this).apply {
            text = "الماسح الذكي للمستندات"
            textSize = 19f
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(24))
        }
        rootLayout.addView(subtitleView)

        themeButton = createButton(
            if (isDarkMode) "☀️  الوضع النهاري" else "🌙  الوضع الليلي",
            "#334155"
        ).apply {
            setOnClickListener { toggleDarkMode() }
        }
        rootLayout.addView(themeButton)

        scanButton = createButton("📷  مسح مستند أو اختيار صورة", "#2563EB").apply {
            setOnClickListener { startScanner() }
        }
        rootLayout.addView(scanButton)

        saveButton = createButton("📥  حفظ ملف PDF", "#059669").apply {
            setOnClickListener {
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                saveLauncher.launch("ScanPro_$timestamp.pdf")
            }
        }
        rootLayout.addView(saveButton)

        shareButton = createButton("📤  مشاركة المستند", "#7C3AED").apply {
            setOnClickListener { shareCurrentPDF() }
        }
        rootLayout.addView(shareButton)

        libraryButton = createButton("📚  مكتبة المستندات", "#D97706").apply {
            setOnClickListener { showLibraryDialog() }
        }
        rootLayout.addView(libraryButton)

        statusView = TextView(this).apply {
            text = "جاهز لمسح المستندات"
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(14))
        }
        rootLayout.addView(statusView)

        footerView = TextView(this).apply {
            text = "معالجة محلية • بدون علامة مائية"
            textSize = 13f
            gravity = Gravity.CENTER
        }
        rootLayout.addView(footerView)

        savedInstanceState?.let { state ->
            pdfUri = state.getString("pdf")?.let(Uri::parse)
            savedUri = state.getString("saved")?.let(Uri::parse)
            isSaving = state.getBoolean("saving", false)
            statusView.text = state.getString("status") ?: "جاهز لمسح المستندات"
        }

        applyTheme()
        updateButtonsState()
    }

    private fun toggleDarkMode() {
        isDarkMode = !isDarkMode
        prefs.edit().putBoolean("dark_mode", isDarkMode).apply()
        themeButton.text = if (isDarkMode) "☀️  الوضع النهاري" else "🌙  الوضع الليلي"
        applyTheme()
    }

    private fun applyTheme() {
        if (isDarkMode) {
            rootLayout.setBackgroundColor(Color.parseColor("#0F172A"))
            titleView.setTextColor(Color.parseColor("#F8FAFC"))
            subtitleView.setTextColor(Color.parseColor("#CBD5E1"))
            statusView.setTextColor(Color.parseColor("#E2E8F0"))
            footerView.setTextColor(Color.parseColor("#94A3B8"))
        } else {
            rootLayout.setBackgroundColor(Color.parseColor("#F1F5F9"))
            titleView.setTextColor(Color.parseColor("#0F172A"))
            subtitleView.setTextColor(Color.parseColor("#475569"))
            statusView.setTextColor(Color.parseColor("#334155"))
            footerView.setTextColor(Color.parseColor("#64748B"))
        }
    }

    private fun startScanner() {
        isSaving = false
        statusView.text = "جارٍ تشغيل الماسح الضوئي..."
        updateButtonsState()

        scanner.getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                val request = IntentSenderRequest.Builder(sender).build()
                scanLauncher.launch(request)
            }
            .addOnFailureListener {
                statusView.text = "تعذر تشغيل الماسح. تحقق من خدمات Google Play والاتصال بالإنترنت."
                updateButtonsState()
            }
    }

    private fun shareUri(uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("ScanPro PDF", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "مشاركة المستند"))
    }

    private fun shareCurrentPDF() {
        val uriToShare = savedUri ?: pdfUri ?: return
        shareUri(uriToShare)
    }

    private fun showLibraryDialog() {
        val files = scansDir.listFiles { file ->
            file.isFile && file.extension.equals("pdf", ignoreCase = true)
        }?.sortedByDescending { it.lastModified() } ?: emptyList()

        if (files.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("مكتبة المستندات")
                .setMessage("لا توجد مستندات محفوظة في المكتبة الداخلية بعد.")
                .setPositiveButton("حسنًا", null)
                .show()
            return
        }

        val names = files.map { it.name }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("مكتبة المستندات (${files.size})")
            .setItems(names) { _, which ->
                val chosenFile = files[which]
                showFileActionsDialog(chosenFile)
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun showFileActionsDialog(file: File) {
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(arrayOf("مشاركة الملف", "حذف من المكتبة")) { _, actionIndex ->
                when (actionIndex) {
                    0 -> shareUri(uriForFile(file))
                    1 -> {
                        if (file.delete()) {
                            statusView.text = "تم حذف ${file.name} من المكتبة"
                        } else {
                            statusView.text = "تعذر حذف الملف"
                        }
                    }
                }
            }
            .setNegativeButton("رجوع") { _, _ -> showLibraryDialog() }
            .show()
    }

    private fun uriForFile(file: File): Uri {
        return FileProvider.getUriForFile(
            this,
            "${applicationContext.packageName}.fileprovider",
            file
        )
    }

    private fun updateButtonsState() {
        scanButton.isEnabled = !isSaving
        themeButton.isEnabled = !isSaving
        libraryButton.isEnabled = !isSaving
        saveButton.isEnabled = !isSaving && pdfUri != null
        shareButton.isEnabled = !isSaving && (savedUri != null || pdfUri != null)
    }

    private fun createButton(title: String, color: String): Button {
        return Button(this).apply {
            text = title
            textSize = 17f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            backgroundTintList = null

            background = GradientDrawable().apply {
                setColor(Color.parseColor(color))
                cornerRadius = dp(16).toFloat()
            }

            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(60)
            ).apply {
                setMargins(0, dp(7), 0, dp(7))
            }
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pdf", pdfUri?.toString())
        outState.putString("saved", savedUri?.toString())
        outState.putBoolean("saving", isSaving)
        outState.putString("status", statusView.text.toString())
    }

    override fun onDestroy() {
        super.onDestroy()
        ioExecutor.shutdown()
    }
}
