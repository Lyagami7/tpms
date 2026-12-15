package com.tpms.app.service

import kotlinx.coroutines.CancellationException

/** [runCatching] for coroutines: failures are caught, cancellation is rethrown. */
internal inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
