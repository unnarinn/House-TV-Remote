package app.houseremote.protocol

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Far above any real message, so a corrupt length cannot make the app allocate gigabytes. */
internal const val MAX_MESSAGE = 1 shl 20

/** Reads one message: its length as a varint, then that many bytes. Returns null when the other side closed cleanly. */
internal fun InputStream.readFrame(): ByteArray? {
    var length = 0
    var shift = 0
    while (true) {
        val byte = read()
        if (byte < 0) return if (shift == 0) null else throw EOFException("closed inside a length")
        length = length or ((byte and 0x7f) shl shift)
        if (byte and 0x80 == 0) break
        shift += 7
        if (shift > 21) throw IOException("length is too long")
    }
    if (length > MAX_MESSAGE) throw IOException("message of $length bytes")
    val frame = ByteArray(length)
    var filled = 0
    while (filled < length) {
        val count = read(frame, filled, length - filled)
        if (count < 0) throw EOFException("closed inside a message")
        filled += count
    }
    return frame
}

/** Writes length and message in one call, so they leave in one encrypted record. */
internal fun OutputStream.writeFrame(message: ByteArray) {
    val prefix = ArrayList<Byte>(4)
    var rest = message.size
    while (rest > 0x7f) {
        prefix += ((rest and 0x7f) or 0x80).toByte()
        rest = rest ushr 7
    }
    prefix += rest.toByte()
    write(prefix.toByteArray() + message)
    flush()
}
