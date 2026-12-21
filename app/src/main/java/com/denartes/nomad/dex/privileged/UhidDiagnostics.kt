package com.denartes.nomad.dex.privileged

import android.hardware.input.InputManager
import android.os.Handler
import android.os.HandlerThread
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.view.InputDevice
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

internal class UhidDiagnostics(private val report: (String) -> Unit) : AutoCloseable {
    private val thread = HandlerThread("NomadDEX-uhid-inventory").apply { start() }
    private var manager: InputManager? = null
    private val listener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = event("added", deviceId)
        override fun onInputDeviceChanged(deviceId: Int) = event("changed", deviceId)
        override fun onInputDeviceRemoved(deviceId: Int) = event("removed", deviceId)
    }

    init {
        runCatching {
            manager = ShellEnvironment.inputManager() as InputManager
            manager!!.registerInputDeviceListener(listener, Handler(thread.looper))
        }.onFailure { report("UHID input listener unavailable: $it") }
    }

    private fun event(kind: String, id: Int) {
        val device = InputDevice.getDevice(id)
        if (device == null || isRelevant(device)) {
            report("UHID input device event=$kind id=$id ${describe(device)}")
        }
    }

    private fun isRelevant(device: InputDevice): Boolean =
        device.name == UhidMouseProtocol.DEVICE_NAME ||
            (device.isExternal && !device.isVirtual && device.supportsSource(InputDevice.SOURCE_MOUSE))

    fun inventory(stage: String, existing: Set<Int> = emptySet()) {
        runCatching {
            val ids = InputDevice.getDeviceIds().filter { id ->
                InputDevice.getDevice(id)?.let(::isRelevant) == true
            }
            report("UHID inventory stage=$stage count=${ids.size}")
            ids.forEach { id ->
                val device = InputDevice.getDevice(id)
                val reasons = buildList {
                    if (id in existing) add("existing-id")
                    if (device == null) add("unavailable")
                    if (device != null && device.name != UhidMouseProtocol.DEVICE_NAME) add("name")
                    if (device != null && !device.isEnabled) add("disabled")
                    if (device != null && !device.supportsSource(InputDevice.SOURCE_MOUSE)) add("not-mouse")
                }
                report("UHID inventory stage=$stage id=$id ${describe(device)} rejected=${reasons.joinToString(",").ifEmpty { "none" }}")
            }
        }.onFailure { report("UHID inventory stage=$stage failed: $it") }
    }

    private fun describe(device: InputDevice?): String {
        if (device == null) return "device=unavailable"
        val associatedDisplay = runCatching {
            InputDevice::class.java.getMethod("getAssociatedDisplayId").invoke(device)
        }.getOrElse { "unavailable:${it.javaClass.simpleName}" }
        return "name=${device.name} descriptor=${device.descriptor} vendor=${device.vendorId} " +
            "product=${device.productId} sources=0x${device.sources.toString(16)} enabled=${device.isEnabled} " +
            "external=${device.isExternal} virtual=${device.isVirtual} associatedDisplay=$associatedDisplay"
    }

    fun pollEvents(fd: FileDescriptor) {
        runCatching {
            val poll = StructPollfd().apply { this.fd = fd; events = OsConstants.POLLIN.toShort() }
            repeat(64) {
                if (Os.poll(arrayOf(poll), 0) <= 0 || poll.revents.toInt() and OsConstants.POLLIN == 0) return@runCatching
                val bytes = ByteArray(4380)
                val count = Os.read(fd, bytes, 0, bytes.size)
                if (count < 4) return@runCatching
                val type = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).int
                report("UHID kernel event type=$type bytes=$count")
            }
        }.onFailure { report("UHID lifecycle event read unavailable: $it") }
    }

    fun captureViewports(displayId: Int, uniqueId: String) {
        report("UHID target display id=$displayId uniqueId=$uniqueId")
        runCatching {
            val relevantIds = InputDevice.getDeviceIds().filter {
                InputDevice.getDevice(it)?.let(::isRelevant) == true
            }.toSet()
            val process = ProcessBuilder("/system/bin/dumpsys", "input").redirectErrorStream(true).start()
            val reader = Thread({
                runCatching {
                    var inViewports = false
                    var count = 0
                    var relevantDevice = false
                    var deviceLines = 0
                    val deviceHeader = Regex("^Device\\s+(\\d+):.*")
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            val trimmed = line.trim()
                            val deviceId = deviceHeader.matchEntire(trimmed)?.groupValues?.get(1)?.toIntOrNull()
                            if (deviceId != null) {
                                relevantDevice = deviceId in relevantIds
                                if (relevantDevice && deviceLines++ < 60) report("UHID routing $trimmed")
                            } else if (relevantDevice && deviceLines < 60 && listOf(
                                    "DisplayId:", "Enabled:", "Mode:", "HasAssociatedDisplay:",
                                    "AssociatedDisplay", "Sources:", "IsExternal:"
                                ).any { trimmed.startsWith(it, ignoreCase = true) }
                            ) {
                                report("UHID routing $trimmed")
                                deviceLines++
                            }
                            if (trimmed.startsWith("Viewports:", ignoreCase = true)) {
                                inViewports = true
                                relevantDevice = false
                                report("UHID input viewport section $trimmed")
                                if (trimmed.contains("displayId", ignoreCase = true) ||
                                    trimmed.contains("uniqueId", ignoreCase = true)
                                ) {
                                    report("UHID viewport targetUniqueIdMatch=${trimmed.contains(uniqueId)}")
                                    count++
                                }
                            } else if (inViewports && trimmed.isEmpty()) {
                                inViewports = false
                            } else if (inViewports && count < 30) {
                                if (trimmed.contains("Viewport", ignoreCase = true) ||
                                    trimmed.contains("displayId", ignoreCase = true) ||
                                    trimmed.contains("uniqueId", ignoreCase = true) ||
                                    trimmed.contains("type", ignoreCase = true) ||
                                    trimmed.contains("active", ignoreCase = true)
                                ) {
                                    report("UHID input viewport targetUniqueIdMatch=${trimmed.contains(uniqueId)} ${trimmed.take(1200)}")
                                    count++
                                }
                            }
                        }
                    }
                    if (count == 0) report("UHID input viewports unavailable or no viewport entries")
                }.onFailure { report("UHID input viewport read unavailable: $it") }
            }).apply { isDaemon = true; start() }
            if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                report("UHID input viewport diagnostics timed out")
            }
            reader.join(300)
        }.onFailure { report("UHID input viewport diagnostics unavailable: $it") }
    }

    override fun close() {
        runCatching { manager?.unregisterInputDeviceListener(listener) }
        thread.quitSafely()
    }
}
