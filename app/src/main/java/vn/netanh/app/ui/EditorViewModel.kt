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
import vn.netanh.app.data.ApiPrefs
import vn.netanh.app.data.RemotePrefs
import vn.netanh.app.io.FolderIo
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
import vn.netanh.core.IdPhoto
import vn.netanh.core.Mode
import vn.netanh.core.OrtSuperRes
import vn.netanh.core.Phone
import vn.netanh.core.Preset
import vn.netanh.core.Report
import vn.netanh.core.Settings
import vn.netanh.core.OldTone
import vn.netanh.core.Skin
import vn.netanh.core.analyze
import vn.netanh.core.recommend
import vn.netanh.core.remote.ExternalApi
import vn.netanh.core.remote.RemoteBatch
import vn.netanh.core.remote.RemoteClient
import java.io.File

data class Result(val bitmap: Bitmap, val report: Report, val settings: Settings, val preset: Preset,
    val remote: Boolean = false, val level: Int = 0,
    /** Tên API ngoài đang chọn lúc làm (rỗng = không dùng API ngoài); [apiUsed] false = API lỗi, đã làm trên điện thoại. */
    val api: String = "", val apiUsed: Boolean = false)

/** Lịch sử bước: tối đa 10 bước và tổng ~150 triệu điểm ảnh (ảnh lớn thì ít bước hơn); luôn giữ ít nhất 2. */
internal fun capHistory(list: List<Result>): List<Result> {
    var l = list.takeLast(10)
    while (l.size > 2 && l.sumOf { it.bitmap.width.toLong() * it.bitmap.height } > 150_000_000L) l = l.drop(1)
    return l
}

/** Nguồn xử lý (như bản PC 0.16): trên điện thoại, máy chủ GPU (PC của bạn hoặc GPU thuê), hoặc API ngoài bằng khoá của bạn. */
enum class Source(val label: String) { LOCAL("Trên máy"), SERVER("Máy chủ GPU"), API("API ngoài") }

/** Xử lý cả thư mục: [stage] CONFIRM (đã quét, chờ người dùng đồng ý gửi), RUN, DONE. */
data class BatchState(val stage: Stage, val folder: String, val total: Int, val already: Int, val index: Int = 0,
                      val message: String = "", val summary: String = "") {
    enum class Stage { CONFIRM, RUN, DONE }
}

