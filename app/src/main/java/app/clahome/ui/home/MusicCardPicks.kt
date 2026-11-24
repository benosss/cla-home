package app.clahome.ui.home

import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clahome.core.MediaState
import app.clahome.media.picks.MusicPicks
import app.clahome.media.picks.Pick
import app.clahome.media.picks.PickList
import app.clahome.media.picks.PickTab
import app.clahome.ui.RecomposeProbe
import app.clahome.ui.components.tap
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.Thresholds
import app.clahome.ui.motion.animateToLeading
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.motion.sharedArtwork
import app.clahome.ui.motion.swapInPlace
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/*
 * The music card's chip switcher and covers (round 3 spec sections 5 and 6), shared by the playing card and the
 * nothing-playing card. The lists and the actions come from [MusicPicks] (media/picks).
 *
 * No lock while moving (owner decision 2026-11-21, REQUIREMENTS A12 override for this card): the chips and the covers
 * stay live at any speed so the passenger can pick music. Everything else on the card keeps the A12 rules: the
 * Spotify sign-in (a WebView with a keyboard) and the buttons that open full app screens lock while moving.
 */

/**
 * UI-only state of the music card that outlives the Home page (UiModule's UiState holds one for the session): the
 * chip the owner picked, and the covers on screen lately, so coming back to Home redraws them at once instead of
 * flashing their placeholders while [MusicPicks.cover] answers.
 */
@Stable
internal class MusicCardMemory {
    /** The chip the owner tapped this session; null = not picked yet, so the card picks ([shownTab]). */
    var picked: PickTab? by mutableStateOf(null)

    /** Decoded covers by "url@size": at most [COVER_MEMORY] small bitmaps (136 px: about 74 KB each, under 5 MB). Main thread. */
    internal val covers = LruCache<String, ImageBitmap>(COVER_MEMORY)

    /** Laid-out cover titles by "width|title" ([layoutTitle]), so a chip swap or a list refresh measures nothing it has seen. */
    internal val titles = LruCache<String, TitleLayout>(TITLE_MEMORY)

    /** Forgets every cover and laid-out title (signed out: the account's art and titles leave memory). */
    fun clearCovers() {
        covers.evictAll()
        titles.evictAll()
    }
}

// Every cover of a scrolling list is on the card at once (up to 20 in Up next): room for all of them, so none reloads.
private const val COVER_MEMORY = 64
private const val TITLE_MEMORY = 64

private val TABS_PLAYING = listOf(PickTab.UP_NEXT, PickTab.RECENT, PickTab.PLAYLISTS)
private val TABS_IDLE = listOf(PickTab.RECENT, PickTab.PLAYLISTS)

/** The chips the card offers: Up next only with something playing (no queue without a song). Constant lists, so a parent's recomposition can skip the chips. */
internal fun tabsFor(playing: Boolean): List<PickTab> = if (playing) TABS_PLAYING else TABS_IDLE

/**
 * The chip on show. The owner's own pick wins for the rest of the session (it survives page changes). Until then: Up
 * next when the playing app's queue has items, else Recent. With nothing playing there is no Up next chip, so a pick
 * of Up next shows Recent there (and Up next again once something plays).
 */
internal fun shownTab(picked: PickTab?, playing: Boolean, queueHasItems: Boolean): PickTab = when {
    !playing -> if (picked == PickTab.PLAYLISTS) PickTab.PLAYLISTS else PickTab.RECENT
    picked != null -> picked
    queueHasItems -> PickTab.UP_NEXT
    else -> PickTab.RECENT
}

/** Whether the playing app's queue has items: the picks' own Up next list once it has answered, else the session's. */
internal fun queueHasItems(upNext: PickList, media: MediaState?): Boolean = when (upNext) {
    is PickList.Ready -> upNext.items.isNotEmpty()
    PickList.Empty -> false
    PickList.Loading, PickList.NeedsSignIn -> media?.queue?.isNotEmpty() == true
}

internal fun chipLabel(tab: PickTab): String = when (tab) {
    PickTab.UP_NEXT -> "Up next"
    PickTab.RECENT -> "Recent"
    PickTab.PLAYLISTS -> "Playlists"
}

/** The one short line of an empty list. */
internal fun emptyText(tab: PickTab): String = when (tab) {
    PickTab.UP_NEXT -> "Nothing up next"
    PickTab.RECENT -> "Nothing played lately"
    PickTab.PLAYLISTS -> "No playlists yet"
}

