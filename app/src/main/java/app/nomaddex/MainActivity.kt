package app.nomaddex

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.trinadhthatakula.wadb.Wadb
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var connection: AdbPrivilegedConnection
    private lateinit var status: TextView
    private lateinit var start: Button
    private var active = false
    private var pairingReplyHandled = false
    @Volatile private var diagnosticStatus = "Wireless debugging has not connected yet."

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pairingReplyHandled = savedInstanceState?.getBoolean(STATE_PAIRING_REPLY_HANDLED) ?: false
        connection = AdbPrivilegedConnection(this) { message -> diagnosticStatus = message }
        createContent()
        if (hasLocalNetworkPermission()) connection.startDiscovery()
        if (!pairingReplyHandled) handlePairingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (::connection.isInitialized && hasLocalNetworkPermission()) {
            connection.startDiscovery()
            if (connection.paired && !active) connection.connectAsync()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairingIntent(intent)
    }

    override fun onDestroy() {
        if (::connection.isInitialized) connection.close()
        worker.shutdown()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_PAIRING_REPLY_HANDLED, pairingReplyHandled)
        super.onSaveInstanceState(outState)
    }

    private fun createContent() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32.dp, 32.dp, 32.dp, 32.dp)
            setBackgroundColor(Color.rgb(16, 19, 26))
        }
        content.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 30f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }, matchWidth())

        status = TextView(this).apply {
            text = getString(R.string.ready_to_start)
            textSize = 16f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(8.dp, 24.dp, 8.dp, 24.dp)
        }
        content.addView(status, matchWidth())

        start = Button(this).apply {
            text = getString(R.string.start_dex)
            textSize = 18f
            setOnClickListener {
                if (active) stopSession() else checkPrerequisites()
            }
        }
        content.addView(start, matchWidth())

        content.addView(TextView(this).apply {
            text = getString(R.string.troubleshooting)
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(16.dp, 24.dp, 16.dp, 8.dp)
            isClickable = true
            isFocusable = true
            setOnClickListener { openTroubleshooting() }
        }, matchWidth())
        setContentView(content)
    }

    private fun checkPrerequisites() {
        if (!Wadb.isSupported()) {
            showStatus("Wireless debugging pairing requires Android 12 or later.")
            return
        }
        if (!hasLocalNetworkPermission()) {
            if (Build.VERSION.SDK_INT >= 37) {
                showStatus("Allow local network access so NomadDEX can find Wireless debugging.")
                requestPermissions(arrayOf(LOCAL_NETWORK_PERMISSION), LOCAL_NETWORK_REQUEST)
            } else {
                showStatus("Local network access is unavailable. Check your Android network settings.")
            }
            return
        }
        continueStart()
    }

    private fun continueStart() {
        connection.startDiscovery()
        if (connection.paired) {
            startPairedSession()
            return
        }
        if (!hasNotificationPermission()) {
            if (Build.VERSION.SDK_INT >= 33) {
                showStatus("Allow notifications so you can enter the Wireless debugging pairing code securely.")
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST)
            } else {
                showStatus("Enable notifications to pair NomadDEX using the interactive pairing prompt.")
            }
            return
        }
        if (!PairingNotification.notificationsEnabled(this)) {
            showStatus("Turn on NomadDEX notifications and the pairing notification in Troubleshooting, then press Start DeX.")
            return
        }
        beginPairingSetup()
    }

    private fun beginPairingSetup() {
        PairingNotification.show(this)
        showStatus(
            "In Developer options, enable Wireless debugging and choose “Pair device with pairing code.” " +
                "Enter the code in the NomadDEX notification."
        )
        val settings = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        try {
            if (settings.resolveActivity(packageManager) != null) {
                startActivity(settings)
            } else {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        } catch (_: Exception) {
            showStatus("Open Settings → Developer options → Wireless debugging, then enter its pairing code in the NomadDEX notification.")
        }
    }

    private fun handlePairingIntent(intent: Intent?) {
        if (intent?.action != PairingNotification.ACTION_PAIR) return
        val code = PairingNotification.readCode(intent)
        pairingReplyHandled = true
        setIntent(Intent(this, MainActivity::class.java))
        PairingNotification.cancel(this)
        if (code == null || code.length != 6 || code.any { it !in '0'..'9' }) {
            showStatus("Pairing code must contain the six digits shown by Android.")
            if (hasNotificationPermission()) PairingNotification.show(this)
            return
        }
        if (!hasLocalNetworkPermission()) {
            showStatus("Allow local network access, then tap Start DeX and reply to the pairing notification again.")
            if (hasNotificationPermission()) PairingNotification.show(this)
            return
        }
        start.isEnabled = false
        showStatus("Pairing with Wireless debugging…")
        connection.startDiscovery()
        connection.pair(code) { result ->
            runOnUiThread {
                result.onSuccess {
                    showStatus("Paired. Connecting and starting DeX…")
                    PairingNotification.cancel(this)
                    startPairedSession()
                }.onFailure {
                    start.isEnabled = true
                    diagnosticStatus = it.message ?: "Wireless debugging pairing failed."
                    showStatus("Couldn't pair. Keep the pairing dialog open, check the six-digit code, and reply again. See Troubleshooting for details.")
                    if (hasNotificationPermission()) PairingNotification.show(this)
                }
            }
        }
    }

    private fun startPairedSession() {
        start.isEnabled = false
        showStatus("Connecting to Wireless debugging…")
        connection.connectAsync { connected ->
            connected.onFailure {
                runOnUiThread {
                    start.isEnabled = true
                    diagnosticStatus = it.message ?: "Wireless debugging connection failed."
                    showStatus("Couldn't reconnect. Make sure Wireless debugging is on, then try again. See Troubleshooting for details.")
                }
            }.onSuccess {
                showStatus("Starting the privileged DeX service and discovering the desktop…")
                worker.execute {
                    val desktop = connection.startSession()
                    val stream = desktop.mapCatching { connection.startStream().getOrThrow() }
                    runOnUiThread {
                        stream.onSuccess { remote ->
                            active = true
                            start.text = getString(R.string.stop_dex)
                            start.isEnabled = true
                            showStatus("DeX is running. Press Stop DeX here after leaving the fullscreen viewer.")
                            startActivity(
                                Intent(this, ViewerActivity::class.java)
                                    .putExtra(EXTRA_DISPLAY_ID, desktop.getOrThrow().displayId)
                                    .putExtra(EXTRA_DISPLAY_WIDTH, remote.width)
                                    .putExtra(EXTRA_DISPLAY_HEIGHT, remote.height)
                                    .putExtra(EXTRA_STREAM_PORT, remote.port)
                                    .putExtra(EXTRA_STREAM_TOKEN, remote.token)
                            )
                        }.onFailure {
                            active = desktop.isSuccess
                            diagnosticStatus = it.message ?: "DeX activation or desktop streaming failed."
                            updateStartButton()
                            showStatus("Couldn't start DeX. Check Wireless debugging and Samsung DeX, then retry. See Troubleshooting for details.")
                        }
                    }
                }
            }
        }
    }

    private fun stopSession() {
        start.isEnabled = false
        showStatus("Stopping DeX…")
        worker.execute {
            val result = connection.stopSession()
            runOnUiThread {
                result.onSuccess {
                    active = false
                    PairingNotification.cancel(this)
                    showStatus("DeX stopped. Press Start DeX to begin another session.")
                }.onFailure {
                    diagnosticStatus = it.message ?: "Stopping the DeX session failed."
                    showStatus("Couldn't stop DeX. Check Wireless debugging, then retry. See Troubleshooting for details.")
                }
                updateStartButton()
            }
        }
    }

    private fun updateStartButton() {
        start.text = getString(if (active) R.string.stop_dex else R.string.start_dex)
        start.isEnabled = true
    }

    private fun openTroubleshooting() {
        startActivity(
            Intent(this, TroubleshootingActivity::class.java)
                .putExtra(TroubleshootingActivity.EXTRA_STATUS, diagnosticStatus)
                .putExtra(TroubleshootingActivity.EXTRA_PAIRED, connection.paired)
                .putExtra(TroubleshootingActivity.EXTRA_PAIRING_PORT, connection.pairingPort ?: -1)
                .putExtra(TroubleshootingActivity.EXTRA_CONNECTION_PORT, connection.connectionPort ?: -1)
                .putExtra(TroubleshootingActivity.EXTRA_LOCAL_NETWORK_ALLOWED, hasLocalNetworkPermission())
                .putExtra(
                    TroubleshootingActivity.EXTRA_NOTIFICATIONS_ALLOWED,
                    hasNotificationPermission() && PairingNotification.notificationsEnabled(this)
                )
        )
    }

    private fun hasLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT < 37 ||
            checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val request = when (requestCode) {
            LOCAL_NETWORK_REQUEST -> PermissionRequest.LOCAL_NETWORK
            NOTIFICATION_REQUEST -> PermissionRequest.NOTIFICATIONS
            else -> return
        }
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            showStatus(
                when (request) {
                    PermissionRequest.LOCAL_NETWORK ->
                        "Local network access is required. Allow it in Android app settings, then press Start DeX."
                    PermissionRequest.NOTIFICATIONS ->
                        "Notifications are needed for secure pairing. Allow them in Android app settings, then press Start DeX."
                }
            )
            return
        }
        if (request == PermissionRequest.LOCAL_NETWORK) connection.startDiscovery()
        continueStart()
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

    private enum class PermissionRequest { LOCAL_NETWORK, NOTIFICATIONS }

    companion object {
        const val EXTRA_DISPLAY_ID = "app.nomaddex.DISPLAY_ID"
        const val EXTRA_DISPLAY_WIDTH = "app.nomaddex.DISPLAY_WIDTH"
        const val EXTRA_DISPLAY_HEIGHT = "app.nomaddex.DISPLAY_HEIGHT"
        const val EXTRA_STREAM_PORT = "app.nomaddex.STREAM_PORT"
        const val EXTRA_STREAM_TOKEN = "app.nomaddex.STREAM_TOKEN"
        private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val LOCAL_NETWORK_REQUEST = 201
        private const val NOTIFICATION_REQUEST = 202
        private const val STATE_PAIRING_REPLY_HANDLED = "pairing_reply_handled"
    }
}
