package io.github.jeromekai.latent.camera

import androidx.camera.core.Preview
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** CameraX reports the crop in sensor coordinates before display rotation. */
internal fun Preview.displayAspect(): Float? {
    val info = resolutionInfo ?: return null
    val crop = info.cropRect
    if (crop.isEmpty) return null
    val aspect = crop.width().toFloat() / crop.height()
    return if (info.rotationDegrees % 180 == 0) aspect else 1f / aspect
}

/** Match the FIT_CENTER preview, excluding any letterbox margins. */
@Composable
internal fun FramingGrid(aspect: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val width = minOf(size.width, size.height * aspect)
        val height = width / aspect
        val left = (size.width - width) / 2
        val top = (size.height - height) / 2
        for (third in 1..2) {
            val x = left + width * third / 3
            val y = top + height * third / 3
            val color = Color.White.copy(alpha = 0.6f)
            drawLine(color, Offset(x, top), Offset(x, top + height), 1.dp.toPx())
            drawLine(color, Offset(left, y), Offset(left + width, y), 1.dp.toPx())
        }
    }
}