internal const val SIGN_IN_TEXT = "Sign in to Spotify to see this"
internal const val SIGN_IN_BUTTON = "Sign in"

/** The sign-in button while moving: the sign-in screen has a keyboard, so it waits for parked (A12). */
internal const val SIGN_IN_PARKED = "Sign in when parked"

/**
 * A cover title in at most [maxLines] lines, wrapped at word boundaries only: [fits] tells whether a piece of text
 * fits one line. Words fill each line greedily. The last line, and a line whose first word alone is too wide, take the
 * rest of the title ([lastLine]), so a word is never split across two lines and the overflow is ellipsized instead.
 */
internal fun wrapTitle(title: String, maxLines: Int, fits: (String) -> Boolean): List<String> {
    val words = title.trim().split(WHITESPACE).filter { it.isNotEmpty() }
    if (words.isEmpty() || maxLines <= 0) return emptyList()
    val lines = ArrayList<String>(maxLines)
    var i = 0
    while (i < words.size) {
        if (lines.size == maxLines - 1 || !fits(words[i])) {
            lines += lastLine(words.subList(i, words.size), fits)
            break
        }
        val line = StringBuilder(words[i++])
        while (i < words.size && fits("$line ${words[i]}")) line.append(' ').append(words[i++])
        lines += line.toString()
    }
    return lines
}

/**
 * A title's last line: the rest of its words when they fit, else as many whole words as fit followed by an ellipsis
 * ("Waves…", never "Waves Br…"). Only a first word too wide for the line on its own is left whole for the text to
 * ellipsize, the one case where nothing else can fit.
 */
private fun lastLine(words: List<String>, fits: (String) -> Boolean): String {
    val rest = words.joinToString(" ")
    if (fits(rest)) return rest
    var n = 0
    while (n < words.size - 1 && fits(words.subList(0, n + 1).joinToString(" ") + ELLIPSIS)) n++
    return if (n == 0) rest else words.subList(0, n).joinToString(" ") + ELLIPSIS
}

internal const val ELLIPSIS = "…"

private val WHITESPACE = Regex("\\s+")

/** A cover title laid out by [layoutTitle]: its lines and the text size (px) they are drawn at. */
internal data class TitleLayout(val lines: List<String>, val sizePx: Int)

/** Cover title sizes, largest first: 22 px (spec 5), stepped down to a 19 px floor so a long word stays whole. */
internal val COVER_TITLE_SIZES = listOf(22, 21, 20, 19)

/**
 * A cover title in at most [maxLines] lines of [widthPx]: [width] measures one line of text at a size in px.
 * The largest of [sizes] at which every word fits the width is used, then [wrapTitle] wraps it at word boundaries, so
 * "Somewhere" or "Kaleidoscopically" is never cut inside the word. Only a word too wide even at the floor size is left
 * for the text to ellipsize. Each word is measured once per size; a line's width is the sum of its words, the spaces
 * and the ellipsis (whole-px widths rounded up, so a line that "fits" never overflows).
 */
internal fun layoutTitle(
    title: String,
    maxLines: Int,
    widthPx: Int,
    sizes: List<Int> = COVER_TITLE_SIZES,
    width: (String, Int) -> Int,
): TitleLayout {
    val words = title.trim().split(WHITESPACE).filter { it.isNotEmpty() }
    if (words.isEmpty() || maxLines <= 0) return TitleLayout(emptyList(), sizes.first())
    for ((i, size) in sizes.withIndex()) {
        val wordWidths = HashMap<String, Int>()
        val wordWidth = { w: String -> wordWidths.getOrPut(w) { width(w, size) } }
        if (i < sizes.lastIndex && words.any { wordWidth(it) > widthPx }) continue
        val space = (width("x x", size) - width("xx", size)).coerceAtLeast(1)
        val ellipsis = width(ELLIPSIS, size)
        val fits = { piece: String ->
            val ends = piece.endsWith(ELLIPSIS)
            val body = if (ends) piece.removeSuffix(ELLIPSIS) else piece
            val parts = body.split(' ')
            parts.sumOf(wordWidth) + space * (parts.size - 1) + (if (ends) ellipsis else 0) <= widthPx
        }
        return TitleLayout(wrapTitle(title, maxLines, fits), size)
    }
    error("no sizes")
}

