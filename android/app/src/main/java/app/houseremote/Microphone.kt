package app.houseremote

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import app.houseremote.protocol.VOICE_RATE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** A tenth of a second, in bytes. */
private const val PIECE = VOICE_RATE * 2 / 10

fun Context.mayRecord() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** What the phone's microphone hears, for as long as it is collected. Ends if the microphone cannot be used. */
@SuppressLint("MissingPermission") // lint does not see that mayRecord checks it
fun microphone(context: Context): Flow<ByteArray> = flow {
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
            val size = recorder.read(samples, 0, PIECE)
            if (size <= 0) break
            emit(samples.copyOf(size))
        }
    } finally {
        recorder.release()
    }
}
    .flowOn(Dispatchers.IO)
