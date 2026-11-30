package com.otidotid.alke.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** ALKE instrument glyphs. Scalable 24-unit geometry, one stroke system.
 *  Icons are presentation only; routes, callbacks and accessibility labels remain at call sites.
 */
internal object AlkeIcons {
    private fun glyph(name: String, path: String): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp,
            viewportWidth = 24f, viewportHeight = 24f)
            .addPath(pathData = PathParser().parsePathString(path).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            .build()
    val Home by lazy { glyph("ALKE Home", "M3 10.5L12 3L21 10.5V21H15V14H9V21H3Z") }
    val Progress by lazy { glyph("ALKE Progress", "M3 19L9 12L13 15L21 5 M15 5H21V11") }
    val Insight by lazy { glyph("ALKE Insight", "M12 3C7 3 3 7 3 12C3 15 5 18 8 19V22H16V19C19 18 21 15 21 12C21 7 17 3 12 3Z M12 7V11 M10 9H14 M8 14L10 16L16 11") }
    val Train by lazy { glyph("ALKE Train", "M3 9V15 M6 6V18 M6 12H18 M18 6V18 M21 9V15") }
    val Profile by lazy { glyph("ALKE Profile", "M12 11A4 4 0 1 0 12 3A4 4 0 1 0 12 11Z M4 21V19C4 15 8 13 12 13C16 13 20 15 20 19V21") }
    val Flame by lazy { glyph("ALKE Flame", "M12 22C7 22 4 18.5 4 14C4 10 7 7 9 5C9 8 11 9 12 10C15 7 15 4 15 2C19 6 21 10 20 15C19.5 19 16.5 22 12 22Z M12 21C9.5 21 8 19 8 17C8 15 10 13 12 11C13 14 16 15 16 17C16 19.5 14.5 21 12 21Z") }
    val Rest by lazy { glyph("ALKE Rest", "M20.5 15.5C13.5 17.5 7 11.5 9 3.5C4 5.5 2.5 11 4.8 15.8C7.5 21.2 15.4 23.3 20.5 15.5Z M17 3V9 M14 6H20") }
    val Run by lazy { glyph("ALKE Run", "M15 5A2 2 0 1 0 15 1A2 2 0 1 0 15 5Z M8 8L12 7L16 12H21 M12 7L10 14L15 17L14 22 M10 14L7 19H2") }
    val Dining by lazy { glyph("ALKE Dining", "M5 2V9C5 12 9 12 9 9V2 M7 2V22 M17 2C13 4 13 9 13 12H17V22 M17 2V12") }
    val Protein by lazy { glyph("ALKE Protein", "M4 15L7 12L10 15L13 10L12 5L16 3L19 7L19 14C19 18 15 21 11 21H7C4 21 3 19 3 17Z") }
    val Grain by lazy { glyph("ALKE Grain", "M12 22V6 M12 13C6 13 4 9 4 5C9 5 12 8 12 13Z M12 17C18 17 20 13 20 9C15 9 12 12 12 17Z M12 8C9 5 9 3 12 1C15 3 15 5 12 8Z") }
    val Drop by lazy { glyph("ALKE Drop", "M12 2C9 7 4 12 4 16A8 8 0 0 0 20 16C20 12 15 7 12 2Z M8 16C8 18 9 19 11 19") }
    val Leaf by lazy { glyph("ALKE Leaf", "M3 20L20 3C11 2 3 6 4 13C5 20 15 20 19 13C21 9 21 5 20 3 M8 15L8 10 M13 10H17") }
    val Pulse by lazy { glyph("ALKE Pulse", "M3 6H21V19H3Z M5 13H8L10 9L13 16L15 12H19") }
    val Trend by lazy { glyph("ALKE Trend", "M3 20H21 M4 16L9 11L13 14L20 5 M15 5H20V10") }
    val History by lazy { glyph("ALKE History", "M3 12A9 9 0 1 1 6 18.5 M3 5V12H10 M12 7V12L16 15") }
    val Journal by lazy { glyph("ALKE Journal", "M3 5C7 4 10 5 12 8C14 5 17 4 21 5V20C17 19 14 20 12 22C10 20 7 19 3 20Z M12 8V22") }
    val Spark by lazy { glyph("ALKE Spark", "M12 2L14.5 9.5L22 12L14.5 14.5L12 22L9.5 14.5L2 12L9.5 9.5Z M19 2V6 M17 4H21") }
}
