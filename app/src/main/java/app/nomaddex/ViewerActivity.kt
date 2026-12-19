package app.nomaddex

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import java.util.concurrent.Executors

class ViewerActivity : Activity(), SurfaceHolder.Callback {
    private val worker = Executors.newSingleThreadExecutor()
    private var displayId = -1
    private var currentSurface: Surface? = null
    private var width = 0
    private var height = 0
    private var desktopWidth = 0
    private var desktopHeight = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        displayId = intent.getIntExtra(MainActivity.EXTRA_DISPLAY_ID, -1)
        desktopWidth = intent.getIntExtra(MainActivity.EXTRA_DISPLAY_WIDTH, 0)
        desktopHeight = intent.getIntExtra(MainActivity.EXTRA_DISPLAY_HEIGHT, 0)
        if (displayId <= 0 || desktopWidth <= 0 || desktopHeight <= 0) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val view = SurfaceView(this).apply { holder.setFixedSize(desktopWidth, desktopHeight) }
        view.holder.addCallback(this)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view)
        }
        setContentView(root)
        root.post {
            val scale = minOf(
                root.width.toFloat() / desktopWidth,
                root.height.toFloat() / desktopHeight
            )
            val viewWidth = (desktopWidth * scale).toInt()
            val viewHeight = (desktopHeight * scale).toInt()
            view.layoutParams = FrameLayout.LayoutParams(viewWidth, viewHeight, Gravity.CENTER)
        }
        hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        currentSurface = holder.surface
        connectSurface()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        this.width = width
        this.height = height
        currentSurface = holder.surface
        connectSurface()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        currentSurface = null
        worker.execute { runCatching { PrivilegedConnection.service?.stopMirroring() } }
    }

    override fun onDestroy() {
        worker.shutdown()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }

    private fun connectSurface() {
        val surface = currentSurface ?: return
        if (!surface.isValid || width <= 0 || height <= 0) return
        worker.execute {
            try {
                val remote = PrivilegedConnection.service ?: error("Privileged DeX service disconnected")
                remote.mirrorDisplay(displayId, surface, width, height)
            } catch (failure: Exception) {
                runOnUiThread { finish() }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }
}