/** One line of a cover title, in px (22 px text, about 1.2 line height: two lines in a 52 px box, spec "about 53"). */
internal const val COVER_TITLE_LINE = 26

/** Between a cover and its title. */
private const val COVER_TEXT_GAP = 8

/** The subtitle's single line (22 px text). */
private const val COVER_SUBTITLE_H = 26

/** A cover cell's tallest height: the square, a 2-line title and the subtitle. */
internal fun coverCellHeight(size: Int): Int = size + COVER_TEXT_GAP + 2 * COVER_TITLE_LINE + COVER_SUBTITLE_H

/** The chips' height and the gap between them (spec 5). */
internal const val CHIP_H = 60
private const val CHIP_GAP = 10

/**
 * The chip switcher and its covers. [columns] x [rows] covers of [coverSize] px fill the width; the covers area has a
 * fixed height ([coversHeight], or the rest of the space when null), so switching lists never moves anything else.
 * A change of list swaps in place (docs/MOTION.md "Swap": the old covers are gone before the new ones fade in, so two
 * lists are never drawn on top of each other); the chips' pill slides to the new chip.
 */
@Composable
internal fun PicksArea(
    picks: MusicPicks,
    tabs: List<PickTab>,
    shown: PickTab,
    onPick: (PickTab) -> Unit,
    coverSize: Int,
    columns: Int,
    rows: Int,
    gapToCovers: Int,
    memory: MusicCardMemory,
    night: Boolean,
    moving: Boolean,
    playBadge: Boolean,
    modifier: Modifier = Modifier,
    coversHeight: Int? = null,
    onOpenPlaylist: ((Pick, ImageBitmap?) -> Unit)? = null,
) {
    RecomposeProbe.Mark("PicksArea")
    // A chip on show is a chip opened: refresh its list (the picks rate-limit this themselves).
    LaunchedEffect(picks, shown) { picks.refresh(shown) }
    val motion = LocalMotion.current
    val titles = rememberTitleFit(memory)
    Column(modifier) {
        PickChips(tabs, shown, onPick)
        Spacer(Modifier.height(gapToCovers.px))
        val area = if (coversHeight != null) Modifier.fillMaxWidth().height(coversHeight.px) else Modifier.fillMaxWidth().weight(1f)
        AnimatedContent(
            targetState = shown,
            transitionSpec = { motion.swapInPlace(Springs.Snappy) },
            contentAlignment = Alignment.BottomStart,
            label = "pick-list",
            modifier = area,
        ) { tab ->
            val list by remember(picks, tab) { picks.list(tab) }.collectAsStateWithLifecycle()
            PickListContent(tab, list, picks, coverSize, columns, rows, memory, titles, night, moving, playBadge, onOpenPlaylist)
        }
    }
}

/** One list's state: placeholders while loading, the covers, one short line when empty, or the sign-in prompt. */
@Composable
private fun PickListContent(
    tab: PickTab,
    list: PickList,
    picks: MusicPicks,
    coverSize: Int,
    columns: Int,
    rows: Int,
    memory: MusicCardMemory,
    titles: TitleFit,
    night: Boolean,
    moving: Boolean,
    playBadge: Boolean,
    onOpenPlaylist: ((Pick, ImageBitmap?) -> Unit)?,
) {
    val motion = LocalMotion.current
    // Loading, covers, empty and sign-in replace each other in place; a fresh copy of a ready list just redraws.
    AnimatedContent(
        targetState = list,
        contentKey = { it::class },
        transitionSpec = { motion.swapInPlace(Springs.Snappy) },
        contentAlignment = Alignment.BottomStart,
        label = "pick-state",
        modifier = Modifier.fillMaxSize(),
    ) { state ->
        when (state) {
            PickList.Loading -> CoverGrid(columns, rows, coverSize) { _ -> LoadingCover(coverSize) }
            // A stale copy (offline, or not refreshed yet) looks the same: quietly the last good list.
            is PickList.Ready -> if (state.items.isEmpty()) {
                EmptyLine(tab)
            } else {
                // The whole list, scrolling sideways (owner 2026-11-24: "so we can see more"); the first screenful is
                // the same [columns] x [rows] as before.
                ScrollingCovers(state.items, columns, rows, coverSize) { pick ->
                    // Items are keyed by the pick, so a cover's loaded art and fade never carry over to the next list's
                    // item. A playlist cover opens it on the Media page (owner, 2026-11-23: nothing plays until a song or
                    // Play is tapped there); Up next and Recent covers play at once, staying on Home.
                    val open = onOpenPlaylist?.takeIf { pick.kind == Pick.Kind.PLAYLIST }
                    PickCover(pick, coverSize, picks, memory, titles, night, playBadge, flies = open != null) { art ->
                        if (open != null) open(pick, art) else picks.play(pick)
                    }
                }
            }
            PickList.Empty -> EmptyLine(tab)
            PickList.NeedsSignIn -> {
                // Signed out (or the token can't read this list): the account's covers leave memory too.
                LaunchedEffect(Unit) { memory.clearCovers() }
                SignInPrompt(moving, picks::signIn)
            }
        }
    }
}

