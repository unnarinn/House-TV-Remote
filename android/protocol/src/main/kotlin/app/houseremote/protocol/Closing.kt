package app.houseremote.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Only closing a socket stops a blocked read, so cancelling does that. */
suspend fun <S : AutoCloseable, T> S.useUntilCancelled(work: suspend CoroutineScope.(S) -> T): T = coroutineScope {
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
