package com.tthayer.printpal

import com.thelightphone.sdk.ui.LightBarcodeFormats
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CodeRendererTest {

    @Test
    fun `renders QR with quiet zone`() {
        val raster = renderCode("https://example.com/ticket/42", CodeKind.QR, targetWidthPx = 800)
        assertNotNull(raster)
        // Whole-module scaling: width is the largest module multiple <= ~target.
        assertTrue(raster.width in 600..1000, "unexpected width ${raster.width}")
        assertEquals(raster.width, raster.height) // QR modules are square
        // Quiet zone: the outer border is all white.
        assertTrue(!raster[0, 0] && !raster[raster.width - 1, 0])
        assertTrue(!raster[0, raster.height - 1] && !raster[raster.width - 1, raster.height - 1])
        assertTrue(raster.black.any { it }, "no black modules")
    }

    @Test
    fun `renders Aztec and Data Matrix`() {
        assertNotNull(renderCode("BOARDINGPASS123", CodeKind.AZTEC))
        assertNotNull(renderCode("BOARDINGPASS123", CodeKind.DATA_MATRIX))
    }

    @Test
    fun `renders 1D codes`() {
        assertNotNull(renderCode("ABC-12345", CodeKind.CODE_128))
        assertNotNull(renderCode("5901234123457", CodeKind.EAN_13))
        assertNotNull(renderCode("036000291452", CodeKind.UPC_A))
        assertNotNull(renderCode("12345678", CodeKind.CODE_39))
    }

    @Test
    fun `adds Codabar sentinels when missing`() {
        val raster = renderCode("12345", CodeKind.CODABAR)
        assertNotNull(raster)
    }

    @Test
    fun `invalid payloads return null`() {
        assertNull(renderCode("not-digits", CodeKind.EAN_13))
        assertNull(renderCode("", CodeKind.QR))
        assertNull(renderCode("   ", CodeKind.CODE_128))
    }

    @Test
    fun `maps ML Kit formats to kinds`() {
        assertEquals(CodeKind.QR, CodeKind.forMlKitFormat(LightBarcodeFormats.QR))
        assertEquals(CodeKind.AZTEC, CodeKind.forMlKitFormat(LightBarcodeFormats.AZTEC))
        assertEquals(CodeKind.DATA_MATRIX, CodeKind.forMlKitFormat(LightBarcodeFormats.DATA_MATRIX))
        assertEquals(CodeKind.PDF417, CodeKind.forMlKitFormat(LightBarcodeFormats.PDF417))
        assertEquals(CodeKind.CODE_128, CodeKind.forMlKitFormat(LightBarcodeFormats.CODE_128))
        assertNull(CodeKind.forMlKitFormat(-1))
    }

    @Test
    fun `long payload still renders`() {
        val longUrl = "https://example.com/" + "x".repeat(500)
        assertNotNull(renderCode(longUrl, CodeKind.QR))
    }
}
