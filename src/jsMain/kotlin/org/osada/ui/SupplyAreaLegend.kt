package org.osada.ui

import kotlinx.browser.document
import org.osada.GameHolder
import org.osada.TerrainType
import org.osada.i18n.GameText
import org.osada.i18n.I18n
import org.osada.model.Cell
import org.osada.model.GameMap
import org.osada.model.Hex
import org.osada.model.isWorking
import org.osada.rules.ActionAvailability
import org.osada.rules.ActionBlockReason
import org.osada.rules.ActionEffectKind
import org.osada.rules.AirSupply
import org.osada.rules.HexSupply
import org.osada.rules.LogisticsPolicy
import org.osada.rules.SupplySource
import org.osada.rules.UnitActionAvailability
import org.osada.rules.UnitActionContext
import org.osada.rules.UnitActionId
import org.osada.rules.UnitPredicates
import org.osada.rules.ruleset.ActiveRuleset
import org.osada.rules.ruleset.RuleKey
import org.osada.ui.UnitActionPresenter.Line
import org.osada.uiSettings
import org.w3c.dom.HTMLElement

/**
 * The Supply toggle's chrome ([SupplyAreaOverlay]): the sidebar button's state and a compact legend
 * in the map's top-left corner while the shading is drawn.
 *
 * The legend says which rules make the number (standard or regional supply) and explains one
 * hex term by term -- the hex last clicked, or the selected own ground formation's: its terrain,
 * road or rail, ground, the seen enemies alongside, the route share, a depot -- in the unit
 * card's own wording ([UnitActionPresenter.supplyFactorLines]). A hex the view does not shade
 * says why (fog, enemy, no footing) instead of a number.
 *
 * Informational only: `pointer-events: none`, so it never takes a tap or click from the map.
 */
internal object SupplyAreaLegend {
    private const val LEGEND_ID = "osadaSupplyLegend"
    private const val BUTTON_ID = "supplyarea"

    /** Brings the button and the legend in line with the toggle and [map]'s inspected hex.
     *  Cheap enough to run every frame: it writes to the DOM only when something changed. */
    fun sync(map: GameMap?) {
        byId(BUTTON_ID)?.let { toggleButton(it, uiSettings.supplyArea) }
        val shown = map != null && SupplyAreaOverlay.active()
        val legend = if (shown) ensureLegend() else byId(LEGEND_ID)
        if (legend == null) return
        if (legend.hidden == shown) legend.hidden = !shown
        if (!shown || map == null) return
        val mode =
            when {
                SupplyAreaOverlay.regional() && LogisticsPolicy.enabled() -> "logistics"
                SupplyAreaOverlay.regional() -> "regional"
                else -> "standard"
            }
        if (legend.getAttribute("data-mode") != mode) {
            legend.setAttribute("data-mode", mode)
            fillLabels(legend)
        }
        renderDetail(legend.querySelector(".osada-supply-legend__detail") as? HTMLElement, detailLines(map))
    }

    /** The explained hex: the one clicked, else the selected own ground formation's. */
    private fun explainedCell(
        map: GameMap,
        side: Int,
    ): Cell? =
        SupplyAreaOverlay.inspected?.takeIf { it.row in 0 until map.rows && it.col in 0 until map.cols }
            ?: map.currentUnit
                ?.takeIf { it.player?.side == side && !UnitPredicates.isAir(it) && !UnitPredicates.isSea(it) }
                ?.getPos()

    private fun detailLines(map: GameMap): List<Line> {
        val side = GameHolder.instance?.spotSide ?: 0
        val cell = explainedCell(map, side)
        val hex = cell?.let { map.map?.getOrNull(it.row)?.getOrNull(it.col) }
        return if (cell == null || hex == null) {
            listOf(Line("dim", I18n.t("hud.supply_legend.hint")))
        } else {
            val view = SupplyAreaOverlay.cachedView(map, side) ?: HexSupply.View(map, side)
            val reading = HexSupply.read(view, cell.row, cell.col)
            val terrain = GameText.terrain(hex.terrain)
            val head =
                reading.percent?.let { I18n.t("hud.supply_legend.hex", mapOf("terrain" to terrain, "value" to it)) }
                    ?: terrain
            // Distinct: a built depot explained on its own hex is both the hex's supplier and its holder.
            (
                listOf(Line("head", head)) + statusLines(reading, hex) + outcomeLines(map, cell, side) +
                    SupplyLegendReserve.holderLines(map, cell, side)
            ).distinctBy { it.text }
        }
    }

    /**
     * For the selected own formation standing on the explained hex: what Resupply would actually
     * do NOW -- the ammunition and fuel it gains, from the same availability the action button
     * reads -- or why it cannot: already resupplied, already acted (moved or fired with no connected
     * depot alongside), or fully supplied. A share is not enough on its own: rounding and the
     * minimum of one make small capacities behave unlike the percentage.
     */
    private fun outcomeLines(
        map: GameMap,
        cell: Cell,
        side: Int,
    ): List<Line> {
        val unit =
            map.currentUnit?.takeIf { unit ->
                val here = unit.getPos()?.let { it.row == cell.row && it.col == cell.col } == true
                here && unit.player?.side == side && UnitPredicates.isGround(unit)
            }
        val player = map.currentPlayer
        if (unit == null || player == null) return emptyList()
        val context = UnitActionContext(map, unit, player)
        val availability = UnitActionAvailability.forAction(UnitActionId.RESUPPLY, context)
        val reasons = availability.reasons.map { it.reason }
        return when {
            availability.enabled -> gainLines(availability) + SupplyLegendReserve.drawLines(map, unit)
            ActionBlockReason.ALREADY_RESUPPLIED in reasons ->
                listOf(Line("dim", I18n.t("hud.supply_legend.resupplied")))
            ActionBlockReason.FULLY_SUPPLIED in reasons -> listOf(Line("dim", I18n.t("hud.supply_legend.full")))
            ActionBlockReason.ALREADY_MOVED in reasons || ActionBlockReason.ALREADY_FIRED in reasons ->
                listOf(Line("bad", I18n.t("hud.supply_legend.acted")))
            else -> emptyList()
        }
    }

