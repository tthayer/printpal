package com.tthayer.printpal

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightFileShare
import com.thelightphone.sdk.LightQrCodeScanner
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarcodeFormats
import com.thelightphone.sdk.ui.LightScannedBarcode
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Print a Code": scan a code (e.g. one displayed in the Passes tool) with
 * the SDK camera scanner, or type/paste its contents, then re-render and
 * print it via IPP.
 *
 * Passes-install detection is intentionally absent: the Light SDK exposes no
 * package-manager/query API to tools (no Context access; `getSystemService`,
 * `contentResolver`, reflection and `startActivity` are all plugin-blocked),
 * and Passes keeps its store in its own sandboxed filesDir. This flow works
 * for any code, Passes or not.
 *
 * Re-encoding reproduces the payload, not necessarily Passes' exact scanned
 * symbol grid (which Passes itself preserves for this reason); the printed
 * code is valid and scannable.
 */
class CodeViewModel(
    fileShare: LightFileShare,
    private val store: PrinterSettingsStore,
) : LightViewModel<Unit>() {
    private val runner = PrintRunner(fileShare, store)
    val payload = MutableStateFlow<String?>(null)
    val kind = MutableStateFlow(CodeKind.QR)
    val binaryWarning = MutableStateFlow<String?>(null)
    val preview = MutableStateFlow<ImageBitmap?>(null)
    val renderError = MutableStateFlow<String?>(null)
    val paper = MutableStateFlow(PaperSize.LETTER)
    val copies = MutableStateFlow(1)
    val busy = MutableStateFlow(false)
    val status = MutableStateFlow<String?>(null)

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        viewModelScope.launch {
            store.current().let {
                paper.value = it.paper
                copies.value = it.copies
            }
        }
    }

    fun onScanned(barcode: LightScannedBarcode) {
        kind.value = CodeKind.forMlKitFormat(barcode.format) ?: CodeKind.QR
        // ML Kit's text is lossy for binary payloads; the raw bytes are the
        // truth, but ZXing writers take strings — flag it rather than guess.
        binaryWarning.value = if (barcode.rawBytes != null &&
            !barcode.rawBytes.contentEquals(barcode.value.toByteArray(Charsets.UTF_8))
        ) {
            "This code carries binary data — the printed copy is rendered from its text payload and may differ."
        } else {
            null
        }
        setPayload(barcode.value)
    }

    fun onTyped(text: String) {
        binaryWarning.value = null
        setPayload(text.trim())
    }

    private fun setPayload(value: String) {
        payload.value = value.takeIf { it.isNotBlank() }
        status.value = null
        renderPreview()
    }

    private fun renderPreview() {
        val text = payload.value ?: return
        val codeKind = kind.value
        renderError.value = null
        viewModelScope.launch {
            try {
                val raster = withContext(Dispatchers.IO) { renderCode(text, codeKind) }
                if (raster == null) {
                    preview.value = null
                    renderError.value = "That doesn't look like a valid ${codeKind.label} code."
                    return@launch
                }
                preview.value = raster.toBitmap().asImageBitmap()
            } catch (e: Exception) {
                android.util.Log.e("PrintPalCode", "render failed", e)
                preview.value = null
                renderError.value = "Render failed: ${e.message}"
            }
        }
    }

    fun setPaper(value: PaperSize) {
        paper.value = value
        viewModelScope.launch { store.save { it.copy(paper = value) } }
    }

    fun setCopies(value: Int) {
        copies.value = value.coerceIn(1, 99)
        viewModelScope.launch { store.save { it.copy(copies = copies.value) } }
    }

    fun print() {
        val text = payload.value ?: return
        if (busy.value) return
        busy.value = true
        status.value = "Preparing…"
        viewModelScope.launch {
            try {
                store.save { it.copy(paper = paper.value, copies = copies.value) }
                val rendered = withContext(Dispatchers.IO) {
                    val raster = renderCode(text, kind.value)
                        ?: throw IppException("That doesn't look like a valid ${kind.value.label} code.")
                    val bitmap = raster.toBitmap()
                    val pdf = codePdf(bitmap, paper.value, kind.value.label, text)
                    bitmap.recycle()
                    pdf
                }
                status.value = runner.printPdf(rendered, "code-${kind.value.label}")
            } catch (e: IppException) {
                status.value = e.message
            } catch (e: Exception) {
                status.value = "Print failed: ${e.message ?: "unknown error"}"
            } finally {
                busy.value = false
            }
        }
    }
}

