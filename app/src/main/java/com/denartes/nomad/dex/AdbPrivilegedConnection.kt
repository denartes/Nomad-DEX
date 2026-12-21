package com.denartes.nomad.dex

import android.content.Context
import com.trinadhthatakula.wadb.Wadb
import com.trinadhthatakula.wadb.WadbSession
import com.trinadhthatakula.wadb.WadbTerminal
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class AdbPrivilegedConnection(
    context: Context,
    private val onStatus: (String) -> Unit
) : Closeable {
    private val appContext = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val requestIds = AtomicLong()
    private val closed = AtomicBoolean(false)
    private val pending = mutableMapOf<Long, CompletableFuture<String>>()
    private val requestLock = Any()
    @Volatile private var serviceReady = CompletableFuture<Unit>()
    @Volatile private var shellProcessExitCode: Int? = null
    @Volatile private var session: WadbSession? = null
    @Volatile private var terminal: WadbTerminal? = null
    @Volatile var pairingPort: Int? = null
        private set
    @Volatile var connectionPort: Int? = null
        private set
    @Volatile var wirelessDebuggingAdvertised = false
        private set
    @Volatile var pairingEndpoint: AdbEndpoint? = null
        private set
    @Volatile var connectionEndpoint: AdbEndpoint? = null
        private set
    @Volatile private var pairingServiceAdvertised = false
    @Volatile private var connectionServiceAdvertised = false
    @Volatile private var manualPairingPort: Int? = readManualPort(MANUAL_PAIRING_PORT)
    @Volatile private var manualConnectionPort: Int? = readManualPort(MANUAL_CONNECTION_PORT)
    private var pairingDiscovery: Closeable? = null
    private var connectionDiscovery: Closeable? = null
    private val discoveryGeneration = AtomicLong()

    private val pairingPreferences = appContext.getSharedPreferences(PAIRING_PREFERENCES, Context.MODE_PRIVATE)

    val pairingEvidence: PairingEvidence
        get() {
            val fingerprint = runCatching { identityFingerprint() }.getOrNull()
            return PairingEvidence.from(
                hasIdentity,
                fingerprint,
                pairingPreferences.getString(CONFIRMED_IDENTITY, null),
                pairingPreferences.getBoolean(PAIRING_FAILED, false)
            )
        }

    val hasIdentity: Boolean
        get() = runCatching { Wadb.isSupported() && Wadb.hasIdentity(IDENTITY) }.getOrDefault(false)

    private fun identityFingerprint(): String? {
        if (!Wadb.isSupported() || !Wadb.hasIdentity(IDENTITY)) return null
        val certificate = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            .getCertificate("wadb.$IDENTITY") ?: return null
        return Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded)
        )
    }

    fun startDiscovery() {
        if (closed.get()) return
        if (!Wadb.isSupported()) {
            onStatus("Wireless ADB pairing requires Android 12 or later.")
            return
        }
        manualPairingPort = readManualPort(MANUAL_PAIRING_PORT)
        manualConnectionPort = readManualPort(MANUAL_CONNECTION_PORT)
        val generation = discoveryGeneration.incrementAndGet()
        pairingPort = null
        connectionPort = null
        pairingEndpoint = null
        connectionEndpoint = null
        pairingServiceAdvertised = false
        connectionServiceAdvertised = false
        wirelessDebuggingAdvertised = false
        AdbDiagnostics.record(appContext, "mDNS discovery started generation=$generation; cleared previous endpoints")
        try {
            runCatching { pairingDiscovery?.close() }
            runCatching { connectionDiscovery?.close() }
            pairingDiscovery = Wadb.discoverPairingPort(
                appContext,
                {
                    if (generation != discoveryGeneration.get() || closed.get()) return@discoverPairingPort
                    pairingServiceAdvertised = it != null
                    wirelessDebuggingAdvertised = pairingServiceAdvertised || connectionServiceAdvertised
                    pairingEndpoint = AdbEndpoint.select(it, null, System.currentTimeMillis())
                    pairingPort = pairingEndpoint?.port
                    AdbDiagnostics.record(
                        appContext,
                        "mDNS pairing service ${if (it == null) "lost" else "resolved"} generation=$generation advertisedPort=$it selected=${pairingEndpoint?.port} manualFallback=${pairingEndpoint?.manualFallback}"
                    )
                    onStatus(if (pairingPort == null) "Pairing dialog is not currently advertising." else "Wireless debugging pairing endpoint discovered.")
                },
                {
                    if (generation == discoveryGeneration.get()) {
                        AdbDiagnostics.record(appContext, "mDNS pairing discovery failed generation=$generation: ${it.message}")
                        onStatus("Pairing-port discovery failed: ${it.message}")
                    }
                },
                {
                    if (generation == discoveryGeneration.get()) {
                        AdbDiagnostics.record(appContext, "mDNS pairing service unresolved generation=$generation: ${it.message}")
                        onStatus("Pairing service lookup: ${it.message}")
                    }
                }
            )
            connectionDiscovery = Wadb.discoverConnectionPort(
                appContext,
                {
                    if (generation != discoveryGeneration.get() || closed.get()) return@discoverConnectionPort
                    connectionServiceAdvertised = it != null
                    wirelessDebuggingAdvertised = pairingServiceAdvertised || connectionServiceAdvertised
                    connectionEndpoint = AdbEndpoint.select(it, manualConnectionPort, System.currentTimeMillis())
                    connectionPort = connectionEndpoint?.port
                    AdbDiagnostics.record(
                        appContext,
                        "mDNS connection service ${if (it == null) "lost" else "resolved"} generation=$generation advertisedPort=$it selected=${connectionEndpoint?.port} manualFallback=${connectionEndpoint?.manualFallback}"
                    )
                    onStatus(if (connectionPort == null) "Wireless debugging connection is unavailable." else "Wireless debugging connection endpoint discovered.")
                },
                {
                    if (generation == discoveryGeneration.get()) {
                        AdbDiagnostics.record(appContext, "mDNS connection discovery failed generation=$generation: ${it.message}")
                        onStatus("ADB connection discovery failed: ${it.message}")
                    }
                },
                {
                    if (generation == discoveryGeneration.get()) {
                        AdbDiagnostics.record(appContext, "mDNS connection service unresolved generation=$generation: ${it.message}")
                        onStatus("ADB service lookup: ${it.message}")
                    }
                }
            )
        } catch (failure: Exception) {
            AdbDiagnostics.record(appContext, "mDNS discovery start failed generation=$generation: ${failure.message}")
            onStatus("Could not start wireless debugging discovery: ${failure.message}")
        }
    }

    fun refreshManualPorts() {
        manualPairingPort = readManualPort(MANUAL_PAIRING_PORT)
        manualConnectionPort = readManualPort(MANUAL_CONNECTION_PORT)
        pairingPort = null
        connectionPort = null
        pairingEndpoint = null
        connectionEndpoint = null
    }

    fun pair(code: String, onComplete: (Result<Unit>) -> Unit) =
        pair(code, pairingEndpoint, onComplete)

    fun pair(
        code: String,
        endpoint: AdbEndpoint?,
        onComplete: (Result<Unit>) -> Unit
    ) {
        if (closed.get()) {
            onComplete(Result.failure(IllegalStateException("Nomad DEX's ADB connection is closed.")))
            return
        }
        if (!Wadb.isSupported()) {
            onComplete(Result.failure(IllegalStateException("Wireless ADB requires Android 12 or later.")))
            return
        }
        worker.execute {
            val result = runCatching {
                val selectedEndpoint = endpoint
                    ?: error("No advertised pairing endpoint was attached to this code prompt. Keep Android's pairing dialog open and retry.")
                check(!selectedEndpoint.manualFallback) {
                    "Pairing service was not discovered. A troubleshooting port cannot be used for interactive pairing."
                }
                AdbDiagnostics.record(
                    appContext,
                    "pairing exchange starting endpoint=127.0.0.1:${selectedEndpoint.port} discoveredAt=${selectedEndpoint.discoveredAtMillis}"
                )
                val previousFingerprint = identityFingerprint()
                check(pairingPreferences.edit().remove(CONFIRMED_IDENTITY)
                    .putBoolean(PAIRING_FAILED, true).commit()) {
                    "Could not save pairing progress."
                }
                val pairing = Wadb.pair(selectedEndpoint.port, code, IDENTITY, "Nomad DEX")
                check(pairing.deviceGuid.isNotBlank()) { "Pairing returned no device identity." }
                val fingerprint = identityFingerprint()
                    ?: error("Pairing completed, but its local identity could not be verified.")
                check(previousFingerprint == null || previousFingerprint == fingerprint) {
                    "The local ADB identity changed during pairing. Pair again."
                }
                check(pairingPreferences.edit().putString(CONFIRMED_IDENTITY, fingerprint)
                    .putBoolean(PAIRING_FAILED, false).commit()) {
                    "Could not save confirmed pairing."
                }
                AdbDiagnostics.record(
                    appContext,
                    "pairing protocol confirmed endpoint=127.0.0.1:${selectedEndpoint.port} deviceGuid=${pairing.deviceGuid}"
                )
                Unit
            }
            result.exceptionOrNull()?.let {
                AdbDiagnostics.record(appContext, "pairing protocol failed: ${FailureDetails.describe("Pairing", it, code)}")
            }
            onComplete(result)
        }
    }

    fun connectAsync(endpoint: AdbEndpoint? = connectionEndpoint, onComplete: ((Result<Unit>) -> Unit)? = null) {
        if (closed.get()) {
            onComplete?.invoke(Result.failure(IllegalStateException("Nomad DEX's ADB connection is closed.")))
            return
        }
        if (!hasIdentity) {
            onComplete?.invoke(Result.failure(IllegalStateException("Pair Nomad DEX in Wireless debugging first.")))
            return
        }
        val selectedEndpoint = endpoint
        if (selectedEndpoint == null) {
            onComplete?.invoke(Result.failure(IllegalStateException("No current ADB connection endpoint is available.")))
            return
        }
        worker.execute {
            val result = runCatching {
                ensureConnected(selectedEndpoint)
            }
            result.exceptionOrNull()?.let {
                AdbDiagnostics.record(
                    appContext,
                    "ADB connection failed endpoint=127.0.0.1:${selectedEndpoint.port}: ${FailureDetails.describe("TLS/ADB connection", it)}"
                )
            }
            onComplete?.invoke(result)
        }
    }

    fun startSession(width: Int, height: Int): Result<DesktopSession> = runCatching {
        require(width > 0 && height > 0)
        val response = request("START:$width:$height", 90)
        val values = response.split('|')
        check(values.size == 3) { "Invalid privileged service response." }
        DesktopSession(values[0].toInt(), values[1].toInt(), values[2].toInt())
    }

    fun stopSession(): Result<Unit> = runCatching {
        request("STOP", 15).let { }
    }

    fun listDisplays(): Result<String> = runCatching { request("LIST", 15) }

    fun startStream(mouseBackend: MouseInputBackend = MouseInputBackend.MOTION): Result<StreamInfo> = runCatching {
        val values = request("STREAM:${mouseBackend.wireValue}", 30).split('|')
        check(values.size in 5..6) { "Invalid display stream response." }
        StreamInfo(
            values[0].toInt(),
            values[1],
            values[2].toInt(),
            values[3].toInt(),
            values[4].toInt(),
            MouseInputBackend.fromWire(values.getOrNull(5) ?: MouseInputBackend.MOTION.wireValue)
        )
    }

    fun captureDesktopScreenshot(displayId: Int): Result<CapturedDesktopScreenshot> = runCatching {
        require(displayId > 0)
        val directory = File(appContext.cacheDir, "display-captures").apply { mkdirs() }
        check(directory.isDirectory) { "Could not create screenshot cache directory." }
        directory.listFiles()?.sortedByDescending(File::lastModified)?.drop(2)?.forEach(File::delete)
        val destination = File(directory, "dex-display-${System.currentTimeMillis()}.png")
        val partial = File(directory, "${destination.name}.partial")
        val token = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        var imageWidth = 0
        var imageHeight = 0
        var transferred = 0L
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = SCREENSHOT_TIMEOUT_MS
            val transfer = CompletableFuture<Pair<Long, Pair<Int, Int>>>()
            val receiver = Thread({
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = SCREENSHOT_TIMEOUT_MS
                        val input = socket.getInputStream()
                        val receivedToken = ByteArray(token.length)
                        for (index in receivedToken.indices) {
                            val value = input.read()
                            check(value >= 0 && value != '\n'.code) { "Screenshot sender authentication failed." }
                            receivedToken[index] = value.toByte()
                        }
                        check(input.read() == '\n'.code) { "Screenshot sender authentication failed." }
                        check(MessageDigest.isEqual(token.toByteArray(Charsets.US_ASCII), receivedToken)) {
                            "Screenshot sender authentication failed."
                        }
                        var total = 0L
                        FileOutputStream(partial).use { output ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                check(total <= PngScreenshotMetadata.MAX_BYTES) { "Screenshot exceeded the size limit." }
                                output.write(buffer, 0, count)
                            }
                        }
                        check(total >= PngScreenshotMetadata.HEADER_SIZE) { "Screenshot data was empty or incomplete." }
                        val header = ByteArray(PngScreenshotMetadata.HEADER_SIZE)
                        partial.inputStream().use { png ->
                            var offset = 0
                            while (offset < header.size) {
                                val count = png.read(header, offset, header.size - offset)
                                check(count > 0) { "Screenshot PNG header was incomplete." }
                                offset += count
                            }
                        }
                        val (width, height) = PngScreenshotMetadata.dimensions(header)
                        check(partial.renameTo(destination)) { "Could not finalize screenshot file." }
                        transfer.complete(total to (width to height))
                    }
                } catch (failure: Throwable) {
                    transfer.completeExceptionally(failure)
                }
            }, "NomadDEX-screenshot-receiver").apply {
                isDaemon = true
                start()
            }
            try {
                val response = request("CAPTURE:$displayId:${server.localPort}:$token", 35)
                check(response.startsWith("CAPTURED|")) { "Invalid screenshot response from shell service." }
                val (byteCount, dimensions) = transfer.get(SCREENSHOT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
                transferred = byteCount
                imageWidth = dimensions.first
                imageHeight = dimensions.second
                check(response.substringAfter('|').toLongOrNull() == transferred) {
                    "Screenshot byte count did not match shell capture."
                }
            } catch (failure: Throwable) {
                server.close()
                receiver.join(1_000)
                partial.delete()
                destination.delete()
                throw failure
            }
        }
        AdbDiagnostics.record(
            appContext,
            "Captured DeX display screenshot display=$displayId width=$imageWidth height=$imageHeight bytes=$transferred"
        )
        CapturedDesktopScreenshot(destination, imageWidth, imageHeight, transferred)
    }.onFailure {
        AdbDiagnostics.record(
            appContext,
            "DeX display screenshot failed ${it.javaClass.simpleName}: ${it.message ?: "no detail"}"
        )
    }

    private fun readManualPort(key: String): Int? =
        appContext.getSharedPreferences(PORT_PREFERENCES, Context.MODE_PRIVATE)
            .getInt(key, 0)
            .takeIf { it in 1..65535 }

    private fun connectToShell(endpoint: AdbEndpoint): WadbSession {
        val fingerprint = identityFingerprint()
            ?: error("The local ADB identity could not be verified.")
        check(pairingEvidence != PairingEvidence.IDENTITY_CHANGED) {
            "The local ADB identity changed since pairing. Pair again."
        }
        AdbDiagnostics.record(
            appContext,
            "ADB TLS connection attempt endpoint=127.0.0.1:${endpoint.port} manualFallback=${endpoint.manualFallback}"
        )
        val connected = Wadb.connect(endpoint.port, IDENTITY)
        try {
            check(fingerprint == identityFingerprint()) { "The local ADB identity changed during connection." }
            val uid = connected.shell("id -u").stdout.trim()
            check(uid == "2000") {
                "Expected the Android shell identity (UID 2000), but ADB reported UID $uid."
            }
        } catch (failure: Exception) {
            runCatching { connected.close() }
            throw failure
        }
        return connected
    }

    @Synchronized
    private fun ensureConnected(endpoint: AdbEndpoint) {
        check(!closed.get()) { "Nomad DEX's ADB connection is closed." }
        if (terminal != null) return
        val adb = connectToShell(endpoint)
        val interactive = adb.openTerminal()
        serviceReady = CompletableFuture()
        shellProcessExitCode = null
        session = adb
        terminal = interactive
        Thread({
            var shellEndMessage = "ADB shell connection ended before app_process exit status was received."
            try {
                BufferedReader(InputStreamReader(interactive.output, Charsets.UTF_8)).useLines { lines ->
                    lines.forEach { line ->
                        val outputLine = line.trimEnd('\r')
                        if (outputLine.startsWith("NOMADDEX_PROCESS_EXIT:")) {
                            shellProcessExitCode = outputLine.substringAfter(':').toIntOrNull()
                            val exitMessage =
                                "Shell app_process exited with code=${shellProcessExitCode ?: "unparseable"}"
                            AdbDiagnostics.record(
                                appContext,
                                exitMessage
                            )
                            throw IllegalStateException(exitMessage)
                        } else {
                            receiveLine(outputLine)
                        }
                    }
                }
            } catch (failure: Exception) {
                shellEndMessage = "ADB shell connection ended: ${failure.javaClass.simpleName}: " +
                    "${failure.message ?: "no detail"}; app_process exit=${shellProcessExitCode ?: "unknown"}"
                AdbDiagnostics.record(appContext, shellEndMessage)
            } finally {
                onStatus(shellEndMessage)
                serviceReady.completeExceptionally(IllegalStateException("ADB shell service exited."))
                synchronized(this) {
                    if (terminal === interactive) {
                        terminal = null
                        session = null
                    }
                }
                runCatching { interactive.close() }
                runCatching { adb.close() }
                failPending("ADB shell connection was lost.")
            }
        }, "NomadDEX-ADB-output").apply {
            isDaemon = true
            start()
        }
        val apkPath = appContext.applicationInfo.sourceDir
        val quotedPath = "'" + apkPath.replace("'", "'\\''") + "'"
        interactive.sendLine(
            "CLASSPATH=$quotedPath app_process /system/bin com.denartes.nomad.dex.privileged.ShellEntry 2>&1; " +
                "code=\$?; echo NOMADDEX_PROCESS_EXIT:\$code"
        )
        try {
            serviceReady.get(15, TimeUnit.SECONDS)
        } catch (failure: Exception) {
            runCatching { interactive.close() }
            terminal = null
            session = null
            throw IllegalStateException("Could not start the shell-privileged DeX service: ${failure.message}", failure)
        }
        onStatus("Wireless ADB shell and privileged service connected.")
    }

    private fun request(operation: String, timeoutSeconds: Long): String = synchronized(requestLock) {
        ensureConnected(connectionEndpoint ?: error("No current ADB connection endpoint is available."))
        val id = requestIds.incrementAndGet()
        val result = CompletableFuture<String>()
        synchronized(pending) { pending[id] = result }
        AdbDiagnostics.record(appContext, "Privileged request id=$id operation=${operation.substringBefore(':')} started timeoutSeconds=$timeoutSeconds")
        try {
            terminal?.sendLine("$id:$operation")
                ?: error("The shell service is not connected.")
            result.get(timeoutSeconds, TimeUnit.SECONDS).also {
                AdbDiagnostics.record(appContext, "Privileged request id=$id operation=${operation.substringBefore(':')} completed")
            }
        } catch (failure: Exception) {
            AdbDiagnostics.record(appContext, "Privileged request id=$id operation=${operation.substringBefore(':')} failed: ${failure.javaClass.simpleName}")
            throw failure
        } finally {
            synchronized(pending) { pending.remove(id) }
        }
    }

    private fun receiveLine(line: String) {
        if (line.isNotBlank()) AdbDiagnostics.record(appContext, "Shell app_process output (stdout/stderr): $line")
        val prefix = "NOMADDEX:"
        if (!line.startsWith(prefix)) {
            return
        }
        val parts = line.split(':', limit = 4)
        if (parts.size < 4) return
        if (parts[1] == "READY") {
            if (parts[2] == "OK") serviceReady.complete(Unit)
            else serviceReady.completeExceptionally(IllegalStateException(parts[3]))
            return
        }
        val id = parts[1].toLongOrNull() ?: return
        val future = synchronized(pending) { pending[id] } ?: return
        if (parts[2] == "OK") future.complete(parts[3])
        else future.completeExceptionally(IllegalStateException(parts[3]))
    }

    private fun failPending(message: String) {
        synchronized(pending) {
            pending.values.forEach { it.completeExceptionally(IllegalStateException(message)) }
            pending.clear()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        worker.shutdownNow()
        failPending("Nomad DEX ADB connection was closed.")
        Thread({
            val (oldTerminal, oldSession) = synchronized(this) {
                (terminal to session).also {
                    terminal = null
                    session = null
                }
            }
            runCatching { oldTerminal?.sendLine("0:QUIT") }
            runCatching { oldTerminal?.close() }
            runCatching { oldSession?.close() }
            runCatching { pairingDiscovery?.close() }
            runCatching { connectionDiscovery?.close() }
        }, "NomadDEX-ADB-close").apply {
            isDaemon = true
            start()
        }
    }

    data class DesktopSession(val displayId: Int, val width: Int, val height: Int)
    data class StreamInfo(
        val port: Int,
        val token: String,
        val width: Int,
        val height: Int,
        val inputPort: Int,
        val mouseBackend: MouseInputBackend
    )
    data class CapturedDesktopScreenshot(val file: File, val width: Int, val height: Int, val bytes: Long)

    companion object {
        private const val SCREENSHOT_TIMEOUT_MS = 25_000

        private const val IDENTITY = "nomaddex"
        private const val PAIRING_PREFERENCES = "pairing_evidence"
        private const val CONFIRMED_IDENTITY = "confirmed_identity"
        private const val PAIRING_FAILED = "pairing_failed"
        private const val PORT_PREFERENCES = "troubleshooting_ports"
        private const val MANUAL_PAIRING_PORT = "manual_pairing_port"
        private const val MANUAL_CONNECTION_PORT = "manual_connection_port"
    }
}
