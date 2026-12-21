package com.denartes.nomad.dex

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class OpenSourceLicensesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp, 24.dp, 24.dp, 24.dp)
        }
        content.addView(TextView(this).apply {
            text = getString(R.string.open_source_licenses)
            textSize = 24f
        })
        listOf(
            R.string.project_license to "LICENSE",
            R.string.third_party_licenses to "LICENSE-THIRD-PARTY",
            R.string.attribution_notice to "NOTICE"
        ).forEach { (heading, asset) ->
            content.addView(TextView(this).apply {
                text = getString(heading)
                textSize = 18f
                setPadding(0, 20.dp, 0, 4.dp)
            })
            content.addView(TextView(this).apply {
                text = assets.open(asset).bufferedReader(Charsets.UTF_8).use { it.readText() }
                textSize = 14f
                setLineSpacing(2.dp.toFloat(), 1f)
            })
        }
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        })
    }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
}
