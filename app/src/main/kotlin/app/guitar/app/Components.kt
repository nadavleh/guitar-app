package app.guitar.app

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import android.content.res.Configuration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import app.guitar.theory.HapticKind
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.ui.graphics.Shape

/*
 * Shared screen chrome (GUI_DESIGN.md §3.2, GUI review §3.0). Web twin: appBar() in
 * chorect-web/src/app/dom.ts.
 */

/** One app-bar icon action. [label] is the content description (screen readers + long
 *  press tooltip) and the row text when the action spills into the ⋮ overflow. */
data class AppBarAction(
    val icon: ImageVector,
    val label: String,
    val enabled: Boolean = true,
    /** Optional secondary action on long-press (e.g. Drums: Undo, long-press = Redo). */
    val onLongClick: (() -> Unit)? = null,
    val onClick: () -> Unit,
)

/** One ⋮ overflow row (also a context-chip menu row). */
data class AppBarMenuItem(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

/** At most this many icon actions sit in the bar; the rest move into ⋮. */
const val APP_BAR_MAX_ACTIONS = 3

/**
 * The one app bar every full-screen tool uses: title (sentence case, `titleMedium`,
 * text colour — never the act colour, never ALL-CAPS), an optional context chip (the one
 * piece of state the user always wants, e.g. `Q 3/10 · 2 right`), an optional [middle]
 * slot for a compact in-bar control (e.g. Drums' Beat|Blocks pill), then at most
 * [APP_BAR_MAX_ACTIONS] icon actions and a ⋮ overflow holding [overflow] plus any
 * actions past the limit. There is no Back button: system Back and the tab bar own
 * navigation (GUI_DESIGN.md §3.3). 48 dp tall in portrait, 40 dp in landscape (a
 * minimum, so large font scales still fit).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppBar(
    title: String,
    modifier: Modifier = Modifier,
    chip: String? = null,
    actions: List<AppBarAction> = emptyList(),
    overflow: List<AppBarMenuItem> = emptyList(),
    middle: (@Composable RowScope.() -> Unit)? = null,
    /** When non-empty the context chip becomes a button (with ▾) opening these rows —
     *  e.g. Drums' beat-name chip: Load / Save / Rename. */
    chipMenu: List<AppBarMenuItem> = emptyList(),
    /** Show the global Guitar/Cavaco chip + settings gear ([LocalGlobalBar]). Off only on
     *  screens tied to one instrument (cavaquinho Progressions, the guitar CAGED trainer). */
    instrumentSwitch: Boolean = true,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val shown = actions.take(APP_BAR_MAX_ACTIONS)
    val menu = actions.drop(APP_BAR_MAX_ACTIONS).map { AppBarMenuItem(it.label, it.enabled, it.onClick) } + overflow
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().heightIn(min = if (landscape) 40.dp else 48.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (middle == null && chip == null) Modifier.weight(1f) else Modifier,
        )
        if (chip != null) {
            Spacer(Modifier.width(8.dp))
            // The chip hugs its text and ellipsizes when space runs out; the wrapper takes
            // the free width (unless a middle slot wants it) so the actions sit flush right.
            // Beside a middle control the chip is capped so a long name can't squeeze it.
            Box(modifier = if (middle == null) Modifier.weight(1f) else Modifier.widthIn(max = 96.dp)) {
                var chipOpen by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .then(if (chipMenu.isNotEmpty()) Modifier.clickable { chipOpen = true } else Modifier)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            chip,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (chipMenu.isNotEmpty()) Icon(
                            UiIcons.Down, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (chipMenu.isNotEmpty()) {
                    DropdownMenu(expanded = chipOpen, onDismissRequest = { chipOpen = false }) {
                        for (m in chipMenu) {
                            DropdownMenuItem(
                                text = { Text(m.label) },
                                enabled = m.enabled,
                                onClick = { chipOpen = false; m.onClick() },
                            )
                        }
                    }
                }
            }
        }
        if (middle != null) {
            Spacer(Modifier.width(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
                content = middle,
            )
        }
        if (instrumentSwitch) LocalGlobalBar.current?.let { GlobalBarControls(it) }
        for (a in shown) {
            val longClick = a.onLongClick
            if (longClick == null) {
                IconButton(onClick = a.onClick, enabled = a.enabled, modifier = Modifier.size(40.dp)) {
                    Icon(a.icon, contentDescription = a.label)
                }
            } else {
                // IconButton has no long-press: same 40 dp round target via combinedClickable.
                // Long-press stays live while the tap is disabled (Redo with nothing to undo).
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = { if (a.enabled) a.onClick() },
                            onLongClick = longClick,
                            onClickLabel = a.label,
                        ),
                ) {
                    Icon(
                        a.icon, contentDescription = a.label,
                        tint = if (a.enabled) MaterialTheme.colorScheme.onBackground
                        else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.38f),
                    )
                }
            }
        }
        if (menu.isNotEmpty()) {
            var open by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { open = true }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = "More options")
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    for (m in menu) {
                        DropdownMenuItem(
                            text = { Text(m.label) },
                            enabled = m.enabled,
                            onClick = { open = false; m.onClick() },
                        )
                    }
                }
            }
        }
    }
}

