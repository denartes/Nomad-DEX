package com.denartes.nomad.dex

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
import java.util.UUID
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
    private var notifiedPairingEndpoint: AdbEndpoint? = null
    private var connectionAttemptRunning = false
    private var startupOperationRunning = false
    private var sessionId = "none"
    private var settingsOpenedForCurrentWait = false
    @Volatile private var activeDisplayId = -1
    @Volatile private var activeDisplayWidth = 0
    @Volatile private var activeDisplayHeight = 0
    @Volatile private var activeMouseBackend = MouseInputBackend.MOTION.wireValue
    @Volatile private var shuttingDown = false
    private var progressAnimator: ObjectAnimator? = null
    @Volatile private var diagnosticStatus = "Wireless debugging has not connected yet."
    @Volatile private var lastFailure: String? = null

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
        getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE).edit()
            .remove("experiment_non_focusable")
            .remove("experiment_touch_only_window")
            .remove("experiment_composition_diagnostics")
            .remove("experiment_uhid_mouse")
            .remove("experiment_uhid_auto")
            .apply()
        restoreState(savedInstanceState)
        connection = AdbPrivilegedConnection(this) { message ->
            diagnosticStatus = message
            runOnUiThread {
                if (shuttingDown || isFinishing || isDestroyed) return@runOnUiThread
                when {
                    message.startsWith("ADB shell connection ended") &&
                        state.stage == StartupStage.RUNNING -> {
                        transition(StartupEvent.CONNECTION_LOST)
                        connectionAttemptRunning = false
                        lastFailure = "Wireless ADB connection: $message"
                        fail("Wireless debugging disconnected. Press Start DeX to retry.")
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
        sessionDiagnostic("activity resumed")
        if (::connection.isInitialized && state.stage in WAITING_STAGES) {
            evaluateStartup()
        }
    }

    override fun onPause() {
        sessionDiagnostic("activity paused")
        super.onPause()
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == VIEWER_REQUEST) {
            sessionDiagnostic("viewer returned result=$resultCode")
            if (resultCode == ViewerActivity.RESULT_CONNECTION_FAILED && state.stage == StartupStage.RUNNING) {
                lastFailure = ViewerFailureDetails.forTroubleshooting(
                    data?.getStringExtra(ViewerFailureDetails.EXTRA_FAILURE)
                )
                sessionDiagnostic("viewer failure preserved: $lastFailure")
                transition(StartupEvent.STOP_REQUESTED)
                worker.execute {
                    val cleanup = connection.stopSession()
                    runOnUiThread {
                        if (shuttingDown || isFinishing || isDestroyed) return@runOnUiThread
                        if (cleanup.isSuccess) clearActiveDisplay()
                        sessionDiagnostic("viewer failure cleanup success=${cleanup.isSuccess}")
                        fail("$lastFailure Press Start DeX to retry.")
                    }
                }
            }
            return
        }
        if (requestCode == TROUBLESHOOTING_REQUEST && resultCode == RESULT_OK &&
            data?.getBooleanExtra(TroubleshootingActivity.EXTRA_CAPTURE_DISPLAY_SCREENSHOT, false) == true
        ) {
            captureDesktopScreenshot()
            return
        }
        if (requestCode != TROUBLESHOOTING_REQUEST || resultCode != RESULT_OK) return
        connection.refreshManualPorts()
        discoveryStarted = false
        if (data?.getBooleanExtra(TroubleshootingActivity.EXTRA_REPAIR, false) == true) {
            if (state.stage != StartupStage.IDLE && state.stage != StartupStage.FAILED) {
                android.widget.Toast.makeText(
                    this,
                    "Stop the current session or wait for startup to finish before pairing again.",
                    android.widget.Toast.LENGTH_LONG
                ).show()
                return
            }
            forcePairing = true
            settingsOpenedForCurrentWait = false
            transition(StartupEvent.START)
            evaluateStartup()
            return
        }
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
        sessionDiagnostic("activity destroyed changingConfigurations=$isChangingConfigurations")
        shuttingDown = true
        handler.removeCallbacksAndMessages(null)
        stopProgressAnimation()
        if (::connection.isInitialized) {
            val needsCleanup = startupOperationRunning || activeDisplayId > 0 ||
                state.stage == StartupStage.RUNNING || state.stage == StartupStage.STOPPING
            worker.execute {
                if (needsCleanup) {
                    val cleanup = connection.stopSession()
                    sessionDiagnostic("activity destruction cleanup success=${cleanup.isSuccess}")
                }
                connection.close()
            }
        }
        worker.shutdown()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_STAGE, state.stage.name)
        outState.putString(STATE_FAILED_STAGE, state.failedStage?.name)
        outState.putBoolean(STATE_FORCE_PAIRING, forcePairing)
        outState.putString(STATE_LAST_FAILURE, lastFailure)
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
            StartupStage.STOPPING, StartupStage.RUNNING,
            StartupStage.STARTING_PRIVILEGED_SERVICE, StartupStage.STARTING_DESKTOP_STREAM,
            StartupStage.CONNECTING -> StartupState(StartupStage.FAILED, stage)
            StartupStage.PAIRING -> StartupStateMachine.transition(
                StartupState(stage),
                StartupEvent.PAIRING_FAILED
            )
            else -> StartupState(stage, failedStage)
        }
        forcePairing = savedState.getBoolean(STATE_FORCE_PAIRING)
        lastFailure = savedState.getString(STATE_LAST_FAILURE)
    }

    private fun beginStartup() {
        if (state.stage != StartupStage.IDLE && state.stage != StartupStage.FAILED) {
            sessionDiagnostic("ignored duplicate startup request")
            return
        }
        sessionId = UUID.randomUUID().toString()
        sessionDiagnostic("startup requested by user or notification")
        settingsOpenedForCurrentWait = false
        transition(StartupEvent.START)
        evaluateStartup()
    }

    private fun evaluateStartup() {
        if (shuttingDown || !StartupStateMachine.canEvaluateStartup(state.stage, startupOperationRunning)) {
            sessionDiagnostic("startup evaluation ignored")
            return
        }
        if (!Wadb.isSupported()) {
            fail("Wireless debugging pairing requires Android 12 or later.")
            return
        }
        if (!hasLocalNetworkPermission()) {
            transition(StartupEvent.LOCAL_NETWORK_PERMISSION_REQUIRED)
            status.text = "Allow local network access so Nomad DEX can discover Wireless debugging."
            requestPermissions(arrayOf(LOCAL_NETWORK_PERMISSION), LOCAL_NETWORK_REQUEST)
            return
        }
        if (!hasNotificationPermission()) {
            transition(StartupEvent.NOTIFICATION_PERMISSION_REQUIRED)
            status.text = "Allow notifications so Nomad DEX can guide setup and receive the pairing code."
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST)
            return
        }
        if (!PairingNotification.notificationsEnabled(this)) {
            fail("Notifications are disabled. Enable Nomad DEX and pairing notifications in Troubleshooting, then press Start DeX.")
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
        if (state.stage == StartupStage.WAITING_FOR_PAIRING_CODE) {
            val endpoint = connection.pairingEndpoint
            if (endpoint == null && notifiedPairingEndpoint != null) {
                notifiedPairingEndpoint = null
                PairingNotification.show(this, StartupStage.WAITING_FOR_PAIRING_SERVICE, includePairingInput = false)
            } else if (endpoint != null && endpoint != notifiedPairingEndpoint) {
                notifiedPairingEndpoint = endpoint
                PairingNotification.show(
                    this,
                    StartupStage.WAITING_FOR_PAIRING_CODE,
                    includePairingInput = true,
                    alertAgain = true,
                    endpoint = endpoint
                )
            }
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

    private fun needsPairing() = forcePairing || !connection.pairingEvidence.canAttemptConnection

    private fun transitionToConnecting() {
        if (state.stage != StartupStage.CONNECTING) transition(StartupEvent.CONNECTING_STARTED)
    }

    private fun connectAndStart() {
        if (connectionAttemptRunning || shuttingDown ||
            !StartupStateMachine.canEvaluateStartup(state.stage, startupOperationRunning)
        ) return
        if (!wirelessDebuggingEnabled()) {
            evaluateStartup()
            return
        }
        connectionAttemptRunning = true
        startupOperationRunning = true
        sessionDiagnostic("starting connection and session operation")
        val attemptedPort = connection.connectionPort
        handler.removeCallbacks(pollStartup)
        transitionToConnecting()
        connection.connectAsync { connected ->
            runOnUiThread {
                connectionAttemptRunning = false
                if (shuttingDown || isFinishing || isDestroyed) return@runOnUiThread
                connected.onFailure {
                    startupOperationRunning = false
                    lastFailure = FailureDetails.describe("Wireless ADB connection (port $attemptedPort)", it)
                    fail("Wireless ADB connection failed. Press Start DeX to retry, or use Troubleshooting to pair again.")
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
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            val target = DesktopResolution.matchingLandscape(metrics.widthPixels, metrics.heightPixels)
            val desktop = connection.startSession(target.width, target.height)
            if (desktop.isFailure && !shuttingDown) {
                val cleanup = connection.stopSession()
                sessionDiagnostic("failed START cleanup success=${cleanup.isSuccess}")
            }
            runOnUiThread {
                if (shuttingDown || isFinishing || isDestroyed) return@runOnUiThread
                desktop.onFailure {
                    startupOperationRunning = false
                    fail("DeX activation failed: ${it.message}. Check Samsung DeX is available and retry.")
                }.onSuccess {
                    transition(StartupEvent.SERVICE_STARTED)
                    startDesktopStream(it)
                }
            }
        }
    }

    private fun startDesktopStream(desktop: AdbPrivilegedConnection.DesktopSession) {
        activeDisplayId = desktop.displayId
        activeDisplayWidth = desktop.width
        activeDisplayHeight = desktop.height
        transition(StartupEvent.STREAM_STARTED)
        worker.execute {
            val mouseBackend = MouseInputBackend.sessionDefault(
                getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE)
                    .getBoolean(PointerSettings.FORCE_MOTION_FALLBACK, false)
            )
            val result = connection.startStream(mouseBackend)
            if (result.isFailure && !shuttingDown) {
                val cleanup = connection.stopSession()
                sessionDiagnostic("failed STREAM cleanup success=${cleanup.isSuccess}")
                if (cleanup.isSuccess) clearActiveDisplay()
            }
            runOnUiThread {
                if (shuttingDown || isFinishing || isDestroyed) return@runOnUiThread
                result.onFailure {
                    startupOperationRunning = false
                    fail("Desktop streaming failed: ${it.message}. Keep Wireless debugging enabled and retry.")
                }.onSuccess { remote ->
                    startupOperationRunning = false
                    activeDisplayWidth = remote.width
                    activeDisplayHeight = remote.height
                    activeMouseBackend = remote.mouseBackend.wireValue
                    getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE).edit()
                        .putString(PointerSettings.ACTIVE_MOUSE_BACKEND, activeMouseBackend)
                        .apply()
                    transition(StartupEvent.SESSION_STARTED)
                    PairingNotification.cancel(this)
                    start.text = getString(R.string.stop_dex)
                    start.isEnabled = true
                    sessionDiagnostic("launching viewer display=${desktop.displayId} videoPort=${remote.port} inputPort=${remote.inputPort}")
                    startActivityForResult(
                        Intent(this, ViewerActivity::class.java)
                            .putExtra(EXTRA_DISPLAY_ID, desktop.displayId)
                            .putExtra(EXTRA_DISPLAY_WIDTH, remote.width)
                            .putExtra(EXTRA_DISPLAY_HEIGHT, remote.height)
                            .putExtra(EXTRA_STREAM_PORT, remote.port)
                            .putExtra(EXTRA_STREAM_TOKEN, remote.token)
                            .putExtra(EXTRA_STREAM_INPUT_PORT, remote.inputPort)
                            .putExtra(EXTRA_MOUSE_INPUT_BACKEND, remote.mouseBackend.wireValue)
                            .putExtra(EXTRA_SESSION_ID, sessionId),
                        VIEWER_REQUEST
                    )
                }
            }
        }
    }

    private fun handlePairingIntent(intent: Intent?) {
        if (intent?.action != PairingNotification.ACTION_PAIR) return
        val code = PairingNotification.readCode(intent)
        setIntent(Intent(this, MainActivity::class.java))
        if (!StartupStateMachine.canAcceptPairingCode(state.stage)) return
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
            status.text = "Wireless debugging is off. Enable it in Android Settings; Nomad DEX will resume setup automatically."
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
        connection.pair(code) { result ->
            runOnUiThread {
                result.onFailure {
                    lastFailure = FailureDetails.describe("Wireless ADB pairing", it, code)
                    fail("Wireless debugging pairing failed. Press Start DeX to retry with a new pairing code.")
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
        sessionDiagnostic("stop requested")
        transition(StartupEvent.STOP_REQUESTED)
        worker.execute {
            val result = connection.stopSession()
            runOnUiThread {
                result.onSuccess {
                    clearActiveDisplay()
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
        startupOperationRunning = false
        connectionAttemptRunning = false
        sessionDiagnostic("startup failed: $message")
        diagnosticStatus = message
        handler.removeCallbacks(pollStartup)
        transition(StartupEvent.FAILURE)
        status.text = "$message\n\nOpen Troubleshooting for recovery options."
        start.isEnabled = true
    }

    private fun transition(event: StartupEvent) {
        val previousStage = state.stage
        state = StartupStateMachine.transition(state, event)
        sessionDiagnostic("transition event=$event from=$previousStage to=${state.stage}")
        renderState()
        if (StartupStateMachine.shouldAlertPairingCodeNotification(previousStage, state.stage)) {
            val endpoint = connection.pairingEndpoint
            notifiedPairingEndpoint = endpoint
            PairingNotification.show(
                this,
                state.stage,
                includePairingInput = endpoint != null,
                alertAgain = true,
                endpoint = endpoint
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

    private fun sessionDiagnostic(message: String) {
        AdbDiagnostics.record(applicationContext, "Session id=$sessionId stage=${state.stage} $message")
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
                .putExtra(TroubleshootingActivity.EXTRA_LAST_FAILURE, lastFailure)
                .putExtra(TroubleshootingActivity.EXTRA_SESSION_STATUS, state.stage.name)
                .putExtra(TroubleshootingActivity.EXTRA_DISPLAY_ID, activeDisplayId)
                .putExtra(TroubleshootingActivity.EXTRA_DISPLAY_WIDTH, activeDisplayWidth)
                .putExtra(TroubleshootingActivity.EXTRA_DISPLAY_HEIGHT, activeDisplayHeight)
                .putExtra(TroubleshootingActivity.EXTRA_MOUSE_BACKEND, activeMouseBackend)
                .putExtra(TroubleshootingActivity.EXTRA_IDENTITY_PRESENT, connection.hasIdentity)
                .putExtra(TroubleshootingActivity.EXTRA_PAIRING_EVIDENCE, connection.pairingEvidence.name)
                .putExtra(TroubleshootingActivity.EXTRA_PAIRING_PORT, connection.pairingPort ?: -1)
                .putExtra(TroubleshootingActivity.EXTRA_CONNECTION_PORT, connection.connectionPort ?: -1)
                .putExtra(TroubleshootingActivity.EXTRA_LOCAL_NETWORK_ALLOWED, hasLocalNetworkPermission())
                .putExtra(
                    TroubleshootingActivity.EXTRA_NOTIFICATIONS_ALLOWED,
                    hasNotificationPermission() && PairingNotification.notificationsEnabled(this)
                )
                .putExtra(
                    TroubleshootingActivity.EXTRA_CAPTURE_AVAILABLE,
                    state.stage == StartupStage.RUNNING && activeDisplayId > 0
                ),
            TROUBLESHOOTING_REQUEST
        )
    }

    private fun clearActiveDisplay() {
        activeDisplayId = -1
        activeDisplayWidth = 0
        activeDisplayHeight = 0
        activeMouseBackend = MouseInputBackend.MOTION.wireValue
        getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE).edit()
            .putString(PointerSettings.ACTIVE_MOUSE_BACKEND, activeMouseBackend)
            .apply()
    }

    private fun captureDesktopScreenshot() {
        if (state.stage != StartupStage.RUNNING || activeDisplayId <= 0) {
            android.widget.Toast.makeText(this, R.string.capture_requires_active_session, android.widget.Toast.LENGTH_LONG)
                .show()
            return
        }
        val displayId = activeDisplayId
        AdbDiagnostics.record(this, "User requested source display screenshot display=$displayId")
        android.widget.Toast.makeText(this, R.string.capture_started, android.widget.Toast.LENGTH_SHORT).show()
        worker.execute {
            val result = connection.captureDesktopScreenshot(displayId)
            runOnUiThread {
                result.onSuccess { screenshot ->
                    getSharedPreferences(TroubleshootingActivity.CAPTURE_PREFERENCES, MODE_PRIVATE).edit()
                        .putString(TroubleshootingActivity.CAPTURE_FILE, screenshot.file.absolutePath)
                        .putInt(TroubleshootingActivity.CAPTURE_WIDTH, screenshot.width)
                        .putInt(TroubleshootingActivity.CAPTURE_HEIGHT, screenshot.height)
                        .putLong(TroubleshootingActivity.CAPTURE_BYTES, screenshot.bytes)
                        .putInt(TroubleshootingActivity.CAPTURE_DISPLAY_ID, displayId)
                        .putLong(TroubleshootingActivity.CAPTURED_AT, System.currentTimeMillis())
                        .apply()
                    android.widget.Toast.makeText(
                        this,
                        getString(R.string.capture_complete, screenshot.width, screenshot.height),
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }.onFailure {
                    android.widget.Toast.makeText(
                        this,
                        getString(R.string.capture_failed, it.message ?: it.javaClass.simpleName),
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    private fun matchWidth() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    companion object {
        const val EXTRA_DISPLAY_ID = "com.denartes.nomad.dex.DISPLAY_ID"
        const val EXTRA_DISPLAY_WIDTH = "com.denartes.nomad.dex.DISPLAY_WIDTH"
        const val EXTRA_DISPLAY_HEIGHT = "com.denartes.nomad.dex.DISPLAY_HEIGHT"
        const val EXTRA_STREAM_PORT = "com.denartes.nomad.dex.STREAM_PORT"
        const val EXTRA_STREAM_TOKEN = "com.denartes.nomad.dex.STREAM_TOKEN"
        const val EXTRA_STREAM_INPUT_PORT = "com.denartes.nomad.dex.STREAM_INPUT_PORT"
        const val EXTRA_MOUSE_INPUT_BACKEND = "com.denartes.nomad.dex.MOUSE_INPUT_BACKEND"
        const val EXTRA_SESSION_ID = "com.denartes.nomad.dex.SESSION_ID"
        private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val LOCAL_NETWORK_REQUEST = 201
        private const val NOTIFICATION_REQUEST = 202
        private const val TROUBLESHOOTING_REQUEST = 203
        private const val VIEWER_REQUEST = 204
        private const val WIRELESS_DEBUGGING_SETTING = "adb_wifi_enabled"
        private const val STARTUP_POLL_INTERVAL_MS = 1_000L
        private const val STATE_STAGE = "startup_stage"
        private const val STATE_FAILED_STAGE = "startup_failed_stage"
        private const val STATE_FORCE_PAIRING = "startup_force_pairing"
        private const val STATE_LAST_FAILURE = "startup_last_failure"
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
