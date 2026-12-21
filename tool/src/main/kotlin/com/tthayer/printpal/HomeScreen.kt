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
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class HomeViewModel(private val store: PrinterSettingsStore) : LightViewModel<Unit>() {
    val settings = MutableStateFlow(PrinterSettings())

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        viewModelScope.launch {
            store.settings.collect { settings.value = it }
        }
    }
}

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) : LightScreen<Unit, HomeViewModel>(sealedActivity) {

    override val viewModelClass: Class<HomeViewModel> = HomeViewModel::class.java

    override fun createViewModel(): HomeViewModel =
        HomeViewModel(PrinterSettingsStore(lightContext.dataStore))

    @Composable
    override fun Content() {
        val settings by viewModel.settings.collectAsState()
        PrintPalScaffold(title = "PRINTPAL") {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 16.dp),
            ) {
                LightText(
                    text = if (settings.isConfigured) {
                        settings.model ?: "Printer at ${settings.host}"
                    } else {
                        "No printer set up yet"
                    },
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                MenuRow("Print a Photo", "From your Album") {
                    navigateTo(::PhotoListScreen)
                }
                // For codes shown in Passes: the SDK gives tools no way to
                // detect other installed apps, so this entry is always shown
                // (the flow also works for any code, not just Passes).
                MenuRow("Print a Code", "Scan or type a code — e.g. from Passes") {
                    navigateTo(::CodeScreen)
                }
                MenuRow("Print a Note", "Type or paste text, then print") {
                    navigateTo(::NoteScreen)
                }
                MenuRow("Printer Settings", "Wi-Fi printer address, paper") {
                    navigateTo(::PrinterSettingsScreen)
                }
            }
        }
    }
}
