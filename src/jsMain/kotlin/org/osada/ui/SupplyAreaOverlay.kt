package org.osada.ui

import org.osada.model.Cell
import org.osada.model.GameMap
import org.osada.rules.HexSupply
import org.osada.rules.RegionalSupply
import org.osada.uiSettings

/**
 * The sidebar's Supply toggle ([org.osada.UiSettings.supplyArea], key `Q`): shades every hex the
 * viewing side can read with the share of a full refill a ground formation of that side would be
 * resupplied with there, green at 100% shading to red at 0% ([SupplyAreaRenderer]).
 *
 * **One calculation.** Each hex's number is [HexSupply.read]: the terrain, road/rail, ground and
 * adjacent-enemy terms resupply applies, capped by [RegionalSupply]'s route share when that rule is
 * on, and a friendly depot alongside restoring the full refill. Under the standard rules there is
 * no distance term, so the gradient follows the ground; under regional supply it also fades with
 * the route back to a city, port or station.
 *
 * **Fog.** Only seen enemies count, and a hex in or beside the fog of war is left unshaded, so the
 * colours cannot be used to find a hidden unit ([HexSupply]).
 *
 * **Clicking a hex** while the view is on makes it the [inspected] hex, which the legend explains
 * term by term ([SupplyAreaLegend]); with none clicked, the selected own formation's hex is.
 *
 * **Refresh.** The field is recomputed on each repaint and kept, with its [Field.revision], when
 * no hex changed, so [MapRenderer] repaints the whole map only when the shading actually moved.
 * UI state only -- never part of the rules, never sent to a peer.
 */
internal object SupplyAreaOverlay {
    /** No shading on this hex. */
    const val UNSHADED = -1

    /** [percents] is indexed `row * cols + col`, [UNSHADED] where nothing is drawn; [view] holds
     *  the inputs it was read from, for the legend's explanation of one hex. */
    class Field(
        val percents: IntArray,
        val revision: Int,
        val regional: Boolean,
    ) {
        internal var view: HexSupply.View? = null
    }

    private var cachedMap: GameMap? = null
    private var cached: Field? = null
    private var revisions = 0

    /** The hex last clicked while the view was on, or null. */
    var inspected: Cell? = null
        private set

    /** Whether the overlay is to be drawn at all. */
    fun active(): Boolean = uiSettings.supplyArea

    /** Whether the regional route share applies, rather than the standard terms alone. */
    fun regional(): Boolean = RegionalSupply.enabled()

    /** The field to draw for [map] as [side] sees it, or null while the overlay is not [active]. */
    fun current(
        map: GameMap,
        side: Int,
    ): Field? {
        if (!active() || map.map == null || map.rows * map.cols <= 0) return null
        val view = HexSupply.View(map, side)
        val percents = compute(view)
        val regional = regional()
        val previous =
            cached?.takeIf { cachedMap === map && it.regional == regional && it.percents.contentEquals(percents) }
        val field = previous ?: Field(percents, ++revisions, regional)
        field.view = view
        cachedMap = map
        cached = field
        return field
    }

    /** The inputs of the field last computed for [map] and [side], or null. */
    fun cachedView(
        map: GameMap,
        side: Int,
    ): HexSupply.View? = cached?.view?.takeIf { cachedMap === map && it.side == side }

    /** Every hex's shading for [view], uncached. */
    fun compute(view: HexSupply.View): IntArray {
        val map = view.map
        return IntArray(map.rows * map.cols) { cell ->
            HexSupply.read(view, cell / map.cols, cell % map.cols).percent ?: UNSHADED
        }
    }

    /** Remembers a clicked hex for the legend; ignored while the view is off. */
    fun inspect(cell: Cell?) {
        inspected = if (active()) cell?.let { Cell(it.row, it.col) } else null
    }

    /** A map click: remember the hex and refresh the legend at once, since the click itself may
     *  not repaint the map. Nothing while the view is off. */
    fun inspectClick(
        map: GameMap,
        cell: Cell,
    ) {
        if (!active()) return
        inspect(cell)
        SupplyAreaLegend.sync(map)
    }

    /** The sidebar's Supply toggle. Independent of Air/Artillery/Range: a flat wash under their
     *  hatching, so it needs no exclusivity rule ([setMapLayerMode]). */
    fun toggle(ui: UI) {
        uiSettings.supplyArea = !uiSettings.supplyArea
        inspected = null
        SupplyAreaLegend.sync(ui.game.scenario?.map)
        ui.render.render()
    }
}
