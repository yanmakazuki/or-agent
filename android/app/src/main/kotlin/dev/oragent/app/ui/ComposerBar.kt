package dev.oragent.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uniffi.or_core.ImageAttachment
import uniffi.or_core.WebSearchConfig
import uniffi.or_core.WebSearchEngine
import uniffi.or_core.WebSearchMode

fun defaultWebSearchConfig(): WebSearchConfig = WebSearchConfig(
    mode = WebSearchMode.DISABLED,
    engine = WebSearchEngine.AUTO,
    maxResults = 5u,
    enableXSearch = false,
)

@Composable
fun ComposerBar(
    prompt: String,
    onPromptChange: (String) -> Unit,
    isGenerating: Boolean,
    activeSkillCount: Int,
    webSearch: WebSearchConfig,
    pendingImages: List<ImageAttachment>,
    strings: AppStrings,
    onUpdateWebSearch: (WebSearchConfig) -> Unit,
    onOpenSkills: () -> Unit,
    onPickImages: () -> Unit,
    onRemoveImage: (Int) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    val colorScheme = MaterialTheme.colorScheme

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color.Transparent,
                        colorScheme.background.copy(alpha = 0.90f),
                        colorScheme.background,
                    )
                )
            )
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Surface(
            color = colorScheme.surfaceContainer,
            shape = RoundedCornerShape(26.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 8.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (pendingImages.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pendingImages.forEachIndexed { index, image ->
                            PendingImageThumbnail(
                                image = image,
                                removeDescription = strings.removeImageDesc,
                                onRemove = { onRemoveImage(index) },
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box {
                        IconButton(
                            onClick = { showMenu = true },
                            modifier = Modifier
                                .size(40.dp)
                                .semantics { contentDescription = strings.composerMoreActions },
                        ) {
                            PlusIcon()
                        }
                        if (activeSkillCount > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 1.dp, end = 1.dp)
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(colorScheme.primary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (activeSkillCount > 9) "9+" else activeSkillCount.toString(),
                                    color = colorScheme.onPrimary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = 10.sp,
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(strings.addImageMenu) },
                                enabled = !isGenerating && pendingImages.size < MAX_ATTACHED_IMAGES,
                                onClick = {
                                    showMenu = false
                                    onPickImages()
                                },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(strings.webSearchOff) },
                                onClick = {
                                    onUpdateWebSearch(
                                        webSearch.copy(
                                            mode = WebSearchMode.DISABLED,
                                            enableXSearch = false,
                                        )
                                    )
                                    showMenu = false
                                },
                            )
                            listOf(
                                WebSearchEngine.AUTO to strings.webSearchOpenRouterAuto,
                                WebSearchEngine.EXA to strings.webSearchOpenRouterExa,
                                WebSearchEngine.NATIVE to strings.webSearchOpenRouterNative,
                                WebSearchEngine.PERPLEXITY to strings.webSearchOpenRouterPerplexity,
                            ).forEach { (engine, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        onUpdateWebSearch(
                                            WebSearchConfig(
                                                mode = WebSearchMode.OPEN_ROUTER_SERVER,
                                                engine = engine,
                                                maxResults = 5u,
                                                enableXSearch = webSearch.enableXSearch,
                                            )
                                        )
                                        showMenu = false
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(strings.webSearchLocalDdg) },
                                onClick = {
                                    onUpdateWebSearch(
                                        WebSearchConfig(
                                            mode = WebSearchMode.CLIENT_DUCK_DUCK_GO,
                                            engine = WebSearchEngine.AUTO,
                                            maxResults = 5u,
                                            enableXSearch = false,
                                        )
                                    )
                                    showMenu = false
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    val xSearchActive = webSearch.mode == WebSearchMode.OPEN_ROUTER_SERVER &&
                                        webSearch.enableXSearch
                                    Text(strings.webSearchXSearchToggle(xSearchActive))
                                },
                                onClick = {
                                    val updated = if (webSearch.mode == WebSearchMode.OPEN_ROUTER_SERVER) {
                                        webSearch.copy(enableXSearch = !webSearch.enableXSearch)
                                    } else {
                                        WebSearchConfig(
                                            mode = WebSearchMode.OPEN_ROUTER_SERVER,
                                            engine = WebSearchEngine.AUTO,
                                            maxResults = 5u,
                                            enableXSearch = true,
                                        )
                                    }
                                    onUpdateWebSearch(updated)
                                    showMenu = false
                                },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (activeSkillCount > 0) {
                                            "✓ ${strings.skillsActive(activeSkillCount)}"
                                        } else {
                                            strings.selectSkills
                                        }
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    onOpenSkills()
                                },
                            )
                        }
                    }

                    BasicTextField(
                        value = prompt,
                        onValueChange = onPromptChange,
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 8.dp),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(colorScheme.primary),
                        maxLines = 5,
                        decorationBox = { innerTextField ->
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (prompt.isEmpty()) {
                                    Text(
                                        text = strings.messagePlaceholder,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                        maxLines = 1,
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )

                    if (isGenerating) {
                        FilledIconButton(
                            onClick = onCancel,
                            modifier = Modifier
                                .size(42.dp)
                                .semantics { contentDescription = strings.stop },
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = colorScheme.error,
                                contentColor = colorScheme.onError,
                            ),
                        ) {
                            StopIcon()
                        }
                    } else {
                        FilledIconButton(
                            onClick = onSend,
                            enabled = prompt.isNotBlank() || pendingImages.isNotEmpty(),
                            modifier = Modifier
                                .size(42.dp)
                                .semantics { contentDescription = strings.send },
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = colorScheme.primary,
                                contentColor = colorScheme.onPrimary,
                                disabledContainerColor = colorScheme.surfaceContainerHighest,
                                disabledContentColor = colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                            ),
                        ) {
                            SendArrowIcon()
                        }
                    }
                }

                if (webSearch.mode != WebSearchMode.DISABLED) {
                    Row(
                        modifier = Modifier.padding(start = 46.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = formatWebSearchLabel(webSearch, strings),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlusIcon() {
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(20.dp)) {
        val stroke = 2.dp.toPx()
        drawLine(color, Offset(size.width / 2f, size.height * 0.18f), Offset(size.width / 2f, size.height * 0.82f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.18f, size.height / 2f), Offset(size.width * 0.82f, size.height / 2f), stroke, StrokeCap.Round)
    }
}

@Composable
private fun SendArrowIcon() {
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(18.dp)) {
        val stroke = 2.1.dp.toPx()
        val cx = size.width / 2f
        drawLine(color, Offset(cx, size.height * 0.84f), Offset(cx, size.height * 0.18f), stroke, StrokeCap.Round)
        drawLine(color, Offset(cx, size.height * 0.18f), Offset(size.width * 0.24f, size.height * 0.44f), stroke, StrokeCap.Round)
        drawLine(color, Offset(cx, size.height * 0.18f), Offset(size.width * 0.76f, size.height * 0.44f), stroke, StrokeCap.Round)
    }
}

@Composable
private fun StopIcon() {
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(14.dp)) {
        drawRoundRect(
            color = color,
            size = Size(size.width, size.height),
            cornerRadius = CornerRadius(2.5.dp.toPx()),
        )
    }
}

