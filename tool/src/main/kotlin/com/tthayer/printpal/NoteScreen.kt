package com.tthayer.printpal

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightFileShare
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NoteViewModel(
    fileShare: LightFileShare,
    private val store: PrinterSettingsStore,
) : LightViewModel<Unit>() {
    private val runner = PrintRunner(fileShare, store)
    val text = MutableStateFlow("")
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

    fun setText(value: String) {
        text.value = value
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
        val note = text.value.trim()
        if (busy.value || note.isEmpty()) return
        busy.value = true
        status.value = "Preparing…"
        viewModelScope.launch {
            try {
                store.save { it.copy(paper = paper.value, copies = copies.value) }
                val jobName = note.lineSequence().firstOrNull()?.take(40) ?: "Note"
                val pdf = withContext(Dispatchers.IO) { textPdf(note, paper.value, jobName) }
                status.value = runner.printPdf(pdf, jobName)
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

class NoteScreen(sealedActivity: SealedLightActivity) : LightScreen<Unit, NoteViewModel>(sealedActivity) {

    override val viewModelClass: Class<NoteViewModel> = NoteViewModel::class.java

    override fun createViewModel(): NoteViewModel = NoteViewModel(
        fileShare = lightContext.fileShare,
        store = PrinterSettingsStore(lightContext.dataStore),
    )

    @Composable
    override fun Content() {
        val text by viewModel.text.collectAsState()
        val paper by viewModel.paper.collectAsState()
        val copies by viewModel.copies.collectAsState()
        val busy by viewModel.busy.collectAsState()
        val status by viewModel.status.collectAsState()

        fun openEditor() {
            editText(
                title = "Note",
                text = viewModel.text.value,
                singleLine = false,
                showBackButton = true,
            ) { result ->
                if (result is LightTextEditResult.Submitted) viewModel.setText(result.text)
            }
        }

        PrintPalScaffold(title = "PRINT NOTE", onBack = { goBack() }) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 32.dp, vertical = 16.dp),
            ) {
                // The note itself, in a text box: tap anywhere in it to edit
                // (opens the multi-line keyboard editor).
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp)
                        .border(1.dp, LightThemeTokens.colors.content.copy(alpha = 0.35f))
                        .lightClickable { openEditor() }
                        .padding(16.dp),
                ) {
                    if (text.isBlank()) {
                        LightText(
                            text = "Tap here to write your note…\n\n" +
                                "(Notes from Light's built-in Notes tool can't be read by PrintPal yet.)",
                            variant = LightTextVariant.Copy,
                            lighten = true,
                        )
                    } else {
                        LightText(text = text, variant = LightTextVariant.Paragraph)
                    }
                }
                PaperRow(paper) { viewModel.setPaper(it) }
                CopiesStepper(copies) { viewModel.setCopies(it) }
                StatusText(status)
                ActionRow(if (busy) "Printing…" else "PRINT", enabled = !busy && text.isNotBlank()) {
                    viewModel.print()
                }
            }
        }
    }
}
