package app.nomaddex

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.trinadhthatakula.wadb.Wadb
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var connection: AdbPrivilegedConnection
    private lateinit var status: TextView
    private lateinit var pairCode: EditText
    private lateinit var pairingPortLabel: TextView
    private lateinit var connectionPortLabel: TextView
    private lateinit var displays: TextView
    private lateinit var pairButton: Button
    private lateinit var start: Button
    private lateinit var stop: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        connection = AdbPrivilegedConnection(this) { message ->
            showStatus(message)
            refreshPorts()
        }
        createContent()
        requestLocalNetworkPermissionIfNeeded()
        updatePairingStatus()
    }

    override fun onResume() {
        super.onResume()
        updatePairingStatus()
        if (::connection.isInitialized) connection.connectAsync()
    }

    override fun onDestroy() {
        if (::connection.isInitialized) connection.close()
        worker.shutdown()
        super.onDestroy()
    }

    private fun createContent() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24.dp, 24.dp, 24.dp, 24.dp)
            setBackgroundColor(Color.rgb(16, 19, 26))
        }
        content.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 30f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }, matchWidth())

        status = label()
        content.addView(status, matchWidth())
        content.addView(button("Open Wireless debugging settings") { openWirelessDebuggingSettings() }, matchWidth())
        pairingPortLabel = label()
        content.addView(pairingPortLabel, matchWidth())
        content.addView(TextView(this).apply {
            text = "Keep “Pair device with pairing code” open. Enter the code shown there:"
            setTextColor(Color.LTGRAY)
            textSize = 14f
        }, matchWidth())
        pairCode = EditText(this).apply {
            hint = "6-digit pairing code"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(6))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        content.addView(pairCode, matchWidth())
        pairButton = button("Pair this device") { pairDevice() }
        content.addView(pairButton, matchWidth())

        connectionPortLabel = label()
        content.addView(connectionPortLabel, matchWidth())
        start = button(getString(R.string.start_dex)) { startSession() }
        stop = button(getString(R.string.stop_dex)) { stopSession() }
        content.addView(start, matchWidth())
        content.addView(stop, matchWidth())

        displays = label()
        content.addView(displays, matchWidth())
        setContentView(ScrollView(this).apply { addView(content) })
        updateButtons(active = false)
    }

    private fun pairDevice() {
        val code = pairCode.text.toString().trim()
        if (code.length != 6 || code.any { !it.isDigit() }) {
            showStatus("Enter the six-digit code shown in Android Wireless debugging.")
            return
        }
        if (connection.pairingPort == null) {
            showStatus("Pairing port not found. Open the Android pairing-code dialog and try again.")
            return
        }
        pairButton.isEnabled = false
        showStatus("Pairing this app with Android Wireless debugging…")
        connection.pair(code) { result ->
            runOnUiThread {
                pairButton.isEnabled = true
                result.onSuccess {
                    pairCode.text.clear()
                    showStatus("Paired. Waiting for the Wireless debugging connection service…")
                    updatePairingStatus()
                    connection.connectAsync { connected ->
                        connected.onSuccess { showStatus("Wireless ADB shell connected (UID 2000).") }
                        connected.onFailure { showStatus("Paired, but could not connect: ${it.message}") }
                    }
                }.onFailure {
                    showStatus("Pairing failed: ${it.message ?: "check the code and pairing port"}")
                }
            }
        }
    }

    private fun startSession() {
        if (!connection.paired) {
            showStatus("Complete the wireless debugging pairing setup first.")
            return
        }
        start.isEnabled = false
        showStatus("Connecting to the authorised Android shell…")
        connection.connectAsync { connected ->
            connected.onFailure {
                runOnUiThread {
                    showStatus("ADB connection failed: ${it.message}")
                    start.isEnabled = true
                }
            }.onSuccess {
                worker.execute {
                    val result = connection.startSession()
                    val stream = result.mapCatching { connection.startStream().getOrThrow() }
                    runOnUiThread {
                        stream.onSuccess { remote ->
                            val desktop = result.getOrThrow()
                            displays.text = "DeX desktop display ${desktop.displayId} · ${desktop.width} × ${desktop.height}"
                            showStatus("Samsung DeX session is active.")
                            updateButtons(active = true)
                            startActivity(
                                Intent(this, ViewerActivity::class.java)
                                    .putExtra(EXTRA_DISPLAY_ID, desktop.displayId)
                                    .putExtra(EXTRA_DISPLAY_WIDTH, remote.width)
                                    .putExtra(EXTRA_DISPLAY_HEIGHT, remote.height)
                                    .putExtra(EXTRA_STREAM_PORT, remote.port)
                                    .putExtra(EXTRA_STREAM_TOKEN, remote.token)
                            )
                        }.onFailure {
                            showStatus("DeX started, but the viewer could not start: ${it.message}")
                            updateButtons(active = true)
                        }
                    }
                }
            }
        }
    }

    private fun stopSession() {
        stop.isEnabled = false
        worker.execute {
            val result = connection.stopSession()
            runOnUiThread {
                result.onSuccess {
                    displays.text = ""
                    showStatus("DeX session stopped.")
                    updateButtons(active = false)
                }.onFailure {
                    showStatus("Could not stop DeX: ${it.message}")
                    updateButtons(active = true)
                }
            }
        }
    }

    private fun updatePairingStatus() {
        if (!::connection.isInitialized) return
        refreshPorts()
        pairButton.isEnabled = Wadb.isSupported()
        if (!Wadb.isSupported()) {
            showStatus("Integrated wireless ADB requires Android 12 or later.")
            start.isEnabled = false
            return
        }
        if (connection.paired) {
            showStatus("This installation is paired with Wireless debugging.")
            connection.connectAsync()
        } else {
            showStatus("Pair NomadDEX once using Android Wireless debugging. No companion app is needed.")
        }
    }

    private fun refreshPorts() {
        if (!::connection.isInitialized || !::pairingPortLabel.isInitialized) return
        runOnUiThread {
            pairingPortLabel.text = connection.pairingPort?.let { "Pairing port: $it" }
                ?: "Pairing port: waiting for Android's pairing dialog…"
            connectionPortLabel.text = connection.connectionPort?.let { "ADB connection port: $it" }
                ?: "ADB connection port: waiting for Wireless debugging…"
        }
    }

    private fun openWirelessDebuggingSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        if (intent.resolveActivity(packageManager) == null) {
            showStatus("Open Settings → Developer options → Wireless debugging manually.")
            return
        }
        showStatus("Enable Wireless debugging, choose Pair device with pairing code, then enter its code here.")
        startActivity(intent)
    }

    private fun requestLocalNetworkPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf("android.permission.ACCESS_LOCAL_NETWORK"), LOCAL_NETWORK_REQUEST)
        } else {
            connection.startDiscovery()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCAL_NETWORK_REQUEST) {
            if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                connection.startDiscovery()
            } else {
                showStatus("Allow local network access so NomadDEX can discover Wireless debugging.")
            }
        }
    }

    private fun label() = TextView(this).apply {
        textSize = 14f
        setTextColor(Color.LTGRAY)
        gravity = Gravity.CENTER
        setPadding(0, 12.dp, 0, 12.dp)
    }

    private fun button(title: String, action: () -> Unit) = Button(this).apply {
        text = title
        setOnClickListener { action() }
    }

    private fun updateButtons(active: Boolean) {
        start.isEnabled = !active
        stop.isEnabled = active
    }

    private fun showStatus(message: String) {
        if (!::status.isInitialized) return
        runOnUiThread { status.text = message }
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
        const val EXTRA_STREAM_PORT = "app.nomaddex.STREAM_PORT"
        const val EXTRA_STREAM_TOKEN = "app.nomaddex.STREAM_TOKEN"
        private const val LOCAL_NETWORK_REQUEST = 201
    }
}
