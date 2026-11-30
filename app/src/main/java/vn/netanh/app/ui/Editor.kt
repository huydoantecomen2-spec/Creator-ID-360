package vn.netanh.app.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Landscape
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import vn.netanh.app.io.OutFormat
import vn.netanh.core.Backdrop
import vn.netanh.core.Levels
import vn.netanh.core.Mode
import vn.netanh.core.Phone
import vn.netanh.core.Preset
import vn.netanh.core.Settings
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Màn hình chính 0.9 (theo demo huy duyệt 2026-11-25): ảnh ở trên, bảng điều khiển kéo lên từ dưới (3 nấc), hai chế độ
 * Đơn giản / Chuyên sâu dùng chung một bộ thông số. Nút chính ở đáy luôn nằm trên thanh điều hướng hệ thống.
 */

private enum class Snap { PEEK, HALF, FULL }

@Composable
fun EditorScreen(vm: EditorViewModel, onHistory: () -> Unit) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(vm::open) }
    val openPicker = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        tree?.let { vm.pickFolder(it, android.net.Uri.decode(it.lastPathSegment.orEmpty()).substringAfterLast(':').substringAfterLast('/').ifEmpty { "Thư mục" }) }
    }
    val snack = remember { SnackbarHostState() }
    val ctx = LocalContext.current
    LaunchedEffect(vm.message) { vm.message?.let { snack.showSnackbar(it); vm.message = null } }
    LaunchedEffect(vm.shareUri) {
        vm.shareUri?.let { u ->
            runCatching {
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/*")
                    .putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Chia sẻ ảnh"))
            }
            vm.shareUri = null
        }
    }
    BackHandler(enabled = vm.busy) { vm.cancel() }
    var showPresets by remember { mutableStateOf(false) }
    var showHex by remember { mutableStateOf(false) }
    var view by rememberSaveable { mutableStateOf(CompareMode.SPLIT) }
    LaunchedEffect(vm.current) { view = CompareMode.SPLIT }

    Column(Modifier.fillMaxSize().background(C.screen)) {
        TopBar(vm, openPicker, onHistory, onPresets = { showPresets = true }, onFolder = { pickFolder.launch(null) })
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val density = LocalDensity.current
            val total = constraints.maxHeight.toFloat()
            val nav = WindowInsets.navigationBars.getBottom(density).toFloat()
            val dp = density.density
            val footerPx = 96 * dp + nav
            val peekPx = 66 * dp + footerPx
            val halfPx = (total * 0.56f).coerceAtLeast(peekPx + 80 * dp).coerceAtMost(total - 120 * dp)
            val fullPx = (total - 72 * dp).coerceAtLeast(halfPx)
            fun px(s: Snap) = when (s) { Snap.PEEK -> peekPx; Snap.HALF -> halfPx; Snap.FULL -> fullPx }
            var snap by rememberSaveable { mutableStateOf(Snap.HALF) }
            val anim = remember { Animatable(-1f) }
            val scope = rememberCoroutineScope()
            LaunchedEffect(halfPx, fullPx, peekPx) { anim.snapTo(px(snap)) }
            val hasImage = vm.original != null
            val sheetPx = if (!hasImage) footerPx + 22 * dp else if (anim.value < 0) px(snap) else anim.value
            val viewerPx = total - min(sheetPx, halfPx)
            fun settle(velocity: Float) {
                val v = anim.value
                val order = listOf(Snap.PEEK, Snap.HALF, Snap.FULL)
                var target = order.minBy { abs(px(it) - v) }
                if (abs(velocity) > 1200) {
                    val i = order.indexOf(order.minBy { abs(px(it) - v) })
                    target = if (velocity < 0) order[min(2, i + if (px(order[i]) > v) 0 else 1)]
                    else order[maxOf(0, i - if (px(order[i]) < v) 0 else 1)]
                }
                snap = target
                scope.launch { anim.animateTo(px(target), tween(200)) }
            }
            val drag = rememberDraggableState { d -> scope.launch { anim.snapTo((anim.value - d).coerceIn(peekPx, fullPx)) } }

            // ảnh
            Box(Modifier.fillMaxWidth().height(with(density) { viewerPx.toDp() }).background(C.img), contentAlignment = Alignment.Center) {
                val orig = vm.original
                if (orig == null) EmptyState(vm.busy, vm.progress)
                else {
                    CompareView(orig, vm.current?.bitmap?.takeIf { !vm.busy },
                        Modifier.padding(12.dp).aspectRatio(orig.width.toFloat() / orig.height), show = view)
                    if (vm.current != null && !vm.busy) {
                        Row(Modifier.align(Alignment.TopEnd).padding(8.dp).border(1.dp, C.border, Square).clip(Square)) {
                            listOf(CompareMode.BEFORE to "Trước", CompareMode.SPLIT to "Chia", CompareMode.AFTER to "Sau").forEachIndexed { i, (m, t) ->
                                if (i > 0) Box(Modifier.width(1.dp).height(32.dp).background(C.border))
                                Box(Modifier.height(32.dp).width(52.dp).background(if (view == m) C.segOn else C.screen.copy(alpha = 0.92f))
                                    .clickable { view = m }, contentAlignment = Alignment.Center) {
                                    Text(t, color = if (view == m) Color.White else C.fg, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
            // bảng kéo lên
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(with(density) { sheetPx.toDp() }).background(C.panel)) {
                HorizontalDivider(color = Color(0xFF111111))
                Box(Modifier.fillMaxWidth().height(22.dp)
                    .draggable(drag, Orientation.Vertical, enabled = hasImage, onDragStopped = { v -> settle(v) })
                    .clickable(enabled = hasImage) {
                        snap = when (snap) { Snap.PEEK -> Snap.HALF; Snap.HALF -> Snap.FULL; Snap.FULL -> Snap.HALF }
                        scope.launch { anim.animateTo(px(snap), tween(200)) }
                    }, contentAlignment = Alignment.Center) {
                    Box(Modifier.width(36.dp).height(4.dp).background(Color(0xFF5C5C5C), RoundedCornerShape(2.dp)))
                }
                if (hasImage) {
                    Row(Modifier.fillMaxWidth().height(44.dp).draggable(drag, Orientation.Vertical, onDragStopped = { v -> settle(v) })
                        .padding(start = 8.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        // hai tab chia đôi hàng: vạch dưới tab đang chọn (fillMaxWidth) không được kéo tab ra hết chiều ngang
                        // làm mất tab kia (lỗi 0.9–0.10.0 trên máy cỡ chữ lớn); "Trên máy / máy tính" đã có ở chân bảng
                        ModeTab("Đơn giản", !vm.proMode, Modifier.weight(1f)) { vm.setPro(false); if (snap == Snap.PEEK) { snap = Snap.HALF; scope.launch { anim.animateTo(halfPx) } } }
                        ModeTab("Chuyên sâu", vm.proMode, Modifier.weight(1f)) { vm.setPro(true); if (snap == Snap.PEEK) { snap = Snap.HALF; scope.launch { anim.animateTo(halfPx) } } }
                    }
                    HorizontalDivider(color = C.line)
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                        if (vm.proMode) ProBody(vm, onPresets = { showPresets = true }, onHex = { showHex = true })
                        else SimpleBody(vm, onHex = { showHex = true })
                    }
                } else Spacer(Modifier.weight(1f))
                Footer(vm, openPicker)
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).offset(y = with(density) { (-sheetPx).toDp() } - 4.dp)) { d ->
                Snackbar(d, shape = Square, containerColor = Color(0xFF3E3E3E), contentColor = Color(0xFFEEEEEE))
            }
        }
    }
    if (vm.askPair) RemoteSetupDialog(vm, onClose = vm::pairDialogClosed)
    if (vm.askApiKeys) ApiKeysDialog(vm) { vm.askApiKeys = false }
    vm.askConsent?.let { ApiConsentDialog(vm, it) }
    vm.batch?.let { BatchDialog(vm, it) }
    if (vm.showTools) ServerToolsDialog(vm) { vm.showTools = false }
    if (showPresets) PresetManagerDialog(vm) { showPresets = false }
    if (showHex) HexDialog(vm) { showHex = false }
}

private fun usingText(vm: EditorViewModel): String = when {
    vm.apiOn -> "API ngoài · ${vm.selectedEngine?.label ?: "chưa có khoá"}"
    vm.remoteOn -> "Máy tính · mức 6"
    vm.levelAuto -> "Tự động · mức ${vm.effectiveLevel}"
    else -> "Mức ${vm.level} · ${Levels.name(vm.level)}"
}

@Composable
private fun TopBar(vm: EditorViewModel, openPicker: () -> Unit, onHistory: () -> Unit, onPresets: () -> Unit, onFolder: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val o = vm.original
    Row(Modifier.fillMaxWidth().background(C.bar).statusBarsPadding().height(52.dp).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (o != null) vm.sourceName else "Beauty HDR", color = C.fgHi, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val r = vm.current
            val size = when {
                o == null -> "Chưa mở ảnh"
                r != null && !vm.dirty -> "${o.width}×${o.height} → ${r.report.width}×${r.report.height}"
                else -> "${o.width} × ${o.height}"
            }
            Text(size + if (vm.phoneDesc.isNotEmpty() && o != null) " · ${vm.phoneDesc}" else "", color = C.fg2, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = openPicker, enabled = !vm.busy) { Icon(Icons.Outlined.AddPhotoAlternate, "Mở ảnh", tint = C.fg) }
        IconButton(onClick = onHistory) { Icon(Icons.Outlined.History, "Lịch sử", tint = C.fg) }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Thêm", tint = C.fg) }
            DropdownMenu(menu, { menu = false }, shape = Square, containerColor = C.ctl) {
                DropdownMenuItem({ Text("Hoàn tác" + if (vm.results.size > 1) " (${vm.results.size} bước)" else "") }, { menu = false; vm.undo() }, enabled = !vm.busy && vm.results.isNotEmpty())
                DropdownMenuItem({ Text("Đóng ảnh") }, { menu = false; vm.close() }, enabled = !vm.busy && o != null)
                HorizontalDivider(color = C.border)
                DropdownMenuItem({ Text("Công cụ làm đẹp…") }, { menu = false; vm.openTools() }, enabled = !vm.busy && o != null)
                DropdownMenuItem({ Text("Xử lý cả thư mục (máy chủ GPU)…") }, { menu = false; onFolder() }, enabled = !vm.busy)
                DropdownMenuItem({ Text("Máy chủ trên máy tính…") }, { menu = false; vm.requestPair() })
                DropdownMenuItem({ Text("Khoá API ngoài…") }, { menu = false; vm.askApiKeys = true })
                DropdownMenuItem({ Text("Bộ preset theo đối tượng…") }, { menu = false; onPresets() })
            }
        }
    }
}

@Composable
private fun EmptyState(busy: Boolean, progress: String) {
    Column(Modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (busy) {
            LinearProgressIndicator(Modifier.width(160.dp), color = C.accBar, trackColor = Color(0xFF3C3C3C))
            Text(progress, color = C.fg2, fontSize = 13.sp)
        } else {
            Text("Chưa có ảnh", color = C.fg, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text("Chọn ảnh từ Thư viện để làm nét, khử nhiễu, phóng to. Ảnh chỉ rời điện thoại khi bạn chọn mức 6 (máy tính).",
                color = C.fg2, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ModeTab(text: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.fillMaxHeight().clickable(onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (on) C.fgHi else Color(0xFF9A9A9A), fontSize = 15.sp, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (on) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp).background(C.fgHi))
    }
}

// ---------------------------------------------------------------- nút chính ở đáy

@Composable
private fun Footer(vm: EditorViewModel, openPicker: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(C.panel2).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 8.dp)) {
        val r = vm.current
        when {
            vm.original == null -> {
                BigButton("Chọn ảnh", enabled = !vm.busy, onClick = openPicker)
                Meta("JPG, PNG, HEIC, WEBP")
            }
            vm.busy -> {
                Column(Modifier.height(48.dp), verticalArrangement = Arrangement.Center) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp), color = C.accBar, trackColor = Color(0xFF3C3C3C))
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(vm.progress, Modifier.weight(1f), color = Color(0xFFCFCFCF), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Link("Huỷ") { vm.cancel() }
                    }
                }
                Meta(when {
                    vm.apiOn -> "Đang làm trên ${vm.apiLabel.ifEmpty { "API ngoài" }}"
                    vm.remoteOn -> "Đang làm trên ${vm.remoteName.ifEmpty { "máy tính" }}, có thể tắt màn hình"
                    else -> "Đang làm trên điện thoại"
                })
            }
            r != null && !vm.dirty -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton(if (vm.savedUri != null) "Đã lưu, lưu bản khác" else "Lưu vào Thư viện", Modifier.weight(1f)) { vm.save() }
                    Box(Modifier.size(52.dp, 48.dp).border(1.dp, C.border, Square).background(Color(0xFF3A3A3A), Square)
                        .clickable { vm.share() }, contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Share, "Chia sẻ", tint = C.fg) }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                    val how = if (r.apiUsed) r.api else if (r.remote) "máy tính, mức 6" else "mức ${r.level} ${Levels.name(r.level)}"
                    Text("Đã làm nét · $how · ${vm.format.label}", Modifier.weight(1f), color = C.fg2, fontSize = 12.sp, maxLines = 1)
                    Link("Làm lại") { vm.run() }
                }
            }
            else -> {
                BigButton("Làm nét") { vm.run() }
                Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                    val note = when {
                        r != null -> "Đã đổi thông số · ảnh đang là kết quả lần trước"
                        vm.apiOn -> "Gửi tới ${vm.apiLabel.ifEmpty { "API ngoài" }} · ảnh rời điện thoại, có tính phí"
                        vm.remoteOn && vm.remotePaired -> "Gửi tới ${vm.remoteName.ifEmpty { "máy tính" }} · nhanh hay chậm tuỳ máy"
                        vm.remoteOn -> "Chưa ghép nối máy tính"
                        else -> "Trên máy · ảnh không rời điện thoại"
                    }
                    Text(note, Modifier.weight(1f), color = C.fg2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (vm.proMode) Link("Đặt lại tất cả") { vm.resetAdjust() } else Link("Chỉnh chi tiết") { vm.setPro(true) }
                }
            }
        }
    }
}

@Composable
private fun BigButton(text: String, modifier: Modifier = Modifier.fillMaxWidth(), enabled: Boolean = true, onClick: () -> Unit) {
    Box(modifier.height(48.dp).border(1.dp, C.accBorder, Square).background(if (enabled) C.acc else C.acc.copy(alpha = 0.5f), Square)
        .clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable private fun Meta(text: String) {
    Box(Modifier.fillMaxWidth().heightIn(min = 28.dp), contentAlignment = Alignment.CenterStart) { Text(text, color = C.fg2, fontSize = 12.sp) }
}

@Composable
private fun Link(text: String, onClick: () -> Unit) {
    Text(text, Modifier.clickable(onClick = onClick).padding(vertical = 6.dp, horizontal = 2.dp), color = C.accLink, fontSize = 13.sp)
}

// ---------------------------------------------------------------- chế độ Đơn giản

private fun kindIcon(k: Kind): ImageVector = when (k) {
    Kind.AUTO -> Icons.Outlined.AutoAwesome; Kind.PORTRAIT -> Icons.Outlined.Person; Kind.OLD -> Icons.Outlined.PhotoAlbum
    Kind.ID -> Icons.Outlined.Badge; Kind.SCENE -> Icons.Outlined.Landscape; Kind.DARK -> Icons.Outlined.DarkMode
}

@Composable
private fun SimpleBody(vm: EditorViewModel, onHex: () -> Unit) {
    val s = vm.settings
    vm.analysis?.let { a ->
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Info, null, Modifier.size(20.dp), tint = C.fg2)
            Column {
                val faces = if (!a.facesChecked) "" else if (a.faces.isEmpty()) "Không có khuôn mặt, " else "${a.goodFaces.size} khuôn mặt, "
                val sug = vm.reasons.firstOrNull()?.removePrefix("Gợi ý: ")?.substringBefore(" /") ?: ""
                Text("$faces${a.blurLabel}, sáng ${a.lightLabel}." + (if (sug.isNotEmpty()) " Đề xuất: $sug, mức ${vm.autoLevel}." else ""),
                    color = C.fg, fontSize = 13.sp)
                a.warnings.forEach { Text(it, color = C.changed, fontSize = 12.sp) }
                if (vm.kind != Kind.AUTO || !vm.levelAuto) Link("Dùng đề xuất") { vm.useSuggestion() }
            }
        }
    }
    StepHeader("1", "Loại ảnh")
    Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Kind.entries.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { k ->
                    val on = vm.kind == k
                    Column(Modifier.weight(1f).height(68.dp).border(1.dp, if (on) C.borderOn else Color(0xFF444444), Square)
                        .background(if (on) C.ctlOn else C.ctl, Square).clickable(enabled = !vm.busy) { vm.chooseKind(k) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Icon(kindIcon(k), null, Modifier.size(22.dp), tint = if (on) Color.White else Color(0xFFCFCFCF))
                        Spacer(Modifier.height(5.dp))
                        Text(k.label, color = if (on) Color.White else Color(0xFFCFCFCF), fontSize = 13.sp)
                    }
                }
            }
        }
        Note(vm.kind.hint)
        if (vm.kind == Kind.ID) { Note("Màu nền mới"); Swatches(vm, onHex) }
        if (vm.kind == Kind.OLD) {
            Column {
                ToggleRow("Vá bụi, vết ố", s.repair > 0) { on -> vm.adjust { it.copy(repair = if (on) 1.0 else 0.0) } }
                ToggleRow("Hồi màu phai", s.fade > 0) { on -> vm.adjust { it.copy(fade = if (on) 1.0 else 0.0) } }
                ToggleRow("Xoay thẳng ảnh nằm ngang, ngược", s.autoRotate) { on -> vm.adjust { it.copy(autoRotate = on) } }
                ToggleRow("Nâng màu sặc sỡ cho cảnh", s.sceneVivid > 0) { on -> vm.adjust { it.copy(sceneVivid = if (on) 1.0 else 0.0) } }
            }
            Note("Trên điện thoại chỉ vá được đốm nhỏ. Vết xước, nếp gãy: chọn mức 6 để máy tính vá.")
        }
    }
    StepHeader("2", "Nguồn xử lý và mức nét")
    Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SourceBlock(vm)
        LevelSeg(vm)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Mức 6 chạy trên máy tính: " + if (vm.remotePaired) "${vm.remoteName} · đã ghép nối" else "chưa ghép nối",
                Modifier.weight(1f), color = C.fg2, fontSize = 13.sp)
            Link("Cài đặt") { vm.requestPair() }
        }
    }
    StepHeader("+", "Tuỳ chọn thêm")
    Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 14.dp)) {
        ToggleRow("Khử bóng loáng da", s.deshine > 0, enabled = !vm.busy) { on -> vm.setDeshine(if (on) DESHINE_DEFAULT else 0.0) }
        DropRow("Tông màu", vm.lookChoices.firstOrNull { it.first == vm.lookId }?.second ?: "Không (giữ tông ảnh)",
            vm.lookChoices, !vm.busy, false) { vm.chooseLook(it) }
    }
}

/** Cường độ khử bóng da khi vừa bật (như DESHINE_DEFAULT bản PC). */
const val DESHINE_DEFAULT = 0.6

@Composable
private fun StepHeader(n: String, title: String) {
    HorizontalDivider(color = C.line)
    Row(Modifier.fillMaxWidth().height(34.dp).background(C.head).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(18.dp).border(1.dp, Color(0xFF6A6A6A), Square), contentAlignment = Alignment.Center) {
            Text(n, color = Color(0xFFD0D0D0), fontSize = 11.sp)
        }
        Spacer(Modifier.width(8.dp))
        Text(title, color = Color(0xFFE6E6E6), fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
    HorizontalDivider(color = C.line)
}

/** Nguồn xử lý (như bản PC 0.16): Trên máy / Máy chủ GPU / API ngoài; API ngoài chọn dịch vụ và nhập khoá. */
@Composable
private fun SourceBlock(vm: EditorViewModel) {
    Seg(Source.entries, selected = { vm.source == it }, height = 44.dp, enabled = { !vm.busy }, onClick = { vm.chooseSource(it) }) { it, on ->
        Text(it.label, color = if (on) Color.White else Color(0xFFC4C4C4), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
    when (vm.source) {
        Source.LOCAL -> Note("Ảnh không rời điện thoại.")
        Source.SERVER -> Note("Gửi ảnh tới máy tính của bạn hoặc GPU thuê (mức 6): " +
            if (vm.remotePaired) "${vm.remoteName} · đã ghép nối." else "chưa ghép nối.")
        Source.API -> {
            val engines = vm.apiEngines
            if (engines.isEmpty()) Note("Chưa có khoá API nào. Nhập khoá Gemini, OpenAI, Grok, fal.ai, Stability AI hoặc Replicate để dùng.")
            else {
                DropRow("Dịch vụ", vm.selectedEngine?.label.orEmpty(), engines.map { it.id to it.label }, !vm.busy, false) { vm.chooseEngine(it) }
                vm.selectedEngine?.let { Note("${it.price}. ${it.note}. Mức nét không áp dụng. Mỗi lần làm nét sẽ hỏi lại trước khi gửi ảnh ra ngoài.") }
            }
            Link("Khoá API…") { vm.askApiKeys = true }
        }
    }
}

/** Thanh mức nét Tự động + 1–6, giống hệt ở hai chế độ. */
@Composable
private fun LevelSeg(vm: EditorViewModel) {
    val items = listOf(0) + (1..Levels.REMOTE)
    Seg(items, selected = { if (it == 0) vm.levelAuto else !vm.levelAuto && vm.level == it }, height = 48.dp,
        enabled = { !vm.busy }, onClick = { if (it == 0) vm.chooseLevel(auto = true) else vm.chooseLevel(false, it) }) { it, on ->
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (it == 0) "Tự" else "$it", color = if (on) Color.White else Color(0xFFC4C4C4), fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(if (it == 0) "động" else Levels.name(it), color = if (on) Color.White else Color(0xFFB0B0B0), fontSize = 10.sp, maxLines = 1)
        }
    }
    val lv = vm.effectiveLevel
    Note(if (vm.levelAuto) "Tự chọn theo độ mờ và cỡ mặt. Ảnh này: mức $lv, ${Levels.name(lv)}."
         else "Mức ${vm.level} ${Levels.name(vm.level)}: ${Levels.hint(vm.level)}")
}

@Composable
private fun <T> Seg(
    items: List<T>, selected: (T) -> Boolean, onClick: (T) -> Unit, height: Dp = 40.dp, enabled: (T) -> Boolean = { true },
    content: @Composable (T, Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(height).border(1.dp, C.border, Square).clip(Square)) {
        items.forEachIndexed { i, it ->
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(C.border))
            val on = selected(it)
            Box(Modifier.weight(1f).fillMaxHeight().background(if (on) C.segOn else C.ctl).clickable(enabled = enabled(it)) { onClick(it) },
                contentAlignment = Alignment.Center) { content(it, on) }
        }
    }
}

@Composable private fun Note(text: String) { Text(text, color = C.fg2, fontSize = 13.sp, lineHeight = 19.sp) }

@Composable
private fun ToggleRow(label: String, checked: Boolean, changed: Boolean = false, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(enabled = enabled) { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange, enabled = enabled, modifier = Modifier.size(32.dp),
            colors = CheckboxDefaults.colors(checkedColor = C.accBar, uncheckedColor = Color(0xFF8A8A8A), checkmarkColor = Color.White))
        Spacer(Modifier.width(8.dp))
        Text(label, color = Color(0xFFCFCFCF).copy(alpha = if (enabled) 1f else 0.45f), fontSize = 13.sp)
        if (changed) { Spacer(Modifier.width(8.dp)); Dot() }
    }
}

@Composable private fun Dot() { Box(Modifier.size(6.dp).background(C.changed, CircleShape)) }

@Composable
private fun Swatches(vm: EditorViewModel, onHex: () -> Unit) {
    val bg = vm.settings.bgColor
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Backdrop.COLORS.forEach { (label, c) ->
            val on = bg == c.toList()
            Box(Modifier.size(40.dp).then(if (on) Modifier.border(2.dp, Color(0xFFE0E0E0), Square).padding(3.dp) else Modifier)
                .background(Color(c[2], c[1], c[0]), Square).border(1.dp, Color(0xFF555555), Square)
                .clickable(enabled = !vm.busy) { vm.setBackground(c.toList()) })
        }
        Box(Modifier.height(40.dp).border(1.dp, C.border, Square).background(Color(0xFF3A3A3A), Square).clickable(onClick = onHex)
            .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) { Text("Khác…", color = C.fg, fontSize = 14.sp) }
    }
}

@Composable
private fun HexDialog(vm: EditorViewModel, onClose: () -> Unit) {
    var hex by remember { mutableStateOf(vm.settings.bgColor?.let { "#" + Backdrop.toHex(it.toIntArray()) } ?: "#") }
    AlertDialog(onDismissRequest = onClose, shape = Square, containerColor = C.panel,
        title = { Text("Màu nền khác") },
        text = { OutlinedTextField(hex, { hex = it.take(7) }, label = { Text("Mã màu (#RRGGBB)") }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = {
                val c = Backdrop.parseHex(hex)
                if (c == null) vm.message = "Mã màu cần dạng #RRGGBB, ví dụ #2F63C8." else { vm.setBackground(c.toList()); onClose() }
            }) { Text("Dùng", color = C.accLink) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Huỷ", color = C.fg) } },
    )
}

// ---------------------------------------------------------------- chế độ Chuyên sâu

private class Item(val label: String, val content: @Composable () -> Unit)
private class Group(
    val id: String, val title: String, val items: List<Item>,
    val fields: (Settings, Settings) -> Settings, // chép các trường của nhóm từ ref sang cur
    val switch: Boolean? = null, val onSwitch: (Boolean) -> Unit = {},
)

private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").replace('đ', 'd')

private fun pct(v: Double) = (v * 100).roundToInt().toString()

@Composable
private fun ProBody(vm: EditorViewModel, onPresets: () -> Unit, onHex: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val open: SnapshotStateMap<String, Boolean> = remember { mutableStateMapOf("level" to true, "face" to true) }
    val s = vm.settings
    val ref = vm.refSettings
    val en = !vm.busy

    Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 6.dp).fillMaxWidth().height(40.dp)
        .border(1.dp, C.border, Square).background(C.field, Square), contentAlignment = Alignment.CenterStart) {
        Icon(Icons.Outlined.Search, null, Modifier.padding(start = 10.dp).size(18.dp), tint = Color(0xFF9A9A9A))
        BasicTextField(query, { query = it }, Modifier.fillMaxWidth().padding(start = 36.dp, end = 40.dp), singleLine = true,
            textStyle = TextStyle(color = C.fg, fontSize = 14.sp), cursorBrush = SolidColor(C.fg),
            decorationBox = { inner -> if (query.isEmpty()) Text("Tìm thông số, ví dụ: khử nhiễu", color = Color(0xFF8F8F8F), fontSize = 14.sp); inner() })
        if (query.isNotEmpty()) IconButton(onClick = { query = "" }, Modifier.align(Alignment.CenterEnd)) {
            Icon(Icons.Outlined.Close, "Xoá tìm kiếm", tint = Color(0xFFAAAAAA))
        }
    }
    if (query.isBlank()) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Preset.entries.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { p ->
                        val on = vm.preset == p
                        Box(Modifier.weight(1f).height(36.dp).border(1.dp, if (on) C.borderOn else C.border, Square)
                            .background(if (on) C.ctlOn else C.ctl, Square).clickable(enabled = en && p != Preset.CUSTOM) { vm.choosePreset(p) },
                            contentAlignment = Alignment.Center) {
                            Text(p.label, color = if (on) Color.White else Color(0xFFC8C8C8), fontSize = 13.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
                        }
                    }
                }
            }
        }
    }

    val prof = Phone.profile(s.phone)
    val groups = listOf(
        Group("level", "Mức nét và chế độ", listOf(
            Item("Mức nét") { Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { RowLabel("Mức nét"); LevelSeg(vm) } },
            Item("Chế độ") {
                DropRow("Chế độ", s.mode.label, Mode.entries.map { it.name to (it.label + if (vm.isAvailable(it)) "" else " (không dùng được)") },
                    en, s.mode != ref.mode) { k -> Mode.valueOf(k).let { if (vm.isAvailable(it)) vm.chooseMode(it) } }
            },
            Item("Phóng to") {
                SegRow("Phóng to", listOf(0, 1, 2, 4), { s.upscale == it }, { if (it == 0) "Tự động" else "$it×" }) { vm.setScale(it) }
            },
            Item("Cường độ chung") { SliderRow("Cường độ chung", s.strength, 0f..1f, pct(s.strength), s.strength != ref.strength, en, "trộn với ảnh gốc") { v -> vm.adjust { it.copy(strength = v) } } },
        ), { c, r -> c.copy(mode = r.mode, upscale = r.upscale, strength = r.strength) }),
        Group("face", "Khuôn mặt", listOf(
            Item("Đối tượng") { DropRow("Đối tượng", SUBJECT_CHOICES.firstOrNull { it.first == s.subject }?.second ?: s.subject, SUBJECT_CHOICES, en, s.subject != ref.subject) { vm.chooseSubject(it) } },
            Item("Bộ preset") {
                Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Bộ preset: ${vm.activeSet.name}", Modifier.weight(1f), color = Color(0xFFCFCFCF), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    SmallButton("Quản lý", onPresets)
                }
            },
            Item("Phần AI trên mặt") { SliderRow("Phần AI trên mặt", s.faceAi, 0f..1f, pct(s.faceAi), s.faceAi != ref.faceAi, en, "cao: rõ hơn, ít giống gốc") { v -> vm.adjust { it.copy(faceAi = v) } } },
            Item("Trung thực AI") { SliderRow("Trung thực AI", s.fidelity, 0f..1f, pct(s.fidelity), s.fidelity != ref.fidelity, en, "khi gửi máy tính") { v -> vm.adjust { it.copy(fidelity = v) } } },
            Item("Giữ dáng, màu môi gốc") { ToggleRow("Giữ dáng, màu môi gốc", s.keepLips, s.keepLips != ref.keepLips, en) { on -> vm.adjust { it.copy(keepLips = on) } } },
            Item("Khử bóng loáng da") { ToggleRow("Khử bóng loáng da", s.deshine > 0, (s.deshine > 0) != (ref.deshine > 0), en) { on -> vm.setDeshine(if (on) DESHINE_DEFAULT else 0.0) } },
            Item("Mức khử bóng") { SliderRow("Mức khử bóng", s.deshine, 0f..1f, pct(s.deshine), s.deshine != ref.deshine, en && s.deshine > 0, "da dầu, vệt chói") { v -> vm.setDeshine(max(v, 0.01)) } },
            Item("Độ bóng da") { SliderRow("Độ bóng da", s.gloss, 0f..1f, pct(s.gloss), s.gloss != ref.gloss, en) { v -> vm.adjust { it.copy(gloss = v) } } },
            Item("Số mặt tối đa") { SliderRow("Số mặt tối đa", s.maxFaces.toDouble(), 1f..10f, "${s.maxFaces}", s.maxFaces != ref.maxFaces, en, steps = 8) { v -> vm.adjust { it.copy(maxFaces = v.roundToInt()) } } },
        ), { c, r -> c.copy(subject = r.subject, faceAi = r.faceAi, fidelity = r.fidelity, keepLips = r.keepLips, gloss = r.gloss, maxFaces = r.maxFaces, deshine = r.deshine) }),
        Group("light", "Ánh sáng và tông", listOf(
            Item("Tự sửa sáng") { SliderRow("Tự sửa sáng", s.exposure, 0f..1f, pct(s.exposure), s.exposure != ref.exposure, en && !s.lowLight, "tối, chói, ngược sáng") { v -> vm.adjust { it.copy(exposure = v) } } },
            Item("Độ sáng") { SliderRow("Độ sáng", s.brightness, -1f..1f, (s.brightness * 100).roundToInt().let { if (it > 0) "+$it" else "$it" }, s.brightness != ref.brightness, en) { v -> vm.adjust { it.copy(brightness = v) } } },
            Item("Tương phản") { SliderRow("Tương phản", s.contrast, 0f..1f, pct(s.contrast), s.contrast != ref.contrast, en) { v -> vm.adjust { it.copy(contrast = v) } } },
            Item("Tươi sáng") { SliderRow("Tươi sáng", s.tone, 0f..1f, pct(s.tone), s.tone != ref.tone, en) { v -> vm.adjust { it.copy(tone = v) } } },
            Item("Làm sáng ảnh tối (Retinex)") { ToggleRow("Làm sáng ảnh tối (Retinex)", s.lowLight, s.lowLight != ref.lowLight, en) { on -> vm.adjust { it.copy(lowLight = on) } } },
            Item("Tông mẫu") { DropRow("Tông mẫu", vm.lookChoices.firstOrNull { it.first == vm.lookId }?.second ?: "Không (giữ tông ảnh)", vm.lookChoices, en, s.look != ref.look) { vm.chooseLook(it) } },
            Item("Độ mạnh tông mẫu") { SliderRow("Độ mạnh tông mẫu", s.lookAmount, 0f..1f, pct(s.lookAmount), s.lookAmount != ref.lookAmount, en && s.look != null, "trong sáng, ảnh thẻ") { v -> vm.setLookAmount(v) } },
        ), { c, r -> c.copy(exposure = r.exposure, brightness = r.brightness, contrast = r.contrast, tone = r.tone, lowLight = r.lowLight, look = r.look, lookAmount = r.lookAmount) }),
        Group("color", "Màu sắc", listOf(
            Item("Máy chụp") {
                Column {
                    DropRow("Máy chụp", if (vm.phoneChoice == "auto") "Theo EXIF (${prof.label.substringBefore(" (")})" else prof.label.substringBefore(" ("),
                        listOf("auto" to "Tự nhận theo EXIF") + Phone.PROFILES.values.map { it.key to it.label.substringBefore(" (") }, en, false) { vm.choosePhone(it) }
                    if (vm.phoneInfo.isNotEmpty()) Note(vm.phoneInfo)
                }
            },
            Item("Cân bằng trắng") { val v = if (s.wb < 0) prof.wb else s.wb; SliderRow("Cân bằng trắng", v, 0f..1f, pct(v), s.wb != ref.wb, en) { x -> vm.adjust { it.copy(wb = x) } } },
            Item("Sửa da đỏ, vàng") { val v = if (s.skinTone < 0) prof.skin else s.skinTone; SliderRow("Sửa da đỏ, vàng", v, 0f..1f, pct(v), s.skinTone != ref.skinTone, en) { x -> vm.adjust { it.copy(skinTone = x) } } },
            Item("Tăng màu") { SliderRow("Tăng màu", s.color, 0f..1f, pct(s.color), s.color != ref.color, en) { v -> vm.adjust { it.copy(color = v) } } },
        ), { c, r -> c.copy(wb = r.wb, skinTone = r.skinTone, color = r.color) }),
        Group("detail", "Độ nét và nhiễu", listOf(
            Item("Độ nét") { SliderRow("Độ nét", s.sharpness, 0f..1f, pct(s.sharpness), s.sharpness != ref.sharpness, en) { v -> vm.adjust { it.copy(sharpness = v) } } },
            Item("Khử nhiễu tự động") { ToggleRow("Khử nhiễu tự động", s.denoise < 0, (s.denoise < 0) != (ref.denoise < 0), en) { on -> vm.adjust { it.copy(denoise = if (on) -1.0 else 4.0) } } },
            Item("Khử nhiễu") { SliderRow("Khử nhiễu", if (s.denoise < 0) 0.0 else s.denoise, 0f..10f, if (s.denoise < 0) "Tự" else "${s.denoise.roundToInt()}", s.denoise != ref.denoise, en && s.denoise >= 0) { v -> vm.adjust { it.copy(denoise = v) } } },
            Item("Khử mờ tự ước lượng") { ToggleRow("Khử mờ tự ước lượng", s.deblur < 0, (s.deblur < 0) != (ref.deblur < 0), en) { on -> vm.adjust { it.copy(deblur = if (on) -1.0 else 2.0) } } },
            Item("Khử mờ") { SliderRow("Khử mờ", if (s.deblur < 0) 1.0 else s.deblur, 1f..4f, if (s.deblur < 0) "Tự" else "%.1f".format(s.deblur), s.deblur != ref.deblur, en && s.deblur >= 0, "1 = tắt") { v -> vm.adjust { it.copy(deblur = v) } } },
        ), { c, r -> c.copy(sharpness = r.sharpness, denoise = r.denoise, deblur = r.deblur) }),
        Group("restore", "Khôi phục ảnh cũ", listOf(
            Item("Vá bụi, vết ố") { SliderRow("Vá bụi, vết ố", s.repair, 0f..1f, pct(s.repair), s.repair != ref.repair, en) { v -> vm.adjust { it.copy(repair = v) } } },
            Item("Hồi màu phai") { SliderRow("Hồi màu phai", s.fade, 0f..1f, pct(s.fade), s.fade != ref.fade, en) { v -> vm.adjust { it.copy(fade = v) } } },
            Item("Tự xoay ảnh nằm ngang, ngược") { ToggleRow("Tự xoay ảnh nằm ngang, ngược", s.autoRotate, s.autoRotate != ref.autoRotate, en) { on -> vm.adjust { it.copy(autoRotate = on) } } },
            Item("Nâng màu sặc sỡ cho cảnh") { ToggleRow("Nâng màu sặc sỡ cho cảnh", s.sceneVivid > 0, s.sceneVivid != ref.sceneVivid, en) { on -> vm.adjust { it.copy(sceneVivid = if (on) 1.0 else 0.0) } } },
            Item("") { Note("Trên điện thoại chỉ vá được đốm nhỏ. Vết xước, nếp gãy: chọn mức 6 để máy tính vá.") },
        ), { c, r -> c.copy(repair = r.repair, fade = r.fade, autoRotate = r.autoRotate, sceneVivid = r.sceneVivid) },
            switch = s.restoring, onSwitch = { on -> vm.adjust { it.copy(repair = if (on) 1.0 else 0.0, fade = if (on) 1.0 else 0.0, autoRotate = on, sceneVivid = if (on) it.sceneVivid else 0.0) } }),
        Group("bg", "Đổi nền", listOf(
            Item("Màu nền") { Column(Modifier.padding(vertical = 6.dp)) { Swatches(vm, onHex) } },
            Item("") { Note("Cho ảnh thẻ, phông trơn một màu. Nền nhiều vật thể thì giữ nguyên.") },
        ), { c, r -> c.copy(bgColor = r.bgColor) },
            switch = s.bgColor != null, onSwitch = { on -> vm.setBackground(if (on) Backdrop.COLORS[1].second.toList() else null) }),
        Group("src", "Nguồn xử lý", listOf(
            Item("Nguồn xử lý") { Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { SourceBlock(vm) } },
        ), { c, _ -> c }),
        Group("hq", "Chất lượng cao nhất", listOf(
            Item("Máy tính") {
                Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (vm.remotePaired) vm.remoteName.ifEmpty { "Máy tính" } else "Chưa ghép nối", color = Color(0xFFCFCFCF), fontSize = 13.sp)
                        Text(vm.remoteStatus.ifEmpty { if (vm.remotePaired) vm.remoteAddress else "Cùng wifi với điện thoại" }, color = C.fg2, fontSize = 12.sp)
                    }
                    SmallButton("Cài đặt") { vm.requestPair() }
                }
            },
            Item("") { Note("Máy chủ GPU: gửi ảnh tới máy tính của bạn hoặc GPU thuê (mức 6). Gửi kèm máy chụp, phóng to, đối tượng, bộ preset, đổi nền, khôi phục, khử bóng da; tông mẫu áp trên điện thoại. Máy tính không bật thì app tự làm trên điện thoại.") },
        ), { c, _ -> c }, switch = vm.remoteOn, onSwitch = vm::setRemote),
        Group("save", "Lưu ảnh", buildList {
            add(Item("Định dạng") { SegRow("Định dạng", OutFormat.entries, { vm.format == it }, { it.label }) { vm.format = it } })
            if (vm.format != OutFormat.PNG) add(Item("Chất lượng") {
                SliderRow("Chất lượng", vm.quality.toDouble(), 60f..100f, "${vm.quality}", vm.quality != 94, true) { vm.quality = it.roundToInt() }
            })
        }, { c, _ -> c }),
    )

    val q = norm(query.trim())
    var any = false
    groups.forEach { g ->
        val hit = q.isNotEmpty() && norm(g.title).contains(q)
        val items = g.items.filter { q.isEmpty() || hit || (it.label.isNotEmpty() && norm(it.label).contains(q)) }
        if (items.isEmpty()) return@forEach
        any = true
        val reset = g.fields(s, ref)
        val changed = reset != s && g.id != "hq" && g.id != "save"
        val isOpen = q.isNotEmpty() || open[g.id] == true
        HorizontalDivider(color = C.line)
        Row(Modifier.fillMaxWidth().height(46.dp).background(C.head), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).fillMaxHeight().clickable { open[g.id] = !(open[g.id] ?: false) }.padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(20.dp).rotate(if (isOpen) 90f else 0f), tint = Color(0xFFBDBDBD))
                Spacer(Modifier.width(6.dp))
                Text(g.title, color = Color(0xFFE6E6E6), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (changed) { Spacer(Modifier.width(8.dp)); Dot() }
            }
            if (changed) Text("Đặt lại", Modifier.clickable(enabled = en) { vm.resetGroup(g.fields) }.padding(horizontal = 10.dp, vertical = 12.dp),
                color = C.accLink, fontSize = 13.sp)
            g.switch?.let { on ->
                Checkbox(on, { g.onSwitch(it) }, enabled = en, modifier = Modifier.padding(end = 6.dp),
                    colors = CheckboxDefaults.colors(checkedColor = C.accBar, uncheckedColor = Color(0xFF8A8A8A), checkmarkColor = Color.White))
            }
        }
        HorizontalDivider(color = C.line)
        if (isOpen) {
            val dim = g.switch == false
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp)
                .then(if (dim) Modifier.background(Color.Transparent) else Modifier)) {
                Box(Modifier.fillMaxWidth()) {
                    Column { items.forEach { it.content() } }
                    if (dim) Box(Modifier.matchParentSize().background(C.panel.copy(alpha = 0.55f)))
                }
            }
        }
    }
    if (!any) Text("Không có thông số nào khớp “$query”.", Modifier.padding(20.dp), color = C.fg2, fontSize = 13.sp)
    Spacer(Modifier.height(8.dp))
}

