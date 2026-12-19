package app.guitar.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.withStyle
import app.guitar.theory.CavaqSequences
import app.guitar.theory.Fretboard
import app.guitar.theory.NoteSpeller
import app.guitar.theory.PitchClass

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CavaqProgressionsScreen(state: AppState) {
    val cp = state.cavaqProg
    // Stop the loop when NAVIGATING AWAY; keep the picked sequence/key/position.
    // Guard on currentSheet so a rotation (portrait/landscape layout swap disposes+
    // recreates this composable) doesn't stop playback — only a real navigation does.
    DisposableEffect(Unit) { onDispose { if (state.currentSheet != Sheet.CavaqProgressions) cp.stop() } }
    // Seed the idle fretboard preview (first chord's shape) on open.
    LaunchedEffect(Unit) { if (!cp.isPlaying) cp.setPosition(cp.positionIndex) }

    var songsOpen by remember { mutableStateOf(false) }
    if (songsOpen) CavaqSongsDialog(cp.sequenceId, onDismiss = { songsOpen = false })
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 12.dp),
    ) {
    // ---- App bar (shared; no Back button — system Back / the tab bar leave, and the
    // DisposableEffect above stops the loop) ----
    AppBar(
        instrumentSwitch = false,
        title = "Progressions",
        actions = listOf(AppBarAction(Icons.Outlined.LibraryMusic, "Songs with this progression") { songsOpen = true }),
    )
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 12.dp),
    ) {

        // ---- Tabs: the sequence looper, or the chord-forms ("cavaquinho CAGED") view ----
        SegmentedRow(
            options = listOf(false, true),
            selected = cp.showShapes,
            onSelect = { shapes -> if (shapes) { cp.stop(); cp.showShapes = true } else cp.showShapes = false },
            label = { if (it) "Shapes" else "Sequences" },
        )
        Spacer(Modifier.height(8.dp))
        if (cp.showShapes) {
            CavaqShapesPanel(state, cp)
            return@Column
        }

        // ---- Sequence picker ----
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StepPrevButton(onClick = { cp.stepSequence(-1) })
            SequenceDropdown(cp, modifier = Modifier.weight(1f))
            StepNextButton(onClick = { cp.stepSequence(+1) })
        }
        Spacer(Modifier.height(10.dp))

        // ---- Key + transpose ----
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Key: ${cp.keyLabel()}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.width(96.dp))
            TonalButton(onClick = { cp.shiftKey(-1) }) { Text("−") }
            TonalButton(onClick = { cp.shiftKey(+1) }) { Text("+") }
            Spacer(Modifier.weight(1f))
            TonalButton(onClick = { cp.chooseKey(PitchClass.G) }) { Text("Reset to G") }
        }
        Spacer(Modifier.height(8.dp))

        // ---- Tempo ----
        NumericValueText("Tempo: ${cp.bpm} BPM", value = cp.bpm.toFloat(), min = 40f, max = 200f,
            onSet = { cp.changeBpm(it.toInt()) },
            style = MaterialTheme.typography.bodySmall)
        Slider(value = cp.bpm.toFloat(), onValueChange = { cp.changeBpm(it.toInt()) }, valueRange = 40f..200f)

        // ---- Play + position scroller ----
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlayStopButton(playing = cp.isPlaying, onClick = { cp.toggle() })
            Spacer(Modifier.weight(1f))
            Text("Position", style = MaterialTheme.typography.labelMedium)
            StepPrevButton(onClick = { cp.nudgePosition(-1) }, enabled = cp.positionIndex > 0)
            Text("${cp.positionIndex + 1}/${cp.positionCount}", style = MaterialTheme.typography.bodyMedium)
            StepNextButton(onClick = { cp.nudgePosition(+1) }, enabled = cp.positionIndex < cp.positionCount - 1)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (cp.usesSongGrips) "This song plays its own grips (from its chord sheet), so there is one position."
            else "Position moves the whole sequence up/down the neck — each chord is the least-motion voicing from the previous.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))

        // ---- Chord chips (roman + symbol); tap to hear; current bar highlighted ----
        val resolved = cp.resolved
        val labels = cp.labels
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            resolved.forEachIndexed { i, rc ->
                val isCurrent = cp.currentBar == i
                Button(
                    onClick = { cp.playBar(i) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isCurrent) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (isCurrent) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurface,
                    ),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(rc.romanLabel, style = MaterialTheme.typography.labelSmall)
                        Text(labels.getOrElse(i) { rc.symbol }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        // ---- Song sheet: chords over the lyric lines, the sounding chord lit ----
        cp.sheet?.let { sheet ->
            CavaqSongSheet(cp, sheet, labels)
            Spacer(Modifier.height(12.dp))
        }

        // ---- Fretboard (follows playback / shows the current voicing) ----
        val shape = cp.currentShape
        val marks = remember(shape, state.labelMode) {
            shape?.let { shapeMarks(it, state.labelMode) } ?: emptyMap()
        }
        Box(modifier = Modifier.fillMaxWidth().height(220.dp)) {
            FretboardView(
                tuning = cp.tuning,
                marks = marks,
                selectedPosition = null,
                onTap = { pos ->
                    val midi = Fretboard.noteAt(cp.tuning, pos).midi.value
                    state.audio.playNote(midi, durationMillis = state.ringSustainMs)
                },
                numFrets = DISPLAY_FRETS,
                leftHanded = state.leftHanded,
            )
        }
        Spacer(Modifier.height(16.dp))
    }
    }
}

