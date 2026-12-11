package com.kaivoflow.feature.rpa.device

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.io.FileOutputStream

/**
 * An invisible screen that opens Android's print dialog (Print action): text/HTML is laid out by a WebView, a PDF
 * file is handed over as it is. It closes itself when the user comes back from the print dialog.
 */
class PrintActivity : Activity() {

    private var webView: WebView? = null
    private var printing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val job = intent.getStringExtra(EXTRA_JOB) ?: "KaivoFlow document"
        val pdf = intent.getStringExtra(EXTRA_PDF)
        val html = intent.getStringExtra(EXTRA_HTML)
        val printManager = getSystemService(PrintManager::class.java) ?: return finish()
        when {
            pdf != null -> { printManager.print(job, PdfAdapter(File(pdf), job), null); printing = true }
            html != null -> WebView(this).also { webView = it }.apply {
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) {
                        printManager.print(job, view.createPrintDocumentAdapter(job), PrintAttributes.Builder().build())
                        printing = true
                    }
                }
                // Plain text keeps its line breaks; HTML is used as written.
                val body = if (html.trimStart().startsWith("<")) html else "<pre style=\"white-space:pre-wrap;font-family:sans-serif\">" + android.text.Html.escapeHtml(html) + "</pre>"
                loadDataWithBaseURL(null, body, "text/html", "UTF-8", null)
            }
            else -> finish()
        }
    }

    override fun onResume() {
        super.onResume()
        // Back from the print dialog.
        if (printing && hasWindowFocus()) finish()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && printing) finish()
    }

    override fun onDestroy() {
        webView?.destroy()
        super.onDestroy()
    }

    /** Hands a PDF file to the print system page by page as it is. */
    private class PdfAdapter(private val file: File, private val name: String) : PrintDocumentAdapter() {
        override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal, callback: LayoutResultCallback, extras: Bundle?) {
            if (cancel.isCanceled) return callback.onLayoutCancelled()
            callback.onLayoutFinished(PrintDocumentInfo.Builder(name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true)
        }

        override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor, cancel: CancellationSignal, callback: WriteResultCallback) {
            try {
                file.inputStream().use { input -> FileOutputStream(destination.fileDescriptor).use { input.copyTo(it) } }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                callback.onWriteFailed(e.message)
            }
        }
    }

    companion object {
        private const val EXTRA_JOB = "job"
        private const val EXTRA_HTML = "html"
        private const val EXTRA_PDF = "pdf"

        fun intent(context: Context, job: String, html: String?, pdfPath: String?): Intent =
            Intent(context, PrintActivity::class.java).putExtra(EXTRA_JOB, job).putExtra(EXTRA_HTML, html).putExtra(EXTRA_PDF, pdfPath)
    }
}
