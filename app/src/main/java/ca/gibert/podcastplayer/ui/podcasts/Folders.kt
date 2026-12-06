package ca.gibert.podcastplayer.ui.podcasts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.data.repo.Library
import ca.gibert.podcastplayer.data.repo.LibraryItem
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.data.settings.LibraryGridSize
import ca.gibert.podcastplayer.ui.common.Artwork
import ca.gibert.podcastplayer.ui.common.EmptyState
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState

/** Folder colours, stored by index. The first two are the app's teal and indigo. */
internal val FolderColors: List<Pair<Color, String>> = listOf(
    Color(0xFF14B8A6) to "Teal",
    Color(0xFF4338CA) to "Indigo",
    Color(0xFFE11D48) to "Red",
    Color(0xFFEA580C) to "Orange",
    Color(0xFFCA8A04) to "Yellow",
    Color(0xFF16A34A) to "Green",
    Color(0xFF0284C7) to "Blue",
    Color(0xFF9333EA) to "Purple",
    Color(0xFFDB2777) to "Pink",
    Color(0xFF475569) to "Slate",
)

internal fun folderColor(index: Int): Color = FolderColors[index.mod(FolderColors.size)].first

/** Library tile for a folder: its colour, a 2×2 mosaic of the first shows, and its name. */
@Composable
internal fun FolderTile(
    item: LibraryItem.Folder,
    size: LibraryGridSize,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Small tiles are too narrow for a readable name; TalkBack still reads it.
    val showName = size != LibraryGridSize.SMALL
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(shape)
            .background(folderColor(item.folder.color))
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "Folder ${item.folder.name}, ${item.podcasts.size} podcasts, " +
                    "${item.unplayedCount} unplayed"
            },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(if (showName) 8.dp else 5.dp)) {
            val gap = if (showName) 4.dp else 3.dp
            val labelHeight = 18.dp
            val cell = if (showName) (maxHeight - labelHeight - gap * 2) / 2 else (maxHeight - gap) / 2
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                for (row in 0..1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        for (col in 0..1) {
                            val p = item.podcasts.getOrNull(row * 2 + col)
                            if (p != null) {
                                Artwork(p.podcast.artworkUrl, cell, corner = 3.dp)
                            } else {
                                Box(
                                    Modifier
                                        .size(cell)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(Color.Black.copy(alpha = 0.18f)),
                                )
                            }
                        }
                    }
                }
                if (showName) Text(
                    item.folder.name,
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().height(labelHeight),
                )
            }
        }
        if (item.unplayedCount > 0) {
            Badge(
                containerColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(if (showName) 4.dp else 2.dp),
            ) {
                Text(if (item.unplayedCount > 99) "99+" else item.unplayedCount.toString())
            }
        }
    }
}

