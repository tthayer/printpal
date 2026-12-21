package com.tthayer.printpal

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.thelightphone.sdk.ui.LightBarcodeFormats

/**
 * Code symbologies PrintPal can render for printing: the scanned ML Kit
 * format (from [LightBarcodeFormats]) paired with the ZXing format used to
 * re-encode the payload. ZXing is on the Light SDK dependency allow-list
 * (Passes uses the same library).
 */
enum class CodeKind(val label: String, val mlKitFormat: Int, val zxingFormat: BarcodeFormat) {
    QR("QR Code", LightBarcodeFormats.QR, BarcodeFormat.QR_CODE),
    AZTEC("Aztec", LightBarcodeFormats.AZTEC, BarcodeFormat.AZTEC),
    DATA_MATRIX("Data Matrix", LightBarcodeFormats.DATA_MATRIX, BarcodeFormat.DATA_MATRIX),
    PDF417("PDF417", LightBarcodeFormats.PDF417, BarcodeFormat.PDF_417),
    CODE_128("Code 128", LightBarcodeFormats.CODE_128, BarcodeFormat.CODE_128),
    CODE_39("Code 39", LightBarcodeFormats.CODE_39, BarcodeFormat.CODE_39),
    CODE_93("Code 93", LightBarcodeFormats.CODE_93, BarcodeFormat.CODE_93),
    CODABAR("Codabar", LightBarcodeFormats.CODABAR, BarcodeFormat.CODABAR),
    EAN_13("EAN-13", LightBarcodeFormats.EAN_13, BarcodeFormat.EAN_13),
    EAN_8("EAN-8", LightBarcodeFormats.EAN_8, BarcodeFormat.EAN_8),
    UPC_A("UPC-A", LightBarcodeFormats.UPC_A, BarcodeFormat.UPC_A),
    UPC_E("UPC-E", LightBarcodeFormats.UPC_E, BarcodeFormat.UPC_E),
    ITF("ITF", LightBarcodeFormats.ITF, BarcodeFormat.ITF);

    companion object {
        fun forMlKitFormat(format: Int): CodeKind? = entries.firstOrNull { it.mlKitFormat == format }
    }
}

/** A rendered code as a pixel grid: true = black module pixel. Pure JVM so it is unit-testable. */
class CodeRaster(val width: Int, val height: Int, val black: BooleanArray) {
    operator fun get(x: Int, y: Int): Boolean = black[y * width + x]
}

/**
 * Encodes [text] as [kind] and rasterizes it to at least [targetWidthPx]
 * wide with whole-module scaling (crisp edges at print size) plus a quiet
 * zone. Returns null when the payload cannot be encoded in that symbology
 * (e.g. letters in an EAN code).
 */
fun renderCode(text: String, kind: CodeKind, targetWidthPx: Int = 1200): CodeRaster? {
    if (text.isBlank()) return null
    val content = if (kind == CodeKind.CODABAR) withCodabarSentinels(text) else text
    val hints = mutableMapOf<EncodeHintType, Any>(
        EncodeHintType.CHARACTER_SET to "UTF-8",
    )
    when (kind) {
        CodeKind.QR -> {
            hints[EncodeHintType.MARGIN] = 4
            hints[EncodeHintType.ERROR_CORRECTION] = ErrorCorrectionLevel.M
        }
        CodeKind.AZTEC, CodeKind.DATA_MATRIX -> hints[EncodeHintType.MARGIN] = 2
        else -> Unit
    }
    val matrix: BitMatrix = try {
        MultiFormatWriter().encode(content, kind.zxingFormat, 1, 1, hints)
    } catch (e: Exception) {
        return null
    }
    // 1D writers ignore the MARGIN hint, so pad those ourselves; 2D writers
    // already emitted a quiet zone via the hint above.
    val padModules = when (kind) {
        CodeKind.QR, CodeKind.AZTEC, CodeKind.DATA_MATRIX, CodeKind.PDF417 -> 0
        else -> 10
    }
    val modulePx = maxOf(1, targetWidthPx / (matrix.width + padModules * 2))
    val padPx = padModules * modulePx
    val outWidth = matrix.width * modulePx + padPx * 2
    val outHeight = matrix.height * modulePx + padPx
    val black = BooleanArray(outWidth * outHeight)
    for (y in 0 until matrix.height) {
        for (x in 0 until matrix.width) {
            if (!matrix.get(x, y)) continue
            val x0 = x * modulePx + padPx
            val y0 = y * modulePx + padPx / 2
            for (dy in 0 until modulePx) {
                val rowStart = (y0 + dy) * outWidth
                for (dx in 0 until modulePx) {
                    black[rowStart + x0 + dx] = true
                }
            }
        }
    }
    return CodeRaster(outWidth, outHeight, black)
}

private fun withCodabarSentinels(text: String): String {
    val upper = text.uppercase()
    val startOk = upper.firstOrNull() in setOf('A', 'B', 'C', 'D')
    val endOk = upper.lastOrNull() in setOf('A', 'B', 'C', 'D')
    return (if (startOk) "" else "A") + upper + (if (endOk) "" else "A")
}
