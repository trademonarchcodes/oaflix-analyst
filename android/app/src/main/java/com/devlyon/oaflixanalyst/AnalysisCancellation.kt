package com.devlyon.oaflixanalyst

import kotlinx.coroutines.CancellationException

/** One cancellation signal per analysis, including native inference. */
class AnalysisCancellation {
    @Volatile
    var isRequested: Boolean = false
        private set

    private var nativeAbort: (() -> Unit)? = null

    @Synchronized
    fun request() {
        if (isRequested) return
        isRequested = true
        runCatching { nativeAbort?.invoke() }
    }

    // Synchronize installation/removal with request() so native memory
    // cannot be accessed after the owner removes the callback and frees it.
    @Synchronized
    fun attachNativeAbort(abort: () -> Unit) {
        kotlin.check(nativeAbort == null) { "An abort callback is already registered." }
        nativeAbort = abort
        if (isRequested) runCatching { abort() }
    }

    @Synchronized
    fun detachNativeAbort() {
        nativeAbort = null
    }

    fun check() {
        if (isRequested) throw CancellationException("Analysis cancelled")
    }
}

internal object AnalysisRunPolicy {
    fun isBusy(status: String?): Boolean = status == "running" || status == "cancelling"

    fun terminalStatus(cancelRequested: Boolean, succeeded: Boolean): String = when {
        cancelRequested -> "cancelled"
        succeeded -> "completed"
        else -> "failed"
    }

    fun restoreAfterInterruption(status: String): String =
        if (isBusy(status)) "cancelled" else status
}
