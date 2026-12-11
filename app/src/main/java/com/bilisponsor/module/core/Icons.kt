package com.bilisponsor.module.core

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/**
 * Drawables the overlay needs, copied one-to-one from BiliRoamingX.
 *
 * The host has no drawable resources we may reference (LSPosed cannot add
 * resources), so every glyph is painted from a Material vector path. Using the
 * same paths keeps the buttons indistinguishable from the original module's.
 */
object Icons {

    /** Material "thumb_up" (24x24 viewport). */
    const val PATH_THUMB_UP =
        "M1 21h4V9H1v12zm22-11c0-1.1-.9-2-2-2h-6.31l.95-4.57.03-.32c0-.41-.17-.79-.44-1.06" +
            "L14.17 1 7.59 7.59C7.22 7.95 7 8.45 7 9v10c0 1.1.9 2 2 2h9c.83 0 1.54-.5 " +
            "1.84-1.22l3.02-7.05c.09-.23.14-.47.14-.73v-2z"

    /** Material "thumb_down". */
    const val PATH_THUMB_DOWN =
        "M15 3H6c-.83 0-1.54.5-1.84 1.22l-3.02 7.05c-.09.23-.14.47-.14.73v2c0 1.1.9 2 " +
            "2 2h6.31l-.95 4.57-.03.32c0 .41.17.79.44 1.06L9.83 23l6.59-6.59c.36-.36.58-.86" +
            ".58-1.41V5c0-1.1-.9-2-2-2zm4 0v12h4V3h-4z"

    /** Material "shield". */
    const val PATH_SHIELD = "M12 1 3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4z"

    /**
     * Material "play_arrow", the glyph the create button punches into the
     * shield. A small right-pointing triangle reads as "jump ahead" at 22dp and
     * matches the shape used by the launcher icon.
     */
    const val PATH_PLAY = "M9.4 8.3 15.2 12 9.4 15.7z"

    /** White Material-style vector paths (24x24 viewport). */
    class PathIconDrawable(
        private val sizePx: Int,
        private val paths: List<Pair<String, Boolean>>,
        private val tint: Int = Color.WHITE,
    ) : Drawable() {

        // `Paint(...).apply { color = tint }` would be a self-assignment: both
        // sides of the `=` resolve to Paint.color, so the paint kept its default
        // black. Assign through a named local to make the tint stick.
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = tint }

        private val parsed: List<Path> = paths.map { parse(it.first) }

        override fun getIntrinsicWidth(): Int = sizePx

        override fun getIntrinsicHeight(): Int = sizePx

