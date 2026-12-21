package com.tthayer.printpal

import android.Manifest
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightFileShare
import com.thelightphone.sdk.LightMedia
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.getOrNull
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PhotoAccess { UNKNOWN, GRANTED, DENIED }

class PhotoListViewModel(private val media: LightMedia) : LightViewModel<Unit>() {
    val access = MutableStateFlow(PhotoAccess.UNKNOWN)
    val photos = MutableStateFlow<List<LightMedia.Item.Image>>(emptyList())
    val truncated = MutableStateFlow(false)
    val thumbnails = MutableStateFlow<Map<Long, ImageBitmap>>(emptyMap())
    private val thumbnailInFlight = mutableSetOf<Long>()

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        viewModelScope.launch {
            val granted = checkPermission(Manifest.permission.READ_MEDIA_IMAGES)
                .getOrNull()
                ?.permissionResult == LightServiceMethod.GetPermission.Result.Granted
            access.value = if (granted) PhotoAccess.GRANTED else PhotoAccess.DENIED
            if (granted && photos.value.isEmpty()) loadPhotos()
        }
    }

    private fun loadPhotos() {
        viewModelScope.launch(Dispatchers.IO) {
            val library = media.loadImages(limit = 200)
            photos.value = library.items
            truncated.value = library.truncated
        }
    }

    fun ensureThumbnail(item: LightMedia.Item.Image) {
        if (thumbnails.value.containsKey(item.id) || !thumbnailInFlight.add(item.id)) return
        viewModelScope.launch {
            val bitmap = media.decodeImage(item)
            thumbnailInFlight.remove(item.id)
            if (bitmap != null) {
                thumbnails.value = thumbnails.value + (item.id to bitmap)
            }
        }
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}

class PhotoListScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, PhotoListViewModel>(sealedActivity) {

    override val viewModelClass: Class<PhotoListViewModel> = PhotoListViewModel::class.java

    override fun createViewModel(): PhotoListViewModel = PhotoListViewModel(lightContext.media)

    @Composable
    override fun Content() {
        val access by viewModel.access.collectAsState()
        val photos by viewModel.photos.collectAsState()
        val truncated by viewModel.truncated.collectAsState()
        val thumbnails by viewModel.thumbnails.collectAsState()
        val permissionLauncher = rememberPermissionRequestLauncher(Manifest.permission.READ_MEDIA_IMAGES)

        PrintPalScaffold(title = "ALBUM PHOTOS", onBack = { goBack() }) {
            when (access) {
                PhotoAccess.UNKNOWN -> Unit
                PhotoAccess.DENIED -> Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 16.dp),
                ) {
                    LightText(
                        text = "PrintPal needs permission to read your photos so you can pick one to print.",
                        variant = LightTextVariant.Copy,
                    )
                    ActionRow("Allow Photo Access") { permissionLauncher?.launch() }
                }
                PhotoAccess.GRANTED -> {
                    if (photos.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            LightText(text = "No photos found", variant = LightTextVariant.Copy, lighten = true)
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp)) {
                            if (truncated) {
                                item {
                                    LightText(
                                        text = "Showing the 200 most recent photos",
                                        variant = LightTextVariant.Detail,
                                        lighten = true,
                                        modifier = Modifier.padding(vertical = 8.dp),
                                    )
                                }
                            }
                            items(photos, key = { it.id }) { photo ->
                                LaunchedEffect(photo.id) { viewModel.ensureThumbnail(photo) }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .lightClickable {
                                            navigateTo(screenFactory = { PhotoPrintScreen(it, photo) })
                                        }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val thumb = thumbnails[photo.id]
                                    if (thumb != null) {
                                        Image(
                                            bitmap = thumb,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(56.dp),
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(56.dp)
                                                .background(LightThemeTokens.colors.content.copy(alpha = 0.08f)),
                                        )
                                    }
                                    Column(modifier = Modifier.padding(start = 16.dp)) {
                                        LightText(text = photo.name, variant = LightTextVariant.Copy, maxLines = 2)
                                        if (photo.sizeBytes > 0) {
                                            LightText(
                                                text = formatSize(photo.sizeBytes),
                                                variant = LightTextVariant.Detail,
                                                lighten = true,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

class PhotoPrintViewModel(
    private val media: LightMedia,
    private val item: LightMedia.Item.Image,
    fileShare: LightFileShare,
    private val store: PrinterSettingsStore,
) : LightViewModel<Unit>() {
    private val runner = PrintRunner(fileShare, store)
    val preview = MutableStateFlow<ImageBitmap?>(null)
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
            if (preview.value == null) preview.value = media.decodeImage(item)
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
        if (busy.value) return
        busy.value = true
        status.value = "Preparing…"
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    media.readItem(item) { it.readBytes() }
                } ?: throw IppException("Couldn't read that photo.")
                val bitmap = decodeForPrint(bytes) ?: throw IppException("That photo format can't be printed.")
                val pdf = withContext(Dispatchers.IO) { photoPdf(bitmap, paper.value, item.name) }
                bitmap.recycle()
                store.save { it.copy(paper = paper.value, copies = copies.value) }
                status.value = runner.printPdf(pdf, item.name)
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

class PhotoPrintScreen(sealedActivity: SealedLightActivity, private val item: LightMedia.Item.Image) :
    LightScreen<Unit, PhotoPrintViewModel>(sealedActivity) {

    override val viewModelClass: Class<PhotoPrintViewModel> = PhotoPrintViewModel::class.java

    override fun createViewModel(): PhotoPrintViewModel = PhotoPrintViewModel(
        media = lightContext.media,
        item = item,
        fileShare = lightContext.fileShare,
        store = PrinterSettingsStore(lightContext.dataStore),
    )

    @Composable
    override fun Content() {
        val preview by viewModel.preview.collectAsState()
        val paper by viewModel.paper.collectAsState()
        val copies by viewModel.copies.collectAsState()
        val busy by viewModel.busy.collectAsState()
        val status by viewModel.status.collectAsState()

        PrintPalScaffold(title = "PRINT PHOTO", onBack = { goBack() }) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 16.dp),
            ) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    val bitmap = preview
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = item.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        LightText(text = "Loading…", variant = LightTextVariant.Copy, lighten = true)
                    }
                }
                LightText(
                    text = item.name,
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    modifier = Modifier.padding(top = 8.dp),
                )
                PaperRow(paper) { viewModel.setPaper(it) }
                CopiesStepper(copies) { viewModel.setCopies(it) }
                StatusText(status)
                ActionRow(if (busy) "Printing…" else "PRINT", enabled = !busy) { viewModel.print() }
            }
        }
    }
}
