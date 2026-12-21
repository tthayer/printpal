package com.tthayer.printpal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class PrinterSettingsViewModel(private val store: PrinterSettingsStore) : LightViewModel<Unit>() {
    val settings = MutableStateFlow(PrinterSettings())
    val busy = MutableStateFlow(false)
    val status = MutableStateFlow<String?>(null)

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        viewModelScope.launch {
            store.settings.collect { settings.value = it }
        }
    }

    fun saveAddress(raw: String) {
        val (host, port, path) = parsePrinterAddress(raw)
        if (host.isBlank()) {
            status.value = "Enter the printer's IP address or name."
            return
        }
        viewModelScope.launch {
            store.save {
                it.copy(
                    host = host,
                    port = port ?: it.port,
                    path = path ?: it.path,
                    model = null,
                )
            }
            status.value = "Saved $host. Tap Find Printer to verify."
        }
    }

    fun setPaper(value: PaperSize) {
        viewModelScope.launch { store.save { it.copy(paper = value) } }
    }

    /** Probes the usual IPP queue paths at the entered address and saves the one that answers. */
    fun findPrinter() {
        val current = settings.value
        if (current.host.isBlank()) {
            status.value = "Enter the printer's IP address first."
            return
        }
        if (busy.value) return
        busy.value = true
        status.value = "Looking for a printer at ${current.host}…"
        viewModelScope.launch {
            try {
                val client = IppPrinterClient()
                val candidates = listOf(current.path) + IPP_QUEUE_CANDIDATES.filter { it != current.path }
                for (path in candidates) {
                    val info = client.probe(current, path)
                    if (info != null) {
                        store.save {
                            it.copy(path = path, model = info.makeAndModel ?: it.model)
                        }
                        status.value = buildString {
                            append(info.makeAndModel ?: "Printer found")
                            append(" at ${current.host}$path")
                            if (info.stateMessage != null) append(" — ${info.stateMessage}")
                        }
                        return@launch
                    }
                }
                status.value = "No IPP printer answered at ${current.host}. " +
                    "Check the phone and printer are on the same Wi-Fi, and that IPP is enabled on the printer."
            } finally {
                busy.value = false
            }
        }
    }
}

class PrinterSettingsScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, PrinterSettingsViewModel>(sealedActivity) {

    override val viewModelClass: Class<PrinterSettingsViewModel> = PrinterSettingsViewModel::class.java

    override fun createViewModel(): PrinterSettingsViewModel =
        PrinterSettingsViewModel(PrinterSettingsStore(lightContext.dataStore))

    @Composable
    override fun Content() {
        val settings by viewModel.settings.collectAsState()
        val busy by viewModel.busy.collectAsState()
        val status by viewModel.status.collectAsState()

        PrintPalScaffold(title = "PRINTER SETTINGS", onBack = { goBack() }) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 16.dp),
            ) {
                LightText(
                    text = settings.model
                        ?: if (settings.isConfigured) "At ${settings.host}${settings.path}" else "Not configured",
                    variant = LightTextVariant.Paragraph,
                )
                ActionRow("Printer Address") {
                    editText(
                        title = "Printer Address",
                        text = if (settings.isConfigured) {
                            "${settings.host}:${settings.port}${settings.path}"
                        } else {
                            ""
                        },
                        singleLine = true,
                        showBackButton = true,
                        submitLabel = "SAVE",
                    ) { result ->
                        if (result is LightTextEditResult.Submitted) viewModel.saveAddress(result.text)
                    }
                }
                LightText(
                    text = "IP address or name on your Wi-Fi, e.g. 192.168.1.50 — Find Printer probes the IPP queue.",
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    modifier = Modifier.padding(bottom = 16.dp),
                )
                PaperRow(settings.paper) { viewModel.setPaper(it) }
                StatusText(status)
                ActionRow(if (busy) "Searching…" else "Find Printer", enabled = !busy) {
                    viewModel.findPrinter()
                }
            }
        }
    }
}
