package com.denartes.nomad.dex.privileged

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Modified for Nomad DEX from ScrcpyDeX v2.1.1's Apache-2.0 server mechanism.
 * Upstream source: https://github.com/Aureliano021/ScrcpyDex/tree/v2.1.1/server
 * The RTSP/RTP connection is retained until stop(); RTP payloads are intentionally discarded.
 */
internal class LoopbackDexActivator(private val displays: SamsungDisplayManager) {
    private val running = AtomicBoolean(false)
    @Volatile private var playComplete = CountDownLatch(1)
    private val sockets = mutableListOf<DatagramSocket>()
    @Volatile private var rtspSocket: Socket? = null
    private var videoPort = 0
    private var audioPort = 0

    @Synchronized
    fun activate() {
        check(!running.get()) { "A DeX activation is already in progress" }
        playComplete = CountDownLatch(1)
        runCatching { displays.disconnectWirelessDisplay() }
        waitForPortFree()
        videoPort = allocateUdpPort()
        audioPort = allocateUdpPort()
        running.set(true)
        try {
            startUdpDrain(videoPort)
            startUdpDrain(audioPort)
            displays.connectWirelessDex(createConnectionCallback())
            rtspSocket = connectToReceiver()
                ?: error("Samsung Wireless DeX did not open its loopback RTSP socket")
            Thread(::runRtspStateMachine, "NomadDEX-RTSP").apply {
                isDaemon = true
                start()
            }
            check(playComplete.await(15, TimeUnit.SECONDS)) {
                "Timed out waiting for the Wireless DeX RTSP PLAY response"
            }
        } catch (failure: Throwable) {
            stop()
            throw failure
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { rtspSocket?.close() }
        rtspSocket = null
        synchronized(sockets) {
            sockets.forEach { it.close() }
            sockets.clear()
        }
        runCatching { displays.disconnectWirelessDisplay() }
    }

    private fun createConnectionCallback(): Any? = runCatching {
        val type = Class.forName("android.hardware.display.IWifiDisplayConnectionCallback")
        java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            if (method.name == "onFailure") {
                System.err.println("Nomad DEX Wireless DeX connection failed: ${args?.firstOrNull()}")
            }
            null
        }
    }.getOrNull()

    private fun waitForPortFree() {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            try {
                ServerSocket(7236, 1, InetAddress.getByName("127.0.0.1")).use { return }
            } catch (_: Exception) {
                Thread.sleep(100)
            }
        }
    }

    private fun allocateUdpPort(): Int = DatagramSocket(0).use { it.localPort }

    private fun startUdpDrain(port: Int) {
        val socket = DatagramSocket(port, InetAddress.getByName("127.0.0.1"))
        synchronized(sockets) { sockets += socket }
        Thread({
            val packet = DatagramPacket(ByteArray(4096), 4096)
            try {
                while (running.get()) socket.receive(packet)
            } catch (_: Exception) {
                // Closing the socket is the normal stop signal.
            }
        }, "NomadDEX-RTP-$port").apply {
            isDaemon = true
            start()
        }
    }

    private fun connectToReceiver(): Socket? {
        val deadline = System.currentTimeMillis() + 6_000
        while (running.get() && System.currentTimeMillis() < deadline) {
            try {
                return Socket("127.0.0.1", 7236).apply { soTimeout = 35_000; tcpNoDelay = true }
            } catch (_: Exception) {
                Thread.sleep(150)
            }
        }
        return null
    }

    private fun runRtspStateMachine() {
        val socket = rtspSocket ?: return
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
            val output = socket.getOutputStream()
            var presentationUrl = "rtsp://127.0.0.1/wfd1.0/streamid=0"
            var sessionId: String? = null
            var awaitingPlay = false
            val clientCSeq = AtomicInteger(1)

            while (running.get()) {
                val request = reader.readLine() ?: break
                if (request.isBlank()) continue
                var cseq = "1"
                var contentLength = 0
                var responseSession: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    when {
                        line.startsWith("CSeq:", true) -> cseq = line.substringAfter(':').trim()
                        line.startsWith("Content-Length:", true) ->
                            contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        line.startsWith("Session:", true) ->
                            responseSession = line.substringAfter(':').trim().substringBefore(';')
                    }
                }
                val body = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val count = reader.read(body, read, contentLength - read)
                    if (count < 0) break
                    read += count
                }
                val content = String(body, 0, read)

                when {
                    request.startsWith("OPTIONS") -> {
                        send(output, "RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nPublic: org.wfa.wfd1.0, GET_PARAMETER, SET_PARAMETER\r\n\r\n")
                        send(output, "OPTIONS * RTSP/1.0\r\nCSeq: ${clientCSeq.getAndIncrement()}\r\nRequire: org.wfa.wfd1.0\r\n\r\n")
                    }
                    request.startsWith("GET_PARAMETER") -> {
                        val payload = if (content.contains("wfd_video_formats")) {
                            "wfd_client_rtp_ports: RTP/AVP/UDP;unicast $videoPort 0 mode=play\r\n" +
                                "wfd_audio_codecs: LPCM 00000003 00, AAC 0000000f 00\r\n" +
                                "wfd_video_formats: 40 00 01 10 0001bdeb 1fffffff 00003fff 10 0000 001f 11 0780 0438, 02 10 0001bdeb 1fffffff 00000fff 10 0000 001f 11 0780 0438\r\n" +
                                "wfd_content_protection: none\r\n" +
                                "wfd_uibc_capability: input_category_list=HIDC;hidc_cap_list=Keyboard/USB, Mouse/USB, MultiTouch/USB, Gesture/USB, RemoteControl/USB;port=none\r\n"
                        } else ""
                        if (payload.isEmpty()) {
                            send(output, "RTSP/1.0 200 OK\r\nCSeq: $cseq\r\n\r\n")
                        } else {
                            send(output, "RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nContent-Type: text/parameters\r\nContent-Length: ${payload.toByteArray(StandardCharsets.US_ASCII).size}\r\n\r\n$payload")
                        }
                    }
                    request.startsWith("SET_PARAMETER") -> {
                        content.lineSequence().firstOrNull { it.startsWith("wfd_presentation_URL:") }
                            ?.substringAfter(':')?.trim()?.substringBefore(' ')?.let { presentationUrl = it }
                        send(output, "RTSP/1.0 200 OK\r\nCSeq: $cseq\r\n\r\n")
                        if (content.contains("wfd_trigger_method: SETUP")) {
                            send(
                                output,
                                "SETUP $presentationUrl RTSP/1.0\r\nCSeq: ${clientCSeq.getAndIncrement()}\r\n" +
                                    "Transport: RTP/AVP/UDP;unicast;client_port=$videoPort-$audioPort\r\n\r\n"
                            )
                        }
                    }
                    request.startsWith("RTSP/1.0 200 OK") -> {
                        if (sessionId == null && responseSession != null) {
                            sessionId = responseSession
                            awaitingPlay = true
                            send(
                                output,
                                "PLAY $presentationUrl RTSP/1.0\r\nCSeq: ${clientCSeq.getAndIncrement()}\r\n" +
                                    "Session: $sessionId\r\n\r\n"
                            )
                        } else if (awaitingPlay) {
                            playComplete.countDown()
                            awaitingPlay = false
                        }
                    }
                }
            }
        } catch (failure: Exception) {
            if (running.get()) {
                System.err.println("Nomad DEX RTSP session failed: ${failure.message}")
            }
        }
    }

    private fun send(output: java.io.OutputStream, message: String) {
        output.write(message.toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }
}
