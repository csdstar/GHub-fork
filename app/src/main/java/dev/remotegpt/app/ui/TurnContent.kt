@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package dev.remotegpt.app.ui

import dev.remotegpt.app.tr
import dev.remotegpt.app.trq
import dev.remotegpt.app.R

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotegpt.client.*

/** One compact turn: prompt, process disclosure, final response, file summary. */
@Composable fun TurnContent(
    items: List<TimelineItem>,
    active: Boolean,
    preview: (String) -> Unit,
    turnStatus: String? = null,
    syncing: Boolean = false,
    connected: Boolean = true,
    imagePreviews: Map<String, String> = emptyMap(),
    imageLoading: Set<String> = emptySet(),
    onLoadImage: (String) -> Unit = {},
    revision: MessageRevisionActions? = null,
) {
    val turns = items.groupBy { it.turnId }.entries.toList()
    val id = turns.lastOrNull()?.key
    val rows = buildConversationRows(turns, emptyMap(), id.takeIf { active }, id, turnStatus)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        rows.forEach { row ->
            key(row.key) {
                ConversationRowContent(row, preview, turnStatus, syncing, connected, imagePreviews, imageLoading,
                    onLoadImage, revision)
            }
        }
    }
}

/** Render one independently measured row in the conversation LazyColumn. */
@Composable internal fun ConversationRowContent(
    row: ConversationRow,
    preview: (String) -> Unit,
    turnStatus: String?,
    syncing: Boolean,
    connected: Boolean,
    imagePreviews: Map<String, String>,
    imageLoading: Set<String>,
    onLoadImage: (String) -> Unit,
    revision: MessageRevisionActions?,
    onExpand: () -> Unit = {},
) {
    when (row) {
        is ConversationRow.User -> Column {
            TimelineCard(row.item, preview, imagePreviews = imagePreviews, imageLoading = imageLoading, onLoadImage = onLoadImage)
            UserMessageActions(row.item.text, if (revision?.editableItemId == row.item.id && revision.edit == null)
                ({ revision.onBegin(row.item.id) }) else null)
        }
        is ConversationRow.AssistantBlock -> TimelineCard(
            row.item.copy(
                text = row.source,
                imagePaths = if (row.isLastBlock) row.item.imagePaths else emptyList(),
            ),
            preview,
            assistantOutput = row.showSync && row.index == 0,
            assistantSyncing = syncing,
            assistantConnected = connected,
            assistantShowSync = row.showSync && row.index == 0,
            imagePreviews = imagePreviews,
            imageLoading = imageLoading,
            onLoadImage = onLoadImage,
            preparsedMarkdown = row.preparsed,
        )
        is ConversationRow.AssistantFallback -> TimelineCard(
            row.item, preview, assistantOutput = row.showSync, assistantSyncing = syncing,
            assistantConnected = connected, imagePreviews = imagePreviews,
            imageLoading = imageLoading, onLoadImage = onLoadImage,
        )
        is ConversationRow.Question -> TimelineCard(row.item, preview)
        is ConversationRow.Execution -> ExecutionSummary(
            row.items, row.active, row.imageCount, syncing, connected,
            preview, turnStatus, imagePreviews, imageLoading, onLoadImage, onExpand,
        )
        is ConversationRow.Image -> TimelineCard(row.item, preview, imagePreviews = imagePreviews,
            imageLoading = imageLoading, onLoadImage = onLoadImage)
        is ConversationRow.Files -> FileSummary(row.items, preview)
        is ConversationRow.Reply -> ReplyActions(row.item.text, completed = row.completed)
    }
}

private const val EXECUTION_PAGE_SIZE = 20

// History marks a whole active turn incomplete, even when individual commands have finished.
internal fun TimelineItem.isRunningCommand(): Boolean =
    kind == "commandExecution" && itemTaskStatus(this) == TaskStatus.RUNNING

