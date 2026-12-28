package app.houseremote

import app.houseremote.protocol.Playing
import app.houseremote.protocol.Video
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SeekTest {

    private val test = TestScope()
    private val jumps = mutableListOf<Pair<Video, Long>>()
    private val seek = Seek({ test.currentTime }) { video, position -> jumps += video to position }

    /** Of 100 seconds, and paused in the middle. */
    private val paused =
        Playing(Video("app", 1, "A video", 100_000), 50_000, since = 0, speed = 0.0, isPaused = true, canJump = true)

    private suspend fun follow(playing: Playing?) = seek.follow(flowOf(playing), 100f)

    @Test
    fun `the video jumps once, when the finger lifts`() = test.runTest {
        follow(paused)
        seek.touch()
        seek.grab()
        seek.pull(.1f)
        seek.pull(.05f)
        follow(paused.copy(position = 51_000))
        assertEquals(65_000, seek.shown)
        assertEquals(emptyList<Any>(), jumps)
        seek.drop()
        seek.leave()
        assertEquals(listOf(paused.video to 65_000L), jumps)
        assertEquals(65_000, seek.shown)
    }

    @Test
    fun `a pull stops at the ends, and comes back from there at once`() = test.runTest {
        follow(paused)
        seek.grab()
        seek.pull(-3f)
        assertEquals(0, seek.shown)
        seek.pull(.25f)
        assertEquals(25_000, seek.shown)
        seek.pull(3f)
        assertEquals(100_000, seek.shown)
    }

    @Test
    fun `a pull does nothing to another video, also one as long, or when the finger is taken away`() = test.runTest {
        for (next in listOf(null, paused.copy(paused.video.copy(session = 2)))) {
            follow(paused)
            seek.grab()
            follow(next)
            seek.pull(.1f)
            seek.drop()
            seek.leave()
        }
        seek.grab()
        seek.leave()
        seek.drop()
        assertEquals(emptyList<Any>(), jumps)
    }

    @Test
    fun `a video that plays counts to its end`() = test.runTest {
        val following = launch { follow(paused.copy(speed = 1.0, isPaused = false)) }
        advanceTimeBy(2_001)
        assertEquals(52_000, seek.shown)
        assertEquals(50_000, seek.spoken) // a screen reader hears less of it
        advanceTimeBy(29_000)
        assertEquals(80_000, seek.spoken)
        following.join()
        assertEquals(50_000, currentTime)
        assertEquals(100_000, seek.shown)
    }

    @Test
    fun `the steps of a screen reader start from where the video is, and stay in it`() = test.runTest {
        val following = launch { follow(paused.copy(speed = 1.0, isPaused = false)) }
        advanceTimeBy(20_001)
        following.cancel()
        // It heard that half is over, and asks for five hundredths more and less.
        seek.step(.55f)
        assertEquals(75_000L, jumps.last().second)
        seek.step(.3f)
        assertEquals(30_000L, jumps.last().second)
        seek.step(-.05f)
        assertEquals(0L, jumps.last().second)
        seek.step(1.05f)
        assertEquals(100_000L, jumps.last().second)
    }

    @Test
    fun `hours show only when there are some`() {
        val expected = listOf("0:00" to 999L, "12:04" to 724_000L, "59:59" to 3_599_999L, "1:02:05" to 3_725_000L)
        assertEquals(expected.map { it.first }, expected.map { clock(it.second) })
    }
}
