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
