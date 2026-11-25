package vn.netanh.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * So sánh trước/sau cùng tỉ lệ (đặc tả mục 9): kéo thanh dọc để so, chụm hai ngón để zoom, kéo để di chuyển,
 * chạm đúp để về vừa khung. Không có [after] thì chỉ hiện ảnh gốc.
 */
enum class CompareMode { BEFORE, SPLIT, AFTER }

@Composable
fun CompareView(before: Bitmap, after: Bitmap?, modifier: Modifier = Modifier, show: CompareMode = CompareMode.SPLIT) {
    val beforeImg = remember(before) { before.asImageBitmap() }
    val afterAll = remember(after) { after?.asImageBitmap() }
    val afterImg = if (show == CompareMode.BEFORE) null else afterAll
    val onlyAfter = show == CompareMode.AFTER && afterImg != null
    var split by remember { mutableFloatStateOf(0.5f) }
    // đổi ảnh thì về vừa khung
    var zoom by remember(before, after) { mutableFloatStateOf(1f) }
    var pan by remember(before, after) { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current

    Box(
        modifier
            .clipToBounds() // ảnh zoom không được vẽ đè lên thanh tiêu đề hay bảng điều khiển
            .background(Color(0xFF111111))
            .onSizeChanged { box = it }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoom = 1f; pan = Offset.Zero }) }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, p, z, _ ->
                    val nz = (zoom * z).coerceIn(1f, 8f)
                    // zoom quanh điểm giữa hai ngón
                    val np = if (nz <= 1f) Offset.Zero else centroid - (centroid - pan) * (nz / zoom) + p
                    // không cho kéo ảnh ra khỏi khung
                    pan = Offset(np.x.coerceIn(size.width * (1 - nz), 0f), np.y.coerceIn(size.height * (1 - nz), 0f))
                    zoom = nz
                }
            }
    ) {
        // Khung theo ảnh gốc; ảnh sau (có thể đã phóng 2×/4×) vẽ đúng vào cùng khung đó để hai bên khớp từng điểm
        val ref = beforeImg
        Canvas(Modifier.fillMaxSize()) {
            val k = min(size.width / ref.width, size.height / ref.height)
            val w = ref.width * k
            val h = ref.height * k
            val left = (size.width - w) / 2
            val top = (size.height - h) / 2
            val dstOff = IntOffset(left.roundToInt(), top.roundToInt())
            val dstSize = IntSize(w.roundToInt(), h.roundToInt())
            withTransform({
                translate(pan.x, pan.y)
                scale(zoom, zoom, pivot = Offset.Zero)
            }) {
                if (onlyAfter) {
                    drawImage(afterImg!!, dstOffset = dstOff, dstSize = dstSize, filterQuality = FilterQuality.Medium)
                } else if (afterImg == null) {
                    drawImage(beforeImg, dstOffset = dstOff, dstSize = dstSize, filterQuality = FilterQuality.Medium)
                } else {
                    // cắt theo vị trí thanh trên màn hình, quy về toạ độ trước khi zoom
                    val cut = (size.width * split - pan.x) / zoom
                    clipRect(right = cut) {
                        drawImage(beforeImg, dstOffset = dstOff, dstSize = dstSize, filterQuality = FilterQuality.Medium)
                    }
                    clipRect(left = cut) {
                        drawImage(afterImg, dstOffset = dstOff, dstSize = dstSize, filterQuality = FilterQuality.Medium)
                    }
                }
            }
        }
        if (afterImg != null && !onlyAfter && box.width > 0) {
            val x = with(density) { (box.width * split).toDp() }
            Box(
                Modifier
                    .offset(x = x - 16.dp)
                    .width(32.dp)
                    .fillMaxHeight()
                    .pointerInput(box) {
                        detectHorizontalDragGestures { change, dx ->
                            change.consume()
                            split = (split + dx / box.width).coerceIn(0f, 1f)
                        }
                    }
            ) {
                Box(Modifier.align(Alignment.Center).width(1.dp).fillMaxHeight().background(Color(0xD9FFFFFF)))
                Box(Modifier.align(Alignment.Center).width(13.dp).height(32.dp).background(Color(0xFFE6E6E6))
                    .border(1.dp, Color(0xFF222222)))
            }
            Label("Trước", Modifier.align(Alignment.BottomStart))
            Label("Sau", Modifier.align(Alignment.BottomEnd))
        }
    }
}

@Composable
private fun Label(text: String, modifier: Modifier) {
    Text(
        text, color = Color.White, fontSize = 12.sp,
        modifier = modifier.padding(8.dp).background(Color(0xA6000000), RoundedCornerShape(1.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
    )
}
