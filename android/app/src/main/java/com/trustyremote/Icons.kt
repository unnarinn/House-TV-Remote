package com.trustyremote

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The icons in design/icons, as Compose needs them. */
object Icons {
    val Add = icon(line = "M12 5v14M5 12h14")
    val Open = icon(line = "M5.2 8.8 12 15.5l6.8-6.7")
    val Power = icon(line = "M12 3.6v8M7 6.7a7.4 7.4 0 1 0 10 0")
    val Up = icon(line = "M5.2 15.2 12 8.5l6.8 6.7")
    val Right = icon(line = "M8.8 5.2 15.5 12l-6.7 6.8")
    val Down = icon(line = "M5.2 8.8 12 15.5l6.8-6.7")
    val Left = icon(line = "M15.2 5.2 8.5 12l6.7 6.8")
    val Back = icon(line = "M10.8 5.5 4.3 12l6.5 6.5M4.8 12H20")
    val PlayPause = icon(solid = "M3.6 6.5v11L11.9 12z", line = "M16 6.4v11.2M20.7 6.4v11.2")
    val VolumeUp = icon(line = "M5.5 12h13M12 5.5v13")
    val VolumeDown = icon(line = "M5.5 12h13")
    val Home = icon(solid = "M4.6 11.1 12 4.8l7.4 6.3v8.1h-5v-4.7H9.6v4.7h-5z")
    val Mute = icon(solid = "M3.4 9.7v4.6h3.2l4.4 3.7V6L6.6 9.7z", line = "m15.6 9.5 5 5M20.6 9.5l-5 5")
    val Erase =
        icon(
            line = "M9 5.5h9.5a2.5 2.5 0 0 1 2.5 2.5v8a2.5 2.5 0 0 1-2.5 2.5H9L3 12zM11.5 9.5l5 5M16.5 9.5l-5 5",
        )

    private fun icon(line: String? = null, solid: String? = null): ImageVector {
        val ink = SolidColor(Color.Black)
        val builder =
            ImageVector.Builder(
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            )
        fun add(path: String, fill: SolidColor?, width: Float) =
            builder.addPath(
                pathData = PathParser().parsePathString(path).toNodes(),
                fill = fill,
                stroke = ink,
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        solid?.let { add(it, fill = ink, width = 1.8f) }
        line?.let { add(it, fill = null, width = 2.7f) }
        return builder.build()
    }
}