@Composable private fun RowLabel(text: String, hint: String? = null, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(text, color = Color(0xFFCFCFCF), fontSize = 13.sp, lineHeight = 16.sp)
        if (hint != null) Text(hint, color = C.fg2, fontSize = 11.sp, lineHeight = 14.sp)
    }
}

/**
 * Công cụ làm tay chạy trên máy chủ PC (Da, Hình mặt, Mắt·răng·tóc, Trang điểm, Dáng người, Thay áo, LK…). Danh sách tab, thanh và
 * lựa chọn do máy chủ báo (info.tabs) nên PC thêm thanh thì app tự có. Mỗi lần bấm Áp dụng là một bước trên ảnh hiện tại.
 */
@Composable
private fun ServerToolsDialog(vm: EditorViewModel, onClose: () -> Unit) {
    val tabs = vm.allTabs
    var sel by remember(tabs) { mutableStateOf(tabs.firstOrNull()?.key) }
    val tab = tabs.firstOrNull { it.key == sel }
    val values = remember(tab?.key) { mutableStateMapOf<String, Int>().also { m -> tab?.sliders?.forEach { m[it.key] = it.default } } }
    val choices = remember(tab?.key) { mutableStateMapOf<String, String>().also { m -> tab?.options?.forEach { o -> if (o.type == "color") m[o.key] = "#FFFFFF" else o.values.firstOrNull()?.let { m[o.key] = it.first } } } }
    AlertDialog(onDismissRequest = { if (!vm.busy) onClose() }, shape = Square, containerColor = C.panel,
        title = { Text("Công cụ làm đẹp") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (vm.toolsStatus.isNotEmpty()) Note(vm.toolsStatus)
                if (tabs.isNotEmpty()) {
                    DropRow("Công cụ", tab?.label.orEmpty(), tabs.map { it.key to it.label }, !vm.busy, false) { sel = it }
                    Note("Làm trên ảnh đang xem; mỗi lần Áp dụng là một bước, Hoàn tác trong menu ⋮. Thanh = 0 thì không đổi gì.")
                    tab?.options?.forEach { o ->
                        val cur = choices[o.key]
                        if (o.isText) {
                            OutlinedTextField(cur.orEmpty(), { choices[o.key] = it.take(40) }, label = { Text(o.label + if (o.type == "color") " (#RRGGBB)" else "") },
                                singleLine = true, enabled = !vm.busy, modifier = Modifier.fillMaxWidth())
                        } else {
                            DropRow(o.label, o.values.firstOrNull { it.first == cur }?.second.orEmpty(), o.values, !vm.busy, false) { choices[o.key] = it }
                        }
                    }
                    tab?.sliders?.forEach { sl ->
                        val v = values[sl.key] ?: sl.default
                        SliderRow(sl.label, v.toDouble(), sl.min.toFloat()..sl.max.toFloat(), v.toString(), v != sl.default, !vm.busy) {
                            values[sl.key] = it.toInt()
                        }
                    }
                }
                if (vm.busy) Note(vm.progress)
            }
        },
        confirmButton = {
            TextButton(enabled = tab != null && !vm.busy, onClick = {
                val t = tab ?: return@TextButton
                val params = LinkedHashMap<String, Any?>()
                params.putAll(choices); params.putAll(values)
                vm.runTab(t, params)
            }) { Text("Áp dụng", color = C.accLink) }
        },
        dismissButton = {
            TextButton(onClick = { if (vm.busy) vm.cancel() else onClose() }) { Text(if (vm.busy) "Huỷ việc" else "Đóng", color = C.fg) }
        },
    )
}

