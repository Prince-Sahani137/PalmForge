package dev.aienv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Dark = darkColorScheme(
    primary = Color(0xFF6BD8CB), onPrimary = Color(0xFF003732),
    primaryContainer = Color(0xFF133A36), onPrimaryContainer = Color(0xFF9BF0E5),
    secondaryContainer = Color(0xFF263331), onSecondaryContainer = Color(0xFFC2EBE3),
    background = Color(0xFF171717), onBackground = Color(0xFFECECEC),
    surface = Color(0xFF171717), onSurface = Color(0xFFECECEC), onSurfaceVariant = Color(0xFFA1A1AA),
    surfaceContainerLowest = Color(0xFF111111), surfaceContainerLow = Color(0xFF1E1E1E),
    surfaceContainer = Color(0xFF262626), surfaceContainerHigh = Color(0xFF2F2F2F),
    surfaceContainerHighest = Color(0xFF3A3A3A), surfaceVariant = Color(0xFF2F2F2F),
    outline = Color(0xFF7F7F87), outlineVariant = Color(0xFF2F2F2F), error = Color(0xFFFFB4AB),
)

private val Light = lightColorScheme(
    primary = Color(0xFF00685F), onPrimary = Color.White,
    primaryContainer = Color(0xFFD2F2ED), onPrimaryContainer = Color(0xFF003732),
    secondaryContainer = Color(0xFFE3ECEA), onSecondaryContainer = Color(0xFF1F3330),
    background = Color.White, onBackground = Color(0xFF171717),
    surface = Color.White, onSurface = Color(0xFF171717), onSurfaceVariant = Color(0xFF52525B),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF7F7F8),
    surfaceContainer = Color(0xFFF0F0F2), surfaceContainerHigh = Color(0xFFE6E6E9),
    surfaceContainerHighest = Color(0xFFDCDCE0), surfaceVariant = Color(0xFFE6E6E9),
    outline = Color(0xFF71717A), outlineVariant = Color(0xFFE4E4E7), error = Color(0xFFBA1A1A),
)

val Sans = FontFamily(
    Font(R.font.instrument_sans_regular, FontWeight.Normal),
    Font(R.font.instrument_sans_bold, FontWeight.Bold),
)

private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = Sans, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

private val Type = Typography(
    headlineMedium = style(28, 36), headlineSmall = style(24, 32),
    titleLarge = style(20, 28, FontWeight.SemiBold), titleMedium = style(16, 24, FontWeight.SemiBold),
    titleSmall = style(14, 20, FontWeight.SemiBold),
    bodyLarge = style(15, 22), bodyMedium = style(14, 20), bodySmall = style(13, 18),
    labelLarge = style(14, 20, FontWeight.Medium), labelMedium = style(12, 16), labelSmall = style(12, 14),
)

@Composable
fun PalmForgeTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, typography = Type, content = content)

@Composable fun successColor() = if (isSystemInDarkTheme()) Color(0xFF339156) else Color(0xFF15803D)
@Composable fun warningColor() = if (isSystemInDarkTheme()) Color(0xFFBE6A29) else Color(0xFFB45309)

val CardShape = RoundedCornerShape(12.dp)

@Composable
fun outline() = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)

/** A bordered block, used for cards throughout the app. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(outline(), CardShape).padding(12.dp),
        Arrangement.spacedBy(8.dp), content = content,
    )
}

@Composable
fun Symbol(id: Int, label: String?, size: Int = 20, tint: Color = LocalContentColor.current) =
    Icon(painterResource(id), label, Modifier.size(size.dp), tint)

@Composable
fun IconAction(id: Int, label: String, enabled: Boolean = true, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) { Symbol(id, label, tint = if (enabled) tint else tint.copy(alpha = 0.4f)) }
}

@Composable
fun Pill(text: String, selected: Boolean = false, icon: Int? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val content = if (selected) c.onPrimaryContainer else c.onSurfaceVariant
    Row(
        Modifier.clip(CircleShape).background(if (selected) c.primaryContainer else c.surfaceContainerHigh)
            .clickable(enabled = enabled, onClick = onClick).heightIn(min = 36.dp).padding(horizontal = 12.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        icon?.let { Symbol(it, null, 14, content) }
        Text(text, color = content, style = MaterialTheme.typography.labelMedium)
    }
}
