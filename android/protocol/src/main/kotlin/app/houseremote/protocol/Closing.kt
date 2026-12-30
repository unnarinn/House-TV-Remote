package app.houseremote.protocol

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Only closing a socket stops a blocked read, so cancelling does that. The read then fails, which is thrown as the
 * cancellation that caused it.
 */
suspend fun <S : AutoCloseable, T> S.useUntilCancelled(work: suspend CoroutineScope.(S) -> T): T =
    try {
        coroutineScope {
            val hangUp =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        close()
                    }
                }
            try {
                work(this@useUntilCancelled)
            } finally {
                hangUp.cancel()
            }
        }
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        throw e
    }