@Composable private fun ExecutionSummary(
    steps: List<TimelineItem>,
    active: Boolean,
    imageCount: Int,
    syncing: Boolean,
    connected: Boolean,
    preview: (String) -> Unit,
    turnStatus: String?,
    imagePreviews: Map<String, String>,
    imageLoading: Set<String>,
    onLoadImage: (String) -> Unit,
    onExpand: () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    val lastPage = (steps.size - 1).coerceAtLeast(0) / EXECUTION_PAGE_SIZE
    val currentPage = page.coerceAtMost(lastPage)
    val commands = steps.count { it.kind == "commandExecution" }
    val unknown = steps.any { it.kind !in knownTimelineKinds }
    val failures = steps.count { it.failed }
    val status = when {
        active -> TaskStatus.RUNNING
        failures > 0 -> TaskStatus.FAILED
        turnStatus == "interrupted" -> TaskStatus.INTERRUPTED
        steps.all { itemTaskStatus(it) == TaskStatus.COMPLETED } -> TaskStatus.COMPLETED
        else -> TaskStatus.UNKNOWN
    }
    val summary = when {
        failures > 0 -> trq(R.plurals.ui_failed_operations_count, failures)
        active -> tr(R.string.ui_output_receiving)
        unknown -> tr(R.string.ui_execution_details_includes_unsupported_types)
        imageCount > 0 -> tr(R.string.chat_execution_details)
        commands > 0 -> trq(R.plurals.ui_commands_run_count, commands)
        else -> trq(R.plurals.ui_events_count, steps.size)
    }
    // While a turn runs, the command in flight says more than event counts do.
    val runningCommand = if (!active) null else steps.lastOrNull { it.isRunningCommand() }
        ?.commandExecution?.command?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f)),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth()
                    .semantics { stateDescription = if (expanded) tr(R.string.ui_expanded) else tr(R.string.ui_collapsed) }
                    .clickable(role = Role.Button, onClickLabel = if (expanded) tr(R.string.ui_collapse_execution_details) else tr(R.string.ui_view_execution_details)) {
                        if (!expanded) onExpand()
                        expanded = !expanded
                    }
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TaskStatusIcon(status)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(summary, style = MaterialTheme.typography.bodySmall,
                        color = if (failures > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    if (imageCount > 0 || active && commands > 0) {
                        val counts = listOfNotNull(
                            if (imageCount > 0) trq(R.plurals.chat_viewed_images, imageCount) else null,
                            if (commands > 0) trq(R.plurals.chat_command_count, commands) else null,
                            if (steps.size > imageCount + commands) trq(R.plurals.chat_other_count, steps.size - commands - imageCount) else null,
                        )
                        Text(counts.joinToString(" · "), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    runningCommand?.let {
                        Text("\$ $it", style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    }
                }
                // "Synced" is the quiet default, and a live turn already shows its spinner.
                if (syncing || !connected) OutputSyncBadge(active = active, syncing = syncing, connected = connected)
                DisclosureChevron(expanded, WorkbenchIcons.ChevronRight, null,
                    MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Disclosure(expanded) {
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Bound composition even for a turn with hundreds of images.
                    if (lastPage > 0) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { page = currentPage - 1 }, enabled = currentPage > 0) { Text(tr(R.string.chat_prev)) }
                        Text("${currentPage + 1} / ${lastPage + 1}", style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = { page = currentPage + 1 }, enabled = currentPage < lastPage) { Text(tr(R.string.chat_next)) }
                    }
                    steps.subList(currentPage * EXECUTION_PAGE_SIZE, minOf(steps.size, (currentPage + 1) * EXECUTION_PAGE_SIZE)).forEach { item ->
                        key(item.identityKey) {
                            TimelineCard(item, preview, imagePreviews = imagePreviews, imageLoading = imageLoading, onLoadImage = onLoadImage)
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun FileSummary(items: List<TimelineItem>, preview: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val edits = remember(items) { items.flatMap { it.fileEdits } }
    val grouped = remember(edits) { edits.groupBy { it.path }.entries.toList() }
    val repeatedNames = remember(grouped) { grouped.groupingBy { it.key.substringAfterLast('/') }.eachCount().filterValues { it > 1 }.keys }
    val counts = remember(edits) { edits.map { it.lineCounts } }
    val failed = items.any { it.failed }
    val known = !failed && edits.isNotEmpty() && items.all { it.fileEdits.isNotEmpty() } && counts.all { it != null }
    val total = if (known) counts.sumOf { it!!.first } to counts.sumOf { it!!.second } else null
    Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))) {
        Column {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
                .semantics { stateDescription = if (expanded) tr(R.string.ui_expanded) else tr(R.string.ui_collapsed) }
                .clickable(role = Role.Button, onClickLabel = if (expanded) tr(R.string.ui_collapse_details) else tr(R.string.ui_expand_details)) { expanded = !expanded }
                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (failed || items.any { !it.complete }) TaskStatusIcon(if (failed) TaskStatus.FAILED else TaskStatus.RUNNING)
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (failed) tr(R.string.ui_file_changes_failed) else if (grouped.isNotEmpty()) trq(R.plurals.chat_turn_files, grouped.size) else tr(R.string.ui_file_change_details),
                        style = MaterialTheme.typography.labelMedium)
                    ChangeCounts(total)
                }
                DisclosureChevron(expanded, WorkbenchIcons.ChevronRight, null,
                    MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Disclosure(expanded) {
                Column {
                    grouped.take(3).forEach { (path, changes) -> key(path) { FileDiffRow(path, changes, path.substringAfterLast('/') in repeatedNames) } }
                    Disclosure(showAll) {
                        Column {
                            grouped.drop(3).forEach { (path, changes) -> key(path) { FileDiffRow(path, changes, path.substringAfterLast('/') in repeatedNames) } }
                        }
                    }
                    if (grouped.size > 3) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
                        TextButton(onClick = { showAll = !showAll }, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(if (showAll) tr(R.string.chat_fewer_files) else trq(R.plurals.chat_more_files, grouped.size - 3), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                            DisclosureChevron(showAll, WorkbenchIcons.ChevronRight, null, LocalContentColor.current)
                        }
                    }
                    items.filter { it.fileEdits.isEmpty() }.forEach { key(it.identityKey) { Box(Modifier.padding(horizontal = 12.dp)) { TimelineCard(it, preview) } } }
                }
            }
        }
    }
}

@Composable private fun ChangeCounts(counts: Pair<Int, Int>?) {
    if (counts == null) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("+${counts.first}", style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"), color = accentColor(WorkbenchAccent.TEAL))
        Text("−${counts.second}", style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.error)
    }
}

@Composable private fun FileDiffRow(path: String, edits: List<FileEdit>, showParent: Boolean) {
    var expanded by rememberSaveable(path) { mutableStateOf(false) }
    val largeText = LocalDensity.current.fontScale > 1.3f
    val counts = remember(edits) {
        val values = edits.map { it.lineCounts }
        if (values.any { it == null }) null else values.sumOf { it!!.first } to values.sumOf { it!!.second }
    }
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = tr(R.string.chat_show_diff, path)) { expanded = !expanded }
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(WorkbenchIcons.FileCode, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(path.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                if (showParent) path.substringBeforeLast('/', "").takeIf { it.isNotBlank() }?.let {
                    Text(it, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (largeText) ChangeCounts(counts)
            }
            if (!largeText) ChangeCounts(counts)
            DisclosureChevron(expanded, WorkbenchIcons.ChevronRight, null, MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Disclosure(expanded) {
            Column {
                SelectionContainer { Text(path, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall) }
                DiffContent(edits.joinToString("\n\n") { it.diff.ifBlank { tr(R.string.ui_the_server_did_not_provide_a_diff) } })
            }
        }
    }
}

@Composable private fun DiffContent(text: String) {
    CodeBlock(text, "diff", tr(R.string.ui_file_change_details), tr(R.string.ui_copy_diff), framed = false, initiallyWrapped = false)
}