private fun CodeRaster.toBitmap(): Bitmap {
    val pixels = IntArray(width * height) { i ->
        if (black[i]) Color.BLACK else Color.WHITE
    }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, width, 0, 0, width, height)
    }
}

class CodeScreen(sealedActivity: SealedLightActivity) : LightScreen<Unit, CodeViewModel>(sealedActivity) {

    override val viewModelClass: Class<CodeViewModel> = CodeViewModel::class.java

    override fun createViewModel(): CodeViewModel = CodeViewModel(
        fileShare = lightContext.fileShare,
        store = PrinterSettingsStore(lightContext.dataStore),
    )

    @Composable
    override fun Content() {
        var scanning by remember { mutableStateOf(false) }
        val payload by viewModel.payload.collectAsState()
        val kind by viewModel.kind.collectAsState()
        val binaryWarning by viewModel.binaryWarning.collectAsState()
        val preview by viewModel.preview.collectAsState()
        val renderError by viewModel.renderError.collectAsState()
        val paper by viewModel.paper.collectAsState()
        val copies by viewModel.copies.collectAsState()
        val busy by viewModel.busy.collectAsState()
        val status by viewModel.status.collectAsState()

        if (scanning) {
            LightQrCodeScanner(
                onScanned = { value ->
                    viewModel.onScanned(LightScannedBarcode(value, LightBarcodeFormats.QR))
                    scanning = false
                },
                onScannedBarcode = { barcode ->
                    viewModel.onScanned(barcode)
                    scanning = false
                },
                onBack = { scanning = false },
                modifier = Modifier.fillMaxSize(),
                title = "Scan a Code",
                formats = LightBarcodeFormats.COMMON,
            )
            return
        }

        PrintPalScaffold(title = "PRINT A CODE", onBack = { goBack() }) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 16.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    ActionRow("Scan", modifier = Modifier.weight(1f)) { scanning = true }
                    ActionRow("Type", modifier = Modifier.weight(1f)) {
                        editText(
                            title = "Code Contents",
                            text = viewModel.payload.value ?: "",
                            singleLine = false,
                            showBackButton = true,
                        ) { result ->
                            if (result is LightTextEditResult.Submitted) viewModel.onTyped(result.text)
                        }
                    }
                }
                // Fixed height, not weight(1f): on the LP3 the weighted box
                // collapsed to a sliver and the preview never showed.
                Box(
                    modifier = Modifier.fillMaxWidth().height(100.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val bitmap = preview
                    when {
                        bitmap != null -> Image(
                            bitmap = bitmap,
                            contentDescription = kind.label,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(8.dp),
                        )
                        renderError != null -> LightText(
                            text = renderError!!,
                            variant = LightTextVariant.Copy,
                            lighten = true,
                        )
                        payload == null -> LightText(
                            text = "Show a code in Passes and scan it, or type its contents.",
                            variant = LightTextVariant.Copy,
                            lighten = true,
                        )
                        else -> LightText(text = "Rendering…", variant = LightTextVariant.Copy, lighten = true)
                    }
                }
                if (payload != null) {
                    LightText(
                        text = "${kind.label} · ${payload!!.take(80)}",
                        variant = LightTextVariant.Detail,
                        lighten = true,
                        monospace = true,
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    )
                }
                StatusText(binaryWarning)
                PaperRow(paper) { viewModel.setPaper(it) }
                CopiesStepper(copies) { viewModel.setCopies(it) }
                StatusText(status)
                ActionRow(if (busy) "Printing…" else "PRINT", enabled = !busy && payload != null && preview != null) {
                    viewModel.print()
                }
            }
        }
    }
}
