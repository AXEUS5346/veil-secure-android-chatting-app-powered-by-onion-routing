package app.veil.ui.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Letter-tile palette mirroring Messages' monogram colors. */
private val TileColors = listOf(
    Color(0xFFB23D2E),
    Color(0xFFB26A00),
    Color(0xFF7A6A00),
    Color(0xFF2E7D4F),
    Color(0xFF1F6B7D),
    Color(0xFF3A5BB2),
    Color(0xFF7A4BA3)
)

@Composable
fun Monogram(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp
) {
    val trimmed = name.trim()
    val initial = (trimmed.firstOrNull()?.uppercaseChar() ?: '#').toString()
    val index = ((trimmed.hashCode() % TileColors.size) + TileColors.size) % TileColors.size
    Box(
        // Decorative: the name is always rendered beside it, so the letter is not announced twice.
        modifier = modifier.clearAndSetSemantics { }.size(size).background(TileColors[index], CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initial,
            color = Color.White,
            fontSize = (size.value * 0.42f).sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
