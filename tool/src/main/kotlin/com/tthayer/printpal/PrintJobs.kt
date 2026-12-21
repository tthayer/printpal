package com.tthayer.printpal

import com.thelightphone.sdk.LightFileShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves every job as a PDF under the Tool Manager "exports" leaf first (so
 * the user can always download it and print from a computer), then sends it
 * to the configured printer over IPP.
 */
class PrintRunner(
    private val fileShare: LightFileShare,
    private val store: PrinterSettingsStore,
    private val ipp: IppPrinterClient = IppPrinterClient(),
) {
    /** Returns a user-facing status string. Throws IppException on failure. */
    suspend fun printPdf(pdfBytes: ByteArray, jobName: String): String {
        val settings = store.current()
        if (!settings.isConfigured) {
            throw IppException("No printer configured yet — open Printer Settings first.")
        }
        val exportName = exportFileName(jobName)
        withContext(Dispatchers.IO) {
            fileShare.writeStream("exports/$exportName") { it.write(pdfBytes) }
        }
        val result = ipp.printPdf(settings, pdfBytes, jobName)
        return "$result · PDF saved as $exportName"
    }

    private fun exportFileName(jobName: String): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val clean = jobName.substringAfterLast('/').substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '_', '.')
            .ifBlank { "print" }
        return "$stamp-$clean.pdf"
    }
}
