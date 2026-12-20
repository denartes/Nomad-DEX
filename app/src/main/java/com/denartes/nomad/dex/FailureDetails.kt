package com.denartes.nomad.dex

object FailureDetails {
    fun describe(stage: String, failure: Throwable, redact: String? = null): String {
        val seen = mutableSetOf<Throwable>()
        val causes = mutableListOf<String>()
        var current: Throwable? = failure
        while (current != null && seen.add(current) && causes.size < 8) {
            val message = current.message?.let {
                if (redact.isNullOrEmpty()) it else it.replace(redact, "[redacted]")
            }
            causes.add(current.javaClass.simpleName + (message?.let { ": $it" } ?: ""))
            current = current.cause
        }
        return "$stage: ${causes.joinToString(" → ")}"
    }
}
