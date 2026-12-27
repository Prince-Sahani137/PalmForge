package dev.aienv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Graphite ramp with quiet off-white chrome. Teal is a single accent, not a surface tint.
private val Dark = darkColorScheme(
    primary = Color(0xFFEDEDED), onPrimary = Color(0xFF141415),
    primaryContainer = Color(0xFF232325), onPrimaryContainer = Color(0xFFEDEDED),
    secondary = Color(0xFFA1A1A6), onSecondary = Color(0xFF141415),
    secondaryContainer = Color(0xFF232325), onSecondaryContainer = Color(0xFFEDEDED),
    tertiary = Color(0xFF63CFC2), onTertiary = Color(0xFF062B27),
    tertiaryContainer = Color(0xFF123B37), onTertiaryContainer = Color(0xFF9BF0E5),
    background = Color(0xFF141415), onBackground = Color(0xFFEDEDED),
    surface = Color(0xFF141415), onSurface = Color(0xFFEDEDED), onSurfaceVariant = Color(0xFFA1A1A6),
    surfaceContainerLowest = Color(0xFF0F0F10), surfaceContainerLow = Color(0xFF19191B),
    surfaceContainer = Color(0xFF1F1F21), surfaceContainerHigh = Color(0xFF232325),
    surfaceContainerHighest = Color(0xFF2B2B2E), surfaceVariant = Color(0xFF232325),
    outline = Color(0xFF6E6E76), outlineVariant = Color(0xFF2B2B2E),
    error = Color(0xFFEC6A70), onError = Color(0xFF1F0607),
    errorContainer = Color(0xFF3A1C1E), onErrorContainer = Color(0xFFFFB4AB),
)

private val Light = lightColorScheme(
    primary = Color(0xFF171717), onPrimary = Color.White,
    primaryContainer = Color(0xFFF4F4F5), onPrimaryContainer = Color(0xFF171717),
    secondary = Color(0xFF525252), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF4F4F5), onSecondaryContainer = Color(0xFF171717),
    tertiary = Color(0xFF00685F), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD2F2ED), onTertiaryContainer = Color(0xFF003732),
    background = Color(0xFFFAFAFA), onBackground = Color(0xFF171717),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF171717), onSurfaceVariant = Color(0xFF525252),
    surfaceContainerLowest = Color(0xFFFAFAFA), surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF4F4F5), surfaceContainerHigh = Color(0xFFECECEE),
    surfaceContainerHighest = Color(0xFFE4E4E7), surfaceVariant = Color(0xFFF4F4F5),
    outline = Color(0xFF6B6B70), outlineVariant = Color(0xFFE4E4E7),
    error = Color(0xFFDC2626), onError = Color.White,
    errorContainer = Color(0xFFFDEDEC), onErrorContainer = Color(0xFF7F1D1D),
)

val Sans = FontFamily(
    Font(R.font.instrument_sans_regular, FontWeight.Normal),
    Font(R.font.instrument_sans_medium, FontWeight.Medium),
    Font(R.font.instrument_sans_bold, FontWeight.Bold),
)

private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = Sans, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

// Hierarchy comes from size and color. Weight stays at 400 and 500, with bold only as a fallback.
private val Type = Typography(
    headlineMedium = style(28, 34),
    headlineSmall = style(24, 30),
    titleLarge = style(24, 30),
    titleMedium = style(16, 22, FontWeight.Medium),
    titleSmall = style(14, 20, FontWeight.Medium),
    bodyLarge = style(15, 22),
    bodyMedium = style(14, 20),
    bodySmall = style(13, 18),
    labelLarge = style(14, 20, FontWeight.Medium),
    labelMedium = style(12, 16, FontWeight.Medium),
    labelSmall = style(12, 16),
)

private val Shapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(12.dp),
)

@Composable
fun PalmForgeTheme(content: @Composable () -> Unit) =
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        typography = Type,
        shapes = Shapes,
        content = content,
    )

@Composable fun successColor() = if (isSystemInDarkTheme()) Color(0xFF5FC690) else Color(0xFF15803D)
@Composable fun warningColor() = if (isSystemInDarkTheme()) Color(0xFFD9A441) else Color(0xFFB45309)

/** The one accent: teal, used for signal marks, never for surfaces or body text. */
@Composable fun accentColor() = MaterialTheme.colorScheme.tertiary

val CardShape = RoundedCornerShape(12.dp)
private val ControlShape = RoundedCornerShape(8.dp)

@Composable
fun outline() = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)

/** A flat card: raised by one surface step and a hairline, never by a shadow. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(outline(), CardShape).padding(16.dp),
        Arrangement.spacedBy(12.dp), content = content,
    )
}

@Composable
fun Symbol(id: Int, label: String?, size: Int = 18, tint: Color = LocalContentColor.current) =
    Icon(painterResource(id), label, Modifier.size(size.dp), tint)

@Composable
fun IconAction(id: Int, label: String, enabled: Boolean = true, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) { Symbol(id, label, tint = if (enabled) tint else tint.copy(alpha = 0.4f)) }
}

/** Quiet secondary control. Selection is a small surface step with an accent hairline. */
@Composable
fun Pill(text: String, selected: Boolean = false, icon: Int? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val content = if (enabled) c.onSurface else c.onSurface.copy(alpha = 0.4f)
    val shape = ControlShape
    Row(
        Modifier.clip(shape).background(if (selected) c.surfaceContainerHighest else c.surfaceContainerHigh)
            .border(BorderStroke(1.dp, if (selected) c.tertiary.copy(alpha = 0.55f) else c.outlineVariant), shape)
            .clickable(enabled = enabled, onClick = onClick).heightIn(min = 36.dp).padding(horizontal = 12.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        icon?.let { Symbol(it, null, 16, if (selected) c.tertiary else c.onSurfaceVariant) }
        Text(text, color = content, style = MaterialTheme.typography.labelMedium)
    }
}

/** Equal-width tabs; one is always selected. */
@Composable
fun Segmented(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(CardShape).background(c.surfaceContainer).padding(4.dp), Arrangement.spacedBy(4.dp)) {
        options.forEach { option ->
            val on = option == selected
            Box(Modifier.weight(1f).clip(ControlShape).background(if (on) c.surfaceContainerHighest else Color.Transparent)
                .selectable(selected = on, role = Role.Tab) { onSelect(option) }.heightIn(min = 40.dp), Alignment.Center) {
                Text(option, color = if (on) c.onSurface else c.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Asks before something that cannot be undone. */
@Composable
fun Confirm(title: String, detail: String, action: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(detail) },
        confirmButton = { TextButton({ dismiss(); confirm() }) { Text(action, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
    )
}
