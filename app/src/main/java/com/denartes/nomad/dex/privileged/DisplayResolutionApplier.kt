package com.denartes.nomad.dex.privileged

import java.util.concurrent.TimeUnit

internal class DisplayResolutionApplier(
    private val nowMillis: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) }
) {
    fun apply(isApplied: () -> Boolean, request: () -> Unit): Boolean {
        val deadline = nowMillis() + 15_000
        var nextRequest = nowMillis()
        while (nowMillis() < deadline) {
            if (isApplied()) return true
            if (nowMillis() >= nextRequest) {
                request()
                nextRequest = nowMillis() + 1_000
            }
            if (isApplied()) return true
            val remaining = deadline - nowMillis()
            if (remaining > 0) sleep(minOf(100L, remaining))
        }
        return isApplied()
    }
}
