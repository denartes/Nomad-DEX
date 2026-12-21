package com.denartes.nomad.dex

internal class DecoderBackpressure(
    private val nowMillis: () -> Long,
    private val waitMillis: (Long) -> Unit,
    private val timeoutMillis: Long = 5_000,
    private val dequeueTimeoutMicros: Long = 10_000,
    private val retryDelayMillis: Long = 5
) {
    fun acquireInputBuffer(
        tryAgainLater: Int,
        isStopped: () -> Boolean,
        dequeue: (Long) -> Int,
        drainOutput: () -> Unit
    ): Int {
        val deadline = nowMillis() + timeoutMillis
        while (true) {
            check(!isStopped()) { "Video decoding stopped while waiting for an input buffer." }
            check(nowMillis() < deadline) { "Video decoder input buffer timed out after ${timeoutMillis}ms." }
            val index = dequeue(dequeueTimeoutMicros)
            if (index >= 0) return index
            check(index == tryAgainLater) { "Unexpected decoder input status $index." }
            drainOutput()
            check(!isStopped()) { "Video decoding stopped while waiting for an input buffer." }
            val remaining = deadline - nowMillis()
            check(remaining > 0) { "Video decoder input buffer timed out after ${timeoutMillis}ms." }
            waitMillis(minOf(retryDelayMillis, remaining))
        }
    }
}

internal object ViewerFailureDetails {
    const val EXTRA_FAILURE = "com.denartes.nomad.dex.VIEWER_FAILURE"

    fun fromThrowable(failure: Throwable): String =
        "${failure.javaClass.simpleName}: ${(failure.message ?: "No additional details").take(1000)}"

    fun forTroubleshooting(reason: String?): String =
        reason?.takeIf(String::isNotBlank)?.let { "Viewer: $it" } ?: "Viewer failed without an error description."
}
