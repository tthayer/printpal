package com.tthayer.printpal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.lightClickable

@Composable
fun PrintPalScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val themeColors by LightThemeController.colors.collectAsState()
    LightTheme(colors = themeColors) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(LightThemeTokens.colors.background),
        ) {
            LightTopBar(
                leftButton = onBack?.let {
                    LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = it)
                },
                center = LightTopBarCenter.Text(title),
            )
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
fun MenuRow(label: String, detail: String? = null, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable { onClick() }
            .padding(vertical = 14.dp),
    ) {
        LightText(text = label, variant = LightTextVariant.Paragraph)
        if (detail != null) {
            LightText(text = detail, variant = LightTextVariant.Detail, lighten = true)
        }
    }
}

@Composable
fun CopiesStepper(copies: Int, onChange: (Int) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        LightText(
            text = "Copies: $copies",
            variant = LightTextVariant.Copy,
            modifier = Modifier.weight(1f),
        )
        LightText(
            text = "−",
            variant = LightTextVariant.Paragraph,
            modifier = Modifier.lightClickable(enabled = copies > 1) { onChange(copies - 1) }
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )
        LightText(
            text = "+",
            variant = LightTextVariant.Paragraph,
            modifier = Modifier.lightClickable(enabled = copies < 99) { onChange(copies + 1) }
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
}

@Composable
fun PaperRow(paper: PaperSize, onChange: (PaperSize) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        LightText(text = "Paper:", variant = LightTextVariant.Copy, modifier = Modifier.weight(1f))
        PaperSize.entries.forEach { option ->
            LightText(
                text = if (option == paper) "● ${option.label}" else option.label,
                variant = LightTextVariant.Copy,
                modifier = Modifier.lightClickable { onChange(option) }
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
fun StatusText(status: String?) {
    if (status != null) {
        LightText(
            text = status,
            variant = LightTextVariant.Detail,
            lighten = true,
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        )
    }
}

@Composable
fun ActionRow(
    label: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onClick: () -> Unit,
) {
    LightText(
        text = label,
        variant = LightTextVariant.Button,
        modifier = modifier
            .lightClickable(enabled = enabled) { onClick() }
            .padding(vertical = 16.dp),
    )
}
