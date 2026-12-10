package app.guitar.app

import kotlin.math.roundToInt
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import app.guitar.theory.HapticKind
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.guitar.theory.BeatFile
import app.guitar.theory.PercussionInstrument
import app.guitar.theory.PercussionMeter
import app.guitar.theory.PercussionVoices

/**
 * Drum-machine / samba-looper screen ("Rhythm" tab). Pattern-only: the 4-row ×
 * 16-cell step grid itself (2 bars of 2/4 in sixteenths by default). Tapping a
 * cell cycles its voice (silent → voice 1 → … → silent); long-press clears the
 * cell. A tinted column tracks the playhead while looping. Tapping an
 * instrument's row label opens a voice popup (overall + per-voice volume,
 * preview, and Remove); a "+ Add ▾" control in the header adds instruments from
 * the catalog. (Restores the pre-Signal tap-to-mix interaction; see the reverted
 * Signal Mixer/Kit segments this replaces.)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SambaLooperScreen(state: AppState) {
    val samba = state.sambaLooper
    val blocks = state.drumBlocks
    val context = LocalContext.current
    val activity = context.findActivity()
    // The drum machine does NOT auto-rotate (too easy to flip by accident while
    // playing on a stand). Orientation follows ONLY the persistent "Lock landscape"
    // toggle in the ⋮ menu (saved with the drums session).
    val landscape = samba.lockLandscape
    DisposableEffect(landscape) {
        activity?.requestedOrientation =
            if (landscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { }
    }
    // Guard on currentSheet so a rotation (which disposes+recreates this composable
    // when the portrait/landscape layout swaps) doesn't stop playback — only a real
    // navigation away does. Also hand orientation control back to the system on exit.
    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (state.currentSheet != Sheet.SambaLooper) { samba.stop(); blocks.stop() }
        }
    }

    // [Beat | Blocks]: the step-grid editor vs. the phrase sequencer.
    var blocksMode by remember { mutableStateOf(false) }
    // Free-transform state for the drum-loop grid (#6). scaleX/scaleY are INDEPENDENT so
    // you can stretch just the width (widen narrow cells) or just the height. Two-finger
    // pinch zooms + pans; single-finger drag pans once zoomed. Pure render-layer effect
    // (graphicsLayer) over a grid whose 16 cells fit the width at 1× by default.
    // NOTE: kept as MutableFloatState objects (not `by`-delegated local vars) and
    // threaded through to PatternSection by reference — the pinch-zoom gesture
    // below lives inside a `pointerInput(Unit)` block, whose coroutine is launched
    // once and never restarted; it must keep reading/writing the SAME state object
    // across recompositions (and across every event within one continuous gesture),
    // which only holds if the object reference — not a plain Float snapshot — is
    // what gets passed down.
    val scaleX = remember { mutableFloatStateOf(1f) }
    val scaleY = remember { mutableFloatStateOf(1f) }
    val offsetX = remember { mutableFloatStateOf(0f) }
    val offsetY = remember { mutableFloatStateOf(0f) }

    var toneSheetOpen by remember { mutableStateOf(false) }
    // Which track's mixer popup (volumes/remove) is open — triggered from the
    // tool row's Mixer chip, anchored at that track's row label.
    var mixerFor by remember { mutableStateOf<String?>(null) }
    // Track whose row is being saved as a named phrase (tool row 💾 chip).
    var phraseSaveFor by remember { mutableStateOf<PercussionInstrument?>(null) }
    var phraseName by remember { mutableStateOf("") }

    // App-bar driven popups / dialogs (GUI review §3.4: beat chip = Load / Save /
    // Rename; ⋮ = file operations only).
    var loadOpen by remember { mutableStateOf(false) }
    var saveDialog by remember { mutableStateOf(false) }
    var renameDialog by remember { mutableStateOf(false) }
    var wavDialog by remember { mutableStateOf(false) }
    var notesOpen by remember { mutableStateOf(false) }
    var legendShown by remember { mutableStateOf(false) }
    var blockLoadOpen by remember { mutableStateOf(false) }
    var blockRenameDialog by remember { mutableStateOf(false) }
    // Blocks Grid view: render each cell's phrase as a mini 16-step strip.
    var miniGrid by remember { mutableStateOf(false) }
    val savedBeats by samba.savedPatterns.collectAsState(initial = emptyMap())

    // Export the current beat to a JSON file (Storage Access Framework "create
    // document"); Import picks one back and loads it. Same JSON shape as chorect-web.
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri)?.use { os ->
                os.write(BeatFile(samba.loadedName ?: "beat", samba.bpm, samba.swing, samba.pattern, samba.opening, samba.beatNotes).encode().toByteArray())
            }
        }
    }
    var phraseToExport by remember { mutableStateOf<app.guitar.theory.PercussionBuiltins.PresetTrack?>(null) }
    val phraseExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val p = phraseToExport
        if (uri != null && p != null) runCatching {
            context.contentResolver.openOutputStream(uri)?.use { os ->
                os.write(app.guitar.theory.PhraseFile.encode(p).toByteArray())
            }
        }
        phraseToExport = null
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) runCatching {
            val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
                ?: return@runCatching
            val beat = BeatFile.decode(text)
            if (beat != null) {
                samba.loadPattern(beat.pattern, beat.name, beat.bpm, beat.swing, beat.opening, beat.notes)
            } else if (blocks.importBlockFile(text)) {
                // A block file loads into the Blocks view.
                blocksMode = true; samba.stop()
            } else {
                // A phrase file joins the track-preset library instead.
                app.guitar.theory.PhraseFile.decode(text)?.let { blocks.savePhrase(it) }
            }
        }
    }
    // Export the block to a JSON file (embeds the custom phrases it references,
    // so it's portable); Import reads one back. Same shape as chorect-web.
    val exportBlockLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri)?.use { os ->
                os.write(blocks.exportBlockFile().toByteArray())
            }
        }
    }
    val importBlockLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) runCatching {
            val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
                ?: return@runCatching
            blocks.importBlockFile(text)
        }
    }
    val jsonTypes = arrayOf("application/json", "text/plain", "*/*")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(8.dp),
    ) {
        // ----- Shared app bar. [Beat | Blocks] rides in the bar's middle slot; the
        // context chip is the beat (or block) name and opens Load / Save / Rename;
        // Undo (long-press = Redo) is always one tap away; ⋮ holds file operations
        // only. No Back button: leaving (system Back / tab bar) stops both loops via
        // the DisposableEffect above. -----
        val modeSwitch: @Composable RowScope.() -> Unit = {
            SegmentedRow(
                options = listOf(false, true),
                selected = blocksMode,
                onSelect = { b ->
                    blocksMode = b
                    if (b) samba.stop() else blocks.stop()
                },
                label = { if (it) "Blocks" else "Beat" },
                modifier = Modifier.weight(1f).height(36.dp),
                compact = true,
            )
        }
        if (blocksMode) {
            val blk = blocks.block
            AppBar(
                title = "Drums",
                chip = blk.name,
                chipMenu = listOf(
                    AppBarMenuItem("Load block…") { blockLoadOpen = true },
                    AppBarMenuItem("Save block") { blocks.saveCurrent() },
                    AppBarMenuItem("Rename…") { blockRenameDialog = true },
                ),
                middle = modeSwitch,
                actions = listOf(
                    AppBarAction(Icons.Outlined.GridView, if (miniGrid) "Hide phrase grids" else "Show phrase grids") {
                        miniGrid = !miniGrid
                    },
                ),
                overflow = listOf(
                    AppBarMenuItem("Export block…") {
                        exportBlockLauncher.launch(blk.name.replace(Regex("[^\\w-]+"), "_") + ".chorect-block.json")
                    },
                    AppBarMenuItem("Import…") { importBlockLauncher.launch(jsonTypes) },
                    AppBarMenuItem("Clear block") { blocks.clear() },
                ),
            )
        } else {
            val name = samba.loadedName
            AppBar(
                title = "Drums",
                chip = name ?: "Untitled beat",
                chipMenu = listOf(
                    AppBarMenuItem("Load…") { loadOpen = true },
                    AppBarMenuItem("Save…") { saveDialog = true },
                    AppBarMenuItem("Rename…", enabled = name != null) { renameDialog = true },
                ),
                middle = modeSwitch,
                actions = listOf(
                    AppBarAction(
                        Icons.AutoMirrored.Rounded.Undo, "Undo (long-press: Redo)",
                        enabled = samba.canUndo,
                        onLongClick = { samba.redo() },
                    ) { samba.undo() },
                ),
                overflow = listOf(
                    AppBarMenuItem("Save as…") { saveDialog = true },
                    AppBarMenuItem("Export beat…") {
                        exportLauncher.launch("${(name ?: "beat").replace(Regex("[^\\w-]+"), "_")}.chorect.json")
                    },
                    AppBarMenuItem("Export audio (WAV)…") { wavDialog = true },
                    AppBarMenuItem("Import…") { importLauncher.launch(jsonTypes) },
                    AppBarMenuItem("Clear cells") { samba.clearAll() },
                    AppBarMenuItem("Remove all tracks") { samba.removeAllTracks() },
                    AppBarMenuItem(if (notesOpen || samba.beatNotes.isNotEmpty()) "Hide notes" else "Notes") {
                        notesOpen = !notesOpen
                    },
                    AppBarMenuItem(if (legendShown) "Hide gesture help" else "Gesture help") { legendShown = !legendShown },
                    AppBarMenuItem(if (landscape) "Unlock landscape" else "Lock landscape") {
                        samba.lockLandscape = !landscape
                    },
                ),
            )
        }
        // Anchor for the chip's Load lists (they drop down just under the app bar).
        Box {
            LoadBeatsMenu(
                samba, blocks, expanded = loadOpen, onDismiss = { loadOpen = false },
                onExportPhrase = { p ->
                    phraseToExport = p
                    phraseExportLauncher.launch(p.label.replace(Regex("[^\\w-]+"), "_") + ".chorect-phrase.json")
                },
            )
            BlockLoadMenu(blocks, expanded = blockLoadOpen, onDismiss = { blockLoadOpen = false })
        }
        Spacer(Modifier.height(4.dp))

        // ----- Scrollable body: the pattern grid + its controls. -----
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            if (blocksMode) {
                BlocksSection(blocks, miniGrid)
            } else {
                PatternSection(
                    samba = samba,
                    blocks = blocks,
                    notesOpen = notesOpen,
                    legendShown = legendShown,
                    onLegendDismiss = { legendShown = false },
                    scaleX = scaleX, scaleY = scaleY, offsetX = offsetX, offsetY = offsetY,
                    mixerFor = mixerFor,
                    onMixerDismiss = { mixerFor = null },
                    onMixerOpen = { mixerFor = it },
                )
            }
        }

        // The ONE tool row (Draw | Accent | Dynamics | Erase, + the selected track's
        // voices), pinned above the dock so it stays visible while the grid scrolls.
        if (!blocksMode) {
            val selInst = samba.editPattern.instruments.firstOrNull { it.id == samba.selectedTrackId }
            Spacer(Modifier.height(6.dp))
            ToolRow(
                samba, selInst,
                onMixer = { selInst?.let { mixerFor = it.id } },
                onSavePhrase = { phraseSaveFor = selInst },
            )
        }

        Spacer(Modifier.height(8.dp))
        TransportDock(
            playing = if (blocksMode) blocks.isPlaying else samba.isPlaying,
            onPlayStop = {
                if (blocksMode) blocks.toggle()
                else if (samba.isPlaying) samba.stop() else samba.start()
            },
            bpm = if (blocksMode) blocks.bpm else samba.bpm,
            // both playback loops re-read `bpm` live, so no restart is needed here.
            onBpm = { if (blocksMode) blocks.bpm = it else samba.bpm = it },
            toneLabel = state.sound.name,
            onTone = { toneSheetOpen = true },
            inlineBpm = true,
            // Master fader: one output level for the step editor, Blocks and the click.
            volume = samba.masterVolume,
            onVolume = { samba.setMasterVolume(it) },
            // Transport functions live in the dock (GUI review §3.4): Tap tempo + the
            // metronome click (Beat); click + Count-in (Blocks).
            chips = if (blocksMode) listOf(
                DockChip("Click", blocks.metronomeOn) { blocks.toggleMetronome() },
                DockChip("Count-in", blocks.countIn) { blocks.toggleCountIn() },
            ) else listOf(
                DockChip("Tap", null) { samba.tapTempo() },
                DockChip("Click", samba.metronomeOn) { samba.toggleMetronome() },
            ),
        )
        if (toneSheetOpen) ToneSheet(state, onDismiss = { toneSheetOpen = false })
        if (wavDialog) ExportWavDialog(samba) { wavDialog = false }

        val beatNameOk = { n: String -> n.trim().isNotEmpty() && n.none { it in "=;|," } }
        if (saveDialog) {
            NameDialog(
                title = "Save beat", label = "Beat name", initial = samba.loadedName ?: "",
                isValid = beatNameOk,
                onConfirm = { samba.saveCurrent(it.trim()); saveDialog = false },
                onDismiss = { saveDialog = false },
            )
        }
        if (renameDialog) {
            val old = samba.loadedName
            NameDialog(
                title = "Rename beat", label = "New name", initial = old ?: "", confirm = "Rename",
                isValid = beatNameOk,
                onConfirm = { n ->
                    // Save under the new name; drop the old saved copy (a built-in stays).
                    val nn = n.trim()
                    samba.saveCurrent(nn)
                    if (old != null && old != nn && savedBeats.containsKey(old)) samba.deleteSaved(old)
                    renameDialog = false
                },
                onDismiss = { renameDialog = false },
            )
        }
        if (blockRenameDialog) {
            NameDialog(
                title = "Rename block", label = "Block name", initial = blocks.block.name, confirm = "Rename",
                isValid = { it.isNotBlank() },
                onConfirm = { blocks.rename(it.trim()); blockRenameDialog = false },
                onDismiss = { blockRenameDialog = false },
            )
        }

        // Save-as-phrase dialog: names the selected track's row into the phrase
        // library (accents + dynamics included). Same name as a preset replaces it.
        phraseSaveFor?.let { inst ->
            AlertDialog(
                onDismissRequest = { phraseSaveFor = null },
                title = { Text("Save track as phrase") },
                text = {
                    OutlinedTextField(
                        value = phraseName,
                        onValueChange = { phraseName = it },
                        label = { Text("Phrase name (same name replaces a preset)") },
                        singleLine = true,
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = phraseName.isNotBlank(),
                        onClick = {
                            val row = samba.editPattern.grid[inst.id] ?: emptyList()
                            if (blocks.saveTrackAsPreset(inst, row, phraseName)) {
                                phraseSaveFor = null
                                phraseName = ""
                            }
                        },
                    ) { Text("Save") }
                },
                dismissButton = { TextButton(onClick = { phraseSaveFor = null }) { Text("Cancel") } },
            )
        }
    }
}