/** The shows in one folder, in the library's sort order. */
@Composable
fun FolderScreen(
    folderId: Long,
    onBack: () -> Unit,
    onOpenPodcast: (Long) -> Unit,
    onEdit: () -> Unit,
) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val folder by remember(folderId) { c.folders.folder(folderId) }.collectAsStateWithLifecycle(null)
    val library by c.podcasts.library.collectAsStateWithLifecycle(null)
    val folders by c.folders.all.collectAsStateWithLifecycle(emptyList())
    val order by c.folders.order.collectAsStateWithLifecycle(emptyMap())
    val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var seen by remember { mutableStateOf(false) }

    // Leave once the folder disappears (deleted here or elsewhere).
    LaunchedEffect(folder) {
        if (folder != null) seen = true else if (seen) onBack()
    }

    val podcasts = remember(library, settings.librarySort, order, folderId) {
        Library.sortPodcasts(library.orEmpty().filter { it.folderId == folderId }, settings.librarySort, order)
    }
    val shown = rememberTileOrder(podcasts) { Library.podcastKey(it.podcast.id) }
    val haptics = LocalHapticFeedback.current
    val gridState = rememberLazyGridState()
    val reorderState = rememberReorderableLazyGridState(gridState) { from, to ->
        shown.move(from.index, to.index)
    }

    fun save() {
        saveTileOrder(c, shown.settle(), settings.librarySort) {
            Library.positionsOf(Library.build(library.orEmpty(), folders, settings.librarySort, order))
        }
    }

    ScreenScaffold(
        title = folder?.name ?: "",
        onBack = onBack,
        actions = {
            IconButton(onClick = onEdit) { Icon(Icons.Outlined.Edit, contentDescription = "Edit folder") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Delete folder") },
                        onClick = {
                            menu = false
                            confirmDelete = true
                        },
                    )
                }
            }
        },
    ) { padding ->
        when {
            library == null -> Unit
            podcasts.isEmpty() -> Column(
                Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.Center,
            ) {
                EmptyState(title = "This folder is empty", message = "Add podcasts to group them here.") {
                    Button(onClick = onEdit) { Text("Add podcasts") }
                }
            }
            else -> LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(settings.libraryGridSize.minTile),
                contentPadding = PaddingValues(settings.libraryGridSize.spacing + 2.dp),
                horizontalArrangement = Arrangement.spacedBy(settings.libraryGridSize.spacing),
                verticalArrangement = Arrangement.spacedBy(settings.libraryGridSize.spacing),
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                gridItemsIndexed(shown.tiles, key = { _, p -> Library.podcastKey(p.podcast.id) }) { index, p ->
                    ReorderableItem(reorderState, key = Library.podcastKey(p.podcast.id)) { isDragging ->
                        PodcastTile(
                            p,
                            settings.libraryGridSize,
                            onClick = { onOpenPodcast(p.podcast.id) },
                            modifier = Modifier
                                .dragLift(isDragging)
                                .longPressDraggableHandle(
                                    onDragStarted = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        shown.dragging = true
                                    },
                                    onDragStopped = { save() },
                                )
                                .moveActions(index, shown.tiles.size) { to ->
                                    shown.move(index, to)
                                    save()
                                },
                        )
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete folder?") },
            text = { Text("The podcasts in it stay subscribed and move back to your library.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch { c.folders.delete(folderId) }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/**
 * Creates a folder (when [folderId] is null) or edits one: name, colour and which shows it holds.
 * [preselectPodcastId] ticks one show up front, for "New folder" from a podcast page.
 * [onSaved] receives the folder's id.
 */
@Composable
fun FolderEditScreen(
    folderId: Long?,
    preselectPodcastId: Long?,
    onBack: () -> Unit,
    onSaved: (Long) -> Unit,
) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val library by c.podcasts.library.collectAsStateWithLifecycle(null)
    val folders by c.folders.all.collectAsStateWithLifecycle(emptyList())
    var name by remember { mutableStateOf("") }
    var color by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(folderId) {
        if (folderId != null) {
            c.folders.folder(folderId).first()?.let {
                name = it.name
                color = it.color
            }
            selected = c.folders.podcastIdsIn(folderId).toSet()
        } else {
            // Rotate through the palette so new folders don't all look alike.
            color = c.folders.all.first().size % FolderColors.size
            selected = setOfNotNull(preselectPodcastId)
        }
        loaded = true
    }

    val folderNames = remember(folders) { folders.associate { it.id to it.name } }
    val podcasts = remember(library) { library.orEmpty().sortedBy { Library.nameKey(it.podcast.title) } }

    ScreenScaffold(
        title = if (folderId == null) "New folder" else "Edit folder",
        onBack = onBack,
        actions = {
            TextButton(
                enabled = loaded && !saving && name.isNotBlank(),
                onClick = {
                    saving = true
                    scope.launch {
                        val id = if (folderId == null) {
                            c.folders.create(name, color, selected)
                        } else {
                            c.folders.update(folderId, name, color, selected)
                            folderId
                        }
                        onSaved(id)
                    }
                },
            ) { Text("Save") }
        },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(vertical = 12.dp),
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            item(key = "name") {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MAX_NAME) },
                    label = { Text("Folder name") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
            item(key = "colours") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(FolderColors) { i, (swatch, label) ->
                        Box(
                            Modifier
                                .size(48.dp)
                                .selectable(selected = color == i, role = Role.RadioButton, onClick = { color = i })
                                .semantics { contentDescription = label },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(36.dp).clip(CircleShape).background(swatch),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (color == i) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White)
                            }
                        }
                    }
                }
            }
            item(key = "heading") {
                Text(
                    "Podcasts · ${selected.size} selected",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (library != null && podcasts.isEmpty()) {
                item(key = "none") {
                    Text(
                        "Subscribe to some podcasts first, then add them here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(podcasts, key = { it.podcast.id }) { p ->
                val id = p.podcast.id
                val checked = id in selected
                val elsewhere = p.folderId?.takeIf { it != folderId }?.let { folderNames[it] }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = checked,
                            role = Role.Checkbox,
                            onValueChange = { selected = if (it) selected + id else selected - id },
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(p.podcast.artworkUrl, 44.dp, corner = 4.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.podcast.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (elsewhere != null) {
                            Text(
                                if (checked) "Moves from $elsewhere" else "In $elsewhere",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Checkbox(checked = checked, onCheckedChange = null)
                }
            }
        }
    }
}

/** Picks the folder for one podcast. Choosing applies immediately. */
@Composable
fun MoveToFolderDialog(
    podcastId: Long,
    onDismiss: () -> Unit,
    onNewFolder: () -> Unit,
) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val folders by c.folders.all.collectAsStateWithLifecycle(emptyList())
    val current by remember(podcastId) { c.folders.folderIdFor(podcastId) }.collectAsStateWithLifecycle(null)

    @Composable
    fun Option(label: String, swatch: Color?, selected: Boolean, onSelect: () -> Unit) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(12.dp))
            if (swatch != null) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(swatch))
                Spacer(Modifier.width(8.dp))
            }
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move to folder") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Option("No folder", null, current == null) {
                    scope.launch { c.folders.move(podcastId, null) }
                }
                folders.forEach { f ->
                    Option(f.name, folderColor(f.color), current == f.id) {
                        scope.launch { c.folders.move(podcastId, f.id) }
                    }
                }
                TextButton(onClick = onNewFolder) {
                    Icon(Icons.Outlined.CreateNewFolder, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("New folder…")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

private const val MAX_NAME = 40
