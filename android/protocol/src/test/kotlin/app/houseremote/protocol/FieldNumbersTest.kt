package app.houseremote.protocol

import com.squareup.wire.Message
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The bytes follow published descriptions of the messages. The fakes of the other tests are made from the same .proto
 * files as the app, so they understand a wrong number too.
 */
class FieldNumbersTest {

    private val hex = CodeFormat(3, 6)

    private val pairing =
        listOf(
            PairingMessage(2, 200, request = PairingRequest("a", "b")) to
                listOf(8, 2, 16, 200, 1, 82, 6, 10, 1, 97, 18, 1, 98),
            PairingMessage(request_ack = Empty()) to listOf(90, 0),
            PairingMessage(options = PairingOptions(listOf(hex), listOf(hex), 1)) to
                listOf(162, 1, 14, 10, 4, 8, 3, 16, 6, 18, 4, 8, 3, 16, 6, 24, 1),
            PairingMessage(configuration = PairingConfiguration(hex, 1)) to
                listOf(242, 1, 8, 10, 4, 8, 3, 16, 6, 16, 1),
            PairingMessage(configuration_ack = Empty()) to listOf(250, 1, 0),
            PairingMessage(secret = Secret("a".encodeUtf8())) to listOf(194, 2, 3, 10, 1, 97),
            PairingMessage(secret_ack = Secret("a".encodeUtf8())) to listOf(202, 2, 3, 10, 1, 97),
        )

    private val toTv =
        listOf(
            ToTv(configure = Configure(639, DeviceInfo("a", "b", 1, "c", "d", "e"))) to
                listOf(10, 22, 8, 255, 4, 18, 17, 10, 1, 97, 18, 1, 98, 24, 1, 34, 1, 99, 42, 1, 100, 50, 1, 101),
            ToTv(set_active = SetActive(611)) to listOf(18, 3, 8, 227, 4),
            ToTv(ping_response = PingResponse(25)) to listOf(74, 2, 8, 25),
            ToTv(key = KeyInject(24, 1)) to listOf(82, 4, 8, 24, 16, 1),
            ToTv(text_edit = TextEdit(1, 4, listOf(Edit(change = Change(2, 3, "a")), Edit(action = FieldAction(3))))) to
                listOf(170, 1, 21, 8, 1, 16, 4, 26, 9, 18, 7, 8, 2, 16, 3, 26, 1, 97, 26, 4, 42, 2, 8, 3),
            ToTv(voice_begin = VoiceBegin(1, 16_000, 16, 2)) to listOf(242, 1, 9, 8, 1, 80, 128, 125, 88, 16, 96, 2),
            ToTv(voice_sound = "a".encodeUtf8()) to listOf(250, 1, 1, 97),
            ToTv(voice_end = VoiceEnd(1)) to listOf(130, 2, 2, 8, 1),
            ToTv(open_link = OpenLink("a", "b", true)) to listOf(210, 5, 8, 10, 1, 97, 18, 1, 98, 24, 1),
        )

    private val fromTv =
        listOf(
            FromTv(configure = Configure(1)) to listOf(10, 2, 8, 1),
            FromTv(features_ready = FeaturesReady()) to listOf(18, 0),
            FromTv(error = TvError(7, ToTv(key = KeyInject(1)))) to listOf(26, 8, 8, 7, 18, 4, 82, 2, 8, 1),
            FromTv(ping = PingRequest(25)) to listOf(66, 2, 8, 25),
            FromTv(text_field = FieldReport(Editor(1, 2, 3, "a", "b"), TextState(4, "c"))) to
                listOf(162, 1, 21, 10, 12, 8, 1, 16, 2, 24, 3, 82, 1, 97, 98, 1, 98, 18, 5, 8, 4, 18, 1, 99),
            FromTv(keyboard = KeyboardReport(true)) to listOf(170, 1, 2, 8, 1),
            FromTv(text = TextReport(true, TextState(4))) to listOf(178, 1, 6, 8, 1, 18, 2, 8, 4),
            FromTv(voice_end = VoiceEnd(1)) to listOf(250, 1, 2, 8, 1),
            FromTv(power = Power(true)) to listOf(194, 2, 2, 8, 1),
            FromTv(volume = VolumeState(2, 15, 5, true)) to listOf(146, 3, 8, 32, 2, 48, 15, 56, 5, 64, 1),
        )

    private val shield =
        listOf(
            Envelope(1, "a".encodeUtf8(), 1, 3) to listOf(8, 1, 18, 1, 97, 24, 1, 32, 3),
            Hello(1, "a", 1, 9920) to listOf(8, 1, 18, 1, 97, 24, 1, 40, 192, 77),
            Command(0, "a".encodeUtf8()) to listOf(8, 0, 18, 1, 97),
            AccessLevel(1000) to listOf(8, 232, 7),
            TypedCode("a", "b") to listOf(10, 1, 97, 18, 1, 98),
            CodeAnswer(1, "a".encodeUtf8(), "b".encodeUtf8()) to listOf(8, 1, 26, 1, 97, 34, 1, 98),
            ShieldAppList(listOf(ShieldListedApp("a", "b", true))) to listOf(10, 8, 10, 1, 97, 18, 1, 98, 48, 1),
            StartApp("a") to listOf(10, 1, 97),
            StartAnswer(1) to listOf(8, 1),
        )

    private val cast =
        listOf(
            CastMessage(0, "a", "b", "c", 0, "d") to listOf(8, 0, 18, 1, 97, 26, 1, 98, 34, 1, 99, 40, 0, 50, 1, 100),
        )

    /** In front of each value stands the number of its field times 8, plus 2 when a length follows. */
    @Test
    fun `every field has the number that real TVs know it by`() {
        val messages: List<Pair<Message<*, *>, List<Int>>> = pairing + toTv + fromTv + shield + cast
        for ((message, bytes) in messages) {
            assertEquals("$message", bytes, message.encode().map { it.toUByte().toInt() })
        }
    }
}
