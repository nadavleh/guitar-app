package app.guitar.app

import android.content.res.Configuration
import androidx.compose.foundation.background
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

/*
 * Shared screen chrome (GUI_DESIGN.md §3.2, GUI review §3.0). Web twin: appBar() in
 * chorect-web/src/app/dom.ts.
 */

/** One app-bar icon action. [label] is the content description (screen readers + long
 *  press tooltip) and the row text when the action spills into the ⋮ overflow. */
data class AppBarAction(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
)

/** One ⋮ overflow row. */
data class AppBarMenuItem(val label: String, val onClick: () -> Unit)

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
@Composable
fun AppBar(
    title: String,
    modifier: Modifier = Modifier,
    chip: String? = null,
    actions: List<AppBarAction> = emptyList(),
    overflow: List<AppBarMenuItem> = emptyList(),
    middle: (@Composable RowScope.() -> Unit)? = null,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val shown = actions.take(APP_BAR_MAX_ACTIONS)
    val menu = actions.drop(APP_BAR_MAX_ACTIONS).map { AppBarMenuItem(it.label, it.onClick) } + overflow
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
            Box(modifier = if (middle == null) Modifier.weight(1f) else Modifier) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        chip,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
        for (a in shown) {
            IconButton(onClick = a.onClick, modifier = Modifier.size(40.dp)) {
                Icon(a.icon, contentDescription = a.label)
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
                            onClick = { open = false; m.onClick() },
                        )
                    }
                }
            }
        }
    }
}
