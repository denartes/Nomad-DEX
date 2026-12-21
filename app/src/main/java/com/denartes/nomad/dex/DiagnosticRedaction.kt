package com.denartes.nomad.dex

private val diagnosticTokenPattern = Regex("(?i)(?<![0-9a-f])[0-9a-f]{64}(?![0-9a-f])")

internal fun redactDiagnosticTokens(message: String): String =
    diagnosticTokenPattern.replace(message, "[redacted]")
