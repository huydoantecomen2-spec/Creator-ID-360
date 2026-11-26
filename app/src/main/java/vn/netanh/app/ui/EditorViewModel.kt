package vn.netanh.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.onnxruntime.OrtSession
import org.opencv.core.Mat
import vn.netanh.app.data.AppDb
import vn.netanh.app.data.HistoryEntry
import vn.netanh.app.data.RemotePrefs
import vn.netanh.app.io.ImageError
import vn.netanh.app.io.ImageIo
import vn.netanh.app.io.OutFormat
import vn.netanh.core.AgeGender
import vn.netanh.core.Analysis
import vn.netanh.core.FaceStyles
import vn.netanh.core.Levels
import vn.netanh.core.Backdrop
import vn.netanh.core.PresetError
import vn.netanh.core.PresetLibrary
import vn.netanh.core.PresetSet
import vn.netanh.core.CancelToken
import vn.netanh.core.CancelledException
import vn.netanh.core.Enhancer
import vn.netanh.core.FaceDetector
import vn.netanh.core.Mode
import vn.netanh.core.OrtSuperRes
import vn.netanh.core.Phone
import vn.netanh.core.Preset
import vn.netanh.core.Report
import vn.netanh.core.Settings
import vn.netanh.core.analyze
import vn.netanh.core.recommend
import vn.netanh.core.remote.RemoteClient
import java.io.File

data class Result(val bitmap: Bitmap, val report: Report, val settings: Settings, val preset: Preset,
    val remote: Boolean = false, val level: Int = 0)

