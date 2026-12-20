package app.guitar.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.guitar.theory.ChordQuality
import app.guitar.theory.ChordShape
import app.guitar.theory.FretPosition
import app.guitar.theory.Fretboard
import app.guitar.theory.FretboardHighlight
import app.guitar.theory.FretboardOverlay
import app.guitar.theory.Interval
import app.guitar.theory.NoteSpeller
import app.guitar.theory.PitchClass
import app.guitar.theory.Scale
import app.guitar.theory.ScalePosition
import app.guitar.theory.Tuning

fun intervalName(iv: Interval): String = when (iv.semitones % 12) {
    0 -> "1"; 1 -> "b2"; 2 -> "2"; 3 -> "b3"; 4 -> "3"; 5 -> "4"
    6 -> "b5"; 7 -> "5"; 8 -> "b6"; 9 -> "6"; 10 -> "b7"; 11 -> "7"
    else -> "?"
}

fun chordMarks(
    root: PitchClass,
    quality: ChordQuality,
    tuning: Tuning,
    numFrets: Int,
    labelMode: LabelMode,
    fretRange: IntRange? = null,
): Map<FretPosition, FretMark> =
    overlayMarks(FretboardOverlay.chord(root, quality, tuning, numFrets), labelMode, fretRange, MarkKind.Chord)

fun scaleMarks(
    root: PitchClass,
    scale: Scale,
    tuning: Tuning,
    numFrets: Int,
    labelMode: LabelMode,
    fretRange: IntRange? = null,
): Map<FretPosition, FretMark> =
    overlayMarks(FretboardOverlay.scale(root, scale, tuning, numFrets), labelMode, fretRange, MarkKind.Scale)

/** Chord/scale overlay -> labelled marks, optionally clipped to [fretRange]. */
private fun overlayMarks(
    overlay: Map<FretPosition, FretboardHighlight>,
    labelMode: LabelMode,
    fretRange: IntRange?,
    kind: MarkKind,
): Map<FretPosition, FretMark> {
    val filtered = if (fretRange == null) overlay else overlay.filterKeys { it.fret in fretRange }
    return filtered.mapValues { (_, h) ->
        FretMark(
            label = when (labelMode) {
                LabelMode.Notes -> NoteSpeller.spell(h.pitchClass)
                LabelMode.Intervals -> intervalName(h.interval)
                LabelMode.Empty -> ""
            },
            isRoot = h.isRoot,
            kind = kind,
        )
    }
}

fun scalePositionMarks(
    position: ScalePosition,
    root: PitchClass,
    tuning: Tuning,
    labelMode: LabelMode,
): Map<FretPosition, FretMark> {
    val result = HashMap<FretPosition, FretMark>(position.positions.size)
    for (pos in position.positions) {
        if (pos.stringIndex >= tuning.stringCount) continue
        val note = Fretboard.noteAt(tuning, pos)
        val isRoot = note.pitchClass == root
        val interval = Interval(((note.pitchClass.value - root.value) % 12 + 12) % 12)
        result[pos] = FretMark(
            label = when (labelMode) {
                LabelMode.Notes -> NoteSpeller.spell(note.pitchClass)
                LabelMode.Intervals -> intervalName(interval)
                LabelMode.Empty -> ""
            },
            isRoot = isRoot,
            kind = MarkKind.Scale,
        )
    }
    return result
}

fun pickedMarks(state: AppState): Map<FretPosition, FretMark> {
    val result = HashMap<FretPosition, FretMark>()
    for (pos in state.pickedPositions) {
        if (pos.stringIndex >= state.liveTuning.stringCount) continue
        val note = Fretboard.noteAt(state.liveTuning, pos)
        result[pos] = FretMark(
            label = when (state.labelMode) {
                LabelMode.Notes -> NoteSpeller.spell(note.pitchClass)
                LabelMode.Intervals, LabelMode.Empty -> ""
            },
            isRoot = false,
            kind = MarkKind.Pick,
        )
    }
    return result
}