/** Khoá công cụ chạy trên điện thoại trong hộp Công cụ (không trùng khoá tab của máy chủ). */
const val LOCAL_DA = "local:da"
const val LOCAL_TONE = "local:tone"
const val LOCAL_ID = "local:idphoto"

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
        if (apiOn) updateApiOn(false) // chọn mức nét = quay về Trên máy / Máy chủ GPU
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
        r.settings.copy(faceStyles = null) != settings.copy(faceStyles = null) || r.remote != remoteOn || r.api != apiLabel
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
        val api = if (apiOn) selectedEngine else null
        if (apiOn && api == null) { // chưa có khoá / chưa chọn dịch vụ
            askApiKeys = true; message = "Chưa có khoá API ngoài. Nhập khoá, hoặc chọn nguồn khác."; return
        }
        if (api != null && api.id !in consented && consentOnce != api.id) { askConsent = api; return } // hỏi đồng ý rồi mới gửi ảnh ra ngoài
        consentOnce = null
        busy = true; progress = if (api != null) "Đang gửi tới ${api.label}…" else if (remote) "Đang kết nối máy chủ…" else "Đang xử lý…"
        job = viewModelScope.launch {
            try {
                var fallbackNote: String? = null
                val r = if (api != null) {
                    try {
                        processApi(src, s, p, t, api)
                    } catch (e: Exception) { // API lỗi, hết credit, sai khoá, mất mạng (trừ Huỷ): tự xử lý trên điện thoại
                        if (e is CancelledException) throw e
                        val why = (e as? ExternalApi.ApiError)?.let { "(${it.code}) " }.orEmpty()
                        fallbackNote = "${api.label} lỗi $why${e.message}. Đã xử lý trên điện thoại."
                        progress = "API không dùng được, đang xử lý trên điện thoại…"
                        processLocal(src, s, p, t)
                    }
                } else if (remote) {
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
                results = (results + r.copy(remote = remote, level = effectiveLevel, api = api?.label.orEmpty(),
                    apiUsed = api != null && fallbackNote == null)).let(::capHistory) // giữ tối đa 10 bước, tổng ảnh ≤ ~150 triệu điểm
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

    // ----- Công cụ làm tay qua máy chủ PC (tab Da, Hình mặt, Trang điểm…; PC 0.30+, API "tab")

    var showTools by mutableStateOf(false)
    var serverTabs by mutableStateOf<List<RemoteClient.TabSpec>>(emptyList()); private set
    var toolsStatus by mutableStateOf(""); private set

    /** Công cụ chạy ngay trên điện thoại, không cần máy chủ: tab Da (cổng Kotlin của skin.py PC, mặt nạ da theo màu da). */
    val localTabs: List<RemoteClient.TabSpec> = listOf(
        RemoteClient.TabSpec(LOCAL_DA, "Da (chạy trên điện thoại)",
            Skin.SLIDERS.map { RemoteClient.TabSlider(it, Skin.LABELS.getValue(it), 0, 100, 0) }, emptyList()),
        RemoteClient.TabSpec(LOCAL_TONE, "Đen trắng, sepia, chỉnh tông (trên điện thoại)",
            listOf(RemoteClient.TabSlider("color", "Mức màu", 0, 100, 100), RemoteClient.TabSlider("tone", "Chỉnh tông", 0, 100, 0)),
            listOf(RemoteClient.TabOption("color_mode", "Màu", listOf("keep" to "Giữ nguyên màu", "bw" to "Đen trắng", "sepia" to "Sepia")))),
        RemoteClient.TabSpec(LOCAL_ID, "Cắt ảnh thẻ + tờ in (trên điện thoại)", emptyList(),
            listOf(RemoteClient.TabOption("size", "Cỡ ảnh", IdPhoto.SIZES.map { it.key to it.label }),
                RemoteClient.TabOption("sheet", "Xếp tờ in", listOf("none" to "Không xếp (chỉ ảnh cắt)") + IdPhoto.SHEETS.map { it.key to it.value.first }))))
    val allTabs: List<RemoteClient.TabSpec> get() = localTabs + serverTabs

    /** Mở hộp Công cụ: công cụ trên điện thoại luôn có; đã ghép nối thì hỏi thêm danh sách tab của máy chủ PC. */
    fun openTools() {
        showTools = true
        if (!remotePrefs.paired) {
            serverTabs = emptyList()
            toolsStatus = "Chưa ghép nối máy tính: chỉ có công cụ chạy trên điện thoại. Ghép nối ở menu ⋮ › Máy chủ trên máy tính để có thêm Hình mặt, Trang điểm, Thay áo…"
            return
        }
        toolsStatus = "Đang hỏi máy chủ…"
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { RemoteClient(remotePrefs.address, remotePrefs.token, connectTimeoutMs = 2500).ping() }
            }
            r.onSuccess { i ->
                serverTabs = i.tabs
                toolsStatus = if (i.tabs.isEmpty()) "Máy chủ này chưa có công cụ làm tay: hãy cập nhật Beauty HDR trên máy tính lên bản 0.30 trở lên." else ""
            }.onFailure { e ->
                serverTabs = emptyList()
                if ((e as? RemoteClient.RemoteError)?.kind == RemoteClient.Kind.UNAUTHORIZED) { remotePrefs.unpair(); syncRemote() }
                toolsStatus = "Không kết nối được máy chủ: ${e.message}"
            }
        }
    }

    /** Cắt ảnh thẻ theo cỡ chuẩn (IdPhoto, cổng từ PC); chọn tờ in thì thêm một bước tờ in (Hoàn tác để lấy lại ảnh cắt). */
    private suspend fun runLocalId(tab: RemoteClient.TabSpec, params: Map<String, Any?>, base: Bitmap, orig: Bitmap) {
        if (!aiReady) { message = "Model dò mặt chưa nạp xong, thử lại sau vài giây."; return }
        val size = IdPhoto.SIZES.firstOrNull { it.key == params["size"] } ?: IdPhoto.SIZES[1]
        val sheet = (params["sheet"] as? String)?.takeIf { it in IdPhoto.SHEETS }
        val t0 = System.currentTimeMillis()
        val out = withContext(Dispatchers.Default) {
            val m = ImageIo.toMat(base)
            try {
                val face = IdPhoto.pickFace(enhancer.faceDetector?.let { d -> runCatching { d.detect(m) }.getOrNull() }.orEmpty())
                    ?: return@withContext null
                val c = IdPhoto.crop(m, face, size)
                val photo = ImageIo.toBitmap(c.img)
                val sh = sheet?.let { k -> IdPhoto.makeSheet(c.img, k).let { (mat, n) -> ImageIo.toBitmap(mat).also { mat.release() } to n } }
                c.img.release()
                photo to sh
            } finally { m.release() }
        }
        if (out == null) { message = "Không thấy khuôn mặt trong ảnh để cắt ảnh thẻ."; return }
        val (photo, sh) = out
        val ms = System.currentTimeMillis() - t0
        results = (results + Result(photo, Report(Mode.MANUAL, 1.0, photo.width, photo.height, ms,
            listOf("Ảnh thẻ ${size.label}, 300 dpi (ước đầu từ khung mặt, tự đối chiếu quy định của nơi nộp)")), settings, preset)).let(::capHistory)
        if (sh != null) results = (results + Result(sh.first, Report(Mode.MANUAL, 1.0, sh.first.width, sh.first.height, ms,
            listOf("Tờ in ${IdPhoto.SHEETS.getValue(sheet!!).first}: ${sh.second} ảnh, có vạch cắt")), settings, preset)).let(::capHistory)
        message = "${tab.label}: xong" + (sh?.let { ", tờ in ${it.second} ảnh. Hoàn tác 1 bước để lấy lại ảnh cắt lẻ." } ?: ".")
    }

    /** Đen trắng, sepia, chỉnh tông (OldTone, cổng từ tab Khôi phục ảnh cũ PC 0.35); không cần dò mặt. */
    private suspend fun runLocalTone(tab: RemoteClient.TabSpec, params: Map<String, Any?>, base: Bitmap, orig: Bitmap) {
        val mode = params["color_mode"] as? String ?: "keep"
        val color = ((params["color"] as? Number)?.toDouble() ?: 0.0) / 100.0
        val tone = ((params["tone"] as? Number)?.toDouble() ?: 0.0) / 100.0
        val t0 = System.currentTimeMillis()
        val bmp = withContext(Dispatchers.Default) {
            val m = ImageIo.toMat(base)
            try {
                val out = OldTone.apply(m, mode, color, tone)
                if (out === m) null else ImageIo.toBitmap(out).also { out.release() }
            } finally { m.release() }
        }
        if (bmp == null) { message = "${tab.label}: không có gì thay đổi (chọn Đen trắng hoặc Sepia, hoặc kéo Chỉnh tông)."; return }
        val rep = Report(Mode.MANUAL, bmp.width.toDouble() / orig.width, bmp.width, bmp.height, System.currentTimeMillis() - t0,
            listOf("Đen trắng, sepia, chỉnh tông (trên điện thoại)"))
        results = (results + Result(bmp, rep, settings, preset)).let(::capHistory)
        message = "${tab.label}: đã áp dụng."
    }

    private suspend fun runLocalSkin(tab: RemoteClient.TabSpec, params: Map<String, Any?>, base: Bitmap, orig: Bitmap, t: CancelToken) {
        if (!aiReady) { message = "Model dò mặt chưa nạp xong, thử lại sau vài giây."; return }
        val amounts = Skin.SLIDERS.associateWith { ((params[it] as? Number)?.toDouble() ?: 0.0) / 100.0 }
        val notes = mutableListOf<String>()
        val t0 = System.currentTimeMillis()
        val bmp = withContext(Dispatchers.Default) {
            val m = ImageIo.toMat(base)
            try {
                val (out, n) = enhancer.localSkin(m, amounts, settings.maxFaces, notes, t::check)
                if (n == 0) null else ImageIo.toBitmap(out).also { if (out !== m) out.release() }
            } finally { m.release() }
        }
        if (bmp == null) { message = notes.firstOrNull() ?: "${tab.label}: không có gì thay đổi."; return }
        val rep = Report(Mode.MANUAL, bmp.width.toDouble() / orig.width, bmp.width, bmp.height, System.currentTimeMillis() - t0, notes)
        results = (results + Result(bmp, rep, settings, preset)).let(::capHistory)
        message = "${tab.label}: đã áp dụng."
    }

    /** Chạy một tab trên ảnh HIỆN TẠI (kết quả gần nhất hoặc ảnh gốc); kết quả thành một bước, Hoàn tác bỏ được. */
    fun runTab(tab: RemoteClient.TabSpec, params: Map<String, Any?>) {
        if (busy) return
        val base = current?.bitmap ?: original ?: return
        val orig = original ?: return
        token = CancelToken()
        val t = token
        busy = true; progress = "Đang gửi ảnh tới máy chủ…"
        job = viewModelScope.launch {
            try {
                if (tab.key == LOCAL_DA) { runLocalSkin(tab, params, base, orig, t); return@launch }
                if (tab.key == LOCAL_ID) { runLocalId(tab, params, base, orig); return@launch }
                if (tab.key == LOCAL_TONE) { runLocalTone(tab, params, base, orig); return@launch }
                val res = withContext(Dispatchers.IO) {
                    val bos = java.io.ByteArrayOutputStream()
                    base.compress(Bitmap.CompressFormat.JPEG, 95, bos)
                    RemoteClient(remotePrefs.address, remotePrefs.token).runTab(bos.toByteArray(), tab.key, params, cancel = t) { msg ->
                        viewModelScope.launch { progress = msg }
                    }
                }
                val touched = res.report["touched"] != false
                @Suppress("UNCHECKED_CAST")
                val skipped = (res.report["skipped"] as? List<Any?>)?.mapNotNull { it as? String } ?: emptyList()
                if (!touched) {
                    message = "${tab.label}: không có gì thay đổi." + if (skipped.isNotEmpty()) " " + skipped.joinToString("; ") else ""
                } else {
                    val bmp = BitmapFactory.decodeByteArray(res.jpeg, 0, res.jpeg.size)
                        ?: throw RemoteClient.RemoteError(RemoteClient.Kind.SERVER, "ảnh máy chủ trả về bị hỏng")
                    val notes = listOf("${tab.label} (máy chủ ${res.server.ifEmpty { remotePrefs.serverName }})") + skipped + res.notes
                    val rep = Report(Mode.MANUAL, bmp.width.toDouble() / orig.width, bmp.width, bmp.height, (res.seconds * 1000).toLong(), notes)
                    results = (results + Result(bmp, rep, settings, preset, remote = true)).let(::capHistory)
                    message = tab.label + ": đã áp dụng." + if (skipped.isNotEmpty()) " " + skipped.joinToString("; ") else ""
                }
            } catch (e: CancelledException) {
                message = "Đã huỷ."
            } catch (e: RemoteClient.RemoteError) {
                if (e.kind == RemoteClient.Kind.UNAUTHORIZED) { remotePrefs.unpair(); syncRemote() }
                message = "${tab.label}: ${e.message}"
            } catch (e: OutOfMemoryError) {
                message = "Không đủ bộ nhớ khi làm ${tab.label}."
            } catch (e: Exception) {
                message = "${tab.label}: lỗi ${e.message}"
            } finally {
                busy = false; progress = ""
            }
        }
    }

    // ----- API ngoài (như bản PC 0.16): khoá do người dùng nhập, ảnh gửi thẳng tới dịch vụ, hỏi đồng ý trước

    private val apiPrefs = ApiPrefs(app)
    var apiOn by mutableStateOf(apiPrefs.apiOn); private set
    var apiEngineId by mutableStateOf(apiPrefs.engine); private set
    /** Dịch vụ dùng được (đã có khoá; Replicate cần thêm model). */
    var apiEngines by mutableStateOf(ExternalApi.engines(apiPrefs.config())); private set
    val selectedEngine: ExternalApi.Engine? get() = apiEngines.firstOrNull { it.id == apiEngineId } ?: apiEngines.firstOrNull()
    val apiLabel: String get() = if (apiOn) selectedEngine?.label.orEmpty() else ""
    var askApiKeys by mutableStateOf(false)
    /** Dịch vụ đang chờ người dùng đồng ý gửi ảnh ra ngoài (hiện hộp đồng ý). */
    var askConsent by mutableStateOf<ExternalApi.Engine?>(null); private set
    /** Dịch vụ đã đồng ý "không hỏi lại" trong lần mở app này (không lưu xuống máy, như PC). */
    private val consented = mutableSetOf<String>()

    val source: Source get() = when { remoteOn -> Source.SERVER; apiOn -> Source.API; else -> Source.LOCAL }

    private fun updateApiOn(on: Boolean) { apiOn = on; apiPrefs.apiOn = on }

    fun chooseSource(s: Source) {
        when (s) {
            Source.LOCAL -> { updateApiOn(false); if (remoteOn) setRemote(false) }
            Source.SERVER -> { updateApiOn(false); if (!remoteOn) setRemote(true) }
            Source.API -> {
                if (remoteOn) setRemote(false)
                updateApiOn(true)
                if (apiEngines.isEmpty()) askApiKeys = true
            }
        }
    }

    fun chooseEngine(id: String) { apiEngineId = id; apiPrefs.engine = id }

    fun apiKeyMask(provider: String) = ApiPrefs.mask(apiPrefs.key(provider))
    val replicateModel: String get() = apiPrefs.replicateModel
    val cloudflareAccount: String get() = apiPrefs.cloudflareAccount
    val cloudflareModel: String get() = apiPrefs.cloudflareModel

    /** Lưu khoá: [key] null = giữ khoá cũ (chỉ đổi model), rỗng = xoá. */
    fun saveApiKey(provider: String, key: String?, model: String? = null, account: String? = null) {
        if (key != null) apiPrefs.setKey(provider, key)
        if (provider == ExternalApi.REPLICATE && model != null) apiPrefs.replicateModel = model
        if (provider == ExternalApi.CLOUDFLARE) { account?.let { apiPrefs.cloudflareAccount = it }; model?.let { apiPrefs.cloudflareModel = it } }
        apiEngines = ExternalApi.engines(apiPrefs.config())
        if (apiEngines.none { it.id == apiEngineId }) chooseEngine(apiEngines.firstOrNull()?.id.orEmpty())
        if (apiOn && apiEngines.isEmpty()) updateApiOn(false)
    }

    fun consentAnswer(agree: Boolean, remember: Boolean) {
        val e = askConsent ?: return
        askConsent = null
        if (!agree) { message = "Chưa gửi ảnh. Chọn Trên máy hoặc Máy chủ GPU nếu không muốn ảnh rời điện thoại."; return }
        if (remember) consented += e.id
        consentOnce = e.id
        run()
    }
    private var consentOnce: String? = null

    /** Gửi ảnh tới API ngoài: bỏ EXIF, thu nhỏ theo giới hạn dịch vụ, chờ kết quả. Ném ApiError để [run] tự xử lý trên máy. */
    private suspend fun processApi(src: Mat, s: Settings, p: Preset, t: CancelToken, e: ExternalApi.Engine): Result = withContext(Dispatchers.IO) {
        val orig = original ?: throw IllegalStateException("Chưa có ảnh")
        val plan = ExternalApi.plan(e.id, orig.width, orig.height, s.upscale)
        val (data, mime) = ImageIo.cleanForApi(orig, plan.width, plan.height, plan.maxBytes)
        val t0 = System.currentTimeMillis()
        val out = ExternalApi.run(e, apiPrefs.config(), data, mime, s.upscale, t, say = { msg -> viewModelScope.launch { progress = msg } })
        val bmp = ImageIo.decodeApiResult(out) ?: throw ExternalApi.ApiError("bad_output", "API trả về dữ liệu không phải ảnh")
        val lost = listOfNotNull("khử bóng da".takeIf { s.deshine > 0 }, "tông mẫu".takeIf { s.look != null && s.lookAmount > 0 },
            "đổi nền".takeIf { s.bgColor != null }, "khôi phục ảnh cũ".takeIf { s.restoring })
        val notes = listOf("Xử lý bằng ${e.label} (${e.price})",
            "Chưa kiểm giữ khuôn mặt trên điện thoại: so Trước/Sau, thấy mặt bị đổi thì dùng Trên máy hoặc Máy chủ GPU") +
            (if (lost.isEmpty()) emptyList() else listOf("Dịch vụ ngoài chỉ làm nét/phóng to: ${lost.joinToString(", ")} không áp dụng"))
        Result(bmp, Report(Mode.UPSCALE, bmp.width.toDouble() / orig.width, bmp.width, bmp.height, System.currentTimeMillis() - t0, notes), s, p)
    }

    // ----- xử lý cả thư mục qua máy chủ GPU

    var batch by mutableStateOf<BatchState?>(null); private set
    private var batchFolder: FolderIo? = null
    private var batchItems: List<FolderIo.Entry> = emptyList()

    /** Quét thư mục người dùng chọn, rồi chờ [confirmBatch] (hiện hộp đồng ý gửi cả thư mục tới máy chủ). */
    fun pickFolder(tree: Uri, name: String) {
        if (busy) return
        if (!remotePrefs.paired) { askPair = true; message = "Cần ghép nối máy chủ GPU trước khi xử lý thư mục."; return }
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val f = FolderIo(getApplication<Application>(), tree)
                    val items = f.images(); val done = f.existingOutputs()
                    Triple(f, items, items.count { RemoteBatch.outName(it.name) in done })
                }
            }
            r.onSuccess { (f, items, already) ->
                if (items.isEmpty()) { message = "Thư mục không có ảnh (JPG, PNG, WebP, HEIC…) ở ngay trong nó."; return@onSuccess }
                batchFolder = f; batchItems = items
                batch = BatchState(BatchState.Stage.CONFIRM, name, items.size, already)
            }.onFailure { message = "Không đọc được thư mục: ${it.message}" }
        }
    }

    fun confirmBatch() {
        val st = batch ?: return
        val f = batchFolder ?: return
        if (busy || st.stage != BatchState.Stage.CONFIRM) return
        val items = batchItems
        val s = settings.copy(faceStyles = activeSet.styles)
        val extra = RemoteClient.extraParams(s, FaceStyles.stylesJson(activeSet))
        val phone = if (phoneChoice == "auto") "auto" else phoneChoice
        val c = RemoteClient(remotePrefs.address, remotePrefs.token)
        val t = CancelToken(); token = t
        busy = true; progress = "Đang gửi thư mục tới máy chủ…"
        batch = st.copy(stage = BatchState.Stage.RUN, message = "Đang bắt đầu…")
        job = viewModelScope.launch {
            val done = withContext(Dispatchers.IO) { runCatching { f.existingOutputs() }.getOrDefault(emptySet()) }
            val sum = withContext(Dispatchers.IO) {
                RemoteBatch.run(c, items.map { e -> RemoteBatch.Item(e.name) { f.read(e) } }, level = "6", phone = phone, upscale = s.upscale,
                    maxSide = ImageIo.MAX_REMOTE_SIDE, extra = extra, exists = { it in done }, write = { n, b -> f.write(n, b) }, cancel = t) { i, total, msg ->
                    viewModelScope.launch { batch?.takeIf { it.stage == BatchState.Stage.RUN }?.let { batch = it.copy(index = i, message = msg); progress = msg } }
                }
            }
            if (sum.abortedKind == RemoteClient.Kind.UNAUTHORIZED) { remotePrefs.unpair(); syncRemote() } // máy tính đã huỷ ghép nối
            batch = BatchState(BatchState.Stage.DONE, st.folder, st.total, st.already, items.size,
                summary = sum.text() + ". Ảnh nằm trong thư mục ${FolderIo.OUT_DIR} bên trong thư mục đã chọn; ảnh gốc giữ nguyên." +
                    " Tông mẫu và Nâng màu cảnh chỉ có khi làm từng ảnh trên điện thoại.")
            busy = false; progress = ""
        }
    }

    fun closeBatch() { if (batch?.stage != BatchState.Stage.RUN) { batch = null; batchFolder = null; batchItems = emptyList() } }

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
        if (remotePrefs.enabled && remotePrefs.paired && !apiPrefs.apiOn) { levelAuto = false; level = Levels.REMOTE }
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
