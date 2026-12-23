package com.pg_axis.ytcnv.side_pages

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pg_axis.ytcnv.R
import com.pg_axis.ytcnv.models.Video
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HistoryScreen(
    onBack: () -> Unit,
    onResultSelected: (url: String) -> Unit,
    vm: HistoryViewModel = viewModel()
) {
    var pickerUri: String? by remember { mutableStateOf(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Box(modifier = Modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
        ) {
            // -- Header --
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp)
                    .height(60.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, shape = CutCornerShape(0.dp), modifier = Modifier.size(45.dp).padding(horizontal = 5.dp)) {
                    Icon(
                        painter = painterResource(id = R.drawable.back),
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                Text(
                    text = stringResource(R.string.download_history),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            val lazyListState = rememberLazyListState()
            // Keys of queue rows are Video.uid (Long); everything else in the list uses String keys,
            // so only queue rows can ever be reordered.
            val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
                val fromUid = from.key as? Long
                val toUid = to.key as? Long
                if (fromUid != null && toUid != null) vm.onMoveQueueItem(fromUid, toUid)
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp),
                state = lazyListState
            ) {
                val queue = vm.queue
                if (queue.isNotEmpty()) {
                    item(key = "queue_header") {
                        SectionHeader(stringResource(R.string.queue_section), queue.size)
                    }
                    items(queue, key = { it.uid }) { video ->
                        val isActive = video === vm.activeVideo
                        ReorderableItem(reorderableState, key = video.uid) { isDragging ->
                            QueueItemRow(
                                video = video,
                                isActive = isActive,
                                isDragging = isDragging,
                                paused = video.isPaused,
                                onPause = { vm.togglePause(video) },
                                onRemove = { vm.onRemoveQueueItem(video) }
                            )
                        }
                    }
                }

                val history = vm.settings.downloadHistory
                item(key = "history_header") {
                    SectionHeader(stringResource(R.string.history_section), history.size)
                    if (history.isEmpty()) {
                        Text(
                            stringResource(R.string.empty_history),
                            modifier = Modifier.padding(12.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                items(history, key = { "history_${it.urlOrId}" }) { historyItem ->
                    LaunchedEffect(historyItem.uri, historyItem.downloaded) {
                        if (historyItem.downloaded && historyItem.uri.isNotEmpty()) {
                            val isValid = withContext(Dispatchers.IO) {
                                try {
                                    context.contentResolver
                                        .openFileDescriptor(historyItem.uri.toUri(), "r")
                                        ?.use { true } ?: false
                                } catch (_: Exception) {
                                    false
                                }
                            }
                            if (!isValid) {
                                vm.markUndownloaded(historyItem.urlOrId)
                            }
                        }
                    }

                    HistoryItemRow(
                        titleOrg = historyItem.title,
                        title = historyItem.metadataTitle,
                        author = historyItem.metadataAuthor,
                        isMp3 = historyItem.isMp3,
                        downloaded = historyItem.downloaded,
                        onRemove = { vm.onRemove(historyItem.urlOrId) },
                        onRedownload = { onResultSelected(historyItem.urlOrId) },
                        onShowPicker = {
                            val uriString = historyItem.uri
                            if (uriString == "") {
                                vm.markUndownloaded(historyItem.urlOrId)
                                return@HistoryItemRow
                            }
                            scope.launch {
                                val isValid = withContext(Dispatchers.IO) {
                                    try {
                                        context.contentResolver
                                            .openFileDescriptor(uriString.toUri(), "r")
                                            ?.use { true } ?: false
                                    } catch (_: Exception) {
                                        false
                                    }
                                }
                                if (isValid) {
                                    pickerUri = uriString
                                } else {
                                    vm.markUndownloaded(historyItem.urlOrId)
                                }
                            }
                        }
                    )
                }
            }
        }

        pickerUri?.let { uri ->
            PlaylistPickerSheet(
                songUri = uri.toUri(),
                onDismiss = { pickerUri = null }
            )
        }
    }
}

@Composable
private fun SectionHeader(text: String, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Text(
            count.toString(),
            Modifier.padding(horizontal = 10.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(16.dp))
                .padding(horizontal = 9.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun MediaDetails(title: String, author: String, audio: Boolean?, original: String = "") {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(vertical = 12.dp)) {
        Text(
            title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, color = colors.onSecondaryContainer
        )
        Row(
            Modifier.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (audio != null) {
                Icon(
                    painterResource(if (audio) R.drawable.audio else R.drawable.video),
                    contentDescription = stringResource(if (audio) R.string.audio else R.string.video),
                    modifier = Modifier.size(16.dp), tint = colors.primary
                )
            }
            Text(
                author, Modifier.padding(start = 5.dp), style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSecondaryContainer.copy(alpha = 0.78f)
            )
        }
        if (original.isNotBlank() && original != title) {
            Text(
                original, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis, color = colors.onSecondaryContainer.copy(alpha = 0.65f)
            )
        }
    }
}

@Composable
private fun OptionsMenu(content: @Composable (dismiss: () -> Unit) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.settings), stringResource(R.string.download_options_menu))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            content { expanded = false }
        }
    }
}

@Composable
private fun HistoryItemRow(
    titleOrg: String, title: String, author: String, isMp3: Boolean?, downloaded: Boolean,
    onRemove: () -> Unit, onRedownload: () -> Unit, onShowPicker: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colors.secondaryContainer)
    ) {
        Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(if (downloaded) R.drawable.check else R.drawable.info),
                contentDescription = null, modifier = Modifier.size(20.dp),
                tint = if (downloaded) colors.primary else colors.onSecondaryContainer
            )
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                MediaDetails(title.ifBlank { titleOrg }, author, isMp3, titleOrg)
                if (!downloaded) {
                    Text(
                        stringResource(R.string.history_missing), Modifier.padding(bottom = 10.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            OptionsMenu { dismiss ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.hist_scr_redownload)) },
                    onClick = { dismiss(); onRedownload() }
                )
                if (downloaded) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.pp_add_to)) },
                        onClick = { dismiss(); onShowPicker() }
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.rm_from_history)) },
                    onClick = { dismiss(); onRemove() }
                )
            }
        }
    }
}

