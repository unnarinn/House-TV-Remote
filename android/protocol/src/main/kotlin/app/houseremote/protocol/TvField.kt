package app.houseremote.protocol

// Android's InputType: what kind of text it is, and a variation of that.
private const val KIND = 0x00f
private const val VARIATION = 0xff0
private const val TEXT = 1
private const val NUMBER = 2
private const val PASSWORD = 0x080
private const val WEB_PASSWORD = 0x0e0
private const val PIN = 0x010

// Android's imeOptions.
private const val ACTION = 0xff
private const val NO_ACTION = 1
private const val ENTER_IS_A_KEY = 0x40000000

/**
 * A text field that is open on the TV. [counter] goes up with each change of its [text], and [hint] is what it says
 * while it is empty. [action] is what Enter does, as in Android's EditorInfo, or 0 when Enter is only a key.
 */
data class TvField(
    val id: Int,
    val counter: Int,
    val text: String,
    val hint: String,
    val action: Int,
    val isNumber: Boolean,
    val isSecret: Boolean,
)

/** Null when no field is open. */
internal fun FieldReport.read(): TvField? {
    val editor = editor?.takeIf { it.input_type != 0 } ?: return null
    val kind = editor.input_type and KIND
    val variation = editor.input_type and VARIATION
    val action = editor.ime_options and ACTION
    return TvField(
        editor.id,
        text?.counter ?: 0,
        text?.text.orEmpty(),
        editor.hint,
        action = if (action == NO_ACTION || editor.ime_options and ENTER_IS_A_KEY != 0) 0 else action,
        isNumber = kind == NUMBER,
        isSecret =
            kind == TEXT && (variation == PASSWORD || variation == WEB_PASSWORD) || kind == NUMBER && variation == PIN,
    )
}

/** The one piece in which two texts differ. An emoji is never split. */
internal fun change(before: String, after: String): Change {
    val start = before.commonPrefixWith(after).length
    val same = before.drop(start).commonSuffixWith(after.drop(start)).length
    return Change(start, before.length - same, after.substring(start, after.length - same))
}
