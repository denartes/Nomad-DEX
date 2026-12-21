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
        report("UHID input device event=$kind id=$id ${describe(InputDevice.getDevice(id))}")
    }

    fun inventory(stage: String, existing: Set<Int> = emptySet()) {
        runCatching {
            val ids = InputDevice.getDeviceIds()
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

    fun captureSystemState() {
        val commands = listOf(
            listOf("/system/bin/dumpsys", "input"),
            listOf("/system/bin/logcat", "-d", "-t", "200", "-v", "brief"),
            listOf("/system/bin/getevent", "-lp"),
            listOf("/system/bin/ls", "-lZ", "/dev/uhid", "/sys/class/input")
        )
        val workers = commands.map { command ->
            Thread({
                runCatching {
                    val process = ProcessBuilder(command).redirectErrorStream(true).start()
                    val reader = Thread({
                        runCatching {
                            process.inputStream.bufferedReader().useLines { lines ->
                                val relevant = if (command[0].endsWith("logcat")) {
                                    lines.filter { line ->
                                        listOf("uhid", "InputReader", "EventHub", "Nomad", "InputManager")
                                            .any { line.contains(it, ignoreCase = true) }
                                    }
                                } else lines
                                relevant.take(300).forEach { report("UHID ${command[0].substringAfterLast('/')} $it") }
                            }
                        }
                    }).apply { isDaemon = true; start() }
                    if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) {
                        process.destroyForcibly()
                        report("UHID ${command[0]} diagnostic timed out")
                    }
                    reader.join(300)
                }.onFailure { report("UHID diagnostic command ${command[0]} unavailable: $it") }
            }).apply { isDaemon = true; start() }
        }
        workers.forEach { it.join(2000) }
    }

    override fun close() {
        runCatching { manager?.unregisterInputDeviceListener(listener) }
        thread.quitSafely()
    }
}
