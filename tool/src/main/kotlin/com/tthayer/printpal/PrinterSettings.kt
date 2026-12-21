package com.tthayer.printpal

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class PaperSize(
    val label: String,
    /** IPP media keyword sent with the job (retried without it if rejected). */
    val mediaKeyword: String,
    /** PDF page size in PostScript points (1/72 inch). */
    val widthPt: Int,
    val heightPt: Int,
) {
    LETTER("Letter", "na_letter_8.5x11in", 612, 792),
    A4("A4", "iso_a4_210x297mm", 595, 842);

    companion object {
        fun fromName(name: String?): PaperSize = entries.firstOrNull { it.name == name } ?: LETTER
    }
}

data class PrinterSettings(
    val host: String = "",
    val port: Int = 631,
    val path: String = "/print",
    val model: String? = null,
    val paper: PaperSize = PaperSize.LETTER,
    val copies: Int = 1,
) {
    val isConfigured: Boolean get() = host.isNotBlank()
}

class PrinterSettingsStore(private val dataStore: DataStore<Preferences>) {

    private object Keys {
        val HOST = stringPreferencesKey("printer_host")
        val PORT = intPreferencesKey("printer_port")
        val PATH = stringPreferencesKey("printer_path")
        val MODEL = stringPreferencesKey("printer_model")
        val PAPER = stringPreferencesKey("paper_size")
        val COPIES = intPreferencesKey("copies")
    }

    val settings: Flow<PrinterSettings> = dataStore.data.map { prefs ->
        PrinterSettings(
            host = prefs[Keys.HOST] ?: "",
            port = prefs[Keys.PORT] ?: 631,
            path = prefs[Keys.PATH] ?: "/print",
            model = prefs[Keys.MODEL],
            paper = PaperSize.fromName(prefs[Keys.PAPER]),
            copies = prefs[Keys.COPIES] ?: 1,
        )
    }

    suspend fun current(): PrinterSettings = settings.first()

    suspend fun save(transform: (PrinterSettings) -> PrinterSettings) {
        val updated = transform(current())
        dataStore.edit { prefs ->
            prefs[Keys.HOST] = updated.host
            prefs[Keys.PORT] = updated.port
            prefs[Keys.PATH] = updated.path
            if (updated.model != null) prefs[Keys.MODEL] = updated.model else prefs.remove(Keys.MODEL)
            prefs[Keys.PAPER] = updated.paper.name
            prefs[Keys.COPIES] = updated.copies.coerceIn(1, 99)
        }
    }
}
