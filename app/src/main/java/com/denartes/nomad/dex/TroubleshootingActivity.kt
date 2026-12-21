package com.denartes.nomad.dex

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File

class TroubleshootingActivity : Activity() {
    private var diagnostics = ""
    private lateinit var diagnosticsOutput: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        diagnostics = buildDiagnostics()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp, 24.dp, 24.dp, 24.dp)
        }

        content.addView(TextView(this).apply {
            text = getString(R.string.troubleshooting)
            textSize = 24f
        })
        content.addView(TextView(this).apply {
            text = getString(R.string.diagnostics_privacy_warning)
        })
        val pointerSettings = getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE)
        val displayId = intent.getIntExtra(EXTRA_DISPLAY_ID, -1)
        val displayWidth = intent.getIntExtra(EXTRA_DISPLAY_WIDTH, 0)
        val displayHeight = intent.getIntExtra(EXTRA_DISPLAY_HEIGHT, 0)
        val activeBackend = if (displayId > 0) {
            pointerSettings.getString(
                PointerSettings.ACTIVE_MOUSE_BACKEND,
                intent.getStringExtra(EXTRA_MOUSE_BACKEND)
                    ?: if (pointerSettings.getBoolean(PointerSettings.FORCE_MOTION_FALLBACK, false)) {
                        MouseInputBackend.MOTION.wireValue
                    } else MouseInputBackend.UHID_AUTO.wireValue
            )
        } else "Not active"
        addStatusLine(
            content,
            "Connection",
            intent.getStringExtra(EXTRA_STATUS) ?: "Not connected"
        )
        addStatusLine(
            content,
            "DeX session",
            "${intent.getStringExtra(EXTRA_SESSION_STATUS) ?: "Unknown"}" +
                if (displayId > 0) " (display $displayId)" else ""
        )
        addStatusLine(content, "Device", "${Build.MANUFACTURER} ${Build.MODEL}")
        addStatusLine(
            content,
            "Android",
            "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        )
        addStatusLine(content, "One UI", oneUiVersion())
        addStatusLine(content, "Firmware build", Build.DISPLAY)
        addStatusLine(
            content,
            "DeX display",
            if (displayId > 0 && displayWidth > 0 && displayHeight > 0) {
                "$displayId · ${displayWidth}×$displayHeight"
            } else "Not active"
        )
        addStatusLine(content, "Mouse input backend", activeBackend ?: "Unknown")
        addStatusLine(
            content,
            "Physical mouse",
            if (pointerSettings.getBoolean(PointerSettings.PHYSICAL_MOUSE_CONNECTED, false)) {
                "Connected"
            } else "Not detected"
        )
        addStatusLine(
            content,
            "Last meaningful error",
            intent.getStringExtra(EXTRA_LAST_FAILURE) ?: lastMeaningfulError() ?: "None"
        )
        content.addView(Button(this).apply {
            text = getString(R.string.copy_diagnostics)
            setOnClickListener {
                diagnostics = buildDiagnostics()
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(ClipData.newPlainText("Nomad DEX diagnostics", diagnostics))
                Toast.makeText(this@TroubleshootingActivity, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show()
            }
        })
        content.addView(Button(this).apply {
            text = getString(R.string.save_diagnostics)
            setOnClickListener {
                diagnostics = buildDiagnostics()
                startActivityForResult(
                    Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TITLE, "nomad-dex-diagnostics.txt")
                    },
                    SAVE_DIAGNOSTICS
                )
            }
        })
        content.addView(Button(this).apply {
            text = getString(R.string.clear_diagnostics)
            setOnClickListener {
                AdbDiagnostics.clear(this@TroubleshootingActivity)
                diagnostics = buildDiagnostics()
                diagnosticsOutput.text = diagnostics
            }
        })
        content.addView(CheckBox(this).apply {
            text = getString(R.string.force_motion_fallback)
            isChecked = pointerSettings.getBoolean(PointerSettings.FORCE_MOTION_FALLBACK, false)
            setOnCheckedChangeListener { _, checked ->
                pointerSettings.edit().putBoolean(PointerSettings.FORCE_MOTION_FALLBACK, checked).apply()
            }
        })
        content.addView(TextView(this).apply {
            text = getString(R.string.force_motion_fallback_description)
        })
        content.addView(CheckBox(this).apply {
            text = getString(R.string.verbose_diagnostics)
            isChecked = AdbDiagnostics.verboseEnabled(this@TroubleshootingActivity)
            setOnCheckedChangeListener { _, checked ->
                AdbDiagnostics.setVerboseEnabled(this@TroubleshootingActivity, checked)
            }
        })
        if (intent.getBooleanExtra(EXTRA_CAPTURE_AVAILABLE, false)) {
            content.addView(Button(this).apply {
                text = getString(R.string.capture_source_display)
                setOnClickListener {
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_CAPTURE_DISPLAY_SCREENSHOT, true))
                    finish()
                }
            })
        }
        val capture = currentCapture()
        if (capture != null) {
            content.addView(TextView(this).apply {
                text = getString(R.string.capture_privacy_warning)
            })
            content.addView(TextView(this).apply {
                text = getString(
                    R.string.capture_preview_description,
                    capture.width,
                    capture.height,
                    capture.displayId,
                    android.text.format.DateFormat.format("yyyy-MM-dd HH:mm:ss", capture.capturedAt)
                )
            })
            val preview = ImageView(this).apply {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(capture.file.absolutePath, options)
                if (options.outWidth > 0 && options.outHeight > 0) {
                    val maxPreviewDimension = 900
                    options.inSampleSize = maxOf(
                        1,
                        maxOf(options.outWidth, options.outHeight) / maxPreviewDimension
                    )
                    options.inJustDecodeBounds = false
                    setImageBitmap(BitmapFactory.decodeFile(capture.file.absolutePath, options))
                }
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                maxHeight = 480.dp
                maxWidth = resources.displayMetrics.widthPixels
            }
            content.addView(preview, matchWidth())
            content.addView(Button(this).apply {
                text = getString(R.string.save_source_display_capture)
                setOnClickListener {
                    startActivityForResult(
                        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "image/png"
                            putExtra(Intent.EXTRA_TITLE, "nomad-dex-source-display.png")
                        },
                        SAVE_CAPTURE
                    )
                }
            })
        }
        content.addView(TextView(this).apply {
            text = getString(R.string.detailed_diagnostics)
            textSize = 18f
            setPadding(0, 20.dp, 0, 4.dp)
        })
        diagnosticsOutput = TextView(this).apply {
            text = diagnostics
            textSize = 13f
            setPadding(8.dp, 8.dp, 8.dp, 8.dp)
        }
        content.addView(ScrollView(this).apply {
            isFillViewport = true
            isNestedScrollingEnabled = true
            addView(diagnosticsOutput)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            220.dp
        ))
        addSensitivityControl(
            content,
            pointerSettings,
            PointerSettings.POINTER_SENSITIVITY,
            "Pointer sensitivity"
        )
        addSensitivityControl(
            content,
            pointerSettings,
            PointerSettings.SCROLL_SENSITIVITY,
            "Scroll sensitivity"
        )
        addGestureControl(content, pointerSettings, PointerSettings.TOUCH_SLOP, "Touch movement threshold", 2, 30, 8)
        addGestureControl(content, pointerSettings, PointerSettings.SCROLL_SLOP, "Scroll movement threshold", 2, 30, 10)
        val savedPorts = getSharedPreferences(PORT_PREFERENCES, MODE_PRIVATE)
        val pairingPort = portInput(
            savedPorts.getInt(MANUAL_PAIRING_PORT, 0),
            getString(R.string.manual_pairing_port)
        )
        val connectionPort = portInput(
            savedPorts.getInt(MANUAL_CONNECTION_PORT, 0),
            getString(R.string.manual_connection_port)
        )
        content.addView(pairingPort, matchWidth())
        content.addView(connectionPort, matchWidth())
        content.addView(Button(this).apply {
            text = getString(R.string.save_manual_ports)
            setOnClickListener {
                val pairing = parsePort(pairingPort.text.toString())
                val connection = parsePort(connectionPort.text.toString())
                if (pairing == INVALID_PORT || connection == INVALID_PORT) {
                    Toast.makeText(this@TroubleshootingActivity, R.string.invalid_port, Toast.LENGTH_LONG).show()
                } else {
                    savedPorts.edit()
                        .putInt(MANUAL_PAIRING_PORT, pairing ?: 0)
                        .putInt(MANUAL_CONNECTION_PORT, connection ?: 0)
                        .apply()
                    setResult(RESULT_OK)
                    Toast.makeText(this@TroubleshootingActivity, R.string.manual_ports_saved, Toast.LENGTH_LONG).show()
                }
            }
        })
        content.addView(Button(this).apply {
            text = getString(R.string.pair_again)
            setOnClickListener {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_REPAIR, true))
                finish()
            }
        })
        content.addView(Button(this).apply {
            text = getString(R.string.open_wireless_settings)
            setOnClickListener {
                runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            }
        })
        content.addView(Button(this).apply {
            text = getString(R.string.open_app_settings)
            setOnClickListener {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.fromParts("package", packageName, null))
                    )
                }
            }
        })
        content.addView(Button(this).apply {
            text = getString(R.string.open_notification_settings)
            setOnClickListener {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    )
                }
            }
        })
        content.addView(Button(this).apply {
            text = getString(R.string.open_source_licenses)
            setOnClickListener {
                startActivity(Intent(this@TroubleshootingActivity, OpenSourceLicensesActivity::class.java))
            }
        })
        content.addView(Button(this).apply {
            text = getString(R.string.close)
            setOnClickListener { finish() }
        })
        content.gravity = Gravity.CENTER_VERTICAL
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            isNestedScrollingEnabled = true
            addView(content)
        })
    }

    private fun addStatusLine(parent: LinearLayout, label: String, value: String) {
        parent.addView(TextView(this).apply {
            text = "$label: $value"
            setPadding(0, 3.dp, 0, 3.dp)
        })
    }

    private fun oneUiVersion(): String =
        runCatching { Settings.System.getString(contentResolver, "sem_os_version") }
            .getOrNull()
            ?.takeIf(String::isNotBlank)
            ?: "Unavailable"

    private fun lastMeaningfulError(): String? =
        AdbDiagnostics.read(this).lastOrNull { entry ->
            listOf(" failed", "failure", " error", "denied", "unavailable").any {
                entry.contains(it, ignoreCase = true)
            }
        }

    private fun buildDiagnostics(): String = buildString {
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("One UI: ${oneUiVersion()}")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Firmware: ${Build.DISPLAY}")
        appendLine("DeX session: ${intent.getStringExtra(EXTRA_SESSION_STATUS) ?: "Unknown"}")
        val displayId = intent.getIntExtra(EXTRA_DISPLAY_ID, -1)
        val width = intent.getIntExtra(EXTRA_DISPLAY_WIDTH, 0)
        val height = intent.getIntExtra(EXTRA_DISPLAY_HEIGHT, 0)
        appendLine("DeX display: ${if (displayId > 0) "$displayId ${width}x$height" else "Not active"}")
        val activeBackend = if (displayId > 0) {
            getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE)
                .getString(
                    PointerSettings.ACTIVE_MOUSE_BACKEND,
                    intent.getStringExtra(EXTRA_MOUSE_BACKEND) ?: "Unknown"
                )
        } else "Not active"
        appendLine("Mouse input backend: $activeBackend")
        appendLine("Physical mouse: ${
            if (getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE)
                    .getBoolean(PointerSettings.PHYSICAL_MOUSE_CONNECTED, false)
            ) "Connected" else "Not detected"
        }")
        appendLine("Local network access: ${permissionStatus(EXTRA_LOCAL_NETWORK_ALLOWED)}")
        appendLine("Notifications: ${permissionStatus(EXTRA_NOTIFICATIONS_ALLOWED)}")
        appendLine("Local ADB identity present: ${intent.getBooleanExtra(EXTRA_IDENTITY_PRESENT, false)}")
        appendLine("Pairing exchange: ${pairingStatus()}")
        appendLine("Pairing port: ${formatPort(EXTRA_PAIRING_PORT)}")
        appendLine("Connection port: ${formatPort(EXTRA_CONNECTION_PORT)}")
        currentCapture()?.let { capture ->
            appendLine(
                "Last source display capture: display=${capture.displayId} ${capture.width}x${capture.height} " +
                    "bytes=${capture.bytes} at=${capture.capturedAt}"
            )
        }
        appendLine()
        appendLine("Latest status: ${intent.getStringExtra(EXTRA_STATUS) ?: "No diagnostic status available."}")
        append("Last failure: ${intent.getStringExtra(EXTRA_LAST_FAILURE) ?: lastMeaningfulError() ?: "None"}")
        appendLine()
        appendLine()
        appendLine("Recent ADB diagnostics:")
        AdbDiagnostics.read(this@TroubleshootingActivity).forEach { appendLine(it) }
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SAVE_CAPTURE && resultCode == RESULT_OK) {
            val saved = data?.data?.let(::saveCapture) ?: false
            Toast.makeText(
                this,
                if (saved) R.string.capture_saved else R.string.capture_save_failed,
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (requestCode != SAVE_DIAGNOSTICS || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val saved = runCatching {
            val output = contentResolver.openOutputStream(uri) ?: error("Unable to open diagnostics file")
            output.bufferedWriter(Charsets.UTF_8).use { it.write(diagnostics) }
        }.isSuccess
        Toast.makeText(
            this,
            if (saved) R.string.diagnostics_saved else R.string.diagnostics_save_failed,
            Toast.LENGTH_LONG
        ).show()
    }

    private fun saveCapture(uri: Uri): Boolean = runCatching {
        val capture = currentCapture() ?: error("No source display capture is available.")
        val output = contentResolver.openOutputStream(uri) ?: error("Unable to open capture destination.")
        capture.file.inputStream().use { input ->
            output.use { input.copyTo(it) }
        }
    }.isSuccess

    private fun currentCapture(): Capture? {
        val preferences = getSharedPreferences(CAPTURE_PREFERENCES, MODE_PRIVATE)
        val file = preferences.getString(CAPTURE_FILE, null)?.let(::File)?.takeIf(File::isFile) ?: return null
        val width = preferences.getInt(CAPTURE_WIDTH, 0)
        val height = preferences.getInt(CAPTURE_HEIGHT, 0)
        val displayId = preferences.getInt(CAPTURE_DISPLAY_ID, -1)
        if (width <= 0 || height <= 0 || displayId <= 0) return null
        return Capture(
            file,
            width,
            height,
            preferences.getLong(CAPTURE_BYTES, file.length()),
            displayId,
            preferences.getLong(CAPTURED_AT, file.lastModified())
        )
    }

    private data class Capture(
        val file: File,
        val width: Int,
        val height: Int,
        val bytes: Long,
        val displayId: Int,
        val capturedAt: Long
    )

    private fun pairingStatus(): String =
        when (intent.getStringExtra(EXTRA_PAIRING_EVIDENCE)) {
            PairingEvidence.CONFIRMED.name -> "Confirmed by pairing protocol; device authorization may change"
            PairingEvidence.PAIRING_FAILED.name -> "Not confirmed (last pairing attempt failed or was interrupted)"
            PairingEvidence.IDENTITY_CHANGED.name -> "Local identity changed since pairing; pair again"
            PairingEvidence.NO_IDENTITY.name -> "No local identity"
            else -> "Unknown (local identity alone does not confirm pairing)"
        }

    private fun formatPort(extra: String): String =
        intent.getIntExtra(extra, -1).takeIf { it > 0 }?.toString() ?: "Not discovered"

    private fun permissionStatus(extra: String): String =
        if (intent.getBooleanExtra(extra, false)) "Allowed" else "Not allowed"

    private fun portInput(port: Int, hint: String) = EditText(this).apply {
        inputType = android.text.InputType.TYPE_CLASS_NUMBER
        this.hint = if (port == 0) hint else "$hint ($port)"
        if (port != 0) setText(port.toString())
        setSingleLine(true)
    }

    private fun addSensitivityControl(
        parent: LinearLayout,
        preferences: android.content.SharedPreferences,
        key: String,
        label: String
    ) {
        val sensitivity = preferences.getFloat(key, PointerSettings.DEFAULT_SENSITIVITY)
            .coerceIn(0.25f, 3f)
        val value = TextView(this)
        fun updateLabel(amount: Float) {
            value.text = "$label: ${String.format(java.util.Locale.US, "%.2f", amount)}×"
        }

        updateLabel(sensitivity)
        parent.addView(value)
        parent.addView(SeekBar(this).apply {
            max = 110
            progress = ((sensitivity - 0.25f) * 40).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    val amount = 0.25f + progress / 40f
                    updateLabel(amount)
                    preferences.edit().putFloat(key, amount).apply()
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
            })
        })
    }

    private fun addGestureControl(
        parent: LinearLayout,
        preferences: android.content.SharedPreferences,
        key: String,
        label: String,
        minimum: Int,
        maximum: Int,
        default: Int
    ) {
        val value = preferences.getInt(key, default).coerceIn(minimum, maximum)
        val text = TextView(this)
        fun updateLabel(amount: Int) {
            text.text = "$label: ${amount}${if (key == PointerSettings.TOUCH_SLOP ||
                key == PointerSettings.SCROLL_SLOP
            ) " px" else " ms"}"
        }
        updateLabel(value)
        parent.addView(text)
        parent.addView(SeekBar(this).apply {
            max = maximum - minimum
            progress = value - minimum
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    val amount = minimum + progress
                    updateLabel(amount)
                    preferences.edit().putInt(key, amount).apply()
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
            })
        })
    }

    private fun parsePort(value: String): Int? {
        if (value.isBlank()) return null
        return value.toIntOrNull()?.takeIf { it in 1..65535 } ?: INVALID_PORT
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    companion object {
        const val CAPTURE_PREFERENCES = "diagnostic_screenshot"
        const val CAPTURE_FILE = "file"
        const val CAPTURE_WIDTH = "width"
        const val CAPTURE_HEIGHT = "height"
        const val CAPTURE_BYTES = "bytes"
        const val CAPTURE_DISPLAY_ID = "display_id"
        const val CAPTURED_AT = "captured_at"
        const val EXTRA_CAPTURE_AVAILABLE = "com.denartes.nomad.dex.TROUBLESHOOTING_CAPTURE_AVAILABLE"
        const val EXTRA_CAPTURE_DISPLAY_SCREENSHOT = "com.denartes.nomad.dex.TROUBLESHOOTING_CAPTURE_DISPLAY"
        private const val SAVE_DIAGNOSTICS = 1
        private const val SAVE_CAPTURE = 2
        private const val INVALID_PORT = -1
        private const val PORT_PREFERENCES = "troubleshooting_ports"
        private const val MANUAL_PAIRING_PORT = "manual_pairing_port"
        private const val MANUAL_CONNECTION_PORT = "manual_connection_port"
        const val EXTRA_STATUS = "com.denartes.nomad.dex.TROUBLESHOOTING_STATUS"
        const val EXTRA_LAST_FAILURE = "com.denartes.nomad.dex.TROUBLESHOOTING_LAST_FAILURE"
        const val EXTRA_IDENTITY_PRESENT = "com.denartes.nomad.dex.TROUBLESHOOTING_IDENTITY_PRESENT"
        const val EXTRA_PAIRING_EVIDENCE = "com.denartes.nomad.dex.TROUBLESHOOTING_PAIRING_EVIDENCE"
        const val EXTRA_REPAIR = "com.denartes.nomad.dex.TROUBLESHOOTING_REPAIR"
        const val EXTRA_PAIRING_PORT = "com.denartes.nomad.dex.TROUBLESHOOTING_PAIRING_PORT"
        const val EXTRA_CONNECTION_PORT = "com.denartes.nomad.dex.TROUBLESHOOTING_CONNECTION_PORT"
        const val EXTRA_LOCAL_NETWORK_ALLOWED = "com.denartes.nomad.dex.TROUBLESHOOTING_LOCAL_NETWORK"
        const val EXTRA_NOTIFICATIONS_ALLOWED = "com.denartes.nomad.dex.TROUBLESHOOTING_NOTIFICATIONS"
        const val EXTRA_SESSION_STATUS = "com.denartes.nomad.dex.TROUBLESHOOTING_SESSION_STATUS"
        const val EXTRA_DISPLAY_ID = "com.denartes.nomad.dex.TROUBLESHOOTING_DISPLAY_ID"
        const val EXTRA_DISPLAY_WIDTH = "com.denartes.nomad.dex.TROUBLESHOOTING_DISPLAY_WIDTH"
        const val EXTRA_DISPLAY_HEIGHT = "com.denartes.nomad.dex.TROUBLESHOOTING_DISPLAY_HEIGHT"
        const val EXTRA_MOUSE_BACKEND = "com.denartes.nomad.dex.TROUBLESHOOTING_MOUSE_BACKEND"
    }
}
