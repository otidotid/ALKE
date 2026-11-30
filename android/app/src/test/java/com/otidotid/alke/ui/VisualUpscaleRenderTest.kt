package com.otidotid.alke.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.core.content.res.ResourcesCompat
import com.otidotid.alke.R
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Render real Android resources, not a marketing mock. This is not a full-screen Compose test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VisualUpscaleRenderTest {
    @Test fun tenScenesRenderAtQhdWithoutBlankFrames() {
        val context = RuntimeEnvironment.getApplication()
        val ids = listOf(R.drawable.scene1, R.drawable.scene2, R.drawable.scene3,
            R.drawable.scene4, R.drawable.scene5, R.drawable.scene6, R.drawable.scene7,
            R.drawable.scene8, R.drawable.scene9, R.drawable.scene10)
        val output = File("build/v675-visual-previews").apply { mkdirs() }
        for ((index, id) in ids.withIndex()) {
            val drawable = requireNotNull(context.getDrawable(id))
            val bitmap = Bitmap.createBitmap(1440, 2020, Bitmap.Config.ARGB_8888)
            try {
                drawable.setBounds(0, 0, bitmap.width, bitmap.height)
                drawable.draw(Canvas(bitmap))
                val colors = (0 until 8).flatMap { row ->
                    (0 until 6).map { col -> bitmap.getPixel(100 + col * 240, 100 + row * 250) }
                }
                assertTrue("Scene ${index + 1} has blank pixels", colors.all { android.graphics.Color.alpha(it) > 0 })
                assertTrue("Scene ${index + 1} is a flat fill", colors.toSet().size > 8)
                File(output, "scene-${index + 1}-1440.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
        }
    }

    @Test fun bundledFontLoadsAndSupportsLargerTextRendering() {
        val context = RuntimeEnvironment.getApplication()
        val typeface = requireNotNull(ResourcesCompat.getFont(context, R.font.alke_inter_variable))
        val bitmap = Bitmap.createBitmap(1080, 600, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.rgb(6, 21, 35))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.typeface = typeface
                isSubpixelText = true
                color = android.graphics.Color.WHITE
                textSize = 36f
            }
            val label = "Fitness Age  •  34.5"
            val normal = paint.measureText(label)
            canvas.drawText(label, 48f, 120f, paint)
            paint.textSize = 54f
            val large = paint.measureText(label)
            canvas.drawText(label, 48f, 260f, paint)
            assertTrue(normal > 0f)
            assertTrue("Larger font should render measurably larger", large > normal * 1.35f)
            assertTrue("Reference label should remain within this canvas", large < bitmap.width - 96f)
            val dir = File("build/v675-visual-previews").apply { mkdirs() }
            File(dir, "inter-normal-large.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }
}