    private fun gainLines(availability: ActionAvailability): List<Line> {
        fun amount(kind: ActionEffectKind) = availability.effects.firstOrNull { it.kind == kind }?.amount ?: 0
        val lines =
            mutableListOf(
                Line(
                    "good",
                    I18n.t(
                        "hud.supply_legend.gain",
                        mapOf(
                            "ammo" to amount(ActionEffectKind.SUPPLY_AMMO),
                            "fuel" to amount(ActionEffectKind.SUPPLY_FUEL),
                        ),
                    ),
                ),
            )
        val tAmmo = amount(ActionEffectKind.SUPPLY_TRANSPORT_AMMO)
        val tFuel = amount(ActionEffectKind.SUPPLY_TRANSPORT_FUEL)
        if (tAmmo > 0 || tFuel > 0) {
            lines += Line("good", I18n.t("hud.supply_legend.gain_transport", mapOf("ammo" to tAmmo, "fuel" to tFuel)))
        }
        return lines
    }

    /** Why the hex reads as it does: the unit card's factor lines, or the reason it is unshaded. */
    private fun statusLines(
        reading: HexSupply.Reading,
        hex: Hex,
    ): List<Line> =
        when (reading.status) {
            HexSupply.Status.SUPPLIED -> {
                val context = reading.context
                val factors = context?.let { UnitActionPresenter.supplyFactorLines(it, withTotal = false) }.orEmpty()
                // Under the default `city_only`, a city also refills an idle formation at turn end.
                val cityOnlyAuto = !ActiveRuleset.flag(RuleKey.GROUND_AUTO_SUPPLY, false)
                val autoCity =
                    cityOnlyAuto && context?.source != SupplySource.DEPOT && hex.isWorking(TerrainType.CITY.value)
                if (autoCity) factors + Line("good", I18n.t("hud.supply_legend.city_auto")) else factors
            }
            HexSupply.Status.FOG -> listOf(Line("dim", I18n.t("hud.supply_legend.fog")))
            HexSupply.Status.ENEMY -> listOf(Line("bad", I18n.t("hud.supply_legend.enemy")))
            HexSupply.Status.NO_FOOTING -> listOf(Line("dim", I18n.t("hud.supply_legend.no_footing")))
            HexSupply.Status.RESTRICTED -> listOf(Line("bad", I18n.t("hud.supply_legend.restricted")))
        }

    private fun renderDetail(
        box: HTMLElement?,
        lines: List<Line>,
    ) {
        if (box == null) return
        val signature = lines.joinToString("\n") { "${it.kind}|${it.text}" }
        if (box.getAttribute("data-sig") == signature) return
        box.setAttribute("data-sig", signature)
        box.innerHTML = ""
        lines.forEach { line ->
            val row = document.createElement("div") as HTMLElement
            row.className = "osada-supply-legend__line osada-supply-legend__line--${line.kind}"
            row.textContent = line.text
            box.appendChild(row)
        }
    }

    private fun ensureLegend(): HTMLElement {
        byId(LEGEND_ID)?.let { return it }
        val legend = document.createElement("div") as HTMLElement
        legend.id = LEGEND_ID
        legend.className = "osada-supply-legend"
        legend.setAttribute("aria-live", "polite")
        legend.innerHTML =
            "<div class=\"osada-supply-legend__title\"></div>" +
            "<div class=\"osada-supply-legend__mode\"></div>" +
            "<div class=\"osada-supply-legend__detail\"></div>"
        legend.hidden = true
        document.body?.appendChild(legend)
        fillLabels(legend)
        return legend
    }

    /** Re-reads every label for the current language ([SidebarBuilder.refreshLocalization]). */
    fun refreshLocalization() {
        byId(BUTTON_ID)?.apply {
            textContent = I18n.t("hud.sidebar.supply_area.label")
            title = I18n.t("hud.sidebar.supply_area.help")
        }
        byId(LEGEND_ID)?.let { legend ->
            fillLabels(legend)
            legend.querySelector(".osada-supply-legend__detail")?.removeAttribute("data-sig")
        }
        sync(GameHolder.instance?.scenario?.map)
    }

    private fun fillLabels(legend: HTMLElement) {
        val mode =
            when {
                SupplyAreaOverlay.regional() && AirSupply.enabled() -> "hud.supply_legend.mode_logistics_air"
                SupplyAreaOverlay.regional() && LogisticsPolicy.enabled() -> "hud.supply_legend.mode_logistics"
                SupplyAreaOverlay.regional() -> "hud.supply_legend.mode_regional"
                else -> "hud.supply_legend.mode_standard"
            }
        setText(legend.querySelector(".osada-supply-legend__title"), I18n.t("hud.supply_legend.title"))
        setText(legend.querySelector(".osada-supply-legend__mode"), I18n.t(mode))
    }

    private fun setText(
        element: org.w3c.dom.Element?,
        text: String,
    ) {
        if (element != null && element.textContent != text) element.textContent = text
    }
}