/** One-field name dialog (Save beat / Rename beat / Rename block). */
@Composable
private fun NameDialog(
    title: String,
    label: String,
    initial: String,
    isValid: (String) -> Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    confirm: String = "Save",
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text(label) }, singleLine = true)
        },
        confirmButton = { TextButton(enabled = isValid(text), onClick = { onConfirm(text) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Meter chip label: "2 bars · 2/4 · 16ths" (mirrors web meterChipLabel). */
internal fun meterChipLabel(m: PercussionMeter): String {
    val div = when (m.division) {
        4 -> "quarters"; 8 -> "8ths"; 16 -> "16ths"; 32 -> "32nds"; else -> "1/${m.division}"
    }
    return "${m.bars} bar${if (m.bars == 1) "" else "s"} · ${m.beatsPerBar}/${m.beatUnit} · $div"
}

/** One-line hint under the grid; changes with the tool (replaces the legend card). */
internal fun toolHint(tool: DrumTool, voiceName: String?): String = when (tool) {
    DrumTool.Draw -> if (voiceName != null) "Draw: tap a cell to place $voiceName · tap it again to clear · hold 1.5 s = clear"
        else "Draw: tap a cell to cycle its voices · hold 1.5 s = clear · tap a track name for its voices"
    DrumTool.Accent -> "Accent: tap a hit to make it louder (teal ring) · tap again to undo"
    DrumTool.Dynamics -> "Dynamics: tap a hit to cycle its volume 100 → 75 → 50 → 25 %"
    DrumTool.Erase -> "Erase: tap any cell to clear it"
}

// ---------- PATTERN section ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PatternSection(
    samba: SambaLooperState,
    blocks: BlocksState,
    notesOpen: Boolean,
    legendShown: Boolean,
    onLegendDismiss: () -> Unit,
    scaleX: androidx.compose.runtime.MutableFloatState,
    scaleY: androidx.compose.runtime.MutableFloatState,
    offsetX: androidx.compose.runtime.MutableFloatState,
    offsetY: androidx.compose.runtime.MutableFloatState,
    mixerFor: String? = null,
    onMixerDismiss: () -> Unit = {},
    onMixerOpen: (String) -> Unit = {},
) {
    // ----- Notes: free text saved + exported with the beat; auto-shown when the
    // loaded beat carries notes. -----
    if (notesOpen || samba.beatNotes.isNotEmpty()) {
        OutlinedTextField(
            value = samba.beatNotes,
            onValueChange = { samba.beatNotes = it },
            label = { Text("Notes for this beat — saved and exported with it") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
        )
        Spacer(Modifier.height(6.dp))
    }

    // ----- Meter + swing line: the two most important hidden facts, one line,
    // each chip opens a small popover (GUI review §3.4). -----
    MeterSwingLine(samba, blocks)

    // ----- Gesture legend (hidden by default — "Gesture help" in ⋮) -----
    if (legendShown) {
        Spacer(Modifier.height(8.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    @Composable
                    fun legendLine(head: String, rest: String) {
                        Text(
                            buildAnnotatedString {
                                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(head) }
                                append(rest)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    legendLine("Draw:  ", "tap a cell = cycle its voice; with a track selected, pick a voice chip to place that voice · hold 1.5 s = clear")
                    legendLine("Accent:  ", "tap a hit → it plays louder (teal ring)")
                    legendLine("Dynamics:  ", "tap a hit → its volume cycles 100 → 75 → 50 → 25 % (faded)")
                    legendLine("Erase:  ", "tap any cell → cleared")
                    legendLine("Grid:  ", "pinch = zoom (width and height apart) · drag = pan once zoomed")
                }
                IconButton(onClick = onLegendDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Dismiss", modifier = Modifier.size(18.dp))
                }
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    HorizontalDivider()
    Spacer(Modifier.height(8.dp))

    // ----- Opening section header (the opening grid renders above the loop) -----
    val op = samba.opening
    if (op != null) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "Opening — plays once",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = LocalSignal.current.feedback,
            )
            Spacer(Modifier.width(12.dp))
            Text("Bars", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(4.dp))
            TonalButton(onClick = { samba.editOpening(true); samba.setBars(op.meter.bars - 1) }, contentPadding = STEP_PAD) { Text("−") }
            Text("  ${op.meter.bars}  ", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            TonalButton(onClick = { samba.editOpening(true); samba.setBars(op.meter.bars + 1) }, contentPadding = STEP_PAD) { Text("+") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { samba.removeOpening() }, contentPadding = STEP_PAD) { IconLabel("Remove", leading = UiIcons.Close) }
        }
        Spacer(Modifier.height(4.dp))
    }

    // ----- Grid -----
    // All 16 (× bars) step cells fit the width at 1× (fill-width, no horizontal
    // scroll) so the whole cycle is visible at a glance in landscape. Pinch to
    // zoom in (independent X/Y) and pan for a closer look; a subtle beat-group
    // tint + wider bar gaps make the quarter-note grouping easy to read (#6/#7).
    // When an opening exists, its grid stacks ON TOP of the loop's, separated by
    // a bold rule, and both live inside the same pinch-zoom container.
    val loopKit = samba.pattern.instruments
    val opKit = op?.instruments ?: emptyList()
    fun sectionHeight(rows: Int): Int =
        COUNT_ROW_DP + rows * ROW_HEIGHT_DP + (rows - 1).coerceAtLeast(0) * 6 + CAPTION_DP
    val loopRows = loopKit.size.coerceAtLeast(1)
    val gridHeight = (
        (if (op != null) sectionHeight(opKit.size) + OPENING_DIVIDER_DP else 0) +
            sectionHeight(loopRows)
        ).dp
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(gridHeight)
            .clipToBounds()
            // Gestures on the CONTAINER (never on a cell, so cell taps still hit):
            //  • 2 fingers → independent X/Y zoom (aspect ratio) + pan.
            //  • 1 finger, when zoomed → drag-pan the grid.
            //  • 1 finger, when NOT zoomed → not consumed, so it falls through to
            //    the page scroll and to the per-cell tap/long-press handlers.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var dragging = false
                    var totalDrag = 0f
                    val slop = viewConfiguration.touchSlop
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size >= 2) {
                            val a = pressed[0]; val b = pressed[1]
                            val curDx = kotlin.math.abs(a.position.x - b.position.x)
                            val curDy = kotlin.math.abs(a.position.y - b.position.y)
                            val preDx = kotlin.math.abs(a.previousPosition.x - b.previousPosition.x)
                            val preDy = kotlin.math.abs(a.previousPosition.y - b.previousPosition.y)
                            val zx = if (preDx > 10f) curDx / preDx else 1f
                            val zy = if (preDy > 10f) curDy / preDy else 1f
                            val cenX = (a.position.x + b.position.x) / 2f
                            val cenY = (a.position.y + b.position.y) / 2f
                            val panX = cenX - (a.previousPosition.x + b.previousPosition.x) / 2f
                            val panY = cenY - (a.previousPosition.y + b.previousPosition.y) / 2f
                            val oldSx = scaleX.floatValue; val oldSy = scaleY.floatValue
                            scaleX.floatValue = (scaleX.floatValue * zx).coerceIn(0.4f, 4f)
                            scaleY.floatValue = (scaleY.floatValue * zy).coerceIn(0.4f, 4f)
                            val mx = kotlin.math.max(0f, size.width * (scaleX.floatValue - 1f) / 2f)
                            val my = kotlin.math.max(0f, size.height * (scaleY.floatValue - 1f) / 2f)
                            offsetX.floatValue = (offsetX.floatValue + panX + (cenX - size.width / 2f) * (oldSx - scaleX.floatValue)).coerceIn(-mx, mx)
                            offsetY.floatValue = (offsetY.floatValue + panY + (cenY - size.height / 2f) * (oldSy - scaleY.floatValue)).coerceIn(-my, my)
                            event.changes.forEach { it.consume() }
                            dragging = true
                        } else if (pressed.size == 1 && (scaleX.floatValue > 1.001f || scaleY.floatValue > 1.001f)) {
                            val ch = pressed[0]
                            val dx = ch.position.x - ch.previousPosition.x
                            val dy = ch.position.y - ch.previousPosition.y
                            totalDrag += kotlin.math.abs(dx) + kotlin.math.abs(dy)
                            if (dragging || totalDrag > slop) {
                                dragging = true
                                val mx = kotlin.math.max(0f, size.width * (scaleX.floatValue - 1f) / 2f)
                                val my = kotlin.math.max(0f, size.height * (scaleY.floatValue - 1f) / 2f)
                                offsetX.floatValue = (offsetX.floatValue + dx).coerceIn(-mx, mx)
                                offsetY.floatValue = (offsetY.floatValue + dy).coerceIn(-my, my)
                                ch.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    this.scaleX = scaleX.floatValue
                    this.scaleY = scaleY.floatValue
                    translationX = offsetX.floatValue
                    translationY = offsetY.floatValue
                },
        ) {
            @Composable
            fun caption(text: String) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.width(ROW_LABEL_DP.dp))
                    Text(
                        text,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            @Composable
            fun section(pat: app.guitar.theory.PercussionPattern, kit: List<PercussionInstrument>, inOpening: Boolean) {
                CountRow(pat)
                for ((i, inst) in kit.withIndex()) {
                    InstrumentRow(
                        samba = samba,
                        instrument = inst,
                        index = i,
                        kitSize = kit.size,
                        pat = pat,
                        inOpening = inOpening,
                        mixerOpen = mixerFor == inst.id && samba.editingOpening == inOpening,
                        onMixerDismiss = onMixerDismiss,
                        onMixerOpen = { onMixerOpen(inst.id) },
                        modifier = Modifier.height(ROW_HEIGHT_DP.dp).fillMaxWidth(),
                    )
                    if (i != kit.lastIndex) {
                        Spacer(Modifier.height(6.dp))
                    }
                }
                if (kit.isEmpty() && !inOpening) {
                    Text(
                        "Clean slate — add a track with the Track button below, or load a groove / track preset from the beat name (Load…)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                }
                caption(pat.meter.describe())
            }

            if (op != null) {
                section(op, opKit, inOpening = true)
                // Bold rule between the opening and the loop.
                Spacer(Modifier.height(5.dp))
                Box(
                    Modifier.fillMaxWidth().height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f)),
                )
                Spacer(Modifier.height(3.dp))
                Text("Loop", style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
            section(samba.pattern, loopKit, inOpening = false)
        }
    }

    // ----- Under the grid: + Track, Reset zoom, and the one-line tool hint -----
    Spacer(Modifier.height(6.dp))
    val zoomed = scaleX.floatValue > 1.001f || scaleY.floatValue > 1.001f ||
        offsetX.floatValue != 0f || offsetY.floatValue != 0f
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        AddTrackControl(samba, blocks)
        Spacer(Modifier.weight(1f))
        if (zoomed) {
            TextButton(onClick = {
                scaleX.floatValue = 1f; scaleY.floatValue = 1f
                offsetX.floatValue = 0f; offsetY.floatValue = 0f
            }) { Text("Reset zoom") }
        }
    }
    val selInst = samba.selectedInstrument
    val voiceName = samba.drawVoice?.let { v -> selInst?.let { PercussionVoices.voice(it, v).displayName } }
    Text(
        toolHint(samba.tool, voiceName),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
    )
}

/** "+ Track ⌄": add an instrument / preset track to the kit (moved under the grid). */
@Composable
private fun AddTrackControl(samba: SambaLooperState, blocks: BlocksState) {
    var addMenu by remember { mutableStateOf(false) }
    Box {
        TonalButton(onClick = { addMenu = true }, contentPadding = STEP_PAD, modifier = STEP_MOD) {
            IconLabel("Track", leading = Icons.Rounded.Add, trailing = UiIcons.Down)
        }
        DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
            DropdownMenuItem(text = { Text("Track presets",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant) }, enabled = false, onClick = {})
            for (p in blocks.allPresets()) {
                DropdownMenuItem(
                    text = { Text(p.label) },
                    leadingIcon = { Icon(Icons.Rounded.Star, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    onClick = { samba.addPresetTrack(p); addMenu = false },
                )
            }
            HorizontalDivider()
            val toAdd = samba.instrumentsToAdd()
            if (toAdd.isEmpty()) {
                DropdownMenuItem(text = { Text("(all instruments added)") }, enabled = false, onClick = {})
            }
            for (inst in toAdd) {
                DropdownMenuItem(
                    text = { Text(inst.displayName) },
                    onClick = { samba.addInstrument(inst); addMenu = false },
                )
            }
        }
    }
}

/** Meter chip ("2 bars · 2/4 · 16ths ▾" → bars / time / division / Shift, plus
 *  "＋ Opening" when there is none) and swing chip ("Swing 35% ▾" → amount slider +
 *  model) on one line above the grid. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeterSwingLine(samba: SambaLooperState, blocks: BlocksState) {
    val swingActive = samba.meter.beatUnit == 4 && samba.meter.division == 16
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        var meterOpen by remember { mutableStateOf(false) }
        Box {
            LineChip(meterChipLabel(samba.meter), picker = true) { meterOpen = true }
            DropdownMenu(expanded = meterOpen, onDismissRequest = { meterOpen = false }) {
                Column(Modifier.width(320.dp).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(
                        if (samba.editingOpening) "Opening meter" else "Loop meter",
                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(6.dp))
                    LoopSetupControls(samba)
                    if (samba.opening == null) {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(6.dp))
                        // The opening (intro, plays once) renders as its own grid section
                        // above the loop; start one empty or pre-filled with a preset chunk.
                        var openingMenu by remember { mutableStateOf(false) }
                        Box {
                            TonalButton(onClick = { openingMenu = true }, contentPadding = STEP_PAD,
                                modifier = STEP_MOD) { IconLabel("Opening", leading = Icons.Rounded.Add, trailing = UiIcons.Down) }
                            DropdownMenu(expanded = openingMenu, onDismissRequest = { openingMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("(empty opening)") },
                                    onClick = { openingMenu = false; meterOpen = false; samba.addOpening() },
                                )
                                DropdownMenuItem(text = { Text("From a preset track",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant) }, enabled = false, onClick = {})
                                for (p in blocks.allPresets()) {
                                    DropdownMenuItem(
                                        text = { Text(p.label) },
                                        leadingIcon = { Icon(Icons.Rounded.Star, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                        onClick = { openingMenu = false; meterOpen = false; samba.addOpeningFromPreset(p) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        var swingOpen by remember { mutableStateOf(false) }
        Box {
            LineChip(
                when {
                    !swingActive -> "Swing –"
                    samba.swing == 0 -> "Swing off"
                    else -> "Swing ${samba.swing}%"
                },
                picker = swingActive,
            ) { swingOpen = true }
            DropdownMenu(expanded = swingOpen, onDismissRequest = { swingOpen = false }) {
                Column(Modifier.width(300.dp).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    // Brazilian 16th-note swing (0 = straight). Only meaningful on a 1/16
                    // grid: it keeps the 1st & 2nd 16ths on the grid and pulls the 3rd and
                    // (more so) the 4th early. On any other division it does nothing.
                    NumericValueText(
                        when {
                            !swingActive -> "Swing: 1/16 grid only"
                            samba.swing == 0 -> "Swing: straight"
                            else -> "Swing: ${samba.swing}% (16ths)"
                        },
                        value = samba.swing.toFloat(), min = 0f, max = 100f,
                        onSet = { samba.swing = it.toInt() },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Slider(
                        value = samba.swing.toFloat(),
                        onValueChange = { samba.swing = it.toInt() },
                        valueRange = 0f..100f,
                        enabled = swingActive,
                    )
                    if (swingActive) {
                        Text("Swing model  ·  p = swing%/100", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SegmentedRow(
                            options = app.guitar.theory.SwingModel.entries,
                            selected = samba.swingModel,
                            onSelect = { samba.swingModel = it },
                            label = { it.name },
                        )
                        Text(
                            app.guitar.theory.SWING_MODEL_FORMULA[samba.swingModel] ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Outlined pill used by the meter / swing chips above the grid; [picker] adds the
 *  chevron icon (never a typed marker). */
@Composable
private fun LineChip(label: String, picker: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            if (picker) {
                Spacer(Modifier.width(4.dp))
                Icon(UiIcons.Down, contentDescription = null, modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private const val ROW_LABEL_DP = 128
private const val ROW_HEIGHT_DP = 70   // per-instrument row: name + M/S/mixer all fit
private const val CAPTION_DP = 18      // bar/beat caption strip below the rows
private const val COUNT_ROW_DP = 16    // "1 e & a…" count strip above each grid
private const val OPENING_DIVIDER_DP = 30  // bold rule + LOOP label between sections
private const val LONG_PRESS_CLEAR_MS = 1500L  // hold this long on a cell to clear it

private val STEP_PAD = androidx.compose.foundation.layout.PaddingValues(horizontal = 9.dp, vertical = 2.dp)

/** Height for every STEP_PAD button. Material defaults a Button to a 40dp minimum,
 *  which no contentPadding can undo — and this screen stacks four rows of them
 *  above the pattern grid, so the default cost ~40dp of pure chrome. */
private val STEP_MOD = Modifier.height(32.dp)

/** Walk the ContextWrapper chain to the hosting Activity (Compose's LocalContext is
 *  usually a themed wrapper, so a plain `as? Activity` cast returns null). */
private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Bars / time-signature / division pickers plus the loop-translate control. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoopSetupControls(samba: SambaLooperState) {
    val meter = samba.meter
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Bars stepper
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Bars", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(4.dp))
            TonalButton(onClick = { samba.setBars(meter.bars - 1) }, enabled = meter.bars > 1,
                contentPadding = STEP_PAD) { Text("−") }
            Text(" ${meter.bars} ", style = MaterialTheme.typography.bodyMedium)
            TonalButton(onClick = { samba.setBars(meter.bars + 1) }, enabled = meter.bars < 8,
                contentPadding = STEP_PAD) { Text("+") }
        }
        // Time signature
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Time", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(4.dp))
            var open by remember { mutableStateOf(false) }
            Box {
                TonalButton(onClick = { open = true }, contentPadding = STEP_PAD) {
                    IconLabel("${meter.beatsPerBar}/${meter.beatUnit}", trailing = UiIcons.Down)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    for ((b, u) in TIME_SIGNATURES) {
                        DropdownMenuItem(text = { Text("$b/$u") },
                            onClick = { samba.setTimeSignature(b, u); open = false })
                    }
                }
            }
        }
        // Division
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Note", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(4.dp))
            var open by remember { mutableStateOf(false) }
            Box {
                TonalButton(onClick = { open = true }, contentPadding = STEP_PAD) {
                    IconLabel("1/${meter.division}", trailing = UiIcons.Down)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    for (d in PercussionMeter.DIVISIONS.filter { it % meter.beatUnit == 0 }) {
                        DropdownMenuItem(text = { Text("1/$d") },
                            onClick = { samba.setDivision(d); open = false })
                    }
                }
            }
        }
        // Translate (rotate) the loop by ±n slots, wrap-around.
        TranslateControl(samba)
    }
}

private val TIME_SIGNATURES = listOf(
    2 to 4, 3 to 4, 4 to 4, 5 to 4, 6 to 8, 3 to 8, 12 to 8, 2 to 2,
)

/** "Shift" the loop left/right by ±1, or by a typed amount (wrap-around). With a
 *  track selected it rotates THAT row alone — the label names it so the scope is
 *  never a guess. */
@Composable
private fun TranslateControl(samba: SambaLooperState) {
    var n by remember { mutableStateOf("1") }
    val selected = samba.selectedInstrument
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (selected != null) "Shift · ${selected.displayName}" else "Shift",
            style = MaterialTheme.typography.labelMedium,
        )
        Spacer(Modifier.width(4.dp))
        TonalButton(onClick = { samba.translate(-1) }, contentPadding = STEP_PAD) { Icon(UiIcons.Prev, contentDescription = "Shift left") }
        Spacer(Modifier.width(2.dp))
        TonalButton(onClick = { samba.translate(1) }, contentPadding = STEP_PAD) { Icon(UiIcons.Next, contentDescription = "Shift right") }
        Spacer(Modifier.width(6.dp))
        OutlinedTextField(
            value = n,
            onValueChange = { s -> n = s.filter { it.isDigit() || it == '-' }.take(3) },
            singleLine = true,
            modifier = Modifier.width(64.dp),
        )
        Spacer(Modifier.width(4.dp))
        TonalButton(
            onClick = { (n.toIntOrNull())?.let { samba.translate(it) } },
            contentPadding = STEP_PAD,
        ) { Text("Go") }
    }
}

/** Blocks: the phrase sequencer (mirrors chorect-web's blocksBody). Header
 *  (name / phrase-count / save / load / merge / clear / + track), the tracks ×
 *  phrase-columns grid (tap a cell, pick its phrase from the palette below),
 *  the playing column highlighted, and the used phrases' rule notes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlocksSection(blocks: BlocksState, miniGrid: Boolean) {
    val blk = blocks.block
    val saved = blocks.savedBlocks
    // Picked cell: (track, col); col == -1 is the track's OPENING cell.
    var pick by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    // Header: phrase-count stepper, Merge with…, + Track. (The block name, Load / Save /
    // Rename live in the app-bar chip; Export / Import / Clear in ⋮; Metronome and
    // Count-in in the dock; Grid is the app-bar view toggle — GUI review §3.4.)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Phrases", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(4.dp))
            TonalButton(onClick = { blocks.setPhraseCount(blk.phraseCount - 1) },
                enabled = blk.phraseCount > 1, contentPadding = STEP_PAD, modifier = STEP_MOD) { Text("−") }
            Text("  ${blk.phraseCount}  ", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            TonalButton(onClick = { blocks.setPhraseCount(blk.phraseCount + 1) },
                enabled = blk.phraseCount < 8, contentPadding = STEP_PAD, modifier = STEP_MOD) { Text("+") }
        }
        var mergeOpen by remember { mutableStateOf(false) }
        Box {
            TonalButton(onClick = { mergeOpen = true }, contentPadding = STEP_PAD, modifier = STEP_MOD) { Text("Merge with…") }
            DropdownMenu(expanded = mergeOpen, onDismissRequest = { mergeOpen = false }) {
                val candidates =
                    blocks.builtinBlocks.filter { it.phraseCount == blk.phraseCount && it.name != blk.name }
                        .associateBy { it.name } +
                        saved.filter { it.value.phraseCount == blk.phraseCount && it.key != blk.name }
                for ((name, b) in candidates) {
                    DropdownMenuItem(text = { Text(name) }, onClick = { blocks.mergeWith(b); mergeOpen = false })
                }
                if (candidates.isEmpty()) {
                    DropdownMenuItem(text = { Text("(no blocks with ${blk.phraseCount} phrases)") }, enabled = false, onClick = {})
                }
            }
        }
        var addOpen by remember { mutableStateOf(false) }
        Box {
            Button(onClick = { addOpen = true }, contentPadding = STEP_PAD, modifier = STEP_MOD) {
                IconLabel("Track", leading = Icons.Rounded.Add, trailing = UiIcons.Down)
            }
            DropdownMenu(expanded = addOpen, onDismissRequest = { addOpen = false }) {
                for (inst in blocks.instrumentsToAdd()) {
                    DropdownMenuItem(text = { Text(inst.displayName) },
                        onClick = { blocks.addTrack(inst); addOpen = false })
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))

    if (blk.tracks.isEmpty()) {
        Text(
            "A block sequences phrases: add a track (instrument), then tap its cells to " +
                "place phrases — e.g. entrada → variation → teleco-teco → variation. " +
                "Each phrase plays with its own swing; the block loops.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    // Grid: one COLUMN per track (instrument), phrases stacked VERTICALLY —
    // time flows downward. Row ▶¹ = the opening (plays instead of phrase 1 on
    // the block's first pass only); rows 1..N = the looped phrases.
    val teal = LocalSignal.current.feedback
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Spacer(Modifier.width(26.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            blk.tracks.forEachIndexed { ti, t ->
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        t.instrument.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    SmallIconAction(UiIcons.Close, "Remove ${t.instrument.displayName}") { pick = null; blocks.removeTrack(ti) }
                }
            }
        }
    }
    for (c in -1 until blk.phraseCount) {
        val isOpening = c == -1
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            Box(Modifier.width(26.dp), contentAlignment = Alignment.Center) {
                Text(
                    if (isOpening) "▶¹" else "${c + 1}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                blk.tracks.forEachIndexed { ti, t ->
                    val phrase = if (isOpening) t.opening else t.cells[c]
                    val active = blocks.isPlaying && if (isOpening) {
                        blocks.openingPass && blocks.currentCol == 0 && t.opening != null
                    } else {
                        blocks.currentCol == c && !(c == 0 && blocks.openingPass && t.opening != null)
                    }
                    val picking = pick == (ti to c)
                    val border = when {
                        active -> teal
                        picking -> MaterialTheme.colorScheme.primary
                        isOpening -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                        else -> MaterialTheme.colorScheme.outline
                    }
                    val label = phrase?.let {
                        val i = it.label.indexOf("— ")
                        (if (i < 0) it.label else it.label.substring(i + 2)) +
                            (if (it.swing > 0) " ~${it.swing}%" else "") +
                            (if (it.note.isNotEmpty()) " ※" else "")
                    } ?: (if (isOpening) "▶¹" else "＋")
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (active) teal.copy(alpha = 0.16f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            )
                            .border(if (active || picking) 2.dp else 1.dp, border, RoundedCornerShape(10.dp))
                            .clickable { pick = if (picking) null else (ti to c) }
                            .padding(4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (miniGrid && phrase != null) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    maxLines = 1,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(2.dp))
                                // Mini 16-step strip: a tick per onset — accents
                                // taller/teal, dyn levels dimmer, gap per quarter;
                                // the playing cell rings the sounding 16th.
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    phrase.template.forEachIndexed { i, raw ->
                                        if (i > 0) Spacer(Modifier.width(if (i % 4 == 0) 5.dp else 2.dp))
                                        val acc = raw != null && (raw / 100) % 10 == 1
                                        val dynA = if (raw != null) 1f - 0.25f * (raw / 1000) else 1f
                                        val isPh = active && blocks.currentSlot == i
                                        Box(
                                            Modifier
                                                .width(5.dp)
                                                .height(if (acc) 16.dp else 12.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(
                                                    when {
                                                        raw == null -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
                                                        acc -> teal.copy(alpha = dynA)
                                                        else -> MaterialTheme.colorScheme.primary.copy(alpha = dynA)
                                                    },
                                                )
                                                .then(if (isPh) Modifier.border(1.5.dp, teal, RoundedCornerShape(2.dp)) else Modifier),
                                        )
                                    }
                                }
                            }
                        } else {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                color = if (phrase != null) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        // Visual gap between the one-shot opening row and the looped rows.
        if (isOpening) Spacer(Modifier.height(8.dp))
    }

    // Phrase palette for the picked cell (stays open so the swing can be tuned).
    pick?.let { (ti, c) ->
        if (ti < blk.tracks.size) {
            val track = blk.tracks[ti]
            val current = if (c == -1) track.opening else track.cells[c]
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "${track.instrument.displayName} · ${if (c == -1) "opening ▶¹" else "phrase ${c + 1}"}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                // Reorder this phrase within its track (the touch equivalent of the
                // web's drag-to-reorder): ▲/▼ move it one step, shifting the others.
                if (c != -1) {
                    TextButton(
                        onClick = { if (c > 0) { blocks.moveCell(ti, c, c - 1); pick = ti to (c - 1) } },
                        enabled = c > 0, contentPadding = STEP_PAD,
                    ) { Icon(UiIcons.Up, contentDescription = "Move phrase up") }
                    TextButton(
                        onClick = { if (c < blk.phraseCount - 1) { blocks.moveCell(ti, c, c + 1); pick = ti to (c + 1) } },
                        enabled = c < blk.phraseCount - 1, contentPadding = STEP_PAD,
                    ) { Icon(UiIcons.Down, contentDescription = "Move phrase down") }
                }
                SmallIconAction(UiIcons.Close, "Close") { pick = null }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PalChip("(empty)", selected = current == null) { blocks.setCell(ti, c, null) }
                for (p in blocks.phrasesFor(track.instrument)) {
                    val i = p.label.indexOf("— ")
                    val short = (if (i < 0) p.label else p.label.substring(i + 2)) +
                        (if (p.swing > 0) " ~${p.swing}%" else "")
                    PalChip(short, selected = current?.label == p.label) { blocks.setCell(ti, c, p) }
                }
            }
            // Per-cell swing override: THIS phrase's own clock (0 = straight).
            if (current != null) {
                Spacer(Modifier.height(2.dp))
                NumericValueText(
                    "Swing of this phrase: ${current.swing}%",
                    value = current.swing.toFloat(), min = 0f, max = 100f,
                    onSet = { blocks.setCellSwing(ti, c, it.toInt()) },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = current.swing.toFloat(),
                    onValueChange = { blocks.setCellSwing(ti, c, it.toInt()) },
                    valueRange = 0f..100f,
                )
            }
        }
    }

    // Rule/notes of the phrases in use, shown under the grid (selectable → copyable).
    androidx.compose.foundation.text.selection.SelectionContainer {
        Column {
            val noted = LinkedHashSet<String>()
            for (t in blk.tracks) for (p in t.cells + t.opening) {
                if (p != null && p.note.isNotEmpty() && noted.add(p.label)) {
                    Spacer(Modifier.height(4.dp))
                    Text("※ ${p.label}: ${p.note}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    Spacer(Modifier.height(10.dp))
}

/**
 * "Export audio (WAV)" — renders the loop to a file per track, or as the full mix.
 *
 * It is an offline RENDER, not a recording of playback (see [PercussionRender]), so the
 * file is deterministic and takes a few milliseconds regardless of how long the loop is.
 * Each row writes one file and reports where it landed; the dialog stays open so you can
 * pull several stems in a row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportWavDialog(samba: SambaLooperState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var status by remember { mutableStateOf<String?>(null) }
    val tracks = samba.pattern.instruments

    fun export(onlyTrack: String?, label: String) {
        val wav = samba.exportWav(onlyTrack)
        val where = WavExport.save(context, wav.fileName, wav.bytes)
        status = when {
            where == null -> "Couldn't write $label — storage unavailable."
            wav.result.hits == 0 -> "$label had no hits to render — nothing to export."
            else -> buildString {
                append("Saved $where  (%.1f s)".format(wav.result.durationSec))
                if (wav.result.safetyGain < 1f) append("\nMix was hot — turned down to fit the file.")
                if (wav.result.missingVoices.isNotEmpty()) {
                    append("\nNo sound for ${wav.result.missingVoices.joinToString()} — those hits were skipped.")
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export audio") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("Length", style = MaterialTheme.typography.labelMedium)
                SegmentedRow(
                    options = listOf(1, 2, 4, 8),
                    selected = samba.exportCycles,
                    onSelect = { samba.exportCycles = it },
                    label = { if (it == 1) "1 cycle" else "$it cycles" },
                )
                Spacer(Modifier.height(8.dp))
                SwitchSettingRow(
                    label = "Seamless loop",
                    sub = if (samba.exportLoopExact)
                        "Exactly ${samba.exportCycles} cycle(s); a ring-out past the end wraps to the start"
                    else "Ends one-shot — the last hit is allowed to ring out past the loop",
                    checked = samba.exportLoopExact,
                    onCheckedChange = { samba.exportLoopExact = it },
                )
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Tap what to render — one file each", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                Button(onClick = { export(null, "Full mix") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Full mix (${tracks.count { samba.isAudible(it) }} track(s))")
                }
                for (inst in tracks) {
                    TonalButton(
                        onClick = { export(inst.id, inst.displayName) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        // A muted track still exports as a stem — you asked for it by name.
                        Text(inst.displayName + if (samba.isAudible(inst)) "" else "  (muted in the mix)")
                    }
                }
                status?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** Load… list (opened from the beat-name chip): a scrolling beats popup (Track
 *  presets + Compound grooves + Saved) whose scroll position is REMEMBERED across
 *  openings — the phone keeps the grid full-width (web uses a constantly-open side
 *  panel with the same content). */
@Composable
private fun LoadBeatsMenu(
    samba: SambaLooperState,
    blocks: BlocksState,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onExportPhrase: (app.guitar.theory.PercussionBuiltins.PresetTrack) -> Unit = {},
) {
    val saved by samba.savedPatterns.collectAsState(initial = emptyMap())
    // Hoisted above the menu so closing/reopening keeps the scroll position and folds.
    val listScroll = rememberScrollState()
    var presetsOpen by remember { mutableStateOf(false) }
    var groovesOpen by remember { mutableStateOf(false) }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        BeatList(samba, blocks, saved, listScroll, onLoaded = onDismiss, onExportPhrase = onExportPhrase,
            presetsOpen = presetsOpen, onTogglePresets = { presetsOpen = !presetsOpen },
            groovesOpen = groovesOpen, onToggleGrooves = { groovesOpen = !groovesOpen })
    }
}

/** Blocks Load… list (opened from the block-name chip): built-ins, then saved. */
@Composable
private fun BlockLoadMenu(blocks: BlocksState, expanded: Boolean, onDismiss: () -> Unit) {
    val saved = blocks.savedBlocks
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        // Built-in blocks first (not deletable), then the user's saved blocks.
        DropdownMenuItem(text = { Text("Built-in",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant) }, enabled = false, onClick = {})
        for (b in blocks.builtinBlocks) {
            DropdownMenuItem(
                text = { Text(b.name) },
                leadingIcon = { Icon(Icons.Rounded.Star, contentDescription = null, modifier = Modifier.size(16.dp)) },
                onClick = { blocks.loadBlock(b); onDismiss() },
            )
        }
        DropdownMenuItem(text = { Text("Saved",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant) }, enabled = false, onClick = {})
        for ((name, b) in saved) {
            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, modifier = Modifier.weight(1f))
                        DeleteIconButton("Delete block $name") { blocks.deleteSaved(name) }
                    }
                },
                onClick = { blocks.loadBlock(b); onDismiss() },
            )
        }
        if (saved.isEmpty()) {
            DropdownMenuItem(text = { Text("(no saved blocks yet)") }, enabled = false, onClick = {})
        }
    }
}

