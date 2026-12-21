package com.tthayer.printpal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Longest edge (px) kept when decoding a photo for print: ~8.5in at 300dpi. */
private const val MAX_PRINT_EDGE = 2550

/**
 * Wraps [text] into lines no wider than [maxWidth] (in whatever units the
 * [measure] function uses), preserving explicit new lines. Words longer
 * than a full line are hard-broken. Pure function of [measure] so it can be
 * unit-tested off-device.
 */
fun wrapText(text: String, maxWidth: Float, measure: (String) -> Float): List<String> {
    require(maxWidth > 0)
    val lines = mutableListOf<String>()
    for (paragraph in text.split('\n')) {
        if (paragraph.isBlank()) {
            lines.add("")
            continue
        }
        var current = ""
        fun flush() {
            if (current.isNotEmpty()) {
                lines.add(current)
                current = ""
            }
        }
        for (word in paragraph.split(' ')) {
            if (word.isEmpty()) continue
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (measure(candidate) <= maxWidth || current.isEmpty() && measure(word) > maxWidth) {
                if (measure(candidate) <= maxWidth) {
                    current = candidate
                    continue
                }
                // Single word wider than the line: hard-break it.
                var rest = word
                while (measure(rest) > maxWidth && rest.isNotEmpty()) {
                    var end = rest.length
                    while (end > 1 && measure(rest.substring(0, end)) > maxWidth) end--
                    if (current.isNotEmpty()) flush()
                    lines.add(rest.substring(0, end))
                    rest = rest.substring(end)
                }
                current = rest
            } else {
                flush()
                current = word
            }
        }
        flush()
    }
    return lines
}

/** Decodes image bytes honouring EXIF orientation, sampled to fit [maxEdge]. */
fun decodeForPrint(bytes: ByteArray, maxEdge: Int = MAX_PRINT_EDGE): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > maxEdge || bounds.outHeight / sample > maxEdge) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null

    val rotation = try {
        val exif = ExifInterface(ByteArrayInputStream(bytes))
        when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90f
            ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180f
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270f
            else -> 0f
        }
    } catch (e: Exception) {
        0f
    }
    if (rotation == 0f) return bitmap
    val matrix = Matrix().apply { postRotate(rotation) }
    val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (rotated !== bitmap) bitmap.recycle()
    return rotated
}

/**
 * One-page PDF for a rendered code: [title] at the top, the code centred in
 * the remaining page, and the payload text under it when short enough.
 */
fun codePdf(bitmap: Bitmap, paper: PaperSize, title: String, payload: String?): ByteArray {
    val doc = PdfDocument()
    val page = doc.startPage(PdfDocument.PageInfo.Builder(paper.widthPt, paper.heightPt, 1).create())
    val canvas: Canvas = page.canvas
    canvas.drawColor(Color.WHITE)
    val margin = 54f
    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 20f
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD)
    }
    val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 11f
        typeface = android.graphics.Typeface.MONOSPACE
    }
    var y = margin - titlePaint.fontMetrics.ascent
    if (title.isNotBlank()) {
        canvas.drawText(title, margin, y, titlePaint)
        y += (titlePaint.fontMetrics.descent - titlePaint.fontMetrics.ascent) * 1.6f
    }
    val subLines = payload?.takeIf { it.isNotBlank() }?.let {
        wrapText(it, paper.widthPt - margin * 2) { line -> subPaint.measureText(line) }.take(6)
    } ?: emptyList()
    val subHeight = subLines.size * (subPaint.fontMetrics.descent - subPaint.fontMetrics.ascent) * 1.3f

    val availW = paper.widthPt - margin * 2
    val availH = paper.heightPt - (y - (margin - titlePaint.fontMetrics.ascent)) - margin - subHeight - 12f
    val scale = minOf(availW / bitmap.width, availH / bitmap.height)
    val destW = bitmap.width * scale
    val destH = bitmap.height * scale
    val left = (paper.widthPt - destW) / 2
    val top = y + 12f
    canvas.drawBitmap(bitmap, null, RectF(left, top, left + destW, top + destH), null)

    var subY = top + destH + 24f - subPaint.fontMetrics.ascent
    for (line in subLines) {
        canvas.drawText(line, margin, subY, subPaint)
        subY += (subPaint.fontMetrics.descent - subPaint.fontMetrics.ascent) * 1.3f
    }
    doc.finishPage(page)
    val out = ByteArrayOutputStream()
    doc.writeTo(out)
    doc.close()
    return out.toByteArray()
}

/** One-page PDF with [bitmap] fitted (contain, centred) inside the margins. */
fun photoPdf(bitmap: Bitmap, paper: PaperSize, title: String): ByteArray {
    val doc = PdfDocument()
    val pageInfo = PdfDocument.PageInfo.Builder(paper.widthPt, paper.heightPt, 1).create()
    val page = doc.startPage(pageInfo)
    val canvas: Canvas = page.canvas
    canvas.drawColor(Color.WHITE)
    val margin = 36f
    val availW = paper.widthPt - margin * 2
    val availH = paper.heightPt - margin * 2
    val scale = minOf(availW / bitmap.width, availH / bitmap.height)
    val destW = bitmap.width * scale
    val destH = bitmap.height * scale
    val left = (paper.widthPt - destW) / 2
    val top = (paper.heightPt - destH) / 2
    canvas.drawBitmap(bitmap, null, RectF(left, top, left + destW, top + destH), null)
    doc.finishPage(page)
    val out = ByteArrayOutputStream()
    doc.writeTo(out)
    doc.close()
    return out.toByteArray()
}

/** Multi-page PDF of wrapped [text], Letter/A4 sized. */
fun textPdf(text: String, paper: PaperSize, title: String): ByteArray {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 12f
        typeface = android.graphics.Typeface.SANS_SERIF
    }
    val margin = 54f
    val maxWidth = paper.widthPt - margin * 2
    val lines = wrapText(text, maxWidth) { paint.measureText(it) }
    val lineHeight = (paint.fontMetrics.descent - paint.fontMetrics.ascent) * 1.35f
    val bottomLimit = paper.heightPt - margin

    val doc = PdfDocument()
    var pageNumber = 1
    var page = doc.startPage(
        PdfDocument.PageInfo.Builder(paper.widthPt, paper.heightPt, pageNumber).create(),
    )
    var y = margin - paint.fontMetrics.ascent
    fun newPage() {
        doc.finishPage(page)
        pageNumber++
        page = doc.startPage(
            PdfDocument.PageInfo.Builder(paper.widthPt, paper.heightPt, pageNumber).create(),
        )
        y = margin - paint.fontMetrics.ascent
    }
    for (line in lines) {
        if (y > bottomLimit) newPage()
        if (line.isNotEmpty()) page.canvas.drawText(line, margin, y, paint)
        y += lineHeight
    }
    doc.finishPage(page)
    val out = ByteArrayOutputStream()
    doc.writeTo(out)
    doc.close()
    return out.toByteArray()
}
