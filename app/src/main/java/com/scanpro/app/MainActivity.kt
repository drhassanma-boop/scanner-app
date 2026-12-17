package com.scanpro.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.arabic.ArabicTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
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
    private var isBusy: Boolean = false
    private var isDarkMode: Boolean = false

    private lateinit var rootLayout: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var themeButton: Button
    private lateinit var scanButton: Button
    private lateinit var saveButton: Button
    private lateinit var shareButton: Button
    private lateinit var ocrButton: Button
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
                isBusy = false
                updateButtonsState()
                return@registerForActivityResult
            }

            isBusy = true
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
                    isBusy = false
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
            setPadding(dp(24), dp(36), dp(24), dp(36))
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(rootLayout)
        }

        setContentView(scroll)

        val logo = TextView(this).apply {
            text = "📄"
            textSize = 64f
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
            setPadding(0, dp(6), 0, dp(20))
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

        ocrButton = createButton("🔤  استخراج نص (OCR)", "#0891B2").apply {
            setOnClickListener { promptOcrLanguage() }
        }
        rootLayout.addView(ocrButton)

        libraryButton = createButton("📚  مكتبة المستندات", "#D97706").apply {
            setOnClickListener { showLibraryDialog() }
        }
        rootLayout.addView(libraryButton)

        statusView = TextView(this).apply {
            text = "جاهز لمسح المستندات"
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, dp(12))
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
            isBusy = state.getBoolean("saving", false)
            statusView.text = state.getString("status") ?: "جاهز لمسح المستندات"
        }

        applyTheme()
        updateButtonsState()
    }

    private fun promptOcrLanguage() {
        val targetUri = pdfUri ?: savedUri ?: return
        AlertDialog.Builder(this)
            .setTitle("اختر لغة استخراج النص (OCR)")
            .setItems(arrayOf("العربية (Arabic)", "الإنجليزية (English)")) { _, which ->
                val useArabic = (which == 0)
                extractTextFromPdfUri(targetUri, useArabic)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun extractTextFromPdfUri(uri: Uri, useArabic: Boolean) {
        isBusy = true
        val langLabel = if (useArabic) "العربية" else "الإنجليزية"
        statusView.text = "جارٍ استخراج النص ($langLabel)..."
        updateButtonsState()

        ioExecutor.execute {
            val recognizer = if (useArabic) {
                TextRecognition.getClient(ArabicTextRecognizerOptions.Builder().build())
            } else {
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            }

            var tempPdfFile: File? = null
            var pfd: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            val sb = StringBuilder()
            var errorMsg: String? = null

            try {
                tempPdfFile = File(cacheDir, "ocr_temp_${System.currentTimeMillis()}.pdf")
                contentResolver.openInputStream(uri)?.use { input ->
                    tempPdfFile.outputStream().use { out -> input.copyTo(out) }
                } ?: throw IllegalStateException("تعذر فتح ملف PDF")

                pfd = ParcelFileDescriptor.open(tempPdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(pfd)

                for (i in 0 until renderer.pageCount) {
                    val page = renderer.openPage(i)
                    val scale = 2
                    val bitmap = Bitmap.createBitmap(
                        page.width * scale,
                        page.height * scale,
                        Bitmap.Config.ARGB_8888
                    ).apply {
                        eraseColor(Color.WHITE)
                    }
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    page.close()

                    val inputImage = InputImage.fromBitmap(bitmap, 0)
                    val visionText = Tasks.await(recognizer.process(inputImage))
                    bitmap.recycle()

                    if (renderer.pageCount > 1) {
                        sb.append("--- صفحة ${i + 1} ---\n")
                    }
                    val pageText = visionText.text.trim()
                    sb.append(if (pageText.isNotEmpty()) pageText else "[لا يوجد نص واضح في هذه الصفحة]")
                    sb.append("\n\n")
                }
            } catch (e: Exception) {
                errorMsg = e.localizedMessage ?: "حدث خطأ أثناء استخراج النص"
            } finally {
                try {
                    renderer?.close()
                    pfd?.close()
                    tempPdfFile?.delete()
                    recognizer.close()
                } catch (_: Exception) {
                }
            }

            val finalText = sb.toString().trim()
            runOnUiThread {
                isBusy = false
                updateButtonsState()
                if (errorMsg != null) {
                    statusView.text = "تعذر استخراج النص"
                    AlertDialog.Builder(this)
                        .setTitle("تنبيه OCR")
                        .setMessage("تعذر إتمام استخراج النص:\n$errorMsg\n\nتأكد من اتصال الإنترنت لأول تحميل لنموذج اللغة إن لزم الأمر.")
                        .setPositiveButton("حسنًا", null)
                        .show()
                } else {
                    statusView.text = "اكتمل استخراج النص ($langLabel) ✓"
                    showExtractedTextDialog(
                        if (finalText.isNotEmpty()) finalText else "لم يتم العثور على نص في المستند."
                    )
                }
            }
        }
    }

    private fun showExtractedTextDialog(text: String) {
        val scroll = ScrollView(this).apply {
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        val tv = TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextIsSelectable(true)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        scroll.addView(tv)

        AlertDialog.Builder(this)
            .setTitle("النص المستخرج (OCR)")
            .setView(scroll)
            .setPositiveButton("نسخ النص") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("ScanPro OCR", text))
                Toast.makeText(this, "تم نسخ النص إلى الحافظة", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("مشاركة النص") { _, _ ->
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                startActivity(Intent.createChooser(shareIntent, "مشاركة النص المستخرج"))
            }
            .setNegativeButton("إغلاق", null)
            .show()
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
        isBusy = false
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
            .setItems(arrayOf("مشاركة الملف", "استخراج نص (OCR)", "حذف من المكتبة")) { _, actionIndex ->
                when (actionIndex) {
                    0 -> shareUri(uriForFile(file))
                    1 -> {
                        pdfUri = uriForFile(file)
                        updateButtonsState()
                        promptOcrLanguage()
                    }
                    2 -> {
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
        val hasPdf = pdfUri != null || savedUri != null
        scanButton.isEnabled = !isBusy
        themeButton.isEnabled = !isBusy
        libraryButton.isEnabled = !isBusy
        saveButton.isEnabled = !isBusy && pdfUri != null
        shareButton.isEnabled = !isBusy && hasPdf
        ocrButton.isEnabled = !isBusy && hasPdf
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
                dp(58)
            ).apply {
                setMargins(0, dp(6), 0, dp(6))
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
        outState.putBoolean("saving", isBusy)
        outState.putString("status", statusView.text.toString())
    }

    override fun onDestroy() {
        super.onDestroy()
        ioExecutor.shutdown()
    }
}

       
  
