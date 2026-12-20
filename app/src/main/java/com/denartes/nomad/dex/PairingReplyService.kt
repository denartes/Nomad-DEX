package com.denartes.nomad.dex

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Handler
import android.os.Looper

class PairingReplyService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var processing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(
            PairingNotification.NOTIFICATION_ID,
            PairingNotification.foregroundNotification(this, "Submitting wireless debugging pairing code…")
        )
        if (intent?.action != PairingNotification.ACTION_PAIR || processing) {
            finish(startId)
            return START_NOT_STICKY
        }

        val code = PairingNotification.readCode(intent)
        val port = intent.getIntExtra(PairingNotification.EXTRA_PAIRING_PORT, -1)
        val discoveredAt = intent.getLongExtra(PairingNotification.EXTRA_PAIRING_DISCOVERED_AT, 0L)
        if (code == null || code.length != 6 || code.any { it !in '0'..'9' } ||
            port !in 1..65535 || discoveredAt <= 0L
        ) {
            reportFailure(startId, "Pairing reply was incomplete or expired. Keep the Android pairing dialog open and submit its current six-digit code.")
            return START_NOT_STICKY
        }

        processing = true
        AdbDiagnostics.record(
            this,
            "notification pairing reply received endpoint=127.0.0.1:$port discoveredAt=$discoveredAt"
        )
        val connection = AdbPrivilegedConnection(this) {}
        connection.pair(code, AdbEndpoint(port, discoveredAt)) { result ->
            connection.close()
            mainHandler.post {
                result.onSuccess {
                    AdbDiagnostics.record(this, "notification pairing completed; resuming startup")
                    PairingNotification.cancel(this)
                    startActivity(
                        Intent(this, MainActivity::class.java).apply {
                            action = PairingNotification.ACTION_RESUME
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                    )
                    finish(startId)
                }.onFailure {
                    reportFailure(
                        startId,
                        "Wireless debugging pairing failed: ${FailureDetails.describe("Pairing", it, code)}. Keep the pairing dialog open, request a fresh code, then retry."
                    )
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun reportFailure(startId: Int, message: String) {
        AdbDiagnostics.record(this, "notification pairing failed: $message")
        stopForeground(STOP_FOREGROUND_REMOVE)
        PairingNotification.show(
            this,
            StartupStage.FAILED,
            includePairingInput = false,
            alertAgain = true,
            message = "Pairing failed. Open Nomad DEX to retry with a fresh six-digit code."
        )
        stopSelf(startId)
    }

    private fun finish(startId: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }
}
