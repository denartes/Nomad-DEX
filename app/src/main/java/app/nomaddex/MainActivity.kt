package app.nomaddex

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var displays: TextView
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var open: Button

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) startSession()
            else showStatus("Shizuku permission was not granted.")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        createContent()
        showStatus(if (Shizuku.pingBinder()) "Shizuku connected" else getString(R.string.shizuku_missing))
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        worker.shutdown()
        super.onDestroy()
    }

    private fun createContent() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32.dp, 32.dp, 32.dp, 32.dp)
            setBackgroundColor(Color.rgb(16, 19, 26))
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 32f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }, matchWidth())
        status = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 20.dp, 0, 20.dp)
        }
        root.addView(status, matchWidth())
        start = button(getString(R.string.start_dex)) { startSession() }
        stop = button(getString(R.string.stop_dex)) { stopSession() }
        open = button(getString(R.string.open_desktop)) { openSession() }
        root.addView(start, matchWidth())
        root.addView(stop, matchWidth())
        root.addView(open, matchWidth())
        displays = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 24.dp, 0, 0)
        }
        root.addView(displays, matchWidth())
        setContentView(root)
        updateButtons(active = false)
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    private fun startSession() {
        if (!Shizuku.pingBinder()) {
            showStatus(getString(R.string.shizuku_missing))
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(REQUEST_CODE)
            showStatus("Approve the Shizuku permission request to continue.")
            return
        }
        updateButtons(active = false, busy = true)
        showStatus("Connecting to the privileged service…")
        try {
            PrivilegedConnection.bind(this) { remote ->
                worker.execute {
                    try {
                        val displayId = remote.startSession().toInt()
                        val displayList = remote.listDisplays()
                        val displayEntry = displayList.lineSequence()
                            .firstOrNull { it.startsWith("$displayId|") }
                        val dimensions = displayEntry?.substringAfterLast('|')
                            ?.split('x')
                            ?.mapNotNull(String::toIntOrNull)
                        mainHandler.post {
                            displays.text = displayList
                            showStatus("DeX active · desktop display $displayId")
                            updateButtons(true)
                            startActivity(
                                Intent(this, ViewerActivity::class.java)
                                    .putExtra(EXTRA_DISPLAY_ID, displayId)
                                    .putExtra(EXTRA_DISPLAY_WIDTH, dimensions?.getOrNull(0) ?: 0)
                                    .putExtra(EXTRA_DISPLAY_HEIGHT, dimensions?.getOrNull(1) ?: 0)
                            )
                        }
                    } catch (failure: Exception) {
                        mainHandler.post {
                            showStatus("Could not start DeX: ${failure.message ?: failure.javaClass.simpleName}")
                            updateButtons(false)
                        }
                    }
                }
            }
        } catch (failure: Exception) {
            showStatus("Could not connect Shizuku service: ${failure.message}")
            updateButtons(active = false)
        }
    }

    private fun openSession() = startSession()

    private fun stopSession() {
        val remote = PrivilegedConnection.service
        if (remote == null) {
            showStatus("No privileged DeX session is connected.")
            updateButtons(active = false)
            return
        }
        updateButtons(active = true, busy = true)
        showStatus("Stopping DeX…")
        worker.execute {
            try {
                remote.stopSession()
                mainHandler.post {
                    displays.text = ""
                    showStatus(getString(R.string.session_idle))
                    updateButtons(active = false)
                }
            } catch (failure: Exception) {
                mainHandler.post {
                    showStatus("Could not stop DeX: ${failure.message}")
                    updateButtons(active = true)
                }
            }
        }
    }

    private fun updateButtons(active: Boolean, busy: Boolean = false) {
        start.isEnabled = !active && !busy
        stop.isEnabled = active && !busy
        open.isEnabled = active && !busy
    }

    private fun showStatus(message: String) {
        if (::status.isInitialized) status.text = message
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_DISPLAY_ID = "app.nomaddex.DISPLAY_ID"
        const val EXTRA_DISPLAY_WIDTH = "app.nomaddex.DISPLAY_WIDTH"
        const val EXTRA_DISPLAY_HEIGHT = "app.nomaddex.DISPLAY_HEIGHT"
        private const val REQUEST_CODE = 1001
    }
}