@Composable
private fun BeatList(
    samba: SambaLooperState,
    blocks: BlocksState,
    saved: Map<String, app.guitar.theory.SavedBeat>,
    listScroll: androidx.compose.foundation.ScrollState,
    onLoaded: () -> Unit,
    onExportPhrase: (app.guitar.theory.PercussionBuiltins.PresetTrack) -> Unit = {},
    presetsOpen: Boolean,
    onTogglePresets: () -> Unit,
    groovesOpen: Boolean,
    onToggleGrooves: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(280.dp)
            .heightIn(max = 420.dp)
            .padding(6.dp)
            .verticalScroll(listScroll),
    ) {
        /** Section header; with [onToggle] it folds/unfolds its section (chevron icon:
         *  right = folded, down = open). Sentence case, no ALL-CAPS. */
        @Composable
        fun header(t: String, open: Boolean = true, onToggle: (() -> Unit)? = null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier)
                    .padding(start = 8.dp, top = 8.dp, bottom = 2.dp),
            ) {
                if (onToggle != null) {
                    Icon(if (open) UiIcons.Down else Icons.Rounded.ChevronRight, contentDescription = null,
                        modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                }
                Text(t, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary)
            }
            HorizontalDivider()
        }

        @Composable
        fun beatRow(
            label: String,
            selected: Boolean,
            leading: ImageVector? = null,
            badge: ImageVector? = null,
            trailing: (@Composable () -> Unit)? = null,
            onTap: () -> Unit,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent)
                    .clickable(onClick = onTap)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                if (leading != null) {
                    Icon(leading, contentDescription = null, modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    label,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (badge != null) {
                    Spacer(Modifier.width(4.dp))
                    Icon(badge, contentDescription = null, modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                trailing?.invoke()
            }
        }

        // Track presets: tap to ADD the chunk as a track to the current beat.
        // User-defined phrases (person badge) can be deleted; save one via the palette's Save.
        header("Track presets", presetsOpen, onTogglePresets)
        val customs = blocks.customPresets.keys
        if (presetsOpen) for (p in blocks.allPresets()) {
            val isCustom = p.label in customs
            beatRow(
                p.label + (if (p.swing > 0) " ~${p.swing}%" else ""),
                selected = false,
                leading = Icons.Rounded.Star,
                badge = if (isCustom) Icons.Rounded.Person else null,
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Loop the phrase ALONE: replaces the whole beat with just this
                        // track (Undo brings the previous beat back).
                        SmallIconAction(UiIcons.Loop, "Loop ${p.label} alone") { samba.loadPresetAsBeat(p) }
                        if (isCustom) {
                            // Export the phrase as a .chorect-phrase.json (Import reads it back).
                            SmallIconAction(Icons.Rounded.FileDownload, "Export ${p.label}") { onExportPhrase(p) }
                            SmallIconAction(UiIcons.Close, "Delete ${p.label}", destructive = true) { blocks.deleteTrackPreset(p.label) }
                        }
                    }
                },
            ) {
                samba.addPresetTrack(p)
            }
        }
        header("Compound grooves", groovesOpen, onToggleGrooves)
        if (groovesOpen) for (b in app.guitar.theory.PercussionBuiltins.ALL + app.guitar.theory.PercussionBuiltins.STUDY) {
            beatRow(b.name + if (b.opening != null) " ▶¹" else "", samba.loadedName == b.name, leading = Icons.Rounded.Star) {
                samba.loadPattern(b.pattern, b.name, b.bpm, opening = b.opening)
                onLoaded()
            }
        }
        header("Saved")
        for ((name, beat) in saved) {
            beatRow(
                name + (if (beat.opening != null) " ▶¹" else ""),
                samba.loadedName == name,
                badge = if (beat.notes.isNotEmpty()) Icons.AutoMirrored.Rounded.Notes else null,
                trailing = {
                    SmallIconAction(UiIcons.Close, "Delete $name", destructive = true) { samba.deleteSaved(name) }
                },
            ) {
                samba.loadPattern(beat.main, name, opening = beat.opening, notes = beat.notes)
                onLoaded()
            }
        }
        if (saved.isEmpty()) {
            Text(
                "(no saved beats yet)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(8.dp),
            )
        }
    }
}