/** An empty list: one short line in the middle of the covers area. */
@Composable
private fun EmptyLine(tab: PickTab) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        BasicText(emptyText(tab), style = sub(24), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * [columns] x [rows] fixed slots spread across the width, from the top of their area (the gap under the chips stays
 * the spec's 16 px whatever the titles' lengths), rows 12 px apart. A short list leaves its trailing slots empty
 * rather than spreading two covers to the edges.
 */
@Composable
private fun CoverGrid(columns: Int, rows: Int, slotWidth: Int, cell: @Composable (Int) -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(COVER_ROW_GAP.px, Alignment.Top)) {
        for (r in 0 until rows) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                for (c in 0 until columns) Box(Modifier.width(slotWidth.px)) { cell(r * columns + c) }
            }
        }
    }
}

private const val COVER_ROW_GAP = 12

/**
 * The order a sideways-scrolling grid of [rows] rows needs (it fills column by column) so that each screenful of
 * [columns] x [rows] still reads row by row, newest first, as the fixed grid did; the next screenful follows to the
 * right. One row: the list as it is.
 */
internal fun <T> pagedForColumns(items: List<T>, columns: Int, rows: Int): List<T> {
    if (rows <= 1 || columns <= 0) return items
    val page = columns * rows
    val out = ArrayList<T>(items.size)
    for (start in items.indices step page) {
        for (c in 0 until columns) for (r in 0 until rows) items.getOrNull(start + r * columns + c)?.let(out::add)
    }
    return out
}

/**
 * The whole list, scrolling sideways: [columns] covers of [slotWidth] px fill the width as [CoverGrid]'s slots do
 * (the same gap, to the pixel's rounding), and the rest follow off the right edge ([pagedForColumns] for two or more
 * [rows]).
 */
@Composable
private fun ScrollingCovers(items: List<Pick>, columns: Int, rows: Int, slotWidth: Int, cell: @Composable (Pick) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val slot = slotWidth.px
        val gap = if (columns > 1) ((maxWidth - slot * columns) / (columns - 1)).coerceAtLeast(0.dp) else 0.dp
        // Not lazy: a list is at most a few dozen covers, and every one composed keeps the cover flight and taps simple.
        val stacks = remember(items, columns, rows) { pagedForColumns(items, columns, rows).chunked(rows.coerceAtLeast(1)) }
        Row(
            Modifier.fillMaxSize().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.Top,
        ) {
            for (stack in stacks) {
                Column(Modifier.width(slot), verticalArrangement = Arrangement.spacedBy(COVER_ROW_GAP.px, Alignment.Top)) {
                    for (pick in stack) key(pick.key) { cell(pick) }
                }
            }
        }
    }
}

/**
 * One cover: the art (a gradient placeholder until it has loaded), its title in up to 2 lines wrapped at word
 * boundaries and its subtitle on one line. A tap plays it on the car at once, moving or not.
 */
