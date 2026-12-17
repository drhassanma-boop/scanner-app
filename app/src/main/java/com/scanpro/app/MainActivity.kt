package com.scanpro.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfDocument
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
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    private enum class EnhancementStrength(
        val label: String,
        val flattenStrength: Float,
        val whiteThreshold: Float,
        val contrastWithFlatten: Float,
        val brightnessWithFlatten: Float,
        val contrastOnlyBoost: Float,
        val brightnessOnlyBoost: Float
    ) {
        LIGHT(
            label = "خفيف (حماية قصوى للنصوص والكسور)",
            flattenStrength = 0.45f,
            whiteThreshold = 244f,
            contrastWithFlatten = 1.12f,
            brightnessWithFlatten = 3f,
            contrastOnlyBoost = 1.20f,
            brightnessOnlyBoost = 4f
        ),
        BALANCED(
            label = "متوازن (موصى به للمستندات)",
            flattenStrength = 0.70f,
            whiteThreshold = 238f,
            contrastWithFlatten = 1.22f,
            brightnessWithFlatten = 5f,
            contrastOnlyBoost = 1.32f,
            brightnessOnlyBoost = 6f
        ),
        STRONG(
            label = "قوي (للخلفيات الداكنة أو الباهتة جدًا)",
            flattenStrength = 0.90f,
            whiteThreshold = 232f,
            contrastWithFlatten = 1.34f,
            brightnessWithFlatten = 8f,
            contrastOnlyBoost = 1.45f,
            brightnessOnlyBoost = 8f
        )
    }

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

    // حالة تصوير البطاقة من الوجهين
    private var idScanMode: Boolean = false
    private var awaitingBackId: Boolean = false
    private var frontIdBitmap: Bitmap? = null

    private lateinit var rootLayout: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var themeButton: Button
    private lateinit var scanButton: Button
    private lateinit var idScanButton: Button
    private lateinit var pickFileButton: Button
    private lateinit var enhanceButton: Button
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
                    if (idScanMode) {
                        handleIdScanStep(pdf.uri)
                    } else {
                        handleStandardScanResult(pdf.uri, pdf.pageCount)
                    }
                } else {
                    resetIdScanState()
                    statusView.text = "تعذر إنشاء ملف PDF"
                    updateButtonsState()
                }
            } else {
                resetIdScanState()
                statusView.text = "تم إلغاء المسح"
                updateButtonsState()
            }
        }

    private val pickFileLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult

            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
            }

            pdfUri = uri
            savedUri = uri
            statusView.text = "تم اختيار ملف من الهاتف ✓"
            updateButtonsState()
            extractTextFromUri(uri)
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
            setPadding(dp(22), dp(24), dp(22), dp(24))
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(rootLayout)
        }

        setContentView(scroll)

        val logo = TextView(this).apply {
            text = "📄"
            textSize = 54f
            gravity = Gravity.CENTER
        }
        rootLayout.addView(logo)

        titleView = TextView(this).apply {
            text = "Scan Pro"
            textSize = 30f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
        }
        rootLayout.addView(titleView)

        subtitleView = TextView(this).apply {
            text = "الماسح الذكي للمستندات"
            textSize = 17f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(12))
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
            setOnClickListener {
                resetIdScanState()
                startScanner()
            }
        }
        rootLayout.addView(scanButton)

        idScanButton = createButton("🪪  مسح بطاقة (وجهين)", "#4F46E5").apply {
            setOnClickListener { startTwoSidedIdScan() }
        }
        rootLayout.addView(idScanButton)

        pickFileButton = createButton("📂  اختيار ملف من الهاتف (OCR)", "#0F766E").apply {
            setOnClickListener {
                pickFileLauncher.launch(arrayOf("application/pdf", "image/*"))
            }
        }
        rootLayout.addView(pickFileButton)

        enhanceButton = createButton("✨  تحسين المستند", "#BE185D").apply {
            setOnClickListener { showEnhancementDialog() }
        }
        rootLayout.addView(enhanceButton)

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
            setOnClickListener { startOcrForCurrentDocument() }
        }
        rootLayout.addView(ocrButton)

        libraryButton = createButton("📚  مكتبة المستندات", "#D97706").apply {
            setOnClickListener { showLibraryDialog() }
        }
        rootLayout.addView(libraryButton)

        statusView = TextView(this).apply {
            text = "جاهز لمسح المستندات"
            textSize = 15.5f
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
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

    // ==================== مسح البطاقة من الوجهين ====================

    private fun startTwoSidedIdScan() {
        resetIdScanState()
        idScanMode = true
        awaitingBackId = false
        statusView.text = "وضع البطاقة: صوّر الوجه الأمامي أولًا"
        startScanner()
    }

    private fun resetIdScanState() {
        idScanMode = false
        awaitingBackId = false
        frontIdBitmap?.recycle()
        frontIdBitmap = null
    }

    private fun handleIdScanStep(scannedPdfUri: Uri) {
        isBusy = true
        statusView.text = if (!awaitingBackId) {
            "جارٍ تجهيز الوجه الأمامي..."
        } else {
            "جارٍ دمج الوجهين في ملف PDF..."
        }
        updateButtonsState()

        ioExecutor.execute {
            val rendered = renderFirstPageToBitmap(scannedPdfUri)
            if (rendered == null) {
                runOnUiThread {
                    isBusy = false
                    resetIdScanState()
                    statusView.text = "تعذر قراءة صورة البطاقة"
                    updateButtonsState()
                }
                return@execute
            }

            if (!awaitingBackId) {
                frontIdBitmap?.recycle()
                frontIdBitmap = rendered
                awaitingBackId = true

                runOnUiThread {
                    isBusy = false
                    statusView.text = "تم التقاط الوجه الأمامي ✓"
                    updateButtonsState()

                    AlertDialog.Builder(this)
                        .setTitle("الوجه الخلفي للبطاقة")
                        .setMessage("تم التقاط الوجه الأمامي بنجاح. هل تريد تصوير الوجه الخلفي الآن؟")
                        .setPositiveButton("تصوير الوجه الخلفي") { _, _ ->
                            startScanner()
                        }
                        .setNegativeButton("إلغاء") { _, _ ->
                            resetIdScanState()
                            statusView.text = "تم إلغاء مسح البطاقة"
                            updateButtonsState()
                        }
                        .setCancelable(false)
                        .show()
                }
            } else {
                val front = frontIdBitmap
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val outFile = File(scansDir, "ScanPro_ID_$timestamp.pdf")
                val merged = if (front != null && !front.isRecycled) {
                    mergeFrontAndBackToPdf(front, rendered, outFile)
                } else {
                    false
                }

                rendered.recycle()
                resetIdScanState()

                runOnUiThread {
                    isBusy = false
                    if (merged && outFile.exists()) {
                        val fileUri = uriForFile(outFile)
                        pdfUri = fileUri
                        savedUri = null
                        statusView.text = "تم إنشاء ملف البطاقة (وجهين) في صفحة واحدة ✓"
                    } else {
                        statusView.text = "تعذر دمج وجهي البطاقة"
                    }
                    updateButtonsState()
                }
            }
        }
    }

    private fun renderFirstPageToBitmap(uri: Uri): Bitmap? {
        var tempFile: File? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        return try {
            tempFile = File(cacheDir, "id_page_${System.currentTimeMillis()}.pdf")
            contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { out -> input.copyTo(out) }
            } ?: return null

            pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            if (renderer.pageCount <= 0) return null

            val page = renderer.openPage(0)
            val scale = 2
            val bitmap = Bitmap.createBitmap(
                max(1, page.width * scale),
                max(1, page.height * scale),
                Bitmap.Config.ARGB_8888
            ).apply {
                eraseColor(Color.WHITE)
            }
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            page.close()
            bitmap
        } catch (_: Exception) {
            null
        } finally {
            try {
                renderer?.close()
                pfd?.close()
                tempFile?.delete()
            } catch (_: Exception) {
            }
        }
    }

    private fun mergeFrontAndBackToPdf(front: Bitmap, back: Bitmap, outputFile: File): Boolean {
        val pdfDocument = PdfDocument()
        return try {
            val pageWidth = 1240
            val cardMargin = 48
            val labelSpace = 36
            val usableWidth = pageWidth - (cardMargin * 2)

            val frontScaled = scaleToWidth(front, usableWidth)
            val backScaled = scaleToWidth(back, usableWidth)
            val pageHeight = max(
                1754,
                frontScaled.height + backScaled.height + (cardMargin * 3) + (labelSpace * 2)
            )

            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create()
            val page = pdfDocument.startPage(pageInfo)
            val canvas = page.canvas

            canvas.drawColor(Color.WHITE)

            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.DKGRAY
                textSize = 24f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }

            val frontTop = cardMargin + labelSpace
            canvas.drawText("الوجه الأمامي (Front)", cardMargin.toFloat(), cardMargin + 22f, labelPaint)
            canvas.drawBitmap(frontScaled, cardMargin.toFloat(), frontTop.toFloat(), null)

            val backLabelY = frontTop + frontScaled.height + cardMargin + 22f
            val backTop = frontTop + frontScaled.height + cardMargin + labelSpace
            canvas.drawText("الوجه الخلفي (Back)", cardMargin.toFloat(), backLabelY, labelPaint)
            canvas.drawBitmap(backScaled, cardMargin.toFloat(), backTop.toFloat(), null)

            pdfDocument.finishPage(page)

            FileOutputStream(outputFile).use { out ->
                pdfDocument.writeTo(out)
                out.flush()
            }

            frontScaled.recycle()
            backScaled.recycle()
            outputFile.exists() && outputFile.length() > 0L
        } catch (_: Exception) {
            false
        } finally {
            pdfDocument.close()
        }
    }

    private fun scaleToWidth(bitmap: Bitmap, targetWidth: Int): Bitmap {
        if (bitmap.width == targetWidth) {
            return bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        val ratio = targetWidth.toFloat() / bitmap.width.toFloat()
        val targetHeight = max(1, (bitmap.height * ratio).toInt())
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
    }

    private fun handleStandardScanResult(scannedUri: Uri, pageCount: Int) {
        isBusy = true
        statusView.text = "جارٍ تجهيز المستند..."
        updateButtonsState()

        ioExecutor.execute {
            var preparedUri: Uri? = null
            try {
                val tempFile = File(scansDir, "Temp_Scan_${System.currentTimeMillis()}.pdf")
                contentResolver.openInputStream(scannedUri)?.use { input ->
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
                isBusy = false
                pdfUri = preparedUri ?: scannedUri
                savedUri = null
                statusView.text = "تم المسح بنجاح ✓\nعدد الصفحات: $pageCount"
                updateButtonsState()
            }
        }
    }

    // ==================== تحسين الصور والمستندات ====================

    private fun showEnhancementDialog() {
        val targetUri = pdfUri ?: savedUri ?: return
        val options = arrayOf(
            "إزالة الظلال وآثار طيات الورق",
            "تحسين المستندات الباهتة والصور القديمة"
        )
        val checked = booleanArrayOf(true, true)
        val strengths = EnhancementStrength.entries.toTypedArray()
        val strengthLabels = strengths.map { it.label }.toTypedArray()
        var selectedStrengthIndex = 1 // متوازن افتراضيًا

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }

        val optionsLabel = TextView(this).apply {
            text = "نوع المعالجة:"
            setTypeface(null, Typeface.BOLD)
            textSize = 15f
            setPadding(0, 0, 0, dp(6))
        }
        container.addView(optionsLabel)

        val option1 = android.widget.CheckBox(this).apply {
            text = options[0]
            isChecked = checked[0]
            setOnCheckedChangeListener { _, isChecked -> checked[0] = isChecked }
        }
        val option2 = android.widget.CheckBox(this).apply {
            text = options[1]
            isChecked = checked[1]
            setOnCheckedChangeListener { _, isChecked -> checked[1] = isChecked }
        }
        container.addView(option1)
        container.addView(option2)

        val strengthTitle = TextView(this).apply {
            text = "شدة التحسين:"
            setTypeface(null, Typeface.BOLD)
            textSize = 15f
            setPadding(0, dp(12), 0, dp(6))
        }
        container.addView(strengthTitle)

        val strengthValueView = TextView(this).apply {
            text = strengthLabels[selectedStrengthIndex]
            textSize = 14f
            setPadding(0, 0, 0, dp(6))
        }
        container.addView(strengthValueView)

        val chooseStrengthBtn = Button(this).apply {
            text = "اختيار مستوى الشدة"
            isAllCaps = false
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("مستوى شدة التحسين")
                    .setSingleChoiceItems(strengthLabels, selectedStrengthIndex) { dialog, which ->
                        selectedStrengthIndex = which
                        strengthValueView.text = strengthLabels[selectedStrengthIndex]
                        dialog.dismiss()
                    }
                    .show()
            }
        }
        container.addView(chooseStrengthBtn)

        AlertDialog.Builder(this)
            .setTitle("خيارات تحسين المستند")
            .setView(container)
            .setPositiveButton("تطبيق التحسين") { _, _ ->
                val removeShadows = checked[0]
                val boostFaded = checked[1]
                if (!removeShadows && !boostFaded) {
                    Toast.makeText(this, "اختر خيارًا واحدًا على الأقل", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                applyEnhancementToDocument(
                    uri = targetUri,
                    removeShadowsAndCreases = removeShadows,
                    boostFadedText = boostFaded,
                    strength = strengths[selectedStrengthIndex]
                )
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun applyEnhancementToDocument(
        uri: Uri,
        removeShadowsAndCreases: Boolean,
        boostFadedText: Boolean,
        strength: EnhancementStrength
    ) {
        isBusy = true
        statusView.text = "جارٍ تحسين المستند (${strength.name})..."
        updateButtonsState()

        ioExecutor.execute {
            var tempFile: File? = null
            var pfd: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            val pdfDocument = PdfDocument()
            var errorMsg: String? = null
            var outFile: File? = null

            try {
                val mimeType = contentResolver.getType(uri) ?: ""
                val isImage = mimeType.startsWith("image/")
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                outFile = File(scansDir, "ScanPro_Enhanced_$timestamp.pdf")

                if (isImage) {
                    val rawBitmap = contentResolver.openInputStream(uri)?.use { input ->
                        BitmapFactory.decodeStream(input)
                    } ?: throw IllegalStateException("تعذر قراءة الصورة")

                    val enhanced = enhanceDocumentBitmap(
                        rawBitmap,
                        removeShadowsAndCreases,
                        boostFadedText,
                        strength
                    )
                    if (enhanced !== rawBitmap) rawBitmap.recycle()

                    writeBitmapToSinglePagePdf(pdfDocument, enhanced, outFile)
                    enhanced.recycle()
                } else {
                    tempFile = File(cacheDir, "enhance_temp_${System.currentTimeMillis()}.pdf")
                    contentResolver.openInputStream(uri)?.use { input ->
                        tempFile.outputStream().use { out -> input.copyTo(out) }
                    } ?: throw IllegalStateException("تعذر فتح ملف PDF")

                    pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    renderer = PdfRenderer(pfd)

                    for (i in 0 until renderer.pageCount) {
                        val page = renderer.openPage(i)
                        val scale = 2
                        val pageBitmap = Bitmap.createBitmap(
                            max(1, page.width * scale),
                            max(1, page.height * scale),
                            Bitmap.Config.ARGB_8888
                        ).apply {
                            eraseColor(Color.WHITE)
                        }
                        page.render(pageBitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        page.close()

                        val enhancedPage = enhanceDocumentBitmap(
                            pageBitmap,
                            removeShadowsAndCreases,
                            boostFadedText,
                            strength
                        )
                        if (enhancedPage !== pageBitmap) pageBitmap.recycle()

                        val pageInfo = PdfDocument.PageInfo.Builder(
                            enhancedPage.width,
                            enhancedPage.height,
                            i + 1
                        ).create()
                        val pdfPage = pdfDocument.startPage(pageInfo)
                        pdfPage.canvas.drawBitmap(enhancedPage, 0f, 0f, null)
                        pdfDocument.finishPage(pdfPage)
                        enhancedPage.recycle()
                    }

                    FileOutputStream(outFile).use { fos ->
                        pdfDocument.writeTo(fos)
                        fos.flush()
                    }
                }

                if (outFile == null || !outFile.exists() || outFile.length() == 0L) {
                    throw IllegalStateException("تعذر إنشاء ملف PDF المحسّن")
                }
            } catch (e: Exception) {
                errorMsg = e.localizedMessage ?: "حدث خطأ أثناء التحسين"
            } finally {
                try {
                    pdfDocument.close()
                    renderer?.close()
                    pfd?.close()
                    tempFile?.delete()
                } catch (_: Exception) {
                }
            }

            runOnUiThread {
                isBusy = false
                if (errorMsg != null || outFile == null) {
                    statusView.text = "تعذر تحسين المستند"
                    AlertDialog.Builder(this)
                        .setTitle("تنبيه التحسين")
                        .setMessage("تعذر إتمام التحسين:\n${errorMsg ?: "خطأ غير معروف"}")
                        .setPositiveButton("حسنًا", null)
                        .show()
                } else {
                    val enhancedUri = uriForFile(outFile)
                    pdfUri = enhancedUri
                    savedUri = null
                    statusView.text = "تم تحسين المستند وحفظه في المكتبة ✓"
                }
                updateButtonsState()
            }
        }
    }

    private fun writeBitmapToSinglePagePdf(pdfDocument: PdfDocument, bitmap: Bitmap, outFile: File) {
        val pageInfo = PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, 1).create()
        val page = pdfDocument.startPage(pageInfo)
        page.canvas.drawBitmap(bitmap, 0f, 0f, null)
        pdfDocument.finishPage(page)
        FileOutputStream(outFile).use { fos ->
            pdfDocument.writeTo(fos)
            fos.flush()
        }
    }

    private fun enhanceDocumentBitmap(
        source: Bitmap,
        removeShadowsAndCreases: Boolean,
        boostFadedText: Boolean,
        strength: EnhancementStrength
    ): Bitmap {
        var working = source.copy(Bitmap.Config.ARGB_8888, true)

        if (removeShadowsAndCreases) {
            working = flattenLighting(
                src = working,
                flattenStrength = strength.flattenStrength,
                whiteThreshold = strength.whiteThreshold
            )
        }

        if (boostFadedText) {
            working = boostDocumentReadability(
                src = working,
                contrast = if (removeShadowsAndCreases) strength.contrastWithFlatten else strength.contrastOnlyBoost,
                brightness = if (removeShadowsAndCreases) strength.brightnessWithFlatten else strength.brightnessOnlyBoost
            )
        }

        return working
    }

    private fun flattenLighting(
        src: Bitmap,
        flattenStrength: Float,
        whiteThreshold: Float
    ): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 24 || h < 24) return src

        // تقدير ناعم للخلفية لتقليل الهالات حول الحروف الرفيعة والكسور
        val bgWidth = min(180, max(56, w / 5))
        val bgHeight = max(24, (h.toFloat() / w.toFloat() * bgWidth).toInt())
        val smallBg = Bitmap.createScaledBitmap(src, bgWidth, bgHeight, true)
        val pass1 = Bitmap.createScaledBitmap(smallBg, max(16, bgWidth / 2), max(12, bgHeight / 2), true)
        val smoothBg = Bitmap.createScaledBitmap(pass1, w, h, true)

        smallBg.recycle()
        pass1.recycle()

        val srcPixels = IntArray(w * h)
        val bgPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)
        smoothBg.getPixels(bgPixels, 0, w, 0, 0, w, h)
        smoothBg.recycle()

        val outPixels = IntArray(w * h)
        val alphaBlend = flattenStrength.coerceIn(0.1f, 1.0f)

        for (i in srcPixels.indices) {
            val c = srcPixels[i]
            val b = bgPixels[i]

            val r = Color.red(c).toFloat()
            val g = Color.green(c).toFloat()
            val bl = Color.blue(c).toFloat()

            val br = max(70f, Color.red(b).toFloat())
            val bg = max(70f, Color.green(b).toFloat())
            val bbl = max(70f, Color.blue(b).toFloat())

            // تسوية تدريجية للإضاءة مع الحفاظ على جزء من الأصل لتجنب تآكل الخطوط الدقيقة
            val flatR = (r / br) * 246f
            val flatG = (g / bg) * 246f
            val flatB = (bl / bbl) * 246f

            var nr = r * (1f - alphaBlend) + flatR * alphaBlend
            var ng = g * (1f - alphaBlend) + flatG * alphaBlend
            var nbl = bl * (1f - alphaBlend) + flatB * alphaBlend

            if (nr > whiteThreshold && ng > whiteThreshold && nbl > whiteThreshold) {
                nr = 255f
                ng = 255f
                nbl = 255f
            }

            outPixels[i] = Color.argb(
                Color.alpha(c),
                min(255, max(0, nr.toInt())),
                min(255, max(0, ng.toInt())),
                min(255, max(0, nbl.toInt()))
            )
        }

        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(outPixels, 0, w, 0, 0, w, h)
        src.recycle()
        return result
    }

    private fun boostDocumentReadability(
        src: Bitmap,
        contrast: Float,
        brightness: Float
    ): Bitmap {
        val delta = 128f * (1f - contrast) + brightness
        val cm = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, delta,
                0f, contrast, 0f, 0f, delta,
                0f, 0f, contrast, 0f, delta,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        src.recycle()
        return out
    }

    // ==================== استخراج النص (OCR) ====================

    private fun startOcrForCurrentDocument() {
        val targetUri = pdfUri ?: savedUri ?: return
        extractTextFromUri(targetUri)
    }

    private fun extractTextFromUri(uri: Uri) {
        isBusy = true
        statusView.text = "جارٍ استخراج النص (English / Latin)..."
        updateButtonsState()

        ioExecutor.execute {
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

            var tempFile: File? = null
            var pfd: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            val sb = StringBuilder()
            var errorMsg: String? = null

            try {
                val mimeType = contentResolver.getType(uri) ?: ""
                val isImage = mimeType.startsWith("image/")

                if (isImage) {
                    val bitmap = contentResolver.openInputStream(uri)?.use { input ->
                        BitmapFactory.decodeStream(input)
                    } ?: throw IllegalStateException("تعذر قراءة الصورة")

                    val inputImage = InputImage.fromBitmap(bitmap, 0)
                    val visionText = Tasks.await(recognizer.process(inputImage))
                    bitmap.recycle()

                    val text = visionText.text.trim()
                    sb.append(if (text.isNotEmpty()) text else "[لم يتم العثور على نص واضح في الصورة]")
                } else {
                    tempFile = File(cacheDir, "ocr_temp_${System.currentTimeMillis()}.pdf")
                    contentResolver.openInputStream(uri)?.use { input ->
                        tempFile.outputStream().use { out -> input.copyTo(out) }
                    } ?: throw IllegalStateException("تعذر فتح ملف PDF")

                    pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    renderer = PdfRenderer(pfd)

                    for (i in 0 until renderer.pageCount) {
                        val page = renderer.openPage(i)
                        val scale = 2
                        val bitmap = Bitmap.createBitmap(
                            max(1, page.width * scale),
                            max(1, page.height * scale),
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
                }
            } catch (e: Exception) {
                errorMsg = e.localizedMessage ?: "حدث خطأ أثناء استخراج النص"
            } finally {
                try {
                    renderer?.close()
                    pfd?.close()
                    tempFile?.delete()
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
                        .setMessage("تعذر إتمام استخراج النص:\n$errorMsg")
                        .setPositiveButton("حسنًا", null)
                        .show()
                } else {
                    statusView.text = "اكتمل استخراج النص ✓"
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

    // ==================== الواجهة والمكتبة والمشاركة ====================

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
                resetIdScanState()
                statusView.text = "تعذر تشغيل الماسح. تحقق من خدمات Google Play والاتصال بالإنترنت."
                updateButtonsState()
            }
    }

    private fun shareUri(uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = contentResolver.getType(uri) ?: "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("ScanPro Document", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "مشاركة المستند"))
    }

    private fun shareCurrentPDF() {
        val uriToShare = pdfUri ?: savedUri ?: return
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
                        val fileUri = uriForFile(file)
                        pdfUri = fileUri
                        savedUri = fileUri
                        updateButtonsState()
                        extractTextFromUri(fileUri)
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
        val hasDocument = pdfUri != null || savedUri != null
        scanButton.isEnabled = !isBusy
        idScanButton.isEnabled = !isBusy
        pickFileButton.isEnabled = !isBusy
        enhanceButton.isEnabled = !isBusy && hasDocument
        themeButton.isEnabled = !isBusy
        libraryButton.isEnabled = !isBusy
        saveButton.isEnabled = !isBusy && pdfUri != null
        shareButton.isEnabled = !isBusy && hasDocument
        ocrButton.isEnabled = !isBusy && hasDocument
    }

    private fun createButton(title: String, color: String): Button {
        return Button(this).apply {
            text = title
            textSize = 16f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            backgroundTintList = null

            background = GradientDrawable().apply {
                setColor(Color.parseColor(color))
                cornerRadius = dp(15).toFloat()
            }

            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(52)
            ).apply {
                setMargins(0, dp(4), 0, dp(4))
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
        resetIdScanState()
        ioExecutor.shutdown()
    }
}
