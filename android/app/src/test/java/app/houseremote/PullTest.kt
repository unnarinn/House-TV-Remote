package app.houseremote

import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val FRAME_MS = 16L

@OptIn(ExperimentalCoroutinesApi::class)
class PullTest {

    private val test = TestScope()
    private val frames =
        object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                delay(FRAME_MS)
                return onFrame(test.currentTime * 1_000_000)
            }
        }
    private var closed = 0
    private val pull = Pull(test.backgroundScope + frames, enough = 80f) { closed++ }

    @Test
    fun `a sheet that moves right before the finger lifts still goes back`() = test.runTest {
        pull.by(30f)
        pull.by(10f)
        pull.letGo()
        advanceTimeBy(2_000)
        assertEquals(0f, pull.down)
        assertEquals(0, closed)
    }

    @Test
    fun `the last bit of a pull counts towards closing`() = test.runTest {
        pull.by(70f)
        pull.by(20f)
        pull.letGo()
        assertEquals(1, closed)
    }

    @Test
    fun `a sheet that is caught on its way back stays with the finger`() = test.runTest {
        pull.by(40f)
        pull.letGo()
        advanceTimeBy(5 * FRAME_MS)
        pull.by(10f)
        val caught = pull.down
        assertTrue("$caught", caught > 10f && caught < 50f)
        advanceTimeBy(2_000)
        assertEquals(caught, pull.down)
    }
}
