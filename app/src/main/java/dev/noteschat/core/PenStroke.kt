package dev.noteschat.core

/** One line drawn on a photo. Its [points] are fractions of the width and height of the photo, so it fits every size. */
data class PenStroke(val color: Color, val points: List<Point>) {
    data class Point(val x: Float, val y: Float)

    /** One of them can be seen on every photo: red on paper and bright things, white on dark or red ones. */
    enum class Color(val title: String, val argb: Int) { RED("Red", 0xFFE00020.toInt()), WHITE("White", 0xFFFFFFFF.toInt()) }

    /** Where it is after the photo was turned to the right by a quarter. */
    fun turned() = copy(points = points.map { Point(1 - it.y, it.x) })

    companion object {
        /** How wide a line is, as a fraction of the longer side of the photo. */
        const val WIDTH = 0.006f

        /** The pen can leave the photo, and then the line follows its edge. */
        fun point(x: Float, y: Float) = Point(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
    }
}
