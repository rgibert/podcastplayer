package ca.gibert.podcastplayer.ui.podcasts

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ca.gibert.podcastplayer.AppContainer
import ca.gibert.podcastplayer.data.settings.LibrarySort
import ca.gibert.podcastplayer.monitoring.ErrorReports
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The tiles of one library grid as shown, which can differ from the database while a drag
 * is in progress and just after a drop, until the saved order comes back from Room.
 */
@Stable
internal class TileOrder<T>(initial: List<T>, private val keyOf: (T) -> String) {
    var tiles by mutableStateOf(initial)
        internal set
    var dragging by mutableStateOf(false)

    /** Keys saved by the last drop; source updates are ignored until they match. */
    internal var expected by mutableStateOf<List<String>?>(null)

    fun move(from: Int, to: Int) {
        if (from !in tiles.indices || to !in tiles.indices || from == to) return
        tiles = tiles.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Ends a drag (or a one-step move) and returns the keys in their new order, to save. */
    fun settle(): List<String> {
        dragging = false
        return tiles.map(keyOf).also { expected = it }
    }

    internal fun keysOf(list: List<T>) = list.map(keyOf)
}

@Composable
internal fun <T> rememberTileOrder(source: List<T>, keyOf: (T) -> String): TileOrder<T> {
    val state = remember { TileOrder(source, keyOf) }
    LaunchedEffect(source, state.dragging, state.expected) {
        if (state.dragging) return@LaunchedEffect
        val want = state.expected
        // Room and DataStore update separately after a drop; skip the in-between emissions
        // so the tiles don't jump back for a frame.
        if (want != null && state.keysOf(source) != want) return@LaunchedEffect
        state.expected = null
        state.tiles = source
    }
    LaunchedEffect(state.expected) {
        if (state.expected != null) {
            delay(SETTLE_TIMEOUT_MS)
            state.expected = null // give up waiting, e.g. a refresh added a show meanwhile
        }
    }
    return state
}

/**
 * Saves one level's order. When the library isn't on the custom order yet, the whole
 * current layout is saved first and the sort switches to custom, so only the dragged tile
 * moves. Returns true when the sort was switched.
 */
internal fun saveTileOrder(
    c: AppContainer,
    keys: List<String>,
    currentSort: LibrarySort,
    currentLayout: () -> Map<String, Int>,
): Boolean {
    val seed = if (currentSort != LibrarySort.MANUAL) currentLayout() else null
    c.appScope.launch {
        runCatching {
            c.folders.reorder(keys, seed)
            if (seed != null) c.settings.update { it.copy(librarySort = LibrarySort.MANUAL) }
        }.onFailure { ErrorReports.handled(it, "library_reorder") }
    }
    return seed != null
}

/** Lift effect for the tile being dragged. */
@Composable
internal fun Modifier.dragLift(isDragging: Boolean): Modifier {
    val scale by animateFloatAsState(if (isDragging) 1.08f else 1f, label = "tileScale")
    val elevation by animateDpAsState(if (isDragging) 10.dp else 0.dp, label = "tileElevation")
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .shadow(elevation, RoundedCornerShape(6.dp))
}

/** TalkBack can't long-press and drag, so offer "Move earlier/later" actions on each tile. */
internal fun Modifier.moveActions(index: Int, count: Int, onMove: (to: Int) -> Unit): Modifier =
    semantics {
        customActions = buildList {
            if (index > 0) add(CustomAccessibilityAction("Move earlier") { onMove(index - 1); true })
            if (index < count - 1) add(CustomAccessibilityAction("Move later") { onMove(index + 1); true })
        }
    }

private const val SETTLE_TIMEOUT_MS = 2_000L
