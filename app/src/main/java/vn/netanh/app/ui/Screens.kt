package vn.netanh.app.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.netanh.app.data.HistoryEntry
import vn.netanh.app.io.OutFormat
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.material3.RadioButton
import androidx.compose.ui.graphics.Color
import vn.netanh.core.Backdrop
import vn.netanh.core.FaceStyle
import vn.netanh.core.FaceStyles
import vn.netanh.core.Mode
import vn.netanh.core.PresetSet
import vn.netanh.core.Phone
import vn.netanh.core.Preset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun App(vm: EditorViewModel, sharedUri: Uri?) {
    var showHistory by remember { mutableStateOf(false) }
    LaunchedEffect(sharedUri) { sharedUri?.let { vm.open(it) } }
    BeautyTheme {
        if (showHistory) {
            BackHandler { showHistory = false }
            HistoryScreen(vm, onBack = { showHistory = false })
        } else {
            EditorScreen(vm, onHistory = { showHistory = true })
        }
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LabeledSlider(
    label: String, value: Double, range: ClosedFloatingPointRange<Float>, enabled: Boolean, decimals: Int = 2,
    onChange: (Double) -> Unit,
) {
    // tên và số trên một dòng, thanh trượt cả chiều ngang bên dưới: không bị chật trên màn hình hẹp
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text("%.${decimals}f".format(value), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary)
        }
        val colors = SliderDefaults.colors()
        Slider(
            value = value.toFloat(), onValueChange = { onChange(it.toDouble()) }, valueRange = range, enabled = enabled,
            modifier = Modifier.fillMaxWidth().height(32.dp), colors = colors,
            thumb = {
                Box(Modifier.size(20.dp).background(
                    if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    CircleShape))
            },
            track = { st ->
                SliderDefaults.Track(sliderState = st, modifier = Modifier.height(4.dp), enabled = enabled, colors = colors,
                    drawStopIndicator = null, thumbTrackGapSize = 0.dp)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(vm: EditorViewModel, onBack: () -> Unit) {
    val items by vm.history.collectAsStateWithLifecycle(initialValue = emptyList())
    var confirm by remember { mutableStateOf<HistoryEntry?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Lịch sử") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") } },
            actions = { if (items.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("Xoá hết") } },
        )
    }) { pad ->
        if (items.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) { Text("Chưa có ảnh nào được lưu.") }
        }
        LazyColumn(Modifier.padding(pad)) {
            items(items, key = { it.id }) { e ->
                Card(modifier = Modifier.fillMaxWidth().padding(8.dp), onClick = {
                    // mở ảnh đã lưu bằng ứng dụng xem ảnh của máy
                    runCatching {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(e.outputUri), "image/*")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }
                }) {
                    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val thumb = remember(e.thumbPath) { BitmapFactory.decodeFile(e.thumbPath)?.asImageBitmap() }
                        if (thumb != null) Image(thumb, null, Modifier.size(72.dp), contentScale = ContentScale.Crop)
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Text(e.sourceName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(e.createdAt)),
                                style = MaterialTheme.typography.bodySmall)
                            Text("${e.mode} · ${e.preset} · ${e.width}×${e.height}", style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { confirm = e }) { Icon(Icons.Filled.Delete, "Xoá") }
                    }
                }
            }
        }
    }
    confirm?.let { e ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Xoá bản ghi?") },
            text = { Text("Chỉ xoá khỏi lịch sử, hoặc xoá cả file ảnh đã lưu trong Thư viện.") },
            confirmButton = { TextButton(onClick = { vm.deleteEntry(e, alsoFile = true); confirm = null }) { Text("Xoá cả file") } },
            dismissButton = { TextButton(onClick = { vm.deleteEntry(e, alsoFile = false); confirm = null }) { Text("Chỉ bản ghi") } },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Xoá toàn bộ lịch sử?") },
            text = { Text("Các file ảnh đã lưu vẫn còn trong Thư viện.") },
            confirmButton = { TextButton(onClick = { vm.clearHistory(); confirmClear = false }) { Text("Xoá") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Thôi") } },
        )
    }
}

