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
import androidx.appcompat.app.AppCompatActivity
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var pdfUri: Uri? = null
    private var savedUri: Uri? = null
    private var isSaving: Boolean = false

    private lateinit var scanButton: Button
    private lateinit var saveButton: Button
    private lateinit var shareButton: Button
    private lateinit var status: TextView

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
                    pdfUri = pdf.uri
                    savedUri = null
                    status.text = "تم المسح بنجاح ✓\nعدد الصفحات: ${pdf.pageCount}"
                    updateButtonsState()
                } else {
                    status.text = "تعذر إنشاء ملف PDF"
                    updateButtonsState()
                }
            } else {
                status.text = "تم إلغاء المسح"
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
            status.text = "جارٍ حفظ المستند..."
            updateButtonsState()

            ioExecutor.execute {
                var success = false
                try {
                    contentResolver.openInputStream(source)?.use { input ->
                        contentResolver.openOutputStream(destination)?.use { output ->
                            input.copyTo(output)
                            output.flush()
                            success = true
                        }
                    }
                } catch (_: Exception) {
                    success = false
                }

                runOnUiThread {
                    isSaving = false
                    if (pdfUri == source) {
                        if (success) {
                            savedUri = destination
                            status.text = "تم حفظ ملف PDF بنجاح ✓"
                        } else {
                            status.text = "تعذر حفظ الملف"
                        }
                    }
                    updateButtonsState()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        supportActionBar?.hide()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(24), dp(48), dp(24), dp(48))
            setBackgroundColor(Color.parseColor("#F1F5F9"))
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(layout)
        }

        setContentView(scroll)

        val logo = TextView(this).apply {
            text = "📄"
            textSize = 70f
            gravity = Gravity.CENTER
        }
        layout.addView(logo)

        val title = TextView(this).apply {
            text = "Scan Pro"
            textSize = 34f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(null, Typeface.BOLD)
        }
        layout.addView(title)

        val subtitle = TextView(this).apply {
            text = "الماسح الذكي للمستندات"
            textSize = 19f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, dp(6), 0, dp(30))
        }
        layout.addView(subtitle)

        scanButton = createButton("📷  مسح مستند أو اختيار صورة", "#2563EB").apply {
            setOnClickListener { startScanner() }
        }
        layout.addView(scanButton)

        saveButton = createButton("📥  حفظ ملف PDF", "#059669").apply {
            setOnClickListener {
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                saveLauncher.launch("ScanPro_$timestamp.pdf")
            }
        }
        layout.addView(saveButton)

        shareButton = createButton("📤  مشاركة المستند", "#7C3AED").apply {
            setOnClickListener { sharePDF() }
        }
        layout.addView(shareButton)

        status = TextView(this).apply {
            text = "جاهز لمسح المستندات"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#334155"))
            setPadding(0, dp(28), 0, dp(16))
        }
        layout.addView(status)

        val footer = TextView(this).apply {
            text = "معالجة محلية • بدون علامة مائية"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#64748B"))
        }
        layout.addView(footer)

        savedInstanceState?.let { state ->
            pdfUri = state.getString("pdf")?.let(Uri::parse)
            savedUri = state.getString("saved")?.let(Uri::parse)
            isSaving = state.getBoolean("saving", false)
            status.text = state.getString("status") ?: "جاهز لمسح المستندات"
        }

        updateButtonsState()
    }

    private fun startScanner() {
        isSaving = false
        status.text = "جارٍ تشغيل الماسح الضوئي..."
        updateButtonsState()

        scanner.getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                val request = IntentSenderRequest.Builder(sender).build()
                scanLauncher.launch(request)
            }
            .addOnFailureListener {
                status.text = "تعذر تشغيل الماسح. تحقق من خدمات Google Play والاتصال بالإنترنت."
                updateButtonsState()
            }
    }

    private fun sharePDF() {
        val uri = savedUri ?: return

        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("ScanPro PDF", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        startActivity(Intent.createChooser(intent, "مشاركة المستند"))
    }

    private fun updateButtonsState() {
        scanButton.isEnabled = !isSaving
        saveButton.isEnabled = !isSaving && pdfUri != null
        shareButton.isEnabled = !isSaving && savedUri != null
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
                dp(64)
            ).apply {
                setMargins(0, dp(8), 0, dp(8))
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
        outState.putString("status", status.text.toString())
    }

    override fun onDestroy() {
        super.onDestroy()
        ioExecutor.shutdown()
    }
}
```[cite: 1]

### طريقة استبداله في GitHub
افتح ملف `app/src/main/java/com/scanpro/app/MainActivity.kt` في مستودعك، اضغط على أيقونة التعديل (القلم)، استبدل المحتوى بالكود أعلاه، ثم اضغط **Commit changes...** ثم **Commit changes** ليبدأ GitHub Actions ببناء النسخة المحدثة تلقائيًا[cite: 1].

<FollowUp label="هل تريد إضافة ميزة معينة من قائمة النسخة الاحترافية (مثل OCR أو حماية PDF)؟" query="أضف ميزة حماية ملف PDF بكلمة مرور أو إضافة توقيع إلى تطبيق Scan Pro في أندرويد."/>