@Composable
private fun PickCover(
    pick: Pick,
    size: Int,
    picks: MusicPicks,
    memory: MusicCardMemory,
    titles: TitleFit,
    night: Boolean,
    playBadge: Boolean,
    flies: Boolean,
    onTap: (ImageBitmap?) -> Unit,
) {
    val shape = RoundedCornerShape(COVER_RADIUS.px)
    val art = rememberCover(pick.artUrl, size, picks, memory)
    // A cover that arrives fades in over its placeholder; one already in memory is drawn at once.
    val shown by animateFloatAsState(if (art != null) 1f else 0f, LocalMotion.current.fade(Springs.Smooth), label = "cover-in")
    val placeholder = remember(pick.key) { placeholderBrush(pick.key) }
    Column(
        Modifier
            .semantics(mergeDescendants = true) { contentDescription = (if (flies) OPEN_PREFIX else PLAY_PREFIX) + pick.title }
            .tap { onTap(art) }
            .width(size.px),
    ) {
        Box(
            Modifier
                .size(size.px)
                // A playlist cover flies into the Media page's playlist header (parked; a crossfade while moving).
                .then(if (flies) Modifier.sharedArtwork(collectionArtKey(pick.key)) else Modifier)
                .clip(shape)
                .background(COVER_BASE)
                .drawBehind { drawRect(placeholder) }
                // Night (A11): art dims to 70 %, the covers like the album art.
                .graphicsLayer { alpha = if (night) NIGHT_ART_ALPHA else 1f },
        ) {
            if (art != null) {
                Image(
                    bitmap = art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = shown },
                )
            }
            if (playBadge) PlayBadge(Modifier.align(Alignment.BottomEnd).padding(10.px))
        }
        Spacer(Modifier.height(COVER_TEXT_GAP.px))
        CoverTitle(pick.title, size, titles)
        BasicText(
            pick.subtitle,
            style = sub(22),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(size.px).height(COVER_SUBTITLE_H.px).wrapContentHeight(unbounded = true),
        )
    }
}

/** Prefix of a cover's accessibility label ("Play Night Drive"). */
internal const val PLAY_PREFIX = "Play "

/** Prefix of a playlist cover's label when a tap opens it on the Media page ("Open Drive Home"). */
internal const val OPEN_PREFIX = "Open playlist "

/** The shared-element key of a playlist's cover: Home's cover and the Media page's playlist header. */
internal fun collectionArtKey(uri: String): String = "collection-art:$uri"

private const val COVER_RADIUS = 14
private val COVER_BASE = Color(0xFF1A1A1F)
private const val NIGHT_ART_ALPHA = 0.7f

/** The small play badge on the nothing-playing covers: a 48 px dark circle, 10 px in from the corner. */
@Composable
private fun PlayBadge(modifier: Modifier) {
    Box(modifier.size(48.px).background(Color(0x8C000000), CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Play, 22, LocalInk.current.primary)
    }
}

/**
 * The cover for [url] at [size] px: from the card's memory at once when it was on screen lately, else null until
 * [MusicPicks.cover] has loaded and downscaled it (off the main thread). A failed load stays on the placeholder.
 */
@Composable
private fun rememberCover(url: String?, size: Int, picks: MusicPicks, memory: MusicCardMemory): ImageBitmap? =
    rememberCover(url, size, picks, memory.covers)

