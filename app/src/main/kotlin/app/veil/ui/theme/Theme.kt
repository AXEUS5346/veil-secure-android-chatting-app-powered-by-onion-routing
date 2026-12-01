package app.veil.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.veil.data.Appearance

private val LightColors = lightColorScheme(
    primary = Color(0xFF245C49),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD9EAE1),
    onPrimaryContainer = Color(0xFF173F35),
    secondary = Color(0xFF53655D),
    background = Color(0xFFF8FAF7),
    onBackground = Color(0xFF17201C),
    surface = Color.White,
    onSurface = Color(0xFF17201C),
    surfaceVariant = Color(0xFFEDF2EE),
    onSurfaceVariant = Color(0xFF45534C),
    outline = Color(0xFFCDD7D0),
    error = Color(0xFFA33131)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB4CCBC),
    onPrimary = Color(0xFF00382B),
    primaryContainer = Color(0xFF0B4E3C),
    onPrimaryContainer = Color(0xFFD1E7D9),
    secondary = Color(0xFFBBC7BE),
    onSecondary = Color(0xFF25322C),
    secondaryContainer = Color(0xFF3B4842),
    onSecondaryContainer = Color(0xFFD9E5DC),
    background = Color(0xFF0F1512),
    onBackground = Color(0xFFDFE4DF),
    surface = Color(0xFF17201C),
    onSurface = Color(0xFFDFE4DF),
    surfaceVariant = Color(0xFF3F4944),
    onSurfaceVariant = Color(0xFFBFC9C2),
    outline = Color(0xFF89948C),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF2B8B5)
)

@Composable
fun VeilTheme(appearance: Appearance = Appearance.System, content: @Composable () -> Unit) {
    val dark = when (appearance) {
        Appearance.System -> isSystemInDarkTheme()
        Appearance.Light -> false
        Appearance.Dark -> true
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = MaterialTheme.typography.copy(
            titleLarge = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            bodyMedium = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Default)
        ),
        content = content
    )
}