// ---------- Global instrument switch + settings (every screen, one tap) ----------

/** What the app bar needs for the global controls: the instrument, a one-tap switch to
 *  the other one, and the Settings overlay (opened over the current screen, not instead
 *  of it). Provided once at the root, so no screen has to wire it. */
class GlobalBar(
    val instrument: app.guitar.theory.Instrument,
    val toggleInstrument: () -> Unit,
    val openSettings: () -> Unit,
)

val LocalGlobalBar = compositionLocalOf<GlobalBar?> { null }

/** The Guitar/Cavaco chip (tap = switch, applied at once) and the settings gear.
 *  Sized to sit inside the 6 Dec screen headers without making them taller: the chip
 *  is 32 dp, the gear a 36 dp target (an IconButton would reserve 48 dp). */
@Composable
fun GlobalBarControls(g: GlobalBar, showChip: Boolean = true) {
    if (showChip) InstrumentChip(g)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClickLabel = "Settings", role = androidx.compose.ui.semantics.Role.Button) { g.openSettings() }
            .semantics { contentDescription = "Settings" },
    ) {
        Icon(UiIcons.Settings, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The 32 dp Guitar/Cavaco chip alone (tap = switch), for a row with spare room. */
@Composable
fun InstrumentChip(g: GlobalBar) {
    val cavaco = g.instrument == app.guitar.theory.Instrument.Cavaquinho
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(start = 6.dp)
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (cavaco) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer)
            .clickable(onClickLabel = "Switch to ${if (cavaco) "guitar" else "cavaquinho"}") { g.toggleInstrument() }
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            if (cavaco) "Cavaco ⇄" else "Guitar ⇄",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (cavaco) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
        )
    }
}

// ---------- Component consolidation (GUI_DESIGN.md §4, GUI review §5.4) ----------
// One control per job. Web twins live in chorect-web/src/app/dom.ts (segmented,
// switchRow, choiceGrid, checkChip, tonal .btn, prevBtn/nextBtn/playStopBtn/pickerBtn).
// Typed arrow glyphs and emoji never appear in button labels: the icon carries the
// meaning (pinned by theory/src/test/.../ComponentLintTest.kt).

/** Tonal button — the secondary action (`surface2` fill, text colour). Drop-in for the
 *  old `OutlinedButton`; outlined is reserved for destructive actions. */
@Composable
fun TonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = shape,
        contentPadding = contentPadding,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        content = content,
    )
}

/** The icon family that replaces every typed glyph in buttons, docks and menus
 *  (◀ ▶ ← → ‹ › ▲ ▼ ▾ ■ and emoji). Web twin: the IconName set in icons.ts. */
