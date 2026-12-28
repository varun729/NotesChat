package dev.noteschat.core

import kotlin.math.abs
import kotlin.math.roundToInt

/** The part of a photo that is kept, as fractions of its width and height. */
data class CropBox(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {

    /** What a finger holds: some of the edges, or all four to move the box. */
    data class Hold(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean)

    /** What is within [reach] of the finger. Inside the box, that is the box itself, and elsewhere nothing. */
    fun hold(x: Float, y: Float, reachX: Float, reachY: Float): Hold? {
        if (x < left - reachX || x > right + reachX || y < top - reachY || y > bottom + reachY) return null
        // In a small box, the finger can be near both sides, and then the nearer one counts.
        val l = abs(x - left) <= reachX && abs(x - left) <= abs(x - right)
        val r = !l && abs(x - right) <= reachX
        val t = abs(y - top) <= reachY && abs(y - top) <= abs(y - bottom)
        val b = !t && abs(y - bottom) <= reachY
        return if (l || r || t || b) Hold(l, t, r, b) else Hold(true, true, true, true)
    }

    fun drag(hold: Hold, dx: Float, dy: Float): CropBox {
        if (hold.left && hold.right) {
            val x = dx.coerceIn(-left, 1 - right)
            val y = dy.coerceIn(-top, 1 - bottom)
            return CropBox(left + x, top + y, right + x, bottom + y)
        }
        return CropBox(
            if (hold.left) (left + dx).coerceIn(0f, right - SMALLEST) else left,
            if (hold.top) (top + dy).coerceIn(0f, bottom - SMALLEST) else top,
            if (hold.right) (right + dx).coerceIn(left + SMALLEST, 1f) else right,
            if (hold.bottom) (bottom + dy).coerceIn(top + SMALLEST, 1f) else bottom,
        )
    }

    /** Left, top, width and height in a photo of this size. */
    fun pixels(width: Int, height: Int): List<Int> {
        val x = (left * width).roundToInt().coerceIn(0, width - 1)
        val y = (top * height).roundToInt().coerceIn(0, height - 1)
        return listOf(x, y, ((right * width).roundToInt() - x).coerceIn(1, width - x), ((bottom * height).roundToInt() - y).coerceIn(1, height - y))
    }

    private companion object {
        const val SMALLEST = 0.05f
    }
}
