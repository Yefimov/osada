package org.osada.rules

import org.osada.RoadType
import org.osada.TerrainType
import org.osada.model.Hex

/**
 * Whether a road or railway actually runs ACROSS the edge between two neighbouring hexes, from the
 * imported per-hex direction masks -- the logistics policy's version 2 (`rules/RegionalSupply`,
 * owner 2026-10-21). Before it, a road or rail bit anywhere in the entered hex priced the entry as
 * a road from every side.
 *
 * ### The masks
 *
 * [Hex.road] and [Hex.rail] are six-direction bitmasks ([RoadType]): N 1, NE 2, SE 8, S 16, SW 32,
 * NW 128 (4 and 64 unused), on the offset grid where odd columns sit half a hex lower. Audited over
 * every shipped scenario on 2026-10-21 (`build/reports/logistics-trial-2026-10-21/README.md`):
 * 97.4% of road direction bits are answered by the neighbour they point at, which confirms the
 * mapping; the rest fall into two shapes this rule absorbs.
 *
 * - **One-sided chains.** Some imports record only the outgoing direction (`forward8`: every road
 *   bit points onward and none points back). So an edge carries the layer when EITHER hex points
 *   across it.
 * - **Masks with no direction data.** The KAISER and GCE rail layers store `187` -- all six bits --
 *   on every rail hex, and an engineer's bridge writes `255`. Such a mask says "there is a line
 *   here", not where it goes, so it connects only to neighbours that carry the same layer. The one
 *   exception is a bridge, an omnidirectional ROAD on a water crossing (river, stream, impassable
 *   river): it is a crossing from every bank, so it connects to every neighbour.
 *
 * Both hexes must carry the layer: a road pointing at a hex with no road ends at the edge, and an
 * isolated road hex is infrastructure, never a source. Rail and road are separate layers -- a
 * railway meeting a road in the next hex is not a road crossing.
 */
internal object RoadNetwork {
    private const val N = 1
    private const val NE = 2
    private const val SE = 8
    private const val S = 16
    private const val SW = 32
    private const val NW = 128

    /** All six real direction bits: a mask carrying all of them has no direction data. */
    private const val OMNI = N or NE or SE or S or SW or NW

    private val WATER_CROSSINGS =
        setOf(TerrainType.RIVER.value, TerrainType.STREAM.value, TerrainType.IMPASSABLE_RIVER.value)

    /** Whether a road or a railway runs across the edge from [from] at ([fromRow], [fromCol]) into
     *  [to] at ([toRow], [toCol]). False for hexes that are not neighbours. */
    @Suppress("LongParameterList")
    fun connects(
        from: Hex,
        fromRow: Int,
        fromCol: Int,
        to: Hex,
        toRow: Int,
        toCol: Int,
    ): Boolean {
        val out = directionBit(fromRow, fromCol, toRow, toCol)
        val back = directionBit(toRow, toCol, fromRow, fromCol)
        if (out == 0 || back == 0) return false
        val road = layer(from.road, to.road, out, back, isWater(from), isWater(to))
        val rail = layer(from.rail, to.rail, out, back, fromCrossing = false, toCrossing = false)
        return road || rail
    }

    @Suppress("LongParameterList")
    private fun layer(
        fromMask: Int,
        toMask: Int,
        out: Int,
        back: Int,
        fromCrossing: Boolean,
        toCrossing: Boolean,
    ): Boolean {
        val fromOmni = isOmni(fromMask)
        val toOmni = isOmni(toMask)
        val bridge = (fromOmni && fromCrossing) || (toOmni && toCrossing)
        val bothCarry = fromMask != RoadType.NONE.value && toMask != RoadType.NONE.value
        val fromPoints = fromOmni || fromMask and out != 0
        val toPoints = toOmni || toMask and back != 0
        return bridge || (bothCarry && (fromPoints || toPoints))
    }

    private fun isOmni(mask: Int): Boolean = mask and OMNI == OMNI

    private fun isWater(hex: Hex): Boolean = hex.terrain in WATER_CROSSINGS

    /**
     * The [RoadType] bit pointing from ([row], [col]) at ([toRow], [toCol]), or 0 when they are not
     * neighbours. Odd columns are half a hex lower, as in [HexGeometry.getAdjacent].
     */
    fun directionBit(
        row: Int,
        col: Int,
        toRow: Int,
        toCol: Int,
    ): Int {
        val odd = col % 2
        return when {
            toCol == col && toRow == row - 1 -> N
            toCol == col && toRow == row + 1 -> S
            toCol == col + 1 && toRow == row - 1 + odd -> NE
            toCol == col + 1 && toRow == row + odd -> SE
            toCol == col - 1 && toRow == row + odd -> SW
            toCol == col - 1 && toRow == row - 1 + odd -> NW
            else -> 0
        }
    }
}
