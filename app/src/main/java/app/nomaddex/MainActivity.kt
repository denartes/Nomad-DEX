package app.nomaddex

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.trinadhthatakula.wadb.Wadb
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var connection: AdbPrivilegedConnection
    private lateinit var status: TextView
    private lateinit var start: Button
    private var state = StartupState()
    private var forcePairing = false
    private var discoveryStarted = false
    private var connectionAttemptRunning = false
    private var settingsOpenedForCurrentWait = false
    @Volatile private var shuttingDown = false
    private var progressAnimator: ObjectAnimator? = null
    @Volatile private var diagnosticStatus = "Wireless debugging has not connected yet."

    private val pollStartup = object : Runnable {
        override fun run() {
            when (state.stage) {
                StartupStage.WAITING_FOR_WIRELESS_DEBUGGING,
                StartupStage.WAITING_FOR_PAIRING_SERVICE,
                StartupStage.WAITING_FOR_PAIRING_CODE,
                StartupStage.CONNECTING -> evaluateStartup()
                else -> return
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoreState(savedInstanceState)
        connection = AdbPrivilegedConnection(this) { message ->
            diagnosticStatus = message
            runOnUiThread {
                if (shuttingDown || isFinishing || isDestroyed) return@runOnUiThread
                when {
                    message.startsWith("ADB shell connection ended") &&
                        state.stage == StartupStage.RUNNING -> {
                        connectionAttemptRunning = true
                        transition(StartupEvent.CONNECTION_LOST)
                        status.text = "Wireless debugging disconnected. Reconnecting and restoring the DeX desktop…"
                        scheduleStartupPoll()
                    }
                    message == "Wireless ADB shell reconnected." &&
                        state.stage == StartupStage.CONNECTING -> {
                        connectionAttemptRunning = false
                        handler.removeCallbacks(pollStartup)
                        startPrivilegedSession()
                    }
                    message.startsWith("ADB reconnect attempt 3 failed") &&
                        state.stage == StartupStage.CONNECTING -> {
                        connectionAttemptRunning = false
                        status.text = "Automatic reconnect failed. Checking Wireless debugging again…"
                        scheduleStartupPoll()
                    }
                }
                onDiscoveryUpdate()
            }
        }
        createContent()
        when (intent?.action) {
            PairingNotification.ACTION_PAIR -> handlePairingIntent(intent)
            PairingNotification.ACTION_RESUME -> {
                setIntent(Intent(this, MainActivity::class.java))
                if (state.stage == StartupStage.IDLE || state.stage == StartupStage.FAILED) beginStartup()
                else evaluateStartup()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::connection.isInitialized && state.stage in WAITING_STAGES) {
            evaluateStartup()
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != TROUBLESHOOTING_REQUEST || resultCode != RESULT_OK) return
        connection.refreshManualPorts()
        discoveryStarted = false
        if (state.stage in WAITING_STAGES) evaluateStartup()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (intent.action) {
            PairingNotification.ACTION_PAIR -> handlePairingIntent(intent)
            PairingNotification.ACTION_RESUME -> {
                setIntent(Intent(this, MainActivity::class.java))
                if (state.stage == StartupStage.IDLE || state.stage == StartupStage.FAILED) beginStartup()
                else evaluateStartup()
            }
        }
    }

    override fun onDestroy() {
        shuttingDown = true
        handler.removeCallbacksAndMessages(null)
        stopProgressAnimation()
        if (::connection.isInitialized) connection.close()
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_STAGE, state.stage.name)
        outState.putString(STATE_FAILED_STAGE, state.failedStage?.name)
        outState.putBoolean(STATE_FORCE_PAIRING, forcePairing)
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
            text = StartupStateMachine.progressMessage(state)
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
                when (state.stage) {
                    StartupStage.RUNNING -> stopSession()
                    StartupStage.IDLE, StartupStage.FAILED -> beginStartup()
                    else -> evaluateStartup()
                }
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

    private fun restoreState(savedState: Bundle?) {
        if (savedState == null) return
        val stage = savedState.getString(STATE_STAGE)
            ?.let { runCatching { StartupStage.valueOf(it) }.getOrNull() }
            ?: return
        val failedStage = savedState.getString(STATE_FAILED_STAGE)
            ?.let { runCatching { StartupStage.valueOf(it) }.getOrNull() }
        state = when (stage) {
            StartupStage.STOPPING -> StartupState(StartupStage.RUNNING)
            StartupStage.RUNNING -> StartupState(StartupStage.CONNECTING)
            StartupStage.PAIRING -> StartupStateMachine.transition(
                StartupState(stage),
                StartupEvent.PAIRING_FAILED
            )
            else -> StartupState(stage, failedStage)
        }
        forcePairing = savedState.getBoolean(STATE_FORCE_PAIRING)
    }

    private fun beginStartup() {
        forcePairing = false
        settingsOpenedForCurrentWait = false
        transition(StartupEvent.START)
        evaluateStartup()
    }

    private fun evaluateStartup() {
        if (!Wadb.isSupported()) {
            fail("Wireless debugging pairing requires Android 12 or later.")
            return
        }
        if (!hasLocalNetworkPermission()) {
            transition(StartupEvent.LOCAL_NETWORK_PERMISSION_REQUIRED)
            status.text = "Allow local network access so NomadDEX can discover Wireless debugging."
            requestPermissions(arrayOf(LOCAL_NETWORK_PERMISSION), LOCAL_NETWORK_REQUEST)
            return
        }
        if (!hasNotificationPermission()) {
            transition(StartupEvent.NOTIFICATION_PERMISSION_REQUIRED)
            status.text = "Allow notifications so NomadDEX can guide setup and receive the pairing code."
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST)
            return
        }
        if (!PairingNotification.notificationsEnabled(this)) {
            fail("Notifications are disabled. Enable NomadDEX and pairing notifications in Troubleshooting, then press Start DeX.")
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
            return
        }
        if (!wirelessDebuggingEnabled()) {
            connectionAttemptRunning = false
            if (state.stage != StartupStage.WAITING_FOR_WIRELESS_DEBUGGING) {
                transition(StartupEvent.WIRELESS_DEBUGGING_DISABLED)
                settingsOpenedForCurrentWait = false
            }
            if (!settingsOpenedForCurrentWait) {
                settingsOpenedForCurrentWait = true
                openDeveloperSettings()
            }
            scheduleStartupPoll()
            return
        }
        if (state.stage == StartupStage.WAITING_FOR_WIRELESS_DEBUGGING) {
            transition(StartupEvent.WIRELESS_DEBUGGING_ENABLED)
            settingsOpenedForCurrentWait = false
        }
        ensureDiscovery()
        when {
            needsPairing() -> {
                if (connection.pairingPort != null) {
                    if (state.stage != StartupStage.WAITING_FOR_PAIRING_CODE) {
                        transition(StartupEvent.PAIRING_SERVICE_FOUND)
                    }
                } else {
                    if (state.stage != StartupStage.WAITING_FOR_PAIRING_SERVICE) {
                        transition(StartupEvent.PAIRING_REQUIRED)
                        settingsOpenedForCurrentWait = false
                    }
                    if (!settingsOpenedForCurrentWait) {
                        settingsOpenedForCurrentWait = true
                        openDeveloperSettings()
                    }
                }
                scheduleStartupPoll()
            }
            connection.connectionPort == null -> {
                transitionToConnecting()
                scheduleStartupPoll()
            }
            else -> connectAndStart()
        }
    }

    private fun onDiscoveryUpdate() {
        if (state.stage == StartupStage.WAITING_FOR_PAIRING_SERVICE && connection.pairingPort != null) {
            transition(StartupEvent.PAIRING_SERVICE_FOUND)
        }
        if (needsPairing()) return
        if (connection.connectionPort != null && state.stage == StartupStage.CONNECTING) {
            connectAndStart()
        }
    }

    private fun ensureDiscovery() {
        if (discoveryStarted) return
        discoveryStarted = true
        connection.startDiscovery()
    }

    private fun needsPairing() = forcePairing || !connection.paired

    private fun transitionToConnecting() {
        if (state.stage != StartupStage.CONNECTING) transition(StartupEvent.CONNECTING_STARTED)
    }

    private fun connectAndStart() {
        if (connectionAttemptRunning || state.stage == StartupStage.RUNNING) return
        if (!wirelessDebuggingEnabled()) {
            evaluateStartup()
            return
        }
        connectionAttemptRunning = true
        val attemptedPort = connection.connectionPort
        handler.removeCallbacks(pollStartup)
        transitionToConnecting()
        connection.connectAsync { connected ->
            runOnUiThread {
                connectionAttemptRunning = false
                connected.onFailure {
                    diagnosticStatus = it.message ?: "Wireless debugging connection failed."
                    if (!wirelessDebuggingEnabled()) {
                        transition(StartupEvent.WIRELESS_DEBUGGING_DISABLED)
                        settingsOpenedForCurrentWait = true
                        openDeveloperSettings()
                        scheduleStartupPoll()
                        return@onFailure
                    }
                    if (connection.connectionPort != null && connection.connectionPort != attemptedPort) {
                        transition(StartupEvent.CONNECTING_STARTED)
                        scheduleStartupPoll()
                        return@onFailure
                    }
                    forcePairing = true
                    transition(StartupEvent.CONNECTION_FAILED)
                    status.text = "Wireless debugging connection failed. Your saved pairing may have been revoked; reopen the pairing dialog and enter its latest code in the notification."
                    settingsOpenedForCurrentWait = true
                    openDeveloperSettings()
                    scheduleStartupPoll()
                }.onSuccess {
                    transition(StartupEvent.SHELL_CONNECTED)
                    startPrivilegedSession()
                }
            }
        }
    }

    private fun startPrivilegedSession() {
        transition(StartupEvent.SERVICE_STARTING)
        worker.execute {
            val desktop = connection.startSession()
            runOnUiThread {
                desktop.onFailure {
                    fail("DeX activation failed: ${it.message}. Check Samsung DeX is available and retry.")
                }.onSuccess {
                    transition(StartupEvent.SERVICE_STARTED)
                    startDesktopStream(it)
                }
            }
        }
    }

    private fun startDesktopStream(desktop: AdbPrivilegedConnection.DesktopSession) {
        transition(StartupEvent.STREAM_STARTED)
        worker.execute {
            val result = connection.startStream()
            runOnUiThread {
                result.onFailure {
                    fail("Desktop streaming failed: ${it.message}. Keep Wireless debugging enabled and retry.")
                }.onSuccess { remote ->
                    transition(StartupEvent.SESSION_STARTED)
                    PairingNotification.cancel(this)
                    start.text = getString(R.string.stop_dex)
                    start.isEnabled = true
                    startActivity(
                        Intent(this, ViewerActivity::class.java)
                            .putExtra(EXTRA_DISPLAY_ID, desktop.displayId)
                            .putExtra(EXTRA_DISPLAY_WIDTH, remote.width)
                            .putExtra(EXTRA_DISPLAY_HEIGHT, remote.height)
                            .putExtra(EXTRA_STREAM_PORT, remote.port)
                            .putExtra(EXTRA_STREAM_TOKEN, remote.token)
                    )
                }
            }
        }
    }

    private fun handlePairingIntent(intent: Intent?) {
        if (intent?.action != PairingNotification.ACTION_PAIR) return
        val code = PairingNotification.readCode(intent)
        setIntent(Intent(this, MainActivity::class.java))
        PairingNotification.cancel(this)
        if (code == null || code.length != 6 || code.any { it !in '0'..'9' }) {
            diagnosticStatus = "Pairing code expired or was not six digits."
            if (connection.pairingPort != null) PairingNotification.show(this, StartupStage.WAITING_FOR_PAIRING_CODE)
            status.text = "That pairing code expired or was invalid. Open the pairing dialog for a new code."
            return
        }
        if (!hasLocalNetworkPermission() || !hasNotificationPermission()) {
            status.text = "Grant the requested permissions, then reply to the pairing notification with the current code."
            PairingNotification.show(this, StartupStage.WAITING_FOR_PAIRING_SERVICE, includePairingInput = false)
            return
        }
        if (!wirelessDebuggingEnabled()) {
            transition(StartupEvent.WIRELESS_DEBUGGING_DISABLED)
            settingsOpenedForCurrentWait = true
            PairingNotification.show(this, state.stage, includePairingInput = false)
            status.text = "Wireless debugging is off. Enable it in Android Settings; NomadDEX will resume setup automatically."
            openDeveloperSettings()
            scheduleStartupPoll()
            return
        }
        if (state.stage == StartupStage.IDLE) {
            transition(StartupEvent.START)
            transition(StartupEvent.PAIRING_REQUIRED)
        }
        transition(StartupEvent.PAIRING_CODE_SUBMITTED)
        ensureDiscovery()
        val replaceExistingIdentity = forcePairing
        forcePairing = false
        connection.pair(code, replaceExistingIdentity = replaceExistingIdentity) { result ->
            runOnUiThread {
                result.onFailure {
                    diagnosticStatus = it.message ?: "Pairing failed."
                    transition(StartupEvent.PAIRING_FAILED)
                    val pairingPortAvailable = connection.pairingPort != null
                    if (pairingPortAvailable) {
                        transition(StartupEvent.PAIRING_SERVICE_FOUND)
                    }
                    PairingNotification.show(
                        this,
                        state.stage,
                        includePairingInput = pairingPortAvailable
                    )
                    status.text = "Pairing failed or the code expired. Keep Android's pairing dialog open and enter its latest code in the notification."
                }.onSuccess {
                    forcePairing = false
                    PairingNotification.cancel(this)
                    transition(StartupEvent.PAIRING_SUCCEEDED)
                    status.text = "Paired. Continuing the Start DeX request…"
                    waitForConnectionPort()
                }
            }
        }
    }

    private fun waitForConnectionPort() {
        if (!wirelessDebuggingEnabled()) {
            transition(StartupEvent.WIRELESS_DEBUGGING_DISABLED)
            openDeveloperSettings()
            scheduleStartupPoll()
            return
        }
        ensureDiscovery()
        if (connection.connectionPort != null) {
            connectAndStart()
        } else {
            transitionToConnecting()
            scheduleStartupPoll()
        }
    }

    private fun stopSession() {
        transition(StartupEvent.STOP_REQUESTED)
        worker.execute {
            val result = connection.stopSession()
            runOnUiThread {
                result.onSuccess {
                    PairingNotification.cancel(this)
                    transition(StartupEvent.STOP_SUCCEEDED)
                }.onFailure {
                    diagnosticStatus = it.message ?: "Stopping DeX failed."
                    state = StartupState(StartupStage.RUNNING)
                    renderState()
                    status.text = "Could not stop DeX: ${it.message}. Check Wireless debugging, then press Stop DeX to retry."
                }
            }
        }
    }

    private fun fail(message: String) {
        diagnosticStatus = message
        handler.removeCallbacks(pollStartup)
        transition(StartupEvent.FAILURE)
        status.text = "$message\n\nOpen Troubleshooting for recovery options."
        start.isEnabled = true
    }

    private fun transition(event: StartupEvent) {
        val previousStage = state.stage
        state = StartupStateMachine.transition(state, event)
        renderState()
        if (StartupStateMachine.shouldAlertPairingCodeNotification(previousStage, state.stage)) {
            PairingNotification.show(
                this,
                state.stage,
                includePairingInput = true,
                alertAgain = true
            )
            return
        }
        when (state.stage) {
            StartupStage.IDLE, StartupStage.RUNNING -> PairingNotification.cancel(this)
            StartupStage.WAITING_FOR_LOCAL_NETWORK_PERMISSION,
            StartupStage.WAITING_FOR_NOTIFICATION_PERMISSION,
            StartupStage.WAITING_FOR_WIRELESS_DEBUGGING,
            StartupStage.WAITING_FOR_PAIRING_SERVICE,
            StartupStage.WAITING_FOR_PAIRING_CODE,
            StartupStage.PAIRING,
            StartupStage.CONNECTING,
            StartupStage.STARTING_PRIVILEGED_SERVICE,
            StartupStage.STARTING_DESKTOP_STREAM,
            StartupStage.STOPPING,
            StartupStage.FAILED -> PairingNotification.show(this, state.stage)
            StartupStage.CHECKING_PREREQUISITES ->
                PairingNotification.show(this, state.stage, includePairingInput = false)
        }
    }

    private fun renderState() {
        if (!::status.isInitialized || !::start.isInitialized) return
        status.text = StartupStateMachine.progressMessage(state)
        start.text = getString(if (state.stage == StartupStage.RUNNING) R.string.stop_dex else R.string.start_dex)
        val processing = state.stage !in setOf(StartupStage.IDLE, StartupStage.RUNNING, StartupStage.FAILED)
        start.isEnabled = !processing
        if (processing) startProgressAnimation() else stopProgressAnimation()
    }

    private fun startProgressAnimation() {
        if (progressAnimator?.isRunning == true) return
        progressAnimator = ObjectAnimator.ofFloat(start, "alpha", 1f, 0.62f).apply {
            duration = 700
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stopProgressAnimation() {
        progressAnimator?.cancel()
        progressAnimator = null
        if (::start.isInitialized) start.alpha = 1f
    }

    private fun openDeveloperSettings() {
        runCatching {
            val settings = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            startActivity(if (settings.resolveActivity(packageManager) != null) settings else Intent(Settings.ACTION_SETTINGS))
        }.onFailure {
            diagnosticStatus = "Could not open Developer options: ${it.message}"
            status.text = "Open Settings → Developer options → Wireless debugging. The notification will continue waiting."
        }
    }

    private fun scheduleStartupPoll() {
        handler.removeCallbacks(pollStartup)
        handler.postDelayed(pollStartup, STARTUP_POLL_INTERVAL_MS)
    }

    private fun wirelessDebuggingEnabled(): Boolean {
        val setting = runCatching {
            Settings.Global.getString(contentResolver, WIRELESS_DEBUGGING_SETTING)
        }.getOrNull()
        return when (setting) {
            "1" -> true
            "0" -> false
            else -> connection.wirelessDebuggingAdvertised
        }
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
        when (requestCode) {
            LOCAL_NETWORK_REQUEST -> {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) evaluateStartup()
                else fail("Local network access is required. Allow it in app settings, then press Start DeX.")
            }
            NOTIFICATION_REQUEST -> {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) evaluateStartup()
                else fail("Notifications are required for pairing. Allow them in app settings, then press Start DeX.")
            }
        }
    }

    private fun openTroubleshooting() {
        startActivityForResult(
            Intent(this, TroubleshootingActivity::class.java)
                .putExtra(TroubleshootingActivity.EXTRA_STATUS, diagnosticStatus)
                .putExtra(TroubleshootingActivity.EXTRA_PAIRED, connection.paired)
                .putExtra(TroubleshootingActivity.EXTRA_PAIRING_PORT, connection.pairingPort ?: -1)
                .putExtra(TroubleshootingActivity.EXTRA_CONNECTION_PORT, connection.connectionPort ?: -1)
                .putExtra(TroubleshootingActivity.EXTRA_LOCAL_NETWORK_ALLOWED, hasLocalNetworkPermission())
                .putExtra(
                    TroubleshootingActivity.EXTRA_NOTIFICATIONS_ALLOWED,
                    hasNotificationPermission() && PairingNotification.notificationsEnabled(this)
                ),
            TROUBLESHOOTING_REQUEST
        )
    }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    private fun matchWidth() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    companion object {
        const val EXTRA_DISPLAY_ID = "app.nomaddex.DISPLAY_ID"
        const val EXTRA_DISPLAY_WIDTH = "app.nomaddex.DISPLAY_WIDTH"
        const val EXTRA_DISPLAY_HEIGHT = "app.nomaddex.DISPLAY_HEIGHT"
        const val EXTRA_STREAM_PORT = "app.nomaddex.STREAM_PORT"
        const val EXTRA_STREAM_TOKEN = "app.nomaddex.STREAM_TOKEN"
        private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val LOCAL_NETWORK_REQUEST = 201
        private const val NOTIFICATION_REQUEST = 202
        private const val TROUBLESHOOTING_REQUEST = 203
        private const val WIRELESS_DEBUGGING_SETTING = "adb_wifi_enabled"
        private const val STARTUP_POLL_INTERVAL_MS = 1_000L
        private const val STATE_STAGE = "startup_stage"
        private const val STATE_FAILED_STAGE = "startup_failed_stage"
        private const val STATE_FORCE_PAIRING = "startup_force_pairing"
        private val WAITING_STAGES = setOf(
            StartupStage.WAITING_FOR_LOCAL_NETWORK_PERMISSION,
            StartupStage.WAITING_FOR_NOTIFICATION_PERMISSION,
            StartupStage.WAITING_FOR_WIRELESS_DEBUGGING,
            StartupStage.WAITING_FOR_PAIRING_SERVICE,
            StartupStage.WAITING_FOR_PAIRING_CODE,
            StartupStage.PAIRING,
            StartupStage.CONNECTING,
            StartupStage.STARTING_PRIVILEGED_SERVICE,
            StartupStage.STARTING_DESKTOP_STREAM
        )
    }
}