object UiIcons {
    val Prev: ImageVector get() = Icons.AutoMirrored.Rounded.KeyboardArrowLeft
    val Next: ImageVector get() = Icons.AutoMirrored.Rounded.KeyboardArrowRight
    val Forward: ImageVector get() = Icons.AutoMirrored.Rounded.ArrowForward
    val Play: ImageVector get() = Icons.Rounded.PlayArrow
    val Stop: ImageVector get() = Icons.Rounded.Stop
    val Down: ImageVector get() = Icons.Rounded.ExpandMore
    val Up: ImageVector get() = Icons.Rounded.ExpandLess
    val ArrowDown: ImageVector get() = Icons.Rounded.ArrowDownward
    val ArrowUp: ImageVector get() = Icons.Rounded.ArrowUpward
    val Check: ImageVector get() = Icons.Rounded.Check
    val Close: ImageVector get() = Icons.Rounded.Close
    val Dice: ImageVector get() = Icons.Rounded.Casino
    val Music: ImageVector get() = Icons.Rounded.MusicNote
    val Settings: ImageVector get() = Icons.Rounded.Settings
    val Refresh: ImageVector get() = Icons.Rounded.Refresh
    val Undo: ImageVector get() = Icons.AutoMirrored.Rounded.Undo
    val Edit: ImageVector get() = Icons.Rounded.Edit
    val Volume: ImageVector get() = Icons.AutoMirrored.Rounded.VolumeUp
    val Link: ImageVector get() = Icons.Rounded.Link
    val Warning: ImageVector get() = Icons.Rounded.Warning
    val Loop: ImageVector get() = Icons.Rounded.Repeat
}

/** Button content: an optional leading icon, the label, an optional trailing icon. */
@Composable
fun RowScope.IconLabel(
    text: String,
    leading: ImageVector? = null,
    trailing: ImageVector? = null,
    style: androidx.compose.ui.text.TextStyle? = null,
) {
    if (leading != null) {
        Icon(leading, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
    }
    if (style != null) Text(text, maxLines = 1, style = style) else Text(text, maxLines = 1)
    if (trailing != null) {
        Spacer(Modifier.width(6.dp))
        Icon(trailing, contentDescription = null, modifier = Modifier.size(18.dp))
    }
}

/** `‹ Prev` — the icon carries the direction (tonal unless [primary]). */
@Composable
fun PrevButton(onClick: () -> Unit, enabled: Boolean = true, label: String = "Prev", primary: Boolean = false) {
    if (primary) Button(onClick = onClick, enabled = enabled) { IconLabel(label, leading = Icons.AutoMirrored.Rounded.KeyboardArrowLeft) }
    else TonalButton(onClick = onClick, enabled = enabled) { IconLabel(label, leading = Icons.AutoMirrored.Rounded.KeyboardArrowLeft) }
}

/** `Next ›` — the icon carries the direction (tonal unless [primary]). */
@Composable
fun NextButton(onClick: () -> Unit, enabled: Boolean = true, label: String = "Next", primary: Boolean = false) {
    if (primary) Button(onClick = onClick, enabled = enabled) { IconLabel(label, trailing = Icons.AutoMirrored.Rounded.KeyboardArrowRight) }
    else TonalButton(onClick = onClick, enabled = enabled) { IconLabel(label, trailing = Icons.AutoMirrored.Rounded.KeyboardArrowRight) }
}

/** Filled Play / Stop button with the play / stop icon (no typed ▶ ■ glyphs). */
@Composable
fun PlayStopButton(playing: Boolean, onClick: () -> Unit, playLabel: String = "Play", stopLabel: String = "Stop", enabled: Boolean = true) {
    Button(onClick = onClick, enabled = enabled) {
        IconLabel(if (playing) stopLabel else playLabel, leading = if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow)
    }
}

/** An action that plays / starts something (Start challenge, Generate, Replay): play icon. */
@Composable
fun PlayActionButton(text: String, onClick: () -> Unit, enabled: Boolean = true, tonal: Boolean = false) {
    if (tonal) TonalButton(onClick = onClick, enabled = enabled) { IconLabel(text, leading = Icons.Rounded.PlayArrow) }
    else Button(onClick = onClick, enabled = enabled) { IconLabel(text, leading = Icons.Rounded.PlayArrow) }
}

/** Forward action ("See score", "Send to Looper"): trailing arrow icon. */
@Composable
fun ForwardButton(text: String, onClick: () -> Unit, enabled: Boolean = true, primary: Boolean = false) {
    if (primary) Button(onClick = onClick, enabled = enabled) { IconLabel(text, trailing = Icons.AutoMirrored.Rounded.ArrowForward) }
    else TonalButton(onClick = onClick, enabled = enabled) { IconLabel(text, trailing = Icons.AutoMirrored.Rounded.ArrowForward) }
}

/** Icon-only stepper button (tonal, 40 dp) for position / key steppers. */
@Composable
fun StepIconButton(icon: ImageVector, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(40.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) { Icon(icon, contentDescription = description) }
}

/** Step back (icon-only chevron). */
@Composable
fun StepPrevButton(onClick: () -> Unit, enabled: Boolean = true, description: String = "Previous") =
    StepIconButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, description, onClick, enabled)