@Composable
private fun PendingImageThumbnail(
    image: ImageAttachment,
    removeDescription: String,
    onRemove: () -> Unit,
) {
    val bitmap = rememberDecodedThumbnail(image, maxEdgePx = 256)
    Box(modifier = Modifier.size(72.dp)) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(72.dp)
                    .clip(MaterialTheme.shapes.medium),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(22.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .clickable(onClick = onRemove)
                .semantics { contentDescription = removeDescription },
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "×", style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun formatWebSearchLabel(config: WebSearchConfig, strings: AppStrings): String {
    return when (config.mode) {
        WebSearchMode.DISABLED -> strings.webSearchOff
        WebSearchMode.OPEN_ROUTER_SERVER -> {
            val eng = when (config.engine) {
                WebSearchEngine.AUTO -> "Auto"
                WebSearchEngine.NATIVE -> "Native"
                WebSearchEngine.EXA -> "Exa"
                WebSearchEngine.PERPLEXITY -> "Perplexity"
                WebSearchEngine.PARALLEL -> "Parallel"
            } + if (config.enableXSearch) "+X" else ""
            strings.webSearchChipOpenRouter(eng)
        }
        WebSearchMode.CLIENT_DUCK_DUCK_GO -> strings.webSearchChipDdg
    }
}