@Composable
private fun ReorderableCollectionItemScope.QueueItemRow(
    video: Video, isActive: Boolean, isDragging: Boolean, paused: Boolean,
    onPause: () -> Unit, onRemove: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val elevation by animateDpAsState(if (isDragging) 8.dp else 0.dp, label = "queueRowElevation")
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colors.secondaryContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation),
        border = if (isActive && !paused) BorderStroke(1.dp, colors.primary) else null
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(R.drawable.drag_handle), stringResource(R.string.queue_reorder),
                Modifier.size(48.dp).draggableHandle().padding(14.dp),
                tint = colors.onSecondaryContainer.copy(alpha = 0.7f)
            )
            Box(Modifier.weight(1f)) {
                val format = video.plan?.target?.extension?.uppercase()
                MediaDetails(
                    video.displayTitle,
                    listOfNotNull(format, video.displayAuthor.takeIf { it.isNotBlank() }).joinToString(" · "),
                    video.isAudioTarget
                )
            }
            OptionsMenu { dismiss ->
                DropdownMenuItem(
                    text = { Text(stringResource(if (paused) R.string.queue_resume else R.string.queue_pause)) },
                    leadingIcon = {
                        Icon(painterResource(if (paused) R.drawable.play else R.drawable.pause), null, Modifier.size(18.dp))
                    },
                    enabled = !video.isSaving,
                    onClick = { dismiss(); onPause() }
                )
                DropdownMenuItem(
                    enabled = !video.isSaving,
                    text = { Text(stringResource(R.string.queue_remove)) },
                    onClick = { dismiss(); onRemove() }
                )
            }
        }
        if (video.progressLost) {
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(painterResource(R.drawable.info), null, Modifier.size(18.dp), tint = colors.primary)
                Text(
                    stringResource(R.string.queue_progress_lost),
                    Modifier.padding(start = 10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSecondaryContainer
                )
            }
        }
        if (isActive || paused || video.downloadProgress > 0f) {
            QueueProgress(video, isActive, paused)
        }
    }
}

@Composable
private fun QueueProgress(video: Video, active: Boolean, paused: Boolean) {
    val progress = video.downloadProgress.coerceIn(0f, 1f)
    val color = if (active && !paused) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f)
    val preparing = video.bytesTotal == 0L && progress == 0f && !video.isMuxing
    val label = when {
        video.isSaving -> R.string.queue_saving
        paused -> R.string.queue_paused
        !active -> R.string.queue_section
        video.isMuxing -> R.string.queue_processing
        preparing -> R.string.queue_preparing
        else -> R.string.queue_downloading
    }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
        Row(Modifier.padding(bottom = 6.dp)) {
            Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = color)
            if (!preparing) {
                Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, color = color)
            }
        }
        if (preparing && !paused) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = color)
        } else if (!preparing) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = color)
        }
    }
}
