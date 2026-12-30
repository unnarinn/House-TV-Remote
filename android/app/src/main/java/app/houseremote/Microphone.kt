package app.houseremote

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.houseremote.protocol.VOICE_RATE
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** A tenth of a second, in bytes. */
private const val PIECE = VOICE_RATE * 2 / 10

/** The loudness is measured this often within a piece, so that the light behind Select follows every syllable. */
private const val STEP = PIECE / 5

/** The quietest and the loudest that make a difference, in decibels below the loudest that can be recorded. */
private const val QUIET = -55.0
private const val LOUD = -30.0

/** Nobody reads a question and answers it sooner than this. Android by itself took 22 to 98 ms on a slow emulator. */
private const val FASTEST_FINGER_MS = 500L

fun Context.mayRecord() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/**
 * Asks for the microphone, and does [talk] when it is given. Once it is refused for good, which on most phones takes
 * two refusals, Android shows no question any more, and says so only by answering at once. Then the app's page in the
 * phone's settings opens, where it can still be given.
 *
 * Android's shouldShowRequestPermissionRationale cannot tell that it is refused for good. It is false then, but also
 * after a question that was closed without an answer.
 */
@Composable
fun askForMicrophone(talk: () -> Unit): () -> Unit {
    val context = LocalContext.current
    var askedAt by remember { mutableStateOf<Long?>(null) }
    val question =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGiven ->
            val wasInstant = askedAt?.let { SystemClock.elapsedRealtime() - it < FASTEST_FINGER_MS } == true
            askedAt = null
            if (isGiven) {
                talk()
            } else if (wasInstant) {
                val page = Uri.fromParts("package", context.packageName, null)
                try {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, page))
                } catch (_: ActivityNotFoundException) {} // a managed phone can have its settings hidden
            }
        }
    return {
        if (askedAt == null) { // Android answers a second question at once, with no, while the first is open
            askedAt = SystemClock.elapsedRealtime()
            question.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

/**
 * What the phone's microphone hears, for as long as it is collected. Ends if the microphone cannot be used.
 * [onLoudness] is told how loud it is, from 0 to 1.
 */
@SuppressLint("MissingPermission") // lint does not see that mayRecord checks it
fun microphone(context: Context, onLoudness: (Float) -> Unit): Flow<ByteArray> = flow {
    if (!context.mayRecord()) return@flow
    val channel = AudioFormat.CHANNEL_IN_MONO
    val format = AudioFormat.ENCODING_PCM_16BIT
    val room = maxOf(AudioRecord.getMinBufferSize(VOICE_RATE, channel, format), 4 * PIECE)
    val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, VOICE_RATE, channel, format, room)
    try {
        if (recorder.state != AudioRecord.STATE_INITIALIZED) return@flow
        recorder.startRecording()
        while (true) {
            val samples = ByteArray(PIECE)
            for (at in 0 until PIECE step STEP) {
                if (recorder.read(samples, at, STEP) <= 0) return@flow
                onLoudness(loudness(ByteBuffer.wrap(samples, at, STEP)))
            }
            emit(samples)
        }
    } finally {
        recorder.release()
    }
}
    .flowOn(Dispatchers.IO)

private fun loudness(sound: ByteBuffer): Float {
    val samples = sound.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val count = samples.remaining()
    var squares = 0.0
    while (samples.hasRemaining()) squares += (samples.get() / 32_768.0).pow(2)
    val decibels = 10 * log10(squares / count)
    return ((decibels - QUIET) / (LOUD - QUIET)).coerceIn(0.0, 1.0).toFloat()
}