@Composable
internal fun RemoteSetupDialog(vm: EditorViewModel, onClose: () -> Unit) {
    var address by remember { mutableStateOf(vm.remoteAddress) }
    var code by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Máy chủ trên máy tính") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("1. Trên máy tính mở \"Beauty HDR - Máy chủ cho điện thoại\".\n2. Điện thoại cùng wifi: bấm Tìm máy tính, " +
                    "hoặc nhập địa chỉ hiện trên cửa sổ đó (ở ngoài: địa chỉ Tailscale 100.x.x.x).\n3. Nhập mã 6 số rồi Ghép nối.",
                    style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = vm::discover, enabled = !vm.remoteWorking) { Text("Tìm máy tính trong wifi") }
                vm.discovered.forEach { d ->
                    TextButton(onClick = { address = d.address }) {
                        Text("${d.name} · ${d.device} (${d.address})" + if (address == d.address) "  ✓" else "")
                    }
                }
                OutlinedTextField(address, { address = it }, label = { Text("Địa chỉ (vd. 192.168.1.10:8765)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(code, { v -> code = v.filter { it.isDigit() }.take(6) }, label = { Text("Mã ghép nối 6 số") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth())
                if (vm.remoteWorking) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                if (vm.remoteStatus.isNotEmpty()) Text(vm.remoteStatus, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                if (vm.remotePaired) TextButton(onClick = vm::unpair) { Text("Bỏ ghép nối ${vm.remoteName}") }
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.pair(address, code) }, enabled = !vm.remoteWorking && address.isNotBlank() && code.length == 6) {
                Text("Ghép nối")
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Đóng") } },
    )
}


// ---------------------------------------------------------------- preset theo đối tượng

internal val SUBJECT_CHOICES = listOf("auto" to "Tự động") + FaceStyles.SUBJECTS.entries.map { it.key to it.value } + ("off" to "Tắt")

@Composable
internal fun PresetManagerDialog(vm: EditorViewModel, onClose: () -> Unit) {
    var editing by remember { mutableStateOf<PresetSet?>(null) }
    var exportId by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<PresetSet?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importSets) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val id = exportId
        if (uri != null && id != null) vm.exportSet(id, uri)
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Bộ preset theo đối tượng") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Mỗi bộ có kiểu chỉnh riêng cho trẻ em, nam, nữ, người lớn tuổi. File .netanh.json dùng chung với bản " +
                    "máy tính: xuất ra để gửi cho người khác, nạp file người khác gửi.", style = MaterialTheme.typography.bodySmall)
                vm.presetSets.forEach { p ->
                    Row(Modifier.fillMaxWidth().clickable { vm.chooseSet(p.id) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = vm.activeSet.id == p.id, onClick = { vm.chooseSet(p.id) })
                        Column(Modifier.weight(1f)) {
                            Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val by = listOf(p.author, p.created).filter { it.isNotEmpty() }.joinToString(" · ")
                            if (by.isNotEmpty()) Text(by, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Row(Modifier.padding(start = 40.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (!p.builtin) TextButton(onClick = { editing = p }) { Text("Sửa") }
                        TextButton(onClick = { editing = vm.duplicateSet(p.id) }) { Text("Sao chép") }
                        TextButton(onClick = { exportId = p.id; exporter.launch(vm.exportName(p.id)) }) { Text("Xuất") }
                        if (!p.builtin) TextButton(onClick = { confirmDelete = p }) { Text("Xoá") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Xong") } },
        dismissButton = {
            TextButton(onClick = { importer.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) }) {
                Text("Nạp file…")
            }
        },
    )
    editing?.let { p -> PresetEditDialog(p, onSave = { vm.saveSet(it); editing = null }, onClose = { editing = null }) }
    confirmDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Xoá bộ \"${p.name}\"?") },
            confirmButton = { TextButton(onClick = { vm.deleteSet(p.id); confirmDelete = null }) { Text("Xoá") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Thôi") } },
        )
    }
}

@Composable
private fun PresetEditDialog(set: PresetSet, onSave: (PresetSet) -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf(set.name) }
    var styles by remember { mutableStateOf(FaceStyles.SUBJECT_KEYS.associateWith { set.style(it) }) }
    var subj by remember { mutableStateOf("woman") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Sửa bộ preset") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it.take(FaceStyles.MAX_NAME) }, label = { Text("Tên bộ") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                ChipRow {
                    FaceStyles.SUBJECTS.forEach { (k, label) ->
                        FilterChip(selected = subj == k, onClick = { subj = k }, label = { Text(label) })
                    }
                }
                val st: FaceStyle = styles[subj] ?: FaceStyle()
                FaceStyles.KNOBS.forEach { k ->
                    val r = FaceStyles.RANGES[k]!!
                    LabeledSlider(FaceStyles.KNOB_NAMES[k]!!, st.get(k), r.first.toFloat()..r.second.toFloat(), true) { v ->
                        styles = styles + (subj to st.with(k, (v * 100).roundToInt() / 100.0))
                    }
                }
                Text("Giữ nét thật, Ngũ quan chỉ có tác dụng khi phóng AI hoặc Chân dung AI. Hồng hào âm: da mát hơn, bớt đỏ.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(set.copy(name = name, styles = styles)) }) { Text("Lưu") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Huỷ") } },
    )
}