/** Count strip above a grid: "1 e & a  2 e & a …" aligned with the step cells. */
@Composable
private fun CountRow(pat: app.guitar.theory.PercussionPattern, modifier: Modifier = Modifier) {
    val perBeat = pat.meter.slotsPerBeat.coerceAtLeast(1)
    val slotsPerBar = pat.meter.slotsPerBar.coerceAtLeast(1)
    val sub16 = listOf("", "e", "&", "a")
    Row(modifier = modifier.fillMaxWidth().height(COUNT_ROW_DP.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(ROW_LABEL_DP.dp + 6.dp))
        Row(Modifier.weight(1f)) {
            for (slot in 0 until pat.slots) {
                val pos = slot % perBeat
                val label = when {
                    pos == 0 -> "${(slot / perBeat) % pat.meter.beatsPerBar + 1}"
                    perBeat == 4 -> sub16[pos]
                    perBeat == 2 -> "&"
                    else -> "·"
                }
                Box(Modifier.weight(1f).padding(horizontal = 1.dp), contentAlignment = Alignment.Center) {
                    Text(
                        label,
                        fontSize = if (pos == 0) 11.sp else 9.sp,
                        fontWeight = if (pos == 0) FontWeight.Bold else FontWeight.Normal,
                        color = if (pos == 0) MaterialTheme.colorScheme.onBackground
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if ((slot + 1) % perBeat == 0 && slot != pat.slots - 1) {
                    val isBar = (slot + 1) % slotsPerBar == 0
                    Spacer(Modifier.width(if (isBar) 8.dp else 5.dp))
                }
            }
        }
    }
}

/** Pattern-tab row of one section (loop or opening): instrument name label
 *  (tap → select track / voice palette) + Mute/Solo toggles + its step cells.
 *  Any interaction first makes its section the edit target. */
@Composable
private fun InstrumentRow(
    samba: SambaLooperState,
    instrument: PercussionInstrument,
    index: Int,
    kitSize: Int,
    pat: app.guitar.theory.PercussionPattern,
    inOpening: Boolean,
    mixerOpen: Boolean = false,
    onMixerDismiss: () -> Unit = {},
    onMixerOpen: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val voices = PercussionVoices.voicesFor(instrument)
    val audible = samba.isAudible(instrument)
    val selected = samba.selectedTrackId == instrument.id && samba.editingOpening == inOpening
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        // ---- Row label: instrument name (tap → select track / voice palette) + Mute / Solo ----
        Column(
            modifier = Modifier.width(ROW_LABEL_DP.dp).fillMaxHeight().padding(end = 6.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Box {
                // Tap the name to select the track — opens the voice palette at the
                // bottom (the mixer popup now opens from the palette's Mixer chip).
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
                        .pointerInput(instrument) { detectTapGestures(onTap = { samba.editOpening(inOpening); samba.selectTrack(instrument.id) }) }
                        .padding(vertical = 2.dp),
                ) {
                    // Fixed-width check slot: selecting shows a ✓ WITHOUT changing the
                    // label width, so the grid to the right never shifts (was: appending
                    // " ✓" to the text, which reflowed the row).
                    Box(Modifier.width(13.dp), contentAlignment = Alignment.Center) {
                        if (selected) Icon(UiIcons.Check, contentDescription = "Selected", modifier = Modifier.size(13.dp),
                            tint = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        instrument.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        color = when {
                            selected -> MaterialTheme.colorScheme.primary
                            audible -> MaterialTheme.colorScheme.onBackground
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    // A track with its own swing shows a ~N% badge (dim while the
                    // global swing overrides it).
                    val tSwing = pat.trackSwing[instrument.id] ?: 0
                    if (tSwing > 0) {
                        Text(
                            " ~$tSwing%",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                alpha = if (samba.swing > 0) 0.35f else 0.85f,
                            ),
                        )
                    }
                }
                // Mixer menu: overall + per-voice volume, plus Remove. Opened from the
                // palette's Mixer chip; tap outside to dismiss; stays open across
                // slider drags so levels can be compared.
                DropdownMenu(expanded = mixerOpen, onDismissRequest = onMixerDismiss) {
                    // Overall instrument volume. Lives in the voice popup so the dense
                    // step-grid stays uncluttered.
                    Column(modifier = Modifier.width(260.dp).padding(horizontal = 12.dp, vertical = 4.dp)) {
                        // TRACK volume: saved WITH the beat (PercussionPattern.trackVolume).
                        val vol = samba.volumeOf(instrument)
                        NumericValueText(
                            "Track volume: ${(vol * 100).toInt()}%",
                            value = vol * 100, min = 0f, max = 100f,
                            onSet = { samba.setVolume(instrument, it / 100f) },
                            fontWeight = FontWeight.SemiBold,
                        )
                        Slider(
                            value = vol,
                            onValueChange = { samba.setVolume(instrument, it) },
                            valueRange = 0f..1f,
                        )
                        // Per-TRACK swing: this track's own clock. Only heard while
                        // the beat's global swing is 0 (a nonzero global overrides).
                        val tSwing = samba.editPattern.trackSwing[instrument.id] ?: 0
                        NumericValueText(
                            "Track swing: $tSwing%" + (if (samba.swing > 0) " (overridden by global swing)" else ""),
                            value = tSwing.toFloat(), min = 0f, max = 100f,
                            onSet = { samba.setTrackSwing(instrument, it.toInt()) },
                            fontWeight = FontWeight.SemiBold,
                        )
                        Slider(
                            value = tSwing.toFloat(),
                            onValueChange = { samba.setTrackSwing(instrument, it.toInt()) },
                            valueRange = 0f..100f,
                        )
                        // Per-track swing MODEL (default V2), drives this track's own swing.
                        Text("Track swing model", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SegmentedRow(
                            options = app.guitar.theory.SwingModel.entries,
                            selected = samba.effectiveTrackSwingModel(instrument.id),
                            onSelect = { samba.setTrackSwingModel(instrument.id, it) },
                            label = { it.name },
                        )
                        Text(
                            app.guitar.theory.SWING_MODEL_FORMULA[samba.effectiveTrackSwingModel(instrument.id)] ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider()
                    Text(
                        "  Per-voice volume (tap name to audition)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                    // Each voice: its own level slider; the label auditions the voice
                    // at its current effective gain so tuning is immediate.
                    voices.forEachIndexed { idx, v ->
                        val vvol = samba.voiceVolumeOf(instrument, idx)
                        Column(modifier = Modifier.width(260.dp).padding(horizontal = 12.dp, vertical = 2.dp)) {
                            // Tap = audition; double-tap = type an exact percent.
                            NumericValueText(
                                "${v.glyph}   ${v.displayName}   ·   ${(vvol * 100).toInt()}%",
                                value = vvol * 100, min = 0f, max = 100f,
                                onSet = { samba.setVoiceVolume(instrument, idx, it / 100f) },
                                onTap = { samba.preview(instrument, idx) },
                            )
                            Slider(
                                value = vvol,
                                onValueChange = { samba.setVoiceVolume(instrument, idx, it) },
                                valueRange = 0f..1f,
                            )
                        }
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Duplicate ${instrument.displayName}") },
                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                        onClick = { onMixerDismiss(); samba.editOpening(inOpening); samba.duplicateTrack(instrument) },
                    )
                    DropdownMenuItem(
                        text = { Text("Remove ${instrument.displayName}") },
                        onClick = { onMixerDismiss(); samba.removeInstrument(instrument) },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                ToggleTag("M", on = instrument in samba.muted,
                    onColor = MaterialTheme.colorScheme.error) { samba.toggleMute(instrument) }
                ToggleTag("S", on = instrument in samba.soloed,
                    onColor = MaterialTheme.colorScheme.primary) { samba.toggleSolo(instrument) }
                // Mixer right next to M/S: opens this track's volume/swing popup.
                ToggleTag("", on = mixerOpen, icon = Icons.Rounded.Tune, description = "Mixer",
                    onColor = MaterialTheme.colorScheme.primary) {
                    samba.editOpening(inOpening)
                    if (mixerOpen) onMixerDismiss() else onMixerOpen()
                }
                // Reorder this track up / down (raise / lower to sit two tracks together).
                SmallIconAction(UiIcons.Up, "Move ${instrument.displayName} up", enabled = index > 0) {
                    samba.editOpening(inOpening); samba.reorderInstrument(index, index - 1)
                }
                SmallIconAction(UiIcons.Down, "Move ${instrument.displayName} down", enabled = index < kitSize - 1) {
                    samba.editOpening(inOpening); samba.reorderInstrument(index, index + 1)
                }
            }
        }
        // ---- step cells (dimmed when the track isn't audible) ----
        // Fill-width (weight per cell) so the whole cycle fits at 1×; pinch-zoom the
        // container to enlarge. Beat-group index drives an alternating tint so the
        // quarter-note groups (4 sixteenths each) are easy to count.
        val slots = pat.slots
        val slotsPerBeat = pat.meter.slotsPerBeat.coerceAtLeast(1)
        val slotsPerBar = pat.meter.slotsPerBar.coerceAtLeast(1)
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .alpha(if (audible) 1f else 0.4f),
        ) {
            for (slot in 0 until slots) {
                Cell(
                    samba = samba,
                    instrument = instrument,
                    slot = slot,
                    beatIndex = slot / slotsPerBeat,
                    isBeatStart = slot % slotsPerBeat == 0,
                    pat = pat,
                    inOpening = inOpening,
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(1.dp),
                )
                // Beat separators: a visible vertical rule after each beat (each group
                // of four 16ths), heavier at bar lines, so the quarter-note divisions
                // read clearly — not just a gap.
                if ((slot + 1) % slotsPerBeat == 0 && slot != slots - 1) {
                    val isBar = (slot + 1) % slotsPerBar == 0
                    Box(
                        modifier = Modifier.width(if (isBar) 8.dp else 5.dp).fillMaxHeight(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .width(if (isBar) 3.5.dp else 2.dp)
                                .fillMaxHeight()
                                .background(
                                    MaterialTheme.colorScheme.onBackground.copy(
                                        alpha = if (isBar) 0.9f else 0.6f
                                    )
                                )
                        )
                    }
                }
            }
        }
    }
}

/** The ONE tool row (GUI review §3.4): a single radio `Draw | Accent | Dynamics |
 *  Erase`; with a track selected, its voice chips follow (↻ cycle + one chip per
 *  voice — tapping one also previews it and switches to Draw), then the track's
 *  Mixer / Dup / save-as-phrase / deselect chips (until the track long-press menu,
 *  review item 13, replaces them). Replaces the three toolbar toggles and the old
 *  palette's separate Cycle / voice / Erase brush. */
@Composable
private fun ToolRow(
    samba: SambaLooperState,
    inst: PercussionInstrument?,
    onMixer: () -> Unit,
    onSavePhrase: () -> Unit = {},
) {
    // Tools get their own full-width row so all four always fit; the selected track's
    // voices and track chips scroll beneath it (they used to push Erase off screen).
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    SegmentedRow(
        options = DrumTool.entries,
        selected = samba.tool,
        onSelect = { samba.changeTool(it) },
        label = { it.name },
        compact = true,
    )
    if (inst != null) Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (inst != null) {
            Text(
                inst.displayName,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
            val drawing = samba.tool == DrumTool.Draw
            PalChip("Cycle", drawing && samba.drawVoice == null, icon = Icons.Rounded.Sync) { samba.changeDrawVoice(null) }
            PercussionVoices.voicesFor(inst).forEachIndexed { idx, v ->
                PalChip("${v.glyph} ${v.displayName}", drawing && samba.drawVoice == idx) {
                    samba.changeDrawVoice(idx)
                    samba.preview(inst, idx)   // hear what you're about to paint
                }
            }
            PalChip("Mixer", selected = false, tool = true, onTap = onMixer)
            PalChip("Dup", selected = false, tool = true, icon = Icons.Rounded.ContentCopy) { samba.duplicateTrack(inst) }
            // Save this track's row as a named PHRASE (custom preset): joins the
            // library everywhere; a built-in's name REPLACES it (edit-and-resave).
            PalChip("Phrase", selected = false, tool = true, icon = Icons.Rounded.Save, onTap = onSavePhrase)
            PalChip(null, selected = false, tool = true, icon = UiIcons.Close, description = "Deselect track") { samba.selectTrack(inst.id) }
        }
    }
    }
}

/** One palette chip: pill outline; filled with the act color when selected;
 *  teal (feedback) outline for the tool chips (Mixer / close). An [icon] replaces any
 *  typed glyph (GUI_DESIGN.md §4); a null [label] makes it icon-only ([description]). */
@Composable
private fun PalChip(
    label: String?,
    selected: Boolean,
    tool: Boolean = false,
    icon: ImageVector? = null,
    description: String? = null,
    onTap: () -> Unit,
) {
    val palette = LocalSignal.current
    val fx = rememberFeedback()
    val borderColor = when {
        selected -> MaterialTheme.colorScheme.primary
        tool -> palette.feedback
        else -> MaterialTheme.colorScheme.outline
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(onClick = { fx.haptic(HapticKind.Tick); onTap() })
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        val tint = when {
            selected -> MaterialTheme.colorScheme.onPrimary
            tool -> palette.feedback
            else -> MaterialTheme.colorScheme.onSurface
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = if (label == null) description else null,
                    modifier = Modifier.size(16.dp), tint = tint)
            }
            if (label != null) {
                if (icon != null) Spacer(Modifier.width(4.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    color = tint,
                )
            }
        }
    }
}

/** A small tappable icon (row actions in lists and grid headers): 28 dp target box,
 *  content description for screen readers; [destructive] adds the REJECT haptic. */
@Composable
private fun SmallIconAction(
    icon: ImageVector,
    description: String,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val fx = rememberFeedback()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled) { if (destructive) fx.haptic(HapticKind.Reject); onClick() },
    ) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(16.dp),
            tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                   else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
    }
}

/** Small square toggle used for Mute (M) and Solo (S). Outlined when off (so the
 *  letter stays legible), filled with [onColor] when on. */
@Composable
private fun ToggleTag(
    label: String,
    on: Boolean,
    onColor: Color,
    icon: ImageVector? = null,
    description: String? = null,
    onClick: () -> Unit,
) {
    val fx = rememberFeedback()
    val tint = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (on) onColor else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (on) onColor else MaterialTheme.colorScheme.outline,
                shape = RoundedCornerShape(6.dp),
            )
            .pointerInput(on, fx) { detectTapGestures(onTap = { fx.haptic(HapticKind.Tick); onClick() }) }
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = description, modifier = Modifier.size(16.dp), tint = tint)
        } else {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = tint,
            )
        }
    }
}