/**
 * Per-string mute toggles for Strum (pick) mode. Each chip is one string, labeled
 * by its open-note name (high → low, as seen looking at the neck); tapping toggles
 * a red ✕ mute that excludes the string from the strum. Shared by the Strum sheet
 * and the on-screen strum action bar.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StringMuteRow(state: AppState) {
    val tuning = state.liveTuning
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (s in tuning.stringCount - 1 downTo 0) {
            val name = NoteSpeller.spell(tuning.openStrings[s].pitchClass)
            val muted = s in state.mutedStrings
            FilterChip(
                selected = muted,
                onClick = { state.toggleMutedString(s) },
                label = { Text(if (muted) "✕ $name" else name) },
            )
        }
    }
}

fun shapeMarks(
    shape: ChordShape,
    labelMode: LabelMode,
): Map<FretPosition, FretMark> {
    val result = HashMap<FretPosition, FretMark>()
    for (s in shape.frets.indices) {
        val f = shape.frets[s] ?: continue
        val note = Fretboard.noteAt(shape.tuning, FretPosition(s, f))
        val interval = Interval(((note.pitchClass.value - shape.root.value) % 12 + 12) % 12)
        result[FretPosition(s, f)] = FretMark(
            label = when (labelMode) {
                LabelMode.Notes -> NoteSpeller.spell(note.pitchClass)
                LabelMode.Intervals -> intervalName(interval)
                LabelMode.Empty -> ""
            },
            isRoot = note.pitchClass == shape.root,
        )
    }
    return result
}

@Composable
fun SelectedPositionInfo(
    tuning: Tuning,
    selected: FretPosition?,
    parsedChord: Pair<PitchClass, ChordQuality>?,
) {
    if (selected == null) {
        // Show the current tuning here too (handy in portrait, where the top status
        // bar is far from the neck): low → high open-string note names.
        val tuningNotes = tuning.openStrings.joinToString(" ") { NoteSpeller.spell(it.pitchClass) }
        // On a phone (< 600 dp) the home top bar has no room for the Guitar/Cavaco chip,
        // so the switch rides at the end of this line. It sits in a matchParentSize
        // overlay, so it can never make the line taller (the ⇄ glyph's fallback font
        // grew a plain Row by ~2 px and nudged the neck): nothing moves.
        val g = LocalGlobalBar.current
        val phone = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 600
        val line = "Tuning:  $tuningNotes    ·    tap any spot to inspect"
        Box(Modifier.fillMaxWidth()) {
            Text(
                line,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (g != null && phone) {
                val cavaco = g.instrument == app.guitar.theory.Instrument.Cavaquinho
                Row(Modifier.matchParentSize(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    // Invisible copy of the line = the exact offset of the switch.
                    Text(line, style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color.Transparent,
                        maxLines = 1, softWrap = false,
                        modifier = Modifier.clearAndSetSemantics { })
                    Text(
                        "    ·    " + (if (cavaco) "Cavaco ⇄" else "Guitar ⇄"),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Visible,
                        modifier = Modifier.clickable(
                            onClickLabel = "Switch to ${if (cavaco) "guitar" else "cavaquinho"}",
                        ) { g.toggleInstrument() },
                    )
                }
            }
        }
        return
    }
    if (selected.stringIndex >= tuning.stringCount) return
    val note = Fretboard.noteAt(tuning, selected)
    val noteName = NoteSpeller.spell(note)
    val stringNum = tuning.stringCount - selected.stringIndex
    val openOrFret = if (selected.fret == 0) "open" else "fret ${selected.fret}"
    val tail = parsedChord?.let { (root, _) ->
        val interval = Interval(((note.pitchClass.value - root.value) % 12 + 12) % 12)
        "  ·  ${intervalName(interval)} relative to ${NoteSpeller.spell(root)}"
    } ?: ""
    Text("string $stringNum · $openOrFret · $noteName$tail", style = MaterialTheme.typography.bodySmall)
}

/**
 * A song row for surfaces where ▶ means "the app plays audio" (Theory tab, Workout
 * curriculum): the title is plain text and the two search links are explicitly
 * labelled, so nothing here looks like an in-app play button.
 */
@Composable
internal fun ExternalSongRow(title: String, artist: String, suffix: String = "") {
    val context = LocalContext.current
    val label = if (artist.isNotEmpty()) "$title — $artist$suffix" else "$title$suffix"
    val q = android.net.Uri.encode("$title $artist".trim())
    val open = { url: String -> openUrl(context, url) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("🔗  $label", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text("YouTube", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
            color = androidx.compose.ui.graphics.Color(0xFFFF0000),
            modifier = Modifier.padding(start = 8.dp)
                .clickable { open("https://www.youtube.com/results?search_query=$q") })
        Text("Spotify", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
            color = androidx.compose.ui.graphics.Color(0xFF1DB954),
            modifier = Modifier.padding(start = 8.dp)
                .clickable { open("https://open.spotify.com/search/$q") })
    }
}

/** Open [url] in whatever app handles it; silently ignored if nothing does. */
private fun openUrl(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
    }
}

/**
 * One song-list row shared by every "Songs" popup. The "Title — Artist" text opens a
 * YouTube search for the song (tap); long-press copies "Title — Artist" to the clipboard
 * so you can search it yourself. [suffix] is appended to the label (e.g. "  (A)").
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SongLinkRow(title: String, artist: String, suffix: String = "") {
    val context = LocalContext.current
    val label = "$title — $artist$suffix"
    val q = android.net.Uri.encode("$title $artist")
    val open = { url: String -> openUrl(context, url) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // YouTube is the default target (whole label). Long-press copies "Title — Artist".
        Text(
            "▶  $label",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .weight(1f)
                .combinedClickable(
                    onClick = { open("https://www.youtube.com/results?search_query=$q") },
                    onLongClick = {
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("song", label))
                    },
                ),
        )
        // Spotify alternative — search the same query on open.spotify.com.
        Text(
            "♫",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = androidx.compose.ui.graphics.Color(0xFF1DB954),
            modifier = Modifier
                .padding(start = 10.dp)
                .clickable { open("https://open.spotify.com/search/$q") },
        )
    }
}