/** Step forward (icon-only chevron). */
@Composable
fun StepNextButton(onClick: () -> Unit, enabled: Boolean = true, description: String = "Next") =
    StepIconButton(Icons.AutoMirrored.Rounded.KeyboardArrowRight, description, onClick, enabled)

/** A picker button: `Value ⌄` (chevron icon, never a typed ▾). Opens a menu / sheet. */
@Composable
fun PickerButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    TonalButton(onClick = onClick, modifier = modifier, enabled = enabled) { IconLabel(text, trailing = Icons.Rounded.ExpandMore) }
}

/** On/off setting: label left (+ optional one-line helper), switch right. */
@Composable
fun SwitchSettingRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    sub: String? = null,
    enabled: Boolean = true,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (sub != null) {
                Text(sub, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/** Filter chip for pick-many: a leading check when on. */
@Composable
fun CheckChip(label: String, selected: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    val fx = rememberFeedback()
    val bg by selectionColor(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
    FilterChip(
        selected = selected,
        onClick = { fx.haptic(HapticKind.Tick); onClick() },
        enabled = enabled,
        colors = FilterChipDefaults.filterChipColors(containerColor = bg, selectedContainerColor = bg),
        label = { Text(label, maxLines = 1) },
        leadingIcon = if (selected) {
            { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
        } else null,
    )
}

/**
 * Choice chips in a FIXED grid (pick 1 of 5–12): [columns] equal-width cells per row, so
 * every option keeps its position whatever the labels or selection (no FlowRow reflow).
 * [cell] draws one option (usually a chip / answer key) filling its cell.
 */
@Composable
fun <T> ChoiceGrid(
    options: List<T>,
    columns: Int,
    modifier: Modifier = Modifier,
    cell: @Composable (T) -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (row in options.chunked(columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                for (opt in row) Box(Modifier.weight(1f)) { cell(opt) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Destructive action: outlined, error-coloured (never next to a safe action without a gap). */
@Composable
fun DangerButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val fx = rememberFeedback()
    androidx.compose.material3.OutlinedButton(
        // A destructive commit gets the REJECT haptic (GUI_DESIGN.md §5.1).
        onClick = { fx.haptic(HapticKind.Reject); onClick() },
        modifier = modifier,
        enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.error),
        content = content,
    )
}

/** Delete-this-row icon button (replaces a typed ✕ in a TextButton). */
@Composable
fun DeleteIconButton(description: String, onClick: () -> Unit) {
    val fx = rememberFeedback()
    IconButton(onClick = { fx.haptic(HapticKind.Reject); onClick() }, modifier = Modifier.size(40.dp)) {
        Icon(Icons.Rounded.Close, contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Full-width single-choice segmented row (the 6 Dec look, moved here from Transport.kt so
 *  the haptic tick lives with the other UI controls). Selected segment is filled with the
 *  act color and uses onAct-style (dark-on-act) text via `onPrimary` — never
 *  the M3 `secondary`/`onSecondary` pair, which is too low-contrast for text
 *  (see the T1 ledger note in .superpowers/sdd/progress-signal.md). */
@Composable
fun <T> SegmentedRow(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
) {
    val fx = rememberFeedback()
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        options.forEachIndexed { i, opt ->
            SegmentedButton(
                selected = opt == selected,
                onClick = { if (opt != selected) fx.haptic(app.guitar.theory.HapticKind.Tick); onSelect(opt) },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = options.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primary,
                    activeContentColor = MaterialTheme.colorScheme.onPrimary,
                    activeBorderColor = MaterialTheme.colorScheme.primary,
                ),
                label = { Text(label(opt), maxLines = 1) },
            )
        }
    }
}
