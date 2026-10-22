package org.osada.ui

import org.osada.i18n.I18n
import org.osada.model.Cell
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.getPlayer
import org.osada.rules.DepotSupply
import org.osada.rules.LogisticsReserves
import org.osada.rules.SupplyContextRules
import org.osada.ui.UnitActionPresenter.Line

/**
 * The Supply legend's lines about a depot's finite reserve (`rules/LogisticsReserves`, logistics
 * policy version 3), beside [SupplyAreaLegend], which is at its function budget.
 */
internal object SupplyLegendReserve {
    /** What the delivery just described draws from a depot's reserve, or that the stock left
     *  limits it. Empty without reserves. */
    fun drawLines(
        map: GameMap,
        unit: GameUnit,
    ): List<Line> {
        val terms = SupplyContextRules.getSupplyContext(map, unit).reserve ?: return emptyList()
        val args =
            mapOf("charge" to terms.charge, "wanted" to terms.wanted, "left" to (terms.stock - terms.charge))
        return when {
            terms.limitedByStock -> listOf(Line("bad", I18n.t("hud.supply_legend.reserve_limited", args)))
            terms.charge > 0 -> listOf(Line("dim", I18n.t("hud.supply_legend.reserve_draw", args)))
            else -> emptyList()
        }
    }

    /**
     * The explained hex's own reserve, for its own side: the depot formation standing there, or the
     * built depot on it -- what it holds, whether it is replenished and by how much. An enemy's
     * stock is not shown.
     */
    fun holderLines(
        map: GameMap,
        cell: Cell,
        side: Int,
    ): List<Line> {
        val hex =
            map.map
                ?.getOrNull(cell.row)
                ?.getOrNull(cell.col)
                ?.takeIf { LogisticsReserves.enabled() }
        val holders =
            listOfNotNull(
                hex
                    ?.unit
                    ?.takeIf { !it.destroyed && it.player?.side == side && DepotSupply.isDepot(it) }
                    ?.let { LogisticsReserves.Holder.OfUnit(it) },
                hex
                    ?.takeIf { LogisticsReserves.hasDepot(it) && map.getPlayer(it.depotPlayer).side == side }
                    ?.let { LogisticsReserves.Holder.OfHex(it) },
            )
        return holders.flatMap { holder ->
            reserveLines(LogisticsReserves.terms(map, holder, side)).map { (tone, text) -> Line(tone, text) }
        }
    }
}
