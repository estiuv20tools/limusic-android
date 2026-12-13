package com.simohypers.limusic.ui.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

private fun icon(
    name: String,
    draw: PathBuilder.() -> Unit,
): ImageVector =
    ImageVector
        .Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .apply { path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd, pathBuilder = draw) }
        .build()

/** A screen on a stand. */
val LimusicIcons.Tv: ImageVector by lazy {
    icon("Tv") {
        // Frame, with the screen cut out of it.
        moveTo(3f, 4f)
        horizontalLineTo(21f)
        verticalLineTo(17f)
        horizontalLineTo(3f)
        close()
        moveTo(5f, 6f)
        verticalLineTo(15f)
        horizontalLineTo(19f)
        verticalLineTo(6f)
        close()
        // Stand.
        moveTo(8f, 18f)
        horizontalLineTo(16f)
        verticalLineTo(20f)
        horizontalLineTo(8f)
        close()
    }
}

/** A flat box with a knob and a display: a streamer or an amplifier. */
val LimusicIcons.Streamer: ImageVector by lazy {
    icon("Streamer") {
        moveTo(2f, 7f)
        horizontalLineTo(22f)
        verticalLineTo(17f)
        horizontalLineTo(2f)
        close()
        // Display.
        moveTo(5f, 10f)
        verticalLineTo(12f)
        horizontalLineTo(12f)
        verticalLineTo(10f)
        close()
        // Knob.
        moveTo(19f, 12f)
        arcTo(2.5f, 2.5f, 0f, true, true, 14f, 12f)
        arcTo(2.5f, 2.5f, 0f, true, true, 19f, 12f)
        close()
    }
}
