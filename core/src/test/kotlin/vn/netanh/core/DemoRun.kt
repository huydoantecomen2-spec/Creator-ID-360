package vn.netanh.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import org.opencv.imgcodecs.Imgcodecs
import java.io.File

/** Chạy demo: ./gradlew -PcoreOnly :core:test --tests '*DemoRun*' -Ddemo.in=thu_muc -Ddemo.out=thu_muc */
class DemoRun {
    @Test fun run() {
        val inDir = System.getProperty("demo.in") ?: System.getenv("DEMO_IN")
        val outDir = System.getProperty("demo.out") ?: System.getenv("DEMO_OUT")
        assumeTrue(inDir != null && outDir != null)
        nu.pattern.OpenCV.loadLocally()
        val models = File("../app/src/main/assets/models")
        val e = Enhancer(superRes = OrtSuperRes(File(models, "realesr_compact_dn50.onnx").readBytes()),
            superResStrong = OrtSuperRes(File(models, "realesr_compact_dn100.onnx").readBytes()),
            faceDetector = FaceDetector(File(models, "retinaface_mnet025.onnx").readBytes()))
        val aiModes = Mode.entries.filter { it.needsAi && e.available(it) }.toSet()
        val lines = mutableListOf<String>()
        File(inDir!!).listFiles()!!.filter { it.extension in setOf("png", "jpg") }.sortedBy { it.name }.forEach { f ->
            val img = Imgcodecs.imread(f.path)
            val a = analyze(img, e.faceDetector?.detect(img))
            val rec = recommend(a, aiModes = aiModes)
            val (out, rep) = e.process(img, rec.settings.copy(upscale = 1))
            Imgcodecs.imwrite(File(outDir!!, f.nameWithoutExtension + ".png").path, out)
            lines += listOf(f.nameWithoutExtension, a.summary(), rec.preset.label, rep.summary(), rec.reasons.joinToString("; ")).joinToString("\t")
            println(lines.last())
        }
        File(outDir!!, "summary.tsv").writeText(lines.joinToString("\n"))
    }
}
