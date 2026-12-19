package app.nomaddex

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class TroubleshootingActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val diagnostics = buildString {
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Local network access: ${permissionStatus(EXTRA_LOCAL_NETWORK_ALLOWED)}")
            appendLine("Notifications: ${permissionStatus(EXTRA_NOTIFICATIONS_ALLOWED)}")
            appendLine("Wireless debugging paired: ${intent.getBooleanExtra(EXTRA_PAIRED, false)}")
            appendLine("Pairing port: ${formatPort(EXTRA_PAIRING_PORT)}")
            appendLine("Connection port: ${formatPort(EXTRA_CONNECTION_PORT)}")
            appendLine()
            append("Latest status: ${intent.getStringExtra(EXTRA_STATUS) ?: "No diagnostic status available."}")
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp, 24.dp, 24.dp, 24.dp)
        }
        content.addView(TextView(this).apply {
            text = getString(R.string.troubleshooting)
            textSize = 24f
        })
        content.addView(TextView(this).apply {
            text = diagnostics
            textSize = 15f
            setPadding(0, 20.dp, 0, 20.dp)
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
            text = getString(R.string.close)
            setOnClickListener { finish() }
        })
        content.gravity = Gravity.CENTER_VERTICAL
        setContentView(content)
    }

    private fun formatPort(extra: String): String =
        intent.getIntExtra(extra, -1).takeIf { it > 0 }?.toString() ?: "Not discovered"

    private fun permissionStatus(extra: String): String =
        if (intent.getBooleanExtra(extra, false)) "Allowed" else "Not allowed"

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_STATUS = "app.nomaddex.TROUBLESHOOTING_STATUS"
        const val EXTRA_PAIRED = "app.nomaddex.TROUBLESHOOTING_PAIRED"
        const val EXTRA_PAIRING_PORT = "app.nomaddex.TROUBLESHOOTING_PAIRING_PORT"
        const val EXTRA_CONNECTION_PORT = "app.nomaddex.TROUBLESHOOTING_CONNECTION_PORT"
        const val EXTRA_LOCAL_NETWORK_ALLOWED = "app.nomaddex.TROUBLESHOOTING_LOCAL_NETWORK"
        const val EXTRA_NOTIFICATIONS_ALLOWED = "app.nomaddex.TROUBLESHOOTING_NOTIFICATIONS"
    }
}
