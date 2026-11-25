package vn.netanh.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import org.opencv.imgcodecs.Imgcodecs
import java.io.File

/**
 * Chạy như trên điện thoại (preset Tự động, bộ lọc theo hãng, phóng Tự động), lưu kết quả để so trước/sau khi sửa:
 * ./gradlew -PcoreOnly :core:test --tests '*QualityDemo*' -Dq.in=thu_muc -Dq.out=thu_muc [-Dq.mode=QUICK|PORTRAIT]
 */
class QualityDemo {
    @Test fun run() {
        val inDir = System.getProperty("q.in") ?: System.getenv("Q_IN")
        val outDir = System.getProperty("q.out") ?: System.getenv("Q_OUT")
        assumeTrue(inDir != null && outDir != null)
        val force = (System.getProperty("q.mode") ?: System.getenv("Q_MODE"))?.let { Mode.valueOf(it) }
        nu.pattern.OpenCV.loadLocally()
        val models = File("../app/src/main/assets/models")
        val e = Enhancer(superRes = OrtSuperRes(File(models, "realesr_compact_dn50.onnx").readBytes()),
            superResStrong = OrtSuperRes(File(models, "realesr_compact_dn100.onnx").readBytes()),
            faceDetector = FaceDetector(File(models, "retinaface_mnet025.onnx").readBytes()))
        val aiModes = Mode.entries.filter { it.needsAi && e.available(it) }.toSet()
        File(inDir!!).listFiles()!!.filter { it.extension in setOf("png", "jpg") }.sortedBy { it.name }.forEach { f ->
            val img = Imgcodecs.imread(f.path)
            val a = analyze(img, e.faceDetector?.detect(img))
            val rec = recommend(a, base = Settings(phone = "huawei"), aiModes = aiModes)
            val s = if (force != null) rec.settings.copy(mode = force) else rec.settings
            val (out, rep) = e.process(img, s)
            Imgcodecs.imwrite(File(outDir!!, f.nameWithoutExtension + ".png").path, out)
            println("Q\t${f.name}\t${rec.preset.label}\t${rep.summary()}")
        }
    }
}
