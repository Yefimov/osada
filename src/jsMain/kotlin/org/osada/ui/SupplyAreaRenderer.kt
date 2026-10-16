package org.osada.ui

import kotlin.js.json

/**
 * Paints the Supply toggle's field ([SupplyAreaOverlay]) as a flat translucent wash per hex, its
 * hue running from red at 0% of a full refill through amber to green at 100%.
 *
 * A wash rather than a hatch: the Artillery and Range overlays own the hatched inks and may be on
 * at the same time, and their strokes stay readable over a flat tint. Drawn first of all the
 * per-cell layers, under the hatches, the sprites and every selection ring. Poorer supply is also
 * drawn a little more opaque, so the scale still reads without colour vision.
 */
internal class SupplyAreaRenderer(
    private val rc: RenderContext,
) {
    companion object {
        /** Percentages are drawn in steps of this many, so at most 21 styles are ever built. */
        private const val STEP = 5
        private const val PERCENT = 100
        private const val GREEN_HUE = 120.0
        private const val ALPHA_FULL = 0.24
        private const val ALPHA_EMPTY = 0.42

        /** The wash for [percent] (0..100): hue 0 (red) to 120 (green). */
        fun color(percent: Int): String {
            val p = percent.coerceIn(0, PERCENT)
            val hue = GREEN_HUE * p / PERCENT
            val alpha = ALPHA_EMPTY - (ALPHA_EMPTY - ALPHA_FULL) * p / PERCENT
            return "hsla(${hue.toInt()}, 72%, 46%, ${(alpha * PERCENT).toInt() / PERCENT.toDouble()})"
        }
    }

    private val styles = HashMap<Int, dynamic>()

    /** Washes ([row], [col]) by its share; nothing when the overlay is off or the hex is
     *  unshaded. [x]/[y] are the hex's screen anchor. */
    fun drawCell(
        frame: RenderFrame,
        row: Int,
        col: Int,
        x: Double,
        y: Double,
    ) {
        val percent = frame.supplyArea?.percents?.getOrNull(row * frame.cols + col) ?: return
        if (percent == SupplyAreaOverlay.UNSHADED) return
        rc.drawHex(rc.hexesCtx, x, y, style((percent + STEP / 2) / STEP * STEP))
    }

    private fun style(percent: Int): dynamic =
        styles.getOrPut(percent) {
            json(
                "fillColor" to color(percent),
                "lineColor" to null,
                // 0 makes [HexDrawer.stroke] return before touching the context: a fill only.
                "lineWidth" to 0,
                "lineJoin" to "miter",
            )
        }
}