/** Loại ảnh ở chế độ Đơn giản: mỗi loại ứng với một preset (giống bản PC 0.12). */
enum class Kind(val label: String, val hint: String, val preset: Preset) {
    AUTO("Tự động", "App tự nhận loại ảnh và chọn cách làm.", Preset.AUTO),
    PORTRAIT("Chân dung", "Làm rõ mặt bằng AI, giữ đúng người, theo tuổi và giới tính.", Preset.PORTRAIT),
    OLD("Ảnh cũ", "Ảnh in cũ chụp lại: vá bụi, vết ố, hồi màu phai, xoay thẳng.", Preset.RESTORE),
    ID("Ảnh thẻ", "Đổi màu nền trơn, làm rõ mặt. Nền nhiều vật thể thì giữ nguyên.", Preset.PORTRAIT),
    SCENE("Phong cảnh", "Phóng to cả ảnh bằng AI. Hợp phong cảnh, đồ vật, chữ.", Preset.SHARP),
    DARK("Ảnh tối", "Sửa ảnh tối, ngược sáng, giảm nhiễu. Không tạo chi tiết giả.", Preset.LOW_LIGHT),
}

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val db = AppDb.get(app)
    val history = db.history().all()
    private val enhancer = Enhancer()
    var aiReady by mutableStateOf(false); private set

    private var initJob: Job? = null
    private var openJob: Job? = null

    init {
        // nạp 2 model Real-ESRGAN compact (4,9 MB mỗi file) và RetinaFace (1,7 MB), đóng gói sẵn trong APK nên không cần mạng
        initJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                fun open(name: String) = OrtSuperRes(app.assets.open("models/$name").use { it.readBytes() },
                    "Real-ESRGAN compact", sessionOptions())
                enhancer.superRes = open("realesr_compact_dn50.onnx")
                enhancer.superResStrong = open("realesr_compact_dn100.onnx")
                enhancer.faceDetector = FaceDetector(app.assets.open("models/retinaface_mnet025.onnx").use { it.readBytes() },
                    sessionOptions())
                // đoán tuổi, giới tính (Cydral, CC0) cho preset theo đối tượng: lỗi thì vẫn chạy, mọi mặt dùng "Người lớn"
                enhancer.ageGender = runCatching {
                    AgeGender(app.assets.open("models/age_cydral.onnx").use { it.readBytes() },
                        app.assets.open("models/gender_cydral.onnx").use { it.readBytes() }, sessionOptions())
                }.getOrNull()
                withContext(Dispatchers.Main) { aiReady = true }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) { message = "Không nạp được model AI, chỉ dùng chế độ cổ điển (${e.message})" }
            }
        }
    }

    private fun sessionOptions() = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(4)
        runCatching { addXnnpack(mapOf("intra_op_num_threads" to "4")) } // tăng tốc CPU ARM nếu có
    }

    fun isAvailable(m: Mode): Boolean = aiReady.let { enhancer.available(m) }

    var original by mutableStateOf<Bitmap?>(null); private set
    private var originalMat: Mat? = null
    private var sourceUri: Uri? = null // để gửi nguyên file gốc (còn EXIF, không nén lại) lên máy chủ
    var sourceName by mutableStateOf("anh"); private set
    var analysis by mutableStateOf<Analysis?>(null); private set
    var reasons by mutableStateOf<List<String>>(emptyList()); private set
    private var autoSettings = Settings()

    /** Máy chụp: "auto" = theo EXIF, hoặc khoá hãng trong [Phone.PROFILES] do người dùng chọn. */
    var phoneChoice by mutableStateOf("auto"); private set
    private var detectedPhone = "generic"
    var phoneInfo by mutableStateOf(""); private set
    var phoneDesc by mutableStateOf(""); private set
    private fun phoneKey() = if (phoneChoice == "auto") detectedPhone else phoneChoice

    var preset by mutableStateOf(Preset.AUTO); private set
    var settings by mutableStateOf(Settings()); private set
    var format by mutableStateOf(OutFormat.JPG)
    var quality by mutableStateOf(94)

    /** Kết quả gần nhất ở cuối; Hoàn tác bỏ kết quả cuối. */
    var results by mutableStateOf<List<Result>>(emptyList()); private set
    val current: Result? get() = results.lastOrNull()

    var busy by mutableStateOf(false); private set
    var progress by mutableStateOf(""); private set
    var message by mutableStateOf<String?>(null)

    private var job: Job? = null
    private var token = CancelToken()

    fun open(uri: Uri) {
        if (busy) return
        busy = true; progress = "Đang mở ảnh…"
        openJob = viewModelScope.launch {
            try {
                val (img, mat, an) = withContext(Dispatchers.Default) {
                    val img = ImageIo.load(getApplication(), uri)
                    val mat = ImageIo.toMat(img.bitmap)
                    val faces = enhancer.faceDetector?.let { d -> runCatching { d.detect(mat) }.getOrNull() }
                    Triple(img, mat, analyze(mat, faces))
                }
                originalMat?.release()
                originalMat = mat
                sourceUri = uri
                original = img.bitmap
                sourceName = img.name
                analysis = an
                val (key, desc) = Phone.detect(img.make, img.model)
                detectedPhone = key
                phoneInfo = "Máy chụp: $desc → bộ lọc ${Phone.profile(key).label}"
                val rec = recommend(an, Settings(phone = phoneKey()),
                    aiModes = Mode.entries.filter { it.needsAi && enhancer.available(it) }.toSet())
                autoSettings = rec.settings
                reasons = listOf("Gợi ý: ${rec.preset.label} / ${rec.settings.mode.label}") + rec.reasons + an.warnings
                phoneDesc = desc
                settings = settings.copy(phone = phoneKey(), wb = -1.0, skinTone = -1.0)
                results = emptyList()
                savedUri = null
                // ảnh mới: giữ loại ảnh và mức người dùng đã chọn, tính lại theo phân tích của ảnh này
                rebuild()
            } catch (e: ImageError) {
                message = e.message
            } catch (e: OutOfMemoryError) {
                message = "Ảnh quá lớn so với bộ nhớ máy."
            } catch (e: Exception) {
                message = "Không mở được ảnh: ${e.message}"
            } finally {
                busy = false; progress = ""
            }
        }
    }

    /** Đổi preset; máy chụp và hai mức sửa màu (cân bằng trắng, sửa da) là lựa chọn riêng nên được giữ. */
    fun choosePreset(p: Preset) {
        if (p == Preset.CUSTOM) { preset = p; return }
        preset = p
        val base = keepChoices(if (p == Preset.AUTO) autoSettings else p.applyTo(Settings(upscale = settings.upscale)), p)
        intendedMode = base.mode
        settings = withLevel(base, p)
        refSettings = settings
        syncKind()
        if (p == Preset.AUTO) kind = Kind.AUTO
    }

    // ----- giao diện 0.9: chế độ Đơn giản / Chuyên sâu dùng chung một bộ thông số

    private val uiPrefs = app.getSharedPreferences("ui", 0)
    var proMode by mutableStateOf(uiPrefs.getBoolean("pro", false)); private set
    fun setPro(on: Boolean) { proMode = on; uiPrefs.edit().putBoolean("pro", on).apply() }

    var kind by mutableStateOf(Kind.AUTO); private set
    /** Mức nét 1–6 người dùng chọn; [levelAuto] = Tự động (mức theo ảnh, [autoLevel]). */
    var level by mutableStateOf(3); private set
    var levelAuto by mutableStateOf(true); private set
    val autoLevel: Int get() = Levels.auto(analysis)
    val effectiveLevel: Int get() = if (levelAuto) autoLevel else level
    /** Mức 6: gửi lên máy tính. */
    val remoteOn: Boolean get() = !levelAuto && level == Levels.REMOTE
    /** Chế độ loại ảnh / preset muốn (trước khi áp mức), để đổi mức qua lại không làm Phong cảnh thành Chân dung. */
    private var intendedMode = Mode.QUICK
    /** Thông số ngay sau lần chọn loại ảnh / preset / mức gần nhất: Chuyên sâu so với nó để đánh dấu nhóm đã chỉnh. */
    var refSettings by mutableStateOf(Settings()); private set
    /** Giao diện cần mở hộp ghép nối máy tính (chọn mức 6 khi chưa ghép nối). */
    var askPair by mutableStateOf(false); private set
    private var prevLevel = 5 to false

    private fun withLevel(s: Settings, p: Preset): Settings =
        if (levelAuto && p == Preset.AUTO) s else Levels.apply(s, effectiveLevel, intendedMode, ::isAvailable)

    /** Dựng lại thông số từ loại ảnh và mức đang chọn. */
    private fun rebuild() {
        val k = kind
        val p = k.preset
        var base = keepChoices(if (p == Preset.AUTO) autoSettings else p.applyTo(Settings(upscale = settings.upscale)), p)
        if (k == Kind.SCENE) base = base.copy(mode = Mode.UPSCALE)
        base = base.copy(bgColor = if (k == Kind.ID) (settings.bgColor ?: Backdrop.COLORS[1].second.toList()) else null)
        preset = p
        intendedMode = base.mode
        settings = withLevel(base, p)
        refSettings = settings
    }

    fun chooseKind(k: Kind) { kind = k; rebuild() }

    /** Dùng đề xuất của phân tích ảnh: loại Tự động, mức Tự động. */
    fun useSuggestion() { chooseLevel(auto = true); chooseKind(Kind.AUTO) }

    fun chooseLevel(auto: Boolean, l: Int = level) {
        if (!auto && l == Levels.REMOTE && !remoteOn) prevLevel = level to levelAuto
        levelAuto = auto
        level = if (auto) autoLevel else l.coerceIn(1, Levels.REMOTE)
        val remote = remoteOn
        if (remote) remotePrefs.level = "6"
        remotePrefs.enabled = remote && remotePrefs.paired
        syncRemote()
        if (remote && !remotePrefs.paired) askPair = true
        if (remote) checkServer()
        if (levelAuto && preset == Preset.AUTO) {
            settings = keepChoices(autoSettings, Preset.AUTO); intendedMode = settings.mode
        } else settings = Levels.apply(settings, effectiveLevel, intendedMode, ::isAvailable)
        refSettings = if (levelAuto && preset == Preset.AUTO) settings
            else Levels.apply(refSettings, effectiveLevel, intendedMode, ::isAvailable)
    }

    fun requestPair() { askPair = true }

    /** Hộp ghép nối đóng: chưa ghép nối mà đang chọn mức 6 thì quay về mức trước. */
    fun pairDialogClosed() {
        askPair = false
        if (remoteOn && !remotePrefs.paired) {
            val (l, a) = prevLevel
            chooseLevel(a, if (l == Levels.REMOTE) Levels.MAX_LOCAL else l)
            message = "Chưa ghép nối máy tính nên giữ mức ${effectiveLevel} ${Levels.name(effectiveLevel)}."
        }
    }

    /** Loại ảnh bên Đơn giản đi theo thông số đổi bên Chuyên sâu. */
    private fun syncKind() {
        val s = settings
        kind = when {
            s.restoring -> Kind.OLD
            s.bgColor != null -> Kind.ID
            s.lowLight -> Kind.DARK
            intendedMode == Mode.UPSCALE -> Kind.SCENE
            kind in setOf(Kind.OLD, Kind.ID, Kind.DARK, Kind.SCENE) -> if (intendedMode == Mode.PORTRAIT) Kind.PORTRAIT else Kind.AUTO
            else -> kind
        }
    }

    /** Đặt lại một nhóm bên Chuyên sâu: chép các trường của nhóm từ [refSettings]. */
    fun resetGroup(f: (cur: Settings, ref: Settings) -> Settings) { settings = f(settings, refSettings); syncKind() }

    /** Đã đổi thông số sau lần làm nét gần nhất (nút chính quay về Làm nét). */
    val dirty: Boolean get() = current?.let { r ->
        r.settings.copy(faceStyles = null) != settings.copy(faceStyles = null) || r.remote != remoteOn
    } ?: true

    var savedUri by mutableStateOf<Uri?>(null); private set
    private var savedFor: Result? = null
    /** Uri ảnh vừa lưu cần mở bảng Chia sẻ (giao diện xử lý rồi đặt về null). */
    var shareUri by mutableStateOf<Uri?>(null)

    fun share() {
        val r = current ?: return
        val u = savedUri
        if (u != null && savedFor === r) shareUri = u else save(thenShare = true)
    }

    fun close() {
        if (busy) return
        originalMat?.release(); originalMat = null
        original = null; sourceUri = null; analysis = null; reasons = emptyList(); results = emptyList(); savedUri = null
        phoneInfo = ""; phoneDesc = ""
    }

    /** Máy chụp, sửa màu, đối tượng, đổi nền, giữ môi là lựa chọn riêng của người dùng: giữ khi đổi preset. */
    private fun keepChoices(base: Settings, p: Preset): Settings = base.copy(
        phone = settings.phone, wb = if (p == Preset.RESTORE) 0.0 else settings.wb, skinTone = settings.skinTone,
        subject = settings.subject, bgColor = settings.bgColor, keepLips = settings.keepLips,
        deshine = settings.deshine, look = settings.look, lookAmount = settings.lookAmount,
    )

    /** Chọn máy chụp ("auto" = theo EXIF): đặt lại cân bằng trắng và sửa da về mức của hãng. */
    fun choosePhone(choice: String) {
        phoneChoice = choice
        settings = settings.copy(phone = phoneKey(), wb = -1.0, skinTone = -1.0)
    }

    fun chooseMode(m: Mode) { settings = settings.copy(mode = m); intendedMode = m; preset = Preset.CUSTOM; syncKind() }

    /** Đổi một thông số: preset chuyển sang Tuỳ chỉnh (đặc tả mục 7). */
    fun adjust(change: (Settings) -> Settings) { settings = change(settings); preset = Preset.CUSTOM; syncKind() }

    fun setScale(k: Int) { settings = settings.copy(upscale = k) }

    fun resetAdjust() {
        settings = settings.copy(wb = -1.0, skinTone = -1.0)
        chooseLevel(auto = true)
        chooseKind(Kind.AUTO)
    }

    fun run() {
        val src = originalMat ?: return
        if (busy) return
        val s = settings.copy(faceStyles = activeSet.styles)
        val p = preset
        token = CancelToken()
        val t = token
        val uri = sourceUri
        val remote = remoteOn && remotePrefs.paired && uri != null
        busy = true; progress = if (remote) "Đang kết nối máy chủ…" else "Đang xử lý…"
        job = viewModelScope.launch {
            try {
                var fallbackNote: String? = null
                val r = if (remote) {
                    try {
                        processRemote(uri!!, s, p, t)
                    } catch (e: Exception) { // mọi lỗi máy chủ / mạng (trừ Huỷ): tự xử lý trên điện thoại
                        if (e is CancelledException) throw e
                        if (e is RemoteClient.RemoteError && e.kind == RemoteClient.Kind.UNAUTHORIZED) { remotePrefs.unpair(); syncRemote() }
                        remoteStatus = "Lần trước không dùng được máy chủ: ${e.message}"
                        fallbackNote = "Máy chủ không dùng được (${e.message}). Đã xử lý trên điện thoại."
                        progress = "Máy chủ không có, đang xử lý trên điện thoại…"
                        processLocal(src, s, p, t)
                    }
                } else processLocal(src, s, p, t)
                results = (results + r.copy(remote = remote, level = effectiveLevel)).takeLast(3) // giữ 3 bước hoàn tác cho đỡ tốn bộ nhớ
                message = fallbackNote ?: r.report.summary()
            } catch (e: CancelledException) {
                message = "Đã huỷ."
            } catch (e: OutOfMemoryError) {
                message = "Không đủ bộ nhớ. Hãy chọn phóng 1× hoặc ảnh nhỏ hơn."
            } catch (e: Exception) {
                message = "Lỗi khi xử lý: ${e.message}"
            } finally {
                busy = false; progress = ""
            }
        }
    }

    private suspend fun processLocal(src: Mat, s: Settings, p: Preset, t: CancelToken): Result = withContext(Dispatchers.Default) {
        val (mat, rep) = enhancer.process(src, s, t) { msg -> viewModelScope.launch { progress = msg } }
        val bmp = ImageIo.toBitmap(mat)
        mat.release()
        Result(bmp, rep, s, p)
    }

    /** Gửi ảnh lên máy chủ (PC có GPU, sau này GPU thuê), chờ kết quả. Ném RemoteError để [run] tự quay về xử lý trên máy. */
    private suspend fun processRemote(uri: Uri, s: Settings, p: Preset, t: CancelToken): Result = withContext(Dispatchers.IO) {
        val ctx = getApplication<Application>()
        val orig = original ?: throw IllegalStateException("Chưa có ảnh")
        val bytes = ImageIo.uploadBytes(ctx, uri, orig)
        val level = "6"
        val c = RemoteClient(remotePrefs.address, remotePrefs.token)
        val extra = RemoteClient.extraParams(s, FaceStyles.stylesJson(activeSet))
        // máy tính bản cũ (trước PC 0.10.1) bỏ qua khôi phục ảnh cũ, đổi nền, preset đối tượng: báo cho người dùng
        val feats = runCatching { c.info() }.getOrNull()?.features
        val old = feats?.isEmpty() ?: false
        val missing = (if (old) listOfNotNull(
            "khôi phục ảnh cũ".takeIf { s.restoring }, "đổi nền".takeIf { s.bgColor != null },
            "preset đối tượng".takeIf { s.subject != "off" }) else emptyList()) +
            listOfNotNull("khử bóng da".takeIf { s.deshine > 0 && feats != null && "deshine" !in feats })
        val res = c.enhance(bytes, level = level, phone = s.phone, upscale = s.upscale, maxSide = ImageIo.MAX_REMOTE_SIDE,
            extra = extra, cancel = t) { msg -> viewModelScope.launch { progress = msg } }
        var bmp = BitmapFactory.decodeByteArray(res.jpeg, 0, res.jpeg.size)
            ?: throw RemoteClient.RemoteError(RemoteClient.Kind.SERVER, "ảnh máy chủ trả về bị hỏng")
        // tông mẫu: máy chủ PC chưa nhận tham số này, nên áp trên điện thoại lên ảnh máy tính trả về
        val lookNotes = mutableListOf<String>()
        if (s.look != null && s.lookAmount > 0) {
            withContext(Dispatchers.Main) { progress = "Đang áp tông mẫu…" }
            runCatching {
                val m = ImageIo.toMat(bmp)
                val t = enhancer.localLook(m, s, lookNotes)
                if (t !== m) { bmp = ImageIo.toBitmap(t); t.release() }
                m.release()
            }.onFailure { lookNotes += "Không áp được tông mẫu (${it.javaClass.simpleName})" }
        }
        val mode = when (res.mode) {
            "portrait" -> Mode.PORTRAIT; "old" -> Mode.OLD; "upscale" -> Mode.UPSCALE; "manual" -> Mode.MANUAL
            else -> Mode.QUICK
        }
        val lv = res.report["level"]?.toString()?.removeSuffix(".0") ?: level
        val note = "Máy tính ${res.server.ifEmpty { remotePrefs.serverName }} (${res.device}), mức $lv"
        val warn = if (missing.isEmpty()) emptyList() else listOf("Máy tính đang chạy Beauty HDR bản cũ nên chưa làm " +
            missing.joinToString(", ") + ": hãy cập nhật bản PC mới nhất")
        val rep = Report(mode, bmp.width.toDouble() / orig.width, bmp.width, bmp.height, (res.seconds * 1000).toLong(),
            listOf(note) + warn + res.notes + lookNotes +
                listOfNotNull("Nâng màu cảnh chỉ có khi làm trên điện thoại (máy tính chưa nhận tuỳ chọn này)".takeIf { s.sceneVivid > 0 }))
        withContext(Dispatchers.Main) { remoteStatus = "Đã kết nối ${remotePrefs.serverName}" }
        Result(bmp, rep, s, p)
    }

    // ----- máy chủ: "Chất lượng cao nhất" gửi ảnh lên máy tính có GPU

    private val remotePrefs = RemotePrefs(app)
    var remoteEnabled by mutableStateOf(remotePrefs.enabled); private set
    var remoteLevel by mutableStateOf(remotePrefs.level); private set
    var remoteAddress by mutableStateOf(remotePrefs.address); private set
    var remoteName by mutableStateOf(remotePrefs.serverName); private set
    var remotePaired by mutableStateOf(remotePrefs.paired); private set
    var remoteStatus by mutableStateOf(""); private set
    var remoteWorking by mutableStateOf(false); private set
    var discovered by mutableStateOf<List<RemoteClient.ServerInfo>>(emptyList()); private set

    private fun syncRemote() {
        remoteEnabled = remotePrefs.enabled; remoteLevel = remotePrefs.level; remoteAddress = remotePrefs.address
        remoteName = remotePrefs.serverName; remotePaired = remotePrefs.paired
    }

    /** Công tắc Chất lượng cao nhất bên Chuyên sâu = chọn / bỏ mức 6. */
    fun setRemote(on: Boolean) {
        if (on) chooseLevel(false, Levels.REMOTE)
        else { val (l, a) = prevLevel; chooseLevel(a, if (l == Levels.REMOTE) Levels.MAX_LOCAL else l) }
    }

    fun chooseRemoteLevel(level: String) { remotePrefs.level = level; syncRemote() }

    /** Kiểm tra máy chủ đã ghép nối còn bật và còn nhận điện thoại này không. */
    fun checkServer() {
        if (!remotePrefs.paired) return
        viewModelScope.launch {
            remoteStatus = "Đang kiểm tra máy chủ…"
            remoteStatus = withContext(Dispatchers.IO) {
                try {
                    val i = RemoteClient(remotePrefs.address, remotePrefs.token, connectTimeoutMs = 2500).ping()
                    "Sẵn sàng: ${i.label}" + if (i.busy) " (đang bận ${i.queue + 1} ảnh)" else ""
                } catch (e: RemoteClient.RemoteError) {
                    if (e.kind == RemoteClient.Kind.UNAUTHORIZED) {
                        remotePrefs.unpair(); "Máy tính đã huỷ ghép nối: hãy nhập mã mới"
                    } else "Không thấy máy chủ: sẽ tự xử lý trên điện thoại (${e.message})"
                }
            }
            syncRemote()
        }
    }

    fun discover() {
        if (remoteWorking) return
        remoteWorking = true; remoteStatus = "Đang tìm máy tính trong wifi…"
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching { RemoteClient.discover(2000, RemotePrefs.broadcastAddresses(getApplication<Application>())) }.getOrDefault(emptyList())
            }
            discovered = found
            remoteStatus = if (found.isEmpty()) "Không tìm thấy. Kiểm tra máy tính đã mở \"Beauty HDR - Máy chủ\" và cùng wifi, " +
                "hoặc nhập địa chỉ hiện trên cửa sổ máy chủ." else "Tìm thấy ${found.size} máy, chọn một máy rồi nhập mã"
            remoteWorking = false
        }
    }

    fun pair(address: String, code: String) {
        if (remoteWorking) return
        remoteWorking = true; remoteStatus = "Đang ghép nối…"
        viewModelScope.launch {
            remoteStatus = withContext(Dispatchers.IO) {
                try {
                    val c = RemoteClient(address)
                    val info = c.info()
                    val tok = c.pair(code, Build.MODEL ?: "Điện thoại")
                    remotePrefs.address = address.trim(); remotePrefs.token = tok; remotePrefs.serverName = info.name
                    "Đã ghép nối với ${info.label}. Mức 6 sẵn sàng."
                } catch (e: RemoteClient.RemoteError) {
                    e.message ?: "Lỗi ghép nối"
                }
            }
            if (remotePrefs.paired) { chooseLevel(false, Levels.REMOTE); askPair = false; message = remoteStatus }
            syncRemote()
            remoteWorking = false
        }
    }

    fun unpair() {
        remotePrefs.unpair(); syncRemote(); remoteStatus = "Đã bỏ ghép nối"
        if (remoteOn) chooseLevel(false, Levels.MAX_LOCAL)
    }

    // ----- preset theo đối tượng: thư viện bộ preset (file .netanh.json dùng chung với bản PC)

    private val library = PresetLibrary(File(app.filesDir, "presets"))
    var presetSets by mutableStateOf(library.sets()); private set
    var activeSet by mutableStateOf(library.active()); private set

    private fun reloadSets() { presetSets = library.sets(); activeSet = library.active() }

    fun chooseSubject(key: String) { settings = settings.copy(subject = key) }

    // ----- tuỳ chọn thêm (như bản PC 0.13–0.14): khử bóng da, tông mẫu; giữ qua đổi preset, loại ảnh, mức

    /** Tông mẫu chọn được: Không + các bộ preset có tông mẫu (Trong sáng, Da đẹp ảnh thẻ, bộ người dùng nạp). */
    val lookChoices: List<Pair<String, String>> get() = listOf("" to "Không (giữ tông ảnh)") +
        presetSets.filter { it.look != null }.map { st -> st.id to (if (st.builtin) st.look!!.name else "${st.look!!.name} (${st.name})") }

    val lookId: String get() = settings.look?.let { l -> presetSets.firstOrNull { it.look?.sameAs(l) == true }?.id } ?: ""

    fun chooseLook(id: String) {
        val lk = presetSets.firstOrNull { it.id == id }?.look
        settings = settings.copy(look = lk, lookAmount = if (lk == null) 1.0 else settings.lookAmount)
    }

    fun setLookAmount(v: Double) { settings = settings.copy(lookAmount = v.coerceIn(0.0, 1.0)) }

    fun setDeshine(v: Double) { settings = settings.copy(deshine = v.coerceIn(0.0, 1.0)) }

    fun chooseSet(id: String) { library.setActive(id); reloadSets() }

    /** Nạp file .netanh.json (từ bản PC hoặc người khác gửi). */
    fun importSets(uri: Uri) {
        viewModelScope.launch {
            message = withContext(Dispatchers.IO) {
                try {
                    val ctx = getApplication<Application>()
                    val size = ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                    if (size > FaceStyles.MAX_FILE_BYTES) throw PresetError("file quá lớn để là file preset")
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw PresetError("không đọc được file")
                    val (sets, warn) = library.import(bytes)
                    if (sets.size == 1) library.setActive(sets[0].id)
                    "Đã nạp ${sets.size} bộ preset: ${sets.joinToString { it.name }}" +
                        if (warn.isEmpty()) "" else " (lưu ý: ${warn.take(3).joinToString("; ")}${if (warn.size > 3) "…" else ""})"
                } catch (e: PresetError) {
                    "Không nạp được: ${e.message}"
                } catch (e: Exception) {
                    "Không nạp được file: ${e.message}"
                }
            }
            reloadSets()
        }
    }

    /** Xuất bộ [id] ra file người dùng chọn chỗ lưu (để gửi qua Zalo, email, hoặc nạp vào bản PC). */
    fun exportSet(id: String, uri: Uri) {
        viewModelScope.launch {
            message = withContext(Dispatchers.IO) {
                try {
                    val text = library.export(listOf(id))
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) }
                        ?: throw PresetError("không ghi được file")
                    "Đã xuất bộ preset ra file"
                } catch (e: Exception) {
                    "Không xuất được: ${e.message}"
                }
            }
        }
    }

    fun exportName(id: String): String = FaceStyles.safeFilename(presetSets.firstOrNull { it.id == id }?.name ?: "bo-preset")

    /** Tạo bản sao (bộ mặc định không sửa được) rồi dùng luôn bộ mới. */
    fun duplicateSet(id: String): PresetSet {
        val src = library.get(id)
        val copy = library.save(src.copyAs("${src.name} (bản sao)"))
        library.setActive(copy.id); reloadSets()
        return copy
    }

    fun saveSet(s: PresetSet) {
        try { library.save(s.copy(name = s.name.trim().ifEmpty { "Bộ không tên" }.take(FaceStyles.MAX_NAME))); reloadSets() }
        catch (e: PresetError) { message = e.message }
    }

    fun deleteSet(id: String) {
        try { library.delete(id); reloadSets() } catch (e: PresetError) { message = e.message }
    }

    // ----- đổi nền, khôi phục ảnh cũ

    fun setBackground(bgr: List<Int>?) { settings = settings.copy(bgColor = bgr); syncKind() }

    fun cancel() { token.cancel(); progress = "Đang huỷ…" }

    fun undo() { if (results.isNotEmpty()) results = results.dropLast(1) }

    fun restoreOriginal() { results = emptyList() }

    init {
        // lần trước đang dùng mức 6 và còn ghép nối: giữ
        if (remotePrefs.enabled && remotePrefs.paired) { levelAuto = false; level = Levels.REMOTE }
    }

    fun save(thenShare: Boolean = false) {
        val r = current ?: run { message = "Chưa có kết quả để lưu."; return }
        if (busy) return
        busy = true; progress = "Đang lưu…"
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    val ctx = getApplication<Application>()
                    val uri = ImageIo.save(ctx, r.bitmap, sourceName, format, quality)
                    val thumb = ImageIo.saveThumb(ctx, r.bitmap, System.currentTimeMillis().toString())
                    db.history().add(
                        HistoryEntry(
                            createdAt = System.currentTimeMillis(), sourceName = sourceName, outputUri = uri.toString(),
                            mode = r.report.modeUsed.label, preset = r.preset.label, width = r.report.width,
                            height = r.report.height, millis = r.report.millis, thumbPath = thumb,
                            settingsJson = r.settings.toString(),
                        )
                    )
                    uri
                }
                savedUri = saved; savedFor = r
                if (thenShare) shareUri = saved
                message = "Đã lưu vào Ảnh › Pictures/NetAnh (${format.label}). Ảnh gốc giữ nguyên."
            } catch (e: Exception) {
                message = "Lưu thất bại: ${e.message}"
            } finally {
                busy = false; progress = ""
            }
        }
    }

    fun deleteEntry(e: HistoryEntry, alsoFile: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            if (alsoFile) runCatching { getApplication<Application>().contentResolver.delete(Uri.parse(e.outputUri), null, null) }
            runCatching { File(e.thumbPath).delete() }
            db.history().delete(e)
        }
    }

    fun clearHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            File(getApplication<Application>().filesDir, "thumbs").listFiles()?.forEach { it.delete() }
            db.history().clear()
        }
    }

    override fun onCleared() {
        token.cancel()
        // Xử lý chạy trên Dispatchers.Default không dừng ngay (chỉ dừng ở lần kiểm huỷ kế tiếp, giữa các ô AI).
        // Đóng phiên ONNX / giải phóng Mat ngay lúc đó làm luồng xử lý dùng bộ nhớ đã giải phóng → app sập (lỗi native).
        // 0.5.1: đợi việc đang chạy kết thúc rồi mới giải phóng.
        val mat = originalMat
        originalMat = null
        val release = {
            enhancer.superRes?.close(); enhancer.superResStrong?.close(); enhancer.faceDetector?.close()
            enhancer.ageGender?.close()
            mat?.release()
            Unit
        }
        val running = listOfNotNull(job, openJob, initJob).filter { it.isActive }
        if (running.isEmpty()) release()
        else {
            val left = java.util.concurrent.atomic.AtomicInteger(running.size)
            running.forEach { j -> j.invokeOnCompletion { if (left.decrementAndGet() == 0) release() } }
        }
    }
}
