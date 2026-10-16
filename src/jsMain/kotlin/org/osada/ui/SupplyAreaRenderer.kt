package org.osada.ui

import kotlin.js.json

/**
 * Paints the Supply toggle's field ([SupplyAreaOverlay]) as a flat translucent wash per band.
 *
 * A wash rather than a hatch: the Artillery and Range overlays own the hatched inks and may be on
 * at the same time, and their strokes stay readable over a flat tint. Drawn first of all the
 * per-cell layers, under the hatches, the sprites and every selection ring. Each band steps down
 * in lightness as well as hue (pale teal, amber, orange, dark violet), so it still reads in
 * greyscale. The legend swatches in `osada-theme.css` (`.osada-supply-swatch--*`) repeat these
 * colours; change both together.
 */
internal class SupplyAreaRenderer(
    private val rc: RenderContext,
) {
    companion object {
        private val COLORS =
            mapOf(
                SupplyAreaOverlay.Band.FULL to "rgba(84, 168, 176, 0.20)",
                SupplyAreaOverlay.Band.REDUCED to "rgba(226, 182, 64, 0.30)",
                SupplyAreaOverlay.Band.LOW to "rgba(222, 112, 40, 0.36)",
                SupplyAreaOverlay.Band.CUT to "rgba(70, 30, 96, 0.46)",
            )
    }

    private val styles = HashMap<SupplyAreaOverlay.Band, dynamic>()

    /** Washes ([row], [col]) in its band's colour; nothing when the overlay is off or the hex is
     *  unshaded. [x]/[y] are the hex's screen anchor. */
    fun drawCell(
        frame: RenderFrame,
        row: Int,
        col: Int,
        x: Double,
        y: Double,
    ) {
        val band = frame.supplyArea?.bands?.getOrNull(row * frame.cols + col) ?: return
        rc.drawHex(rc.hexesCtx, x, y, style(band))
    }

    private fun style(band: SupplyAreaOverlay.Band): dynamic =
        styles.getOrPut(band) {
            json(
                "fillColor" to COLORS[band],
                "lineColor" to null,
                // 0 makes [HexDrawer.stroke] return before touching the context: a fill only.
                "lineWidth" to 0,
                "lineJoin" to "miter",
            )
        }
}