        override fun draw(canvas: Canvas) {
            val bounds = bounds
            if (bounds.width() <= 0 || bounds.height() <= 0) return
            val scale = minOf(bounds.width(), bounds.height()) / 24f
            val save = canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.scale(scale, scale)
            paths.forEachIndexed { index, item ->
                val filled = item.second
                paint.style = if (filled) Paint.Style.FILL else Paint.Style.STROKE
                paint.strokeWidth = if (filled) 0f else 1.7f
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                canvas.drawPath(parsed[index], paint)
            }
            canvas.restoreToCount(save)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        private fun parse(data: String): Path {
            val path = Path()
            val tokens = TOKEN.findAll(data).map { it.value }.toList()
            var i = 0
            var cmd = ' '
            var x = 0f
            var y = 0f
            var startX = 0f
            var startY = 0f
            var lastCx = 0f
            var lastCy = 0f

            fun number(): Float = tokens[i++].toFloat()

            while (i < tokens.size) {
                val token = tokens[i]
                if (token.length == 1 && token[0].isLetter()) {
                    cmd = token[0]
                    i++
                }
                when (cmd) {
                    'M' -> {
                        x = number(); y = number()
                        startX = x; startY = y
                        path.moveTo(x, y)
                        cmd = 'L'
                    }
                    'm' -> {
                        x += number(); y += number()
                        startX = x; startY = y
                        path.moveTo(x, y)
                        cmd = 'l'
                    }
                    'L' -> { x = number(); y = number(); path.lineTo(x, y) }
                    'l' -> { x += number(); y += number(); path.lineTo(x, y) }
                    'H' -> { x = number(); path.lineTo(x, y) }
                    'h' -> { x += number(); path.lineTo(x, y) }
                    'V' -> { y = number(); path.lineTo(x, y) }
                    'v' -> { y += number(); path.lineTo(x, y) }
                    'C' -> {
                        val x1 = number(); val y1 = number()
                        val x2 = number(); val y2 = number()
                        x = number(); y = number()
                        path.cubicTo(x1, y1, x2, y2, x, y)
                        lastCx = x2; lastCy = y2
                    }
                    'c' -> {
                        val x1 = x + number(); val y1 = y + number()
                        val x2 = x + number(); val y2 = y + number()
                        val nx = x + number(); val ny = y + number()
                        path.cubicTo(x1, y1, x2, y2, nx, ny)
                        lastCx = x2; lastCy = y2
                        x = nx; y = ny
                    }
                    'S' -> {
                        val x1 = 2 * x - lastCx; val y1 = 2 * y - lastCy
                        val x2 = number(); val y2 = number()
                        x = number(); y = number()
                        path.cubicTo(x1, y1, x2, y2, x, y)
                        lastCx = x2; lastCy = y2
                    }
                    's' -> {
                        val x1 = 2 * x - lastCx; val y1 = 2 * y - lastCy
                        val x2 = x + number(); val y2 = y + number()
                        val nx = x + number(); val ny = y + number()
                        path.cubicTo(x1, y1, x2, y2, nx, ny)
                        lastCx = x2; lastCy = y2
                        x = nx; y = ny
                    }
                    'Q' -> {
                        val x1 = number(); val y1 = number()
                        x = number(); y = number()
                        path.quadTo(x1, y1, x, y)
                        lastCx = x1; lastCy = y1
                    }
                    'q' -> {
                        val x1 = x + number(); val y1 = y + number()
                        val nx = x + number(); val ny = y + number()
                        path.quadTo(x1, y1, nx, ny)
                        lastCx = x1; lastCy = y1
                        x = nx; y = ny
                    }
                    'T' -> {
                        val x1 = 2 * x - lastCx; val y1 = 2 * y - lastCy
                        x = number(); y = number()
                        path.quadTo(x1, y1, x, y)
                        lastCx = x1; lastCy = y1
                    }
                    't' -> {
                        val x1 = 2 * x - lastCx; val y1 = 2 * y - lastCy
                        val nx = x + number(); val ny = y + number()
                        path.quadTo(x1, y1, nx, ny)
                        lastCx = x1; lastCy = y1
                        x = nx; y = ny
                    }
                    'Z', 'z' -> {
                        path.close()
                        x = startX; y = startY
                        cmd = ' '
                    }
                    else -> return path
                }
            }
            return path
        }

        private companion object {
            val TOKEN = Regex("[MmLlHhVvCcSsQqTtZz]|-?(?:\\d+\\.?\\d*|\\.\\d+)")
        }
    }

    /** Two solid fast-forward wedges, used by the "跳过本段" pill. */
    class SkipIconDrawable(
        private val sizePx: Int,
        private val tint: Int = Color.WHITE,
    ) : Drawable() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).also {
            it.style = Paint.Style.FILL
            it.color = tint
        }

        private val path = Path()

        override fun getIntrinsicWidth(): Int = sizePx

        override fun getIntrinsicHeight(): Int = sizePx

        override fun draw(canvas: Canvas) {
            val bounds = bounds
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            path.reset()
            path.moveTo(bounds.left + w * 0.06f, bounds.top + h * 0.14f)
            path.lineTo(bounds.left + w * 0.46f, bounds.top + h * 0.5f)
            path.lineTo(bounds.left + w * 0.06f, bounds.top + h * 0.86f)
            path.close()
            path.moveTo(bounds.left + w * 0.52f, bounds.top + h * 0.14f)
            path.lineTo(bounds.left + w * 0.92f, bounds.top + h * 0.5f)
            path.lineTo(bounds.left + w * 0.52f, bounds.top + h * 0.86f)
            path.close()
            canvas.drawPath(path, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
