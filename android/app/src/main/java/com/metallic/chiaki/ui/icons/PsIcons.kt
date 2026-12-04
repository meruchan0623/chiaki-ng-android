// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Pure vector icons for Chiaki Obsidian Blue UI (zero Emoji, zero extra icon-pack dependency).
 */
object PsIcons {

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()

    private val stroke = SolidColor(Color.White)

    val Console: ImageVector by lazy {
        icon("Console") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 4f); lineTo(19f, 4f); lineTo(19f, 20f); lineTo(5f, 20f); close()
                moveTo(9f, 4f); lineTo(9f, 20f)
                moveTo(14f, 8f); lineTo(16f, 8f)
                moveTo(14f, 12f); lineTo(16f, 12f)
            }
        }
    }

    val Controller: ImageVector by lazy {
        icon("Controller") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6f, 8f); lineTo(18f, 8f); lineTo(20f, 16f); lineTo(17f, 18f); lineTo(15f, 15f)
                lineTo(9f, 15f); lineTo(7f, 18f); lineTo(4f, 16f); close()
                moveTo(8f, 11f); lineTo(10f, 11f)
                moveTo(9f, 10f); lineTo(9f, 12f)
                moveTo(15.5f, 11f); lineTo(16.5f, 11f)
            }
        }
    }

    val Settings: ImageVector by lazy {
        icon("Settings") {
            // Standard 8-tooth gear outline + center hole
            path(fill = stroke) {
                moveTo(19.14f, 12.94f)
                curveTo(19.18f, 12.64f, 19.2f, 12.33f, 19.2f, 12f)
                curveTo(19.2f, 11.67f, 19.18f, 11.36f, 19.14f, 11.06f)
                lineTo(21.16f, 9.48f)
                curveTo(21.34f, 9.34f, 21.39f, 9.07f, 21.28f, 8.87f)
                lineTo(19.36f, 5.55f)
                curveTo(19.24f, 5.33f, 18.99f, 5.26f, 18.77f, 5.33f)
                lineTo(16.38f, 6.29f)
                curveTo(15.88f, 5.91f, 15.35f, 5.59f, 14.76f, 5.35f)
                lineTo(14.4f, 2.81f)
                curveTo(14.36f, 2.57f, 14.16f, 2.4f, 13.92f, 2.4f)
                lineTo(10.08f, 2.4f)
                curveTo(9.84f, 2.4f, 9.65f, 2.57f, 9.61f, 2.81f)
                lineTo(9.25f, 5.35f)
                curveTo(8.66f, 5.59f, 8.12f, 5.92f, 7.63f, 6.29f)
                lineTo(5.24f, 5.33f)
                curveTo(5.02f, 5.25f, 4.77f, 5.33f, 4.65f, 5.55f)
                lineTo(2.74f, 8.87f)
                curveTo(2.62f, 9.08f, 2.66f, 9.34f, 2.86f, 9.48f)
                lineTo(4.88f, 11.06f)
                curveTo(4.84f, 11.36f, 4.8f, 11.69f, 4.8f, 12f)
                curveTo(4.8f, 12.31f, 4.82f, 12.64f, 4.88f, 12.94f)
                lineTo(2.86f, 14.52f)
                curveTo(2.68f, 14.66f, 2.63f, 14.93f, 2.74f, 15.13f)
                lineTo(4.65f, 18.45f)
                curveTo(4.77f, 18.67f, 5.02f, 18.74f, 5.24f, 18.67f)
                lineTo(7.63f, 17.71f)
                curveTo(8.13f, 18.09f, 8.66f, 18.41f, 9.25f, 18.65f)
                lineTo(9.61f, 21.19f)
                curveTo(9.65f, 21.43f, 9.84f, 21.6f, 10.08f, 21.6f)
                lineTo(13.92f, 21.6f)
                curveTo(14.16f, 21.6f, 14.36f, 21.43f, 14.4f, 21.19f)
                lineTo(14.76f, 18.65f)
                curveTo(15.35f, 18.41f, 15.89f, 18.09f, 16.38f, 17.71f)
                lineTo(18.77f, 18.67f)
                curveTo(18.99f, 18.75f, 19.24f, 18.67f, 19.36f, 18.45f)
                lineTo(21.28f, 15.13f)
                curveTo(21.39f, 14.91f, 21.34f, 14.66f, 21.16f, 14.52f)
                lineTo(19.14f, 12.94f)
                close()
                moveTo(12f, 15.6f)
                curveTo(10.02f, 15.6f, 8.4f, 13.98f, 8.4f, 12f)
                curveTo(8.4f, 10.02f, 10.02f, 8.4f, 12f, 8.4f)
                curveTo(13.98f, 8.4f, 15.6f, 10.02f, 15.6f, 12f)
                curveTo(15.6f, 13.98f, 13.98f, 15.6f, 12f, 15.6f)
                close()
            }
        }
    }

    val Discovery: ImageVector by lazy {
        icon("Discovery") {
            // Standard Wi-Fi / LAN radar broadcast waves
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(5f, 12.55f)
                curveTo(7.0f, 10.7f, 9.4f, 9.75f, 12f, 9.75f)
                curveTo(14.6f, 9.75f, 17.0f, 10.7f, 19f, 12.55f)
                moveTo(8.5f, 16f)
                curveTo(9.5f, 15.05f, 10.7f, 14.6f, 12f, 14.6f)
                curveTo(13.3f, 14.6f, 14.5f, 15.05f, 15.5f, 16f)
                moveTo(2f, 9f)
                curveTo(4.9f, 6.3f, 8.3f, 5f, 12f, 5f)
                curveTo(15.7f, 5f, 19.1f, 6.3f, 22f, 9f)
            }
            path(fill = stroke) {
                moveTo(12f, 18.5f)
                curveTo(12.83f, 18.5f, 13.5f, 19.17f, 13.5f, 20f)
                curveTo(13.5f, 20.83f, 12.83f, 21.5f, 12f, 21.5f)
                curveTo(11.17f, 21.5f, 10.5f, 20.83f, 10.5f, 20f)
                curveTo(10.5f, 19.17f, 11.17f, 18.5f, 12f, 18.5f)
                close()
            }
        }
    }

    val Add: ImageVector by lazy {
        icon("Add") {
            path(stroke = stroke, strokeLineWidth = 2.2f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 5f); lineTo(12f, 19f)
                moveTo(5f, 12f); lineTo(19f, 12f)
            }
        }
    }

    val Back: ImageVector by lazy {
        icon("Back") {
            path(stroke = stroke, strokeLineWidth = 2.2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(15f, 6f); lineTo(9f, 12f); lineTo(15f, 18f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        icon("ChevronRight") {
            path(stroke = stroke, strokeLineWidth = 2.2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f)
            }
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            path(stroke = stroke, strokeLineWidth = 2.2f, strokeLineCap = StrokeCap.Round) {
                moveTo(6f, 6f); lineTo(18f, 18f)
                moveTo(18f, 6f); lineTo(6f, 18f)
            }
        }
    }

    val Power: ImageVector by lazy {
        icon("Power") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 3f); lineTo(12f, 11f)
                moveTo(7f, 6.5f); lineTo(5f, 11f); lineTo(7f, 17f); lineTo(12f, 20f)
                lineTo(17f, 17f); lineTo(19f, 11f); lineTo(17f, 6.5f)
            }
        }
    }

    val Edit: ImageVector by lazy {
        icon("Edit") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 20f); lineTo(8f, 19f); lineTo(19f, 8f); lineTo(16f, 5f); lineTo(5f, 16f); close()
            }
        }
    }

    val Delete: ImageVector by lazy {
        icon("Delete") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 7f); lineTo(20f, 7f)
                moveTo(9f, 4f); lineTo(15f, 4f)
                moveTo(6f, 7f); lineTo(7f, 20f); lineTo(17f, 20f); lineTo(18f, 7f)
            }
        }
    }

    val Cloud: ImageVector by lazy {
        icon("Cloud") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6f, 17f); lineTo(18f, 17f); lineTo(20f, 14f); lineTo(18f, 11f)
                lineTo(15f, 8f); lineTo(10f, 8f); lineTo(7f, 11f); lineTo(4f, 14f); close()
            }
        }
    }

    val Shader: ImageVector by lazy {
        icon("Shader") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3f); lineTo(14.5f, 9.5f); lineTo(21f, 12f); lineTo(14.5f, 14.5f)
                lineTo(12f, 21f); lineTo(9.5f, 14.5f); lineTo(3f, 12f); lineTo(9.5f, 9.5f); close()
            }
        }
    }

    val Mic: ImageVector by lazy {
        icon("Mic") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 5f); lineTo(15f, 5f); lineTo(15f, 13f); lineTo(9f, 13f); close()
                moveTo(6f, 11f); lineTo(6f, 14f); lineTo(12f, 17f); lineTo(18f, 14f); lineTo(18f, 11f)
                moveTo(12f, 17f); lineTo(12f, 21f)
            }
        }
    }

    val Tune: ImageVector by lazy {
        icon("Tune") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(4f, 7f); lineTo(20f, 7f)
                moveTo(4f, 12f); lineTo(20f, 12f)
                moveTo(4f, 17f); lineTo(20f, 17f)
                moveTo(9f, 5f); lineTo(9f, 9f)
                moveTo(15f, 10f); lineTo(15f, 14f)
                moveTo(11f, 15f); lineTo(11f, 19f)
            }
        }
    }

    val Play: ImageVector by lazy {
        icon("Play") {
            path(fill = stroke) {
                moveTo(7f, 5f); lineTo(19f, 12f); lineTo(7f, 19f); close()
            }
        }
    }

    val Latency: ImageVector by lazy {
        icon("Latency") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 4f); lineTo(12f, 12f); lineTo(17f, 15f)
                moveTo(12f, 3f); curveTo(16.97f, 3f, 21f, 7.03f, 21f, 12f)
                curveTo(21f, 16.97f, 16.97f, 21f, 12f, 21f)
                curveTo(7.03f, 21f, 3f, 16.97f, 3f, 12f)
                curveTo(3f, 7.03f, 7.03f, 3f, 12f, 3f)
            }
        }
    }

    val PacketLoss: ImageVector by lazy {
        icon("PacketLoss") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3f, 12f); lineTo(7f, 12f); lineTo(10f, 6f); lineTo(14f, 18f); lineTo(17f, 12f); lineTo(21f, 12f)
            }
        }
    }

    val Bitrate: ImageVector by lazy {
        icon("Bitrate") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 17f); lineTo(10f, 11f); lineTo(14f, 14f); lineTo(20f, 7f)
                moveTo(16f, 7f); lineTo(20f, 7f); lineTo(20f, 11f)
            }
        }
    }

    val Display: ImageVector by lazy {
        icon("Display") {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3f, 5f); lineTo(21f, 5f); lineTo(21f, 16f); lineTo(3f, 16f); close()
                moveTo(8f, 20f); lineTo(16f, 20f)
                moveTo(12f, 16f); lineTo(12f, 20f)
            }
        }
    }
}