@Composable
private fun SmallButton(text: String, onClick: () -> Unit) {
    Box(Modifier.height(40.dp).border(1.dp, C.border, Square).background(Color(0xFF3A3A3A), Square).clickable(onClick = onClick)
        .padding(horizontal = 14.dp), contentAlignment = Alignment.Center) { Text(text, color = C.fg, fontSize = 14.sp) }
}

@Composable
private fun SliderRow(
    label: String, value: Double, range: ClosedFloatingPointRange<Float>, text: String, changed: Boolean, enabled: Boolean,
    hint: String? = null, steps: Int = 0, onChange: (Double) -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
        RowLabel(label, hint, Modifier.width(112.dp))
        Spacer(Modifier.width(10.dp))
        ThinSlider(value.toFloat(), range, enabled, steps, Modifier.weight(1f)) { onChange(it.toDouble()) }
        Spacer(Modifier.width(10.dp))
        Box(Modifier.width(46.dp).height(26.dp).border(1.dp, Color(0xFF444444), RoundedCornerShape(1.dp)).background(C.field),
            contentAlignment = Alignment.CenterEnd) {
            Text(text, Modifier.padding(end = 5.dp), color = if (changed) C.changed else Color(0xFFD8D8D8), fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun <T> SegRow(label: String, items: List<T>, selected: (T) -> Boolean, name: (T) -> String, onClick: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
        RowLabel(label, modifier = Modifier.width(112.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            Seg(items, selected, onClick, height = 36.dp) { it, on -> Text(name(it), color = if (on) Color.White else Color(0xFFC4C4C4), fontSize = 13.sp, maxLines = 1) }
        }
    }
}

@Composable
private fun DropRow(label: String, current: String, options: List<Pair<String, String>>, enabled: Boolean, changed: Boolean, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(112.dp), verticalAlignment = Alignment.CenterVertically) {
            RowLabel(label); if (changed) { Spacer(Modifier.width(6.dp)); Dot() }
        }
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().height(38.dp).border(1.dp, C.border, Square).background(Color(0xFF262626), Square)
                .clickable(enabled = enabled) { open = true }.padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(current, Modifier.weight(1f), color = C.fg.copy(alpha = if (enabled) 1f else 0.5f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Outlined.ArrowDropDown, null, tint = C.fg2)
            }
            DropdownMenu(open, { open = false }, shape = Square, containerColor = C.ctl) {
                options.forEach { (k, t) -> DropdownMenuItem({ Text(t, fontSize = 14.sp) }, { open = false; onPick(k) }) }
            }
        }
    }
}

/** Thanh trượt mảnh, núm 20 dp cho ngón tay. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ThinSlider(value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean, steps: Int, modifier: Modifier, onChange: (Float) -> Unit) {
    val colors = androidx.compose.material3.SliderDefaults.colors(activeTrackColor = Color(0xFF8A8A8A), inactiveTrackColor = Color(0xFF5E5E5E),
        disabledActiveTrackColor = Color(0xFF444444), disabledInactiveTrackColor = Color(0xFF3A3A3A), activeTickColor = Color.Transparent,
        inactiveTickColor = Color.Transparent)
    androidx.compose.material3.Slider(
        value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range, enabled = enabled, steps = steps,
        modifier = modifier.height(36.dp), colors = colors,
        thumb = { Box(Modifier.size(20.dp).background(if (enabled) Color(0xFFD6D6D6) else Color(0xFF5A5A5A), CircleShape)) },
        track = { st ->
            androidx.compose.material3.SliderDefaults.Track(sliderState = st, modifier = Modifier.height(2.dp), enabled = enabled, colors = colors,
                drawStopIndicator = null, thumbTrackGapSize = 0.dp)
        },
    )
}