/** App-bar "Songs" action → popup of curated samba songs matching the current sequence's family. */
@Composable
private fun CavaqSongsDialog(sequenceId: String, onDismiss: () -> Unit) {
    run {
        val songs = app.guitar.theory.CavaqSongs.forSequence(sequenceId)
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Close") }
            },
            title = { Text("Samba songs with this progression") },
            text = {
                if (songs.isEmpty()) {
                    Text("No curated songs match this sequence yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        songs.forEach { SongLinkRow(it.title, it.artist, "  (${it.keyLabel})") }
                    }
                }
            },
        )
    }
}

/** Sequence picker dropdown (English name). */
@Composable
private fun SequenceDropdown(cp: CavaqProgState, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        TonalButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            IconLabel("Sequence: ${cp.sequence.nameEn}", trailing = UiIcons.Down)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            CavaqSequences.ALL.forEach { s ->
                DropdownMenuItem(
                    text = { Text(if (s.nameEn == s.namePt) s.nameEn else "${s.nameEn}   ·   ${s.namePt}") },
                    onClick = { cp.setSequence(s.id); open = false },
                )
            }
        }
    }
}

/**
 * Shapes tab: pick a chord (root + type) and see its movable cavaquinho forms — one per
 * chord tone in the bass (3 for a triad, 4 for a four-note chord), up the neck. Each
 * form lists its branch-outs (one string moved to another chord tone); tapping one
 * shows it on that form's fretboard and strums it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CavaqShapesPanel(state: AppState, cp: CavaqProgState) {
    // ---- Chord picker: root ◀ ▶ + type dropdown ----
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StepPrevButton(onClick = { cp.shiftFormRoot(-1) })
        Text(NoteSpeller.spell(cp.formRoot), style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold, modifier = Modifier.width(40.dp))
        StepNextButton(onClick = { cp.shiftFormRoot(+1) })
        var open by remember { mutableStateOf(false) }
        Box(Modifier.weight(1f)) {
            TonalButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                IconLabel("Type: ${cp.formQuality.ifEmpty { "major" }}", trailing = UiIcons.Down)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                app.guitar.theory.CavaqForms.QUALITIES.forEach { q ->
                    DropdownMenuItem(text = { Text(q.ifEmpty { "major" }) },
                        onClick = { cp.chooseFormQuality(q); open = false })
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    val forms = cp.forms()
    val chordName = NoteSpeller.spell(cp.formRoot) + cp.formQuality
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$chordName — ${forms.size} forms", style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f))
        PlayActionButton("Play all", onClick = { cp.playAllForms() })
    }
    Text("One form per chord tone in the bass, low → high on the neck. Branch-outs move one string to another chord tone.",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (forms.isEmpty()) {
        Text("No four-string form for this chord.", style = MaterialTheme.typography.bodyMedium)
        return
    }
    forms.forEachIndexed { i, form ->
        Spacer(Modifier.height(12.dp))
        val pick = cp.formPick[i] ?: 0
        val shape = cp.formShape(i) ?: return@forEachIndexed
        val fretsTxt = { sh: app.guitar.theory.ChordShape -> sh.frets.joinToString(" ") { it?.toString() ?: "x" } }
        Text("Form ${i + 1} · ${app.guitar.theory.CavaqForms.bassLabel(form.bass)} in the bass",
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
            color = if (cp.formPlaying == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.material3.FilterChip(selected = pick == 0, onClick = { cp.pickForm(i, 0) },
                label = { Text("Main  ${fretsTxt(form.shape)}") })
            form.branches.forEachIndexed { k, b ->
                androidx.compose.material3.FilterChip(selected = pick == k + 1, onClick = { cp.pickForm(i, k + 1) },
                    label = { Text("${b.templateName?.removeSuffix(" in the bass") ?: ""} bass  ${fretsTxt(b)}") })
            }
        }
        val marks = remember(shape, state.labelMode) { shapeMarks(shape, state.labelMode) }
        Box(modifier = Modifier.fillMaxWidth().height(150.dp)) {
            FretboardView(
                tuning = cp.tuning,
                marks = marks,
                selectedPosition = null,
                onTap = { pos ->
                    val midi = Fretboard.noteAt(cp.tuning, pos).midi.value
                    state.audio.playNote(midi, durationMillis = state.ringSustainMs)
                },
                numFrets = DISPLAY_FRETS,
                leftHanded = state.leftHanded,
            )
        }
    }
    Spacer(Modifier.height(16.dp))
}

/**
 * The song sheet of a sequence taught from a song: each row's chords at their columns over
 * its lyric line (monospace, so they line up), the chord sounding now lit, tap a chord to
 * hear it. Lyrics are the text the owner pasted on this device (never shipped); without
 * them the rows show chords only. The sheet scrolls itself to the row being played.
 */
