package ru.youkach.app

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Bundle
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.core.graphics.withClip
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Render the compiled Android layers and test the visible mark independently of the launcher mask. */
class LauncherProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val result = Bundle()
        val failure = runCatching {
            val context = targetContext
            val resource = context.applicationInfo.icon
            check(resource == R.mipmap.ic_launcher)
            val icon = context.packageManager.getApplicationIcon(context.applicationInfo) as AdaptiveIconDrawable
            for (size in listOf(48, 96, 432)) {
                icon.setBounds(0, 0, size, size)
                val image = createBitmap(size, size)
                val canvas = Canvas(image)
                icon.foreground.draw(canvas)
                val pixels = IntArray(size * size)
                image.getPixels(pixels, 0, size, 0, 0, size, size)
                val purple = Color.rgb(131, 90, 240)
                val blue = Color.rgb(54, 201, 237)
                check(purple in pixels && blue in pixels)
                var left = size
                var right = -1
                var top = size
                var bottom = -1
                for (i in pixels.indices) {
                    if (Color.alpha(pixels[i]) < 128) continue
                    val x = i % size
                    val y = i / size
                    val dx = 2 * x + 1 - size
                    val dy = 2 * y + 1 - size
                    check(dx * dx + dy * dy <= size * size) { "Circle clips mark at $size px" }
                    left = minOf(left, x)
                    right = maxOf(right, x)
                    top = minOf(top, y)
                    bottom = maxOf(bottom, y)
                }
                check(abs(left + right + 1 - size) <= 1 && abs(top + bottom + 1 - size) <= 1) {
                    "Not centred at $size px: $left, $top, $right, $bottom"
                }
                check(abs(right - left + 1 - size * 83.954545 * 1.0038 / 108) <= 1.5)
                check(abs(bottom - top + 1 - size * 62.5 * 1.0038 / 108) <= 1.5)
                fun at(x: Int, y: Int) = image[(x * size / 108f).roundToInt(), (y * size / 108f).roundToInt()]
                check(Color.alpha(at(37, 39)) == 0) { "Play cutout lost" }
                result.putString("bounds$size", "$left,$top,$right,$bottom")
                if (size == 432) {
                    fun save(name: String) {
                        File(context.cacheDir, "launcher-$name.png").outputStream().use {
                            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    }
                    image.eraseColor(Color.TRANSPARENT)
                    icon.draw(canvas)
                    save("system")
                    for ((name, radius) in listOf("square" to 0.26f, "circle" to 0.5f)) {
                        image.eraseColor(Color.TRANSPARENT)
                        canvas.withClip(Path().apply {
                            addRoundRect(0f, 0f, size.toFloat(), size.toFloat(),
                                size * radius, size * radius, Path.Direction.CW)
                        }) {
                            icon.background.draw(this)
                            icon.foreground.draw(this)
                        }
                        save(name)
                    }
                }
                image.recycle()
            }
        }.exceptionOrNull()
        if (failure != null) result.putString("failure", failure.toString())
        result.putString("check", if (failure == null) "PASS" else "FAIL")
        finish(if (failure == null) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }
}