/** [rememberCover] with its own memory ([covers]: decoded covers by "url@size"), e.g. the Media page's. */
@Composable
internal fun rememberCover(url: String?, size: Int, picks: MusicPicks, covers: LruCache<String, ImageBitmap>, seed: ImageBitmap? = null): ImageBitmap? {
    val key = url?.let { "$it@$size" }
    // A seed (the smaller cover that was tapped) shows until this size has loaded.
    val state = remember(key) { mutableStateOf(key?.let { covers.get(it) } ?: seed) }
    LaunchedEffect(key, picks) {
        if (url == null || key == null || covers.get(key) != null) return@LaunchedEffect
        val loaded = try {
            picks.cover(url, size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (loaded != null) {
            covers.put(key, loaded)
            state.value = loaded
        }
    }
    return state.value
}

/**
 * What the covers measure their titles with: one [TextMeasurer] for the whole area (not one per cover), the title
 * style at each of [COVER_TITLE_SIZES], and the card's title cache ([MusicCardMemory.titles]).
 */
@Stable
internal class TitleFit(private val measurer: TextMeasurer, private val styles: Map<Int, TextStyle>, private val memory: MusicCardMemory) {
    fun style(sizePx: Int): TextStyle = styles.getValue(sizePx)

    fun layout(title: String, widthPx: Int): TitleLayout {
        val key = "$widthPx|$title"
        memory.titles.get(key)?.let { return it }
        return layoutTitle(title, 2, widthPx) { piece, size ->
            measurer.measure(piece, styles.getValue(size), softWrap = false, maxLines = 1).size.width
        }.also { memory.titles.put(key, it) }
    }
}

@Composable
private fun rememberTitleFit(memory: MusicCardMemory): TitleFit {
    val measurer = rememberTextMeasurer(cacheSize = TITLE_MEASURE_CACHE)
    val styles = COVER_TITLE_SIZES.associateWith { text(it, FontWeight.SemiBold) }
    return remember(measurer, styles, memory) { TitleFit(measurer, styles, memory) }
}

/**
 * A cover's title: at most 2 lines, wrapped at word boundaries ([layoutTitle]), a long word kept whole by a slightly
 * smaller size, the overflow ellipsized after a whole word. The 2-line box is kept even for a 1-line title, so the
 * subtitles of a row line up.
 */
@Composable
private fun CoverTitle(title: String, widthPx: Int, titles: TitleFit) {
    val layout = remember(title, widthPx, titles) { titles.layout(title, widthPx) }
    val style = titles.style(layout.sizePx)
    Column(Modifier.width(widthPx.px).height((2 * COVER_TITLE_LINE).px)) {
        for (line in layout.lines) CoverLine(line, style)
    }
}

private const val TITLE_MEASURE_CACHE = 16

@Composable
private fun CoverLine(line: String, style: TextStyle) {
    BasicText(
        line,
        style = style,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().height(COVER_TITLE_LINE.px).wrapContentHeight(unbounded = true),
    )
}

/** A cover still loading: a quiet tile and two text bars in its place. Static: nothing loops (docs/MOTION.md). */
@Composable
private fun LoadingCover(size: Int) {
    Column(Modifier.width(size.px).height(coverCellHeight(size).px)) {
        Box(Modifier.size(size.px).background(LOADING_FILL, RoundedCornerShape(COVER_RADIUS.px)))
        Spacer(Modifier.height((COVER_TEXT_GAP + 5).px))
        Box(Modifier.width((size * 0.8f).px).height(14.px).background(LOADING_FILL, RoundedCornerShape(7.px)))
        Spacer(Modifier.height(18.px))
        Box(Modifier.width((size * 0.55f).px).height(14.px).background(LOADING_FILL, RoundedCornerShape(7.px)))
    }
}

private val LOADING_FILL = Color(0x12FFFFFF)

/** "Sign in to Spotify to see this" and the button to the existing sign-in flow (locked while moving, A12). */
@Composable
internal fun SignInPrompt(moving: Boolean, signIn: () -> Unit) {
    val ink = LocalInk.current
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        BasicText(SIGN_IN_TEXT, style = text(24), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(18.px))
        Row(
            Modifier
                .tap(enabled = !moving, onClick = signIn)
                .height(80.px)
                .then(if (moving) Modifier.graphicsLayer { alpha = LOCKED_ALPHA } else Modifier.background(Tokens.Button, RoundedCornerShape(24.px)))
                .padding(horizontal = 32.px),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (moving) Icon(Icons.Lock, 24, ink.silver.copy(alpha = 0.6f)) else Box(Modifier.size(12.px).background(Tokens.SpotifyGreen, CircleShape))
            Spacer(Modifier.width(12.px))
            BasicText(if (moving) SIGN_IN_PARKED else SIGN_IN_BUTTON, style = text(24, FontWeight.SemiBold, color = if (moving) Tokens.Sub else ink.primary))
        }
    }
}

/** A control that is locked while moving: no button surface, so it doesn't invite a tap that does nothing (A12). */
internal const val LOCKED_ALPHA = 0.45f

/**
 * The chips: 60 tall, 22 px text, 10 apart. The active chip is a pill (white 16 %, 1.5 px white-30 % border) that
 * slides to a newly picked chip on the snappy token (a selection indicator, like the rail's pill); the inactive ones
 * have a 1.5 px white-14 % border. Each chip is as wide as its label in the bold weight, so picking one never
 * reflows the row; the label crossfades between the regular grey and the bold white.
 */
@Composable
internal fun PickChips(tabs: List<PickTab>, selected: PickTab, onPick: (PickTab) -> Unit) {
    val motion = LocalMotion.current
    val bounds = remember(tabs) { mutableStateMapOf<PickTab, ChipSpan>() }
    val left = rememberMotionAnimatable(0f, Thresholds.OFFSET_PX)
    val right = rememberMotionAnimatable(0f, Thresholds.OFFSET_PX)
    var settled by remember { mutableStateOf(false) }
    val target = bounds[selected]
    LaunchedEffect(target, motion) {
        val span = target ?: return@LaunchedEffect
        if (!settled) {
            left.snapTo(span.left)
            right.snapTo(span.right)
            settled = true
            return@LaunchedEffect
        }
        val spec = motion.offset(Springs.Snappy)
        launch { left.animateToLeading(span.left, spec) }
        launch { right.animateToLeading(span.right, spec) }
    }
    val pillFill = Color(0x29FFFFFF)
    val pillBorder = Color(0x4DFFFFFF)
    Row(
        Modifier.drawBehind {
            // Until the pill has been placed once it sits on the selected chip itself, so the first frame shows it.
            val span = if (settled) ChipSpan(left.value, right.value) else bounds[selected] ?: return@drawBehind
            val w = span.right - span.left
            if (w <= 0f) return@drawBehind
            val r = CornerRadius(size.height / 2)
            drawRoundRect(pillFill, Offset(span.left, 0f), Size(w, size.height), r)
            val stroke = CHIP_BORDER_PX
            drawRoundRect(
                pillBorder,
                Offset(span.left + stroke / 2, stroke / 2),
                Size(w - stroke, size.height - stroke),
                CornerRadius(size.height / 2 - stroke / 2),
                style = Stroke(stroke),
            )
        },
        horizontalArrangement = Arrangement.spacedBy(CHIP_GAP.px),
    ) {
        for (tab in tabs) {
            Chip(
                label = chipLabel(tab),
                selected = tab == selected,
                onClick = { onPick(tab) },
                modifier = Modifier.onPlaced { c ->
                    val x = c.positionInParent().x
                    bounds[tab] = ChipSpan(x, x + c.size.width)
                },
            )
        }
    }
}

private data class ChipSpan(val left: Float, val right: Float)

/** The chips' 1.5 px borders, in px. */
private const val CHIP_BORDER_PX = 1.5f

/** An inactive chip's outline: white 14 %. */
private val CHIP_IDLE_BORDER = Color(0x24FFFFFF)

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val on by animateFloatAsState(if (selected) 1f else 0f, LocalMotion.current.fade(Springs.Snappy), label = "chip-on")
    val ink = LocalInk.current
    Box(
        modifier
            .semantics(mergeDescendants = true) { this.selected = selected }
            .tap(onClick = onClick)
            .height(CHIP_H.px)
            // The inactive outline, faded out on the selected chip: the sliding pill draws the active one, and a
            // press (which scales the chip but not the pill) never shows two outlines.
            .drawBehind {
                val a = 1f - on
                if (a <= 0f) return@drawBehind
                val stroke = CHIP_BORDER_PX
                drawRoundRect(
                    CHIP_IDLE_BORDER.copy(alpha = CHIP_IDLE_BORDER.alpha * a),
                    Offset(stroke / 2, stroke / 2),
                    Size(size.width - stroke, size.height - stroke),
                    CornerRadius(size.height / 2 - stroke / 2),
                    style = Stroke(stroke),
                )
            }
            .padding(horizontal = 22.px),
        contentAlignment = Alignment.Center,
    ) {
        // The bold white label sizes the chip; the regular grey one sits under it. Only one is read out.
        BasicText(
            label,
            style = text(22, FontWeight.SemiBold, color = ink.primary),
            maxLines = 1,
            modifier = Modifier.graphicsLayer { alpha = on },
        )
        BasicText(
            label,
            style = text(22, color = Tokens.Sub),
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics {}.graphicsLayer { alpha = 1f - on },
        )
    }
}

/**
 * A cover's placeholder: a soft diagonal gradient picked from [key], so each cover keeps its own colour while it
 * loads and a list never shows a row of identical tiles. Dimmed, so it reads as a placeholder next to real art.
 */
internal fun placeholderBrush(key: String): Brush {
    val (a, b) = PLACEHOLDERS[Math.floorMod(key.hashCode(), PLACEHOLDERS.size)]
    return Brush.linearGradient(listOf(a.copy(alpha = PLACEHOLDER_ALPHA), b.copy(alpha = PLACEHOLDER_ALPHA)))
}

private const val PLACEHOLDER_ALPHA = 0.55f

private val PLACEHOLDERS = listOf(
    Color(0xFF7C3AED) to Color(0xFFEC4899),
    Color(0xFF0EA5E9) to Color(0xFF1E3A8A),
    Color(0xFFF59E0B) to Color(0xFFB91C1C),
    Color(0xFF10B981) to Color(0xFF064E3B),
    Color(0xFF64748B) to Color(0xFF0F172A),
    Color(0xFF22D3EE) to Color(0xFF4338CA),
)