@Composable
private fun CavaqSongSheet(cp: CavaqProgState, sheet: app.guitar.theory.CavaqSheet, labels: List<String>) {
    LaunchedEffect(sheet) { cp.loadLyrics() }
    var editing by remember { mutableStateOf(false) }
    val lyrics = cp.slotLyrics
    val hasLyrics = lyrics.any { it != null }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val playingRow = if (cp.currentBar >= 0) app.guitar.theory.CavaqSheets.rowOfBar(sheet, cp.currentBar) else null
    LaunchedEffect(playingRow) { playingRow?.let { listState.animateScrollToItem((it - 1).coerceAtLeast(0)) } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Song sheet", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (sheet.rows.any { it.lyric != null }) {
            TonalButton(onClick = { editing = true }) { Text(if (cp.lyricsText.isBlank()) "Add lyrics" else "Edit lyrics") }
        }
    }
    if (!hasLyrics && sheet.rows.any { it.lyric != null }) {
        Text("Chords only — tap Add lyrics and paste the song's lyrics (or the whole cifra page) to see them under the chords. They stay on this device.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(6.dp))
    val mono = androidx.compose.ui.text.font.FontFamily.Monospace
    val lit = MaterialTheme.colorScheme.primary
    val onLit = MaterialTheme.colorScheme.onPrimary
    val chordColor = MaterialTheme.colorScheme.tertiary
    androidx.compose.foundation.lazy.LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .padding(8.dp),
    ) {
        items(sheet.rows.size) { r ->
            val row = sheet.rows[r]
            val lyric = row.lyric?.let { lyrics.getOrNull(it) }
            if (row.chords.isEmpty() && lyric == null) return@items
            Column(Modifier.padding(vertical = 2.dp)) {
                if (row.chords.isNotEmpty()) {
                    val text = androidx.compose.ui.text.buildAnnotatedString {
                        var col = 0
                        row.chords.forEach { (c, bar) ->
                            if (c > col) { append(" ".repeat(c - col)); col = c }
                            else if (col > 0) { append(" "); col++ }
                            val name = labels.getOrElse(bar) { "?" }
                            val on = bar == cp.currentBar
                            pushStringAnnotation("bar", bar.toString())
                            withStyle(androidx.compose.ui.text.SpanStyle(
                                color = if (on) onLit else chordColor,
                                background = if (on) lit else androidx.compose.ui.graphics.Color.Transparent,
                                fontWeight = FontWeight.Bold,
                            )) { append(name) }
                            pop()
                            col += name.length
                        }
                    }
                    @Suppress("DEPRECATION")
                    androidx.compose.foundation.text.ClickableText(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = mono),
                        onClick = { off ->
                            text.getStringAnnotations("bar", off, off).firstOrNull()?.let { cp.playBar(it.item.toInt()) }
                        },
                    )
                }
                if (lyric != null) {
                    Text(lyric, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = mono),
                        color = MaterialTheme.colorScheme.onSurface, softWrap = false)
                }
            }
        }
    }
    if (editing) {
        var draft by remember { mutableStateOf(cp.lyricsText) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Lyrics — ${sheet.title}") },
            text = {
                Column {
                    Text("Paste the lyrics (or the whole cifra page — chord lines are skipped). Stored only on this device.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    androidx.compose.material3.OutlinedTextField(
                        value = draft, onValueChange = { draft = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = mono),
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { cp.saveLyrics(draft); editing = false }) { Text("Save") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { editing = false }) { Text("Cancel") }
            },
        )
    }
}
