package vn.netanh.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Màu giao diện 0.9, cùng ngôn ngữ bản PC 0.12: xám trung tính (ảnh nằm trên #1a1a1a để mắt không lệch màu), góc bo 2 dp,
 * không bóng đổ, không gradient, một màu nhấn xanh thép chỉ cho nút chính và thanh tiến độ.
 */
object C {
    val bar = Color(0xFF1F1F1F)
    val img = Color(0xFF1A1A1A)
    val screen = Color(0xFF262626)
    val panel = Color(0xFF2E2E2E)
    val panel2 = Color(0xFF2A2A2A)
    val head = Color(0xFF353535)
    val line = Color(0xFF1B1B1B)
    val line2 = Color(0xFF3D3D3D)
    val ctl = Color(0xFF333333)
    val ctlOn = Color(0xFF4B4B4B)
    val segOn = Color(0xFF555555)
    val border = Color(0xFF4A4A4A)
    val borderOn = Color(0xFF8A8A8A)
    val field = Color(0xFF232323)
    val fg = Color(0xFFDADADA)
    val fgHi = Color(0xFFF2F2F2)
    val fg2 = Color(0xFFA6A6A6)
    val acc = Color(0xFF4A78A8)
    val accBorder = Color(0xFF5A88B8)
    val accLink = Color(0xFF9CC3E8)
    val accBar = Color(0xFF5B9BD5)
    val changed = Color(0xFFE8C27A)
}

val Square = RoundedCornerShape(2.dp)

@Composable
fun BeautyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = C.acc, onPrimary = Color.White, secondary = C.accBar, onSecondary = Color.White,
            background = C.screen, onBackground = C.fg, surface = C.panel, onSurface = C.fg,
            surfaceVariant = C.head, onSurfaceVariant = C.fg2, surfaceContainerHigh = C.panel,
            surfaceContainer = C.panel, surfaceContainerHighest = C.head, outline = C.border, outlineVariant = C.line2,
        ),
        shapes = Shapes(extraSmall = Square, small = Square, medium = Square, large = Square, extraLarge = Square),
        content = content,
    )
}
