package vn.netanh.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import org.opencv.android.OpenCVLoader
import vn.netanh.app.ui.App
import vn.netanh.app.ui.EditorViewModel

class NetAnhApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (!OpenCVLoader.initLocal()) Log.e("NetAnh", "Không nạp được OpenCV")
    }
}

class MainActivity : ComponentActivity() {
    private val vm: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // giao diện nền xám đậm: chữ, biểu tượng thanh hệ thống luôn sáng; app vẽ tràn viền, bảng dưới tự chừa thanh điều hướng
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        val shared = if (savedInstanceState == null) sharedImage(intent) else null
        setContent { App(vm, shared) }
    }

    private fun sharedImage(i: Intent?): Uri? =
        if (i?.action == Intent.ACTION_SEND) IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java) else null
}