@Composable
private fun Cell(
    samba: SambaLooperState,
    instrument: PercussionInstrument,
    slot: Int,
    beatIndex: Int,
    isBeatStart: Boolean,
    pat: app.guitar.theory.PercussionPattern,
    inOpening: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalSignal.current
    val voice = pat.voiceAt(instrument, slot)
    val accented = pat.isAccented(instrument, slot)
    // Per-slot dynamics: quieter hits render faded (Dyn tool cycles the level).
    val dynLevel = if (voice == null) 0 else pat.dynLevelAt(instrument, slot)
    // Playhead lights the section that's actually sounding: the opening rows
    // during the opening pass, the loop rows afterwards. Tracks with their own
    // swing carry their OWN playhead (they anticipate the master clock).
    val isPlayhead = samba.isPlaying && samba.playheadSlotFor(instrument) == slot && samba.playingOpening == inOpening
    val base = MaterialTheme.colorScheme.surfaceVariant
    // Empty cells are brightened (were near-invisible on the black background) and
    // tinted per beat-group so the quarter-note grouping reads at a glance: the first
    // 16th of each beat is brightest, and alternating beats step between two shades.
    val emptyFill = when {
        isBeatStart -> base.copy(alpha = 0.95f)
        beatIndex % 2 == 0 -> base.copy(alpha = 0.75f)
        else -> base.copy(alpha = 0.6f)
    }
    // Hit cells = act (per the Signal palette: hits are the primary/act color,
    // regardless of which voice — the printed glyph already distinguishes voices).
    // Multicolor voices restored (user: "I miss the multicolors of the instruments
    // voices") — voice 1 = act, voice 2 = blue, voice 3+ = teal, as pre-Signal.
    val fillBase = when (voice) {
        null -> emptyFill
        0 -> MaterialTheme.colorScheme.primary
        1 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.secondary
    }
    val fill = if (dynLevel > 0) fillBase.copy(alpha = fillBase.alpha * (1f - 0.22f * dynLevel)) else fillBase
    // Border precedence: playhead > accent ring (feedback teal) > none.
    val borderWidth = if (isPlayhead) 2.dp else if (accented) 2.dp else 0.dp
    val borderColor = when {
        isPlayhead -> MaterialTheme.colorScheme.onBackground
        accented -> palette.feedback
        else -> Color.Transparent
    }
    // Feedback (GUI_DESIGN.md §5): a tick on place / clear, a long-press haptic on the
    // hold-to-clear, a 90 ms pop when a tap places a hit. User input only — the playhead
    // pass never fires a haptic or a tween.
    val fx = rememberFeedback()
    var popTrigger by remember { mutableIntStateOf(0) }
    Box(
        modifier = modifier
            .cellPop(popTrigger, filled = voice != null)
            .clip(RoundedCornerShape(4.dp))
            .background(fill)
            .border(borderWidth, borderColor, RoundedCornerShape(4.dp))
            .pointerInput(instrument, slot, fx) {
                // Tap = the current tool (samba.tapCell reads it live). A DELIBERATE long press (≥1.5 s) clears the
                // cell — long enough that it won't fire by accident while tapping.
                awaitEachGesture {
                    awaitFirstDown()
                    var heldLongEnough = false
                    val up = try {
                        withTimeout(LONG_PRESS_CLEAR_MS) { waitForUpOrCancellation() }
                    } catch (_: PointerEventTimeoutCancellationException) {
                        heldLongEnough = true
                        null
                    }
                    if (heldLongEnough) {
                        fx.haptic(HapticKind.LongPress)
                        samba.editOpening(inOpening)
                        samba.clearCell(instrument, slot)
                        waitForUpOrCancellation()   // swallow the eventual release
                    } else if (up != null) {
                        samba.editOpening(inOpening)   // edits target this cell's section
                        samba.tapCell(instrument, slot)
                        fx.haptic(HapticKind.Tick)
                        popTrigger++
                    }
                    // up == null && !heldLongEnough → gesture cancelled; do nothing.
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (voice != null) {
            Text(
                PercussionVoices.voice(instrument, voice).glyph,
                fontSize = if (accented) 18.sp else 16.sp,
                fontWeight = if (accented) FontWeight.Bold else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}
