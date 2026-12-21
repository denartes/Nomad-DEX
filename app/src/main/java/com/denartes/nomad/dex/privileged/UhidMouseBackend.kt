package com.denartes.nomad.dex.privileged

import android.os.SystemClock
import android.view.InputDevice
import java.io.RandomAccessFile
import java.lang.reflect.InvocationTargetException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class UhidMouseBackend(
    private val displayId: Int,
    private val width: Int,
    private val height: Int,
    private val onDiagnostic: (String) -> Unit
) : AutoCloseable {
    val inputPort = "nomaddex:${android.os.Process.myPid()}:$displayId"
    private var deviceFile: RandomAccessFile? = null
    private var buttonState = 0
    private var lastX = width / 2
    private var lastY = height / 2
    private var closed = false
    private var loggedMovement = false

    init {
        require(displayId > 0 && width > 0 && height > 0)
        require(inputPort.length <= 63)
        val diagnostics = UhidDiagnostics(onDiagnostic)
        var existingDeviceIds = emptySet<Int>()
        try {
            existingDeviceIds = waitForPreviousDeviceRemoval()
            diagnostics.inventory("before-create", existingDeviceIds)
            diagnostics.captureViewports()
            onDiagnostic("UHID input created without explicit display association; Samsung manages native pointer routing.")
            deviceFile = RandomAccessFile("/dev/uhid", "rw")
            val create = UhidMouseProtocol.create2(UhidMouseProtocol.DEVICE_NAME, inputPort, 0x4e44, 0x4445)
            onDiagnostic("UHID CREATE2 structure bytes=${create.size} byteOrder=${ByteOrder.nativeOrder()} descriptor=${UhidMouseProtocol.reportDescriptor.joinToString("") { "%02x".format(it.toInt() and 0xff) }}")
            write(create)
            onDiagnostic(
                "UHID CREATE2 write completed bytes=${create.size} inputPort=$inputPort display=$displayId " +
                    "descriptorBytes=${UhidMouseProtocol.reportDescriptor.size}"
            )
            diagnostics.inventory("after-create", existingDeviceIds)
            val device = awaitAndroidRecognition(existingDeviceIds, diagnostics)
            onDiagnostic(
                "UHID Android recognition confirmed deviceId=${device.id} name=${device.name} " +
                    "sources=${device.sources} descriptor=${device.descriptor} " +
                    "enabled=${device.isEnabled} external=${device.isExternal} virtual=${device.isVirtual}"
            )
            diagnostics.captureViewports()
            onDiagnostic(
                "UHID mouse backend active display=$displayId inputPort=$inputPort; pointer movement and clicks are sent to Samsung-managed routing."
            )
        } catch (failure: Throwable) {
            runCatching { deviceFile?.fd?.let(diagnostics::pollEvents) }
            diagnostics.inventory("before-destroy", existingDeviceIds)
            if (deviceFile != null) diagnostics.captureViewports()
            closeResources()
            try {
                Thread.sleep(300)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            diagnostics.inventory("after-destroy", existingDeviceIds)
            val cause = (failure as? InvocationTargetException)?.targetException ?: failure
            throw IllegalStateException("UHID mouse initialization failed: ${cause.message ?: cause.javaClass.simpleName}", cause)
        } finally {
            diagnostics.close()
        }
    }

    @Synchronized
    fun moveTo(x: Int, y: Int) {
        checkActive()
        require(x in 0 until width && y in 0 until height)
        val deltaX = x - lastX
        val deltaY = y - lastY
        if (deltaX != 0 || deltaY != 0) {
            sendMovement(deltaX, deltaY, wheel = 0)
            if (!loggedMovement) {
                loggedMovement = true
                onDiagnostic("UHID relative movement report written dx=$deltaX dy=$deltaY; pointer routing unverified")
            }
        }
        lastX = x
        lastY = y
    }

    @Synchronized
    fun button(pressed: Boolean, button: Int) {
        checkActive()
        val mask = when (button) {
            1 -> 1
            2 -> 2
            else -> error("Unsupported UHID mouse button $button.")
        }
        buttonState = if (pressed) buttonState or mask else buttonState and mask.inv()
        sendReport(0, 0, 0)
        onDiagnostic("UHID button pressed=$pressed button=$button state=$buttonState x=$lastX y=$lastY")
    }

    @Synchronized
    fun scroll(amount: Int) {
        checkActive()
        require(amount in -30..30 && amount != 0)
        sendReport(0, 0, amount)
        onDiagnostic("UHID wheel amount=$amount state=$buttonState x=$lastX y=$lastY")
    }

    @Synchronized
    fun releaseButtons() {
        if (closed || buttonState == 0) return
        buttonState = 0
        sendReport(0, 0, 0)
        onDiagnostic("UHID all mouse buttons released x=$lastX y=$lastY")
    }

    @Synchronized
    override fun close() {
        if (closed) return
        runCatching { releaseButtons() }
            .onFailure { onDiagnostic("UHID button release during shutdown failed: ${it.message}") }
        closeResources()
        closed = true
        onDiagnostic("UHID mouse teardown finished inputPort=$inputPort; see resource diagnostics above.")
    }

    private fun sendMovement(deltaX: Int, deltaY: Int, wheel: Int) {
        sendReports(UhidMouseProtocol.relativeReports(deltaX, deltaY, buttonState, wheel))
    }

    private fun sendReport(deltaX: Int, deltaY: Int, wheel: Int) {
        sendReports(UhidMouseProtocol.relativeReports(deltaX, deltaY, buttonState, wheel))
    }

    private fun sendReports(reports: List<ByteArray>) {
        reports.forEach { report -> write(UhidMouseProtocol.input2(report)) }
    }

    private fun write(event: ByteArray) {
        val file = checkNotNull(deviceFile) { "UHID device is not open." }
        file.write(event)
    }

    private fun waitForPreviousDeviceRemoval(): Set<Int> {
        val deadline = SystemClock.uptimeMillis() + DEVICE_RECOGNITION_TIMEOUT_MS
        do {
            val previousDeviceStillPresent = InputDevice.getDeviceIds().asSequence()
                .mapNotNull { InputDevice.getDevice(it) }
                .any { it.name == UhidMouseProtocol.DEVICE_NAME }
            if (!previousDeviceStillPresent) return InputDevice.getDeviceIds().toSet()
            Thread.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        error("A prior NomadDEX UHID mouse is still enumerated by Android.")
    }

    private fun awaitAndroidRecognition(existingDeviceIds: Set<Int>, diagnostics: UhidDiagnostics): InputDevice {
        val deadline = SystemClock.uptimeMillis() + DEVICE_RECOGNITION_TIMEOUT_MS
        do {
            val device = InputDevice.getDeviceIds().asSequence()
                .mapNotNull { InputDevice.getDevice(it) }
                .firstOrNull {
                    it.id !in existingDeviceIds &&
                        it.name == UhidMouseProtocol.DEVICE_NAME &&
                        it.isEnabled &&
                        it.supportsSource(InputDevice.SOURCE_MOUSE)
                }
            if (device != null) return device
            Thread.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Android did not enumerate an enabled UHID mouse within ${DEVICE_RECOGNITION_TIMEOUT_MS}ms.")
    }

    private fun closeResources() {
        deviceFile?.let { file ->
            runCatching {
                file.write(UhidMouseProtocol.destroy())
                true
            }
                .onSuccess { onDiagnostic("UHID DESTROY event accepted inputPort=$inputPort") }
                .onFailure { onDiagnostic("UHID DESTROY event failed: ${it.message}") }
            runCatching {
                file.close()
                true
            }
                .onSuccess { onDiagnostic("UHID device descriptor closed inputPort=$inputPort") }
                .onFailure { onDiagnostic("UHID device close failed: ${it.message}") }
        }
        deviceFile = null
    }

    private fun checkActive() {
        check(!closed && deviceFile != null) { "UHID mouse is not active." }
    }
    companion object {
        private const val DEVICE_RECOGNITION_TIMEOUT_MS = 5_000L
    }
}
