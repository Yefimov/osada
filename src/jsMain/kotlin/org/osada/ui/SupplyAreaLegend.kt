package org.osada.ui

import kotlinx.browser.document
import org.osada.GameHolder
import org.osada.i18n.I18n
import org.osada.model.GameMap
import org.osada.rules.RegionalSupply
import org.osada.rules.SupplyContextRules
import org.osada.rules.SupplySource
import org.osada.rules.UnitPredicates
import org.osada.uiSettings
import org.w3c.dom.HTMLElement

/**
 * The Supply toggle's chrome ([SupplyAreaOverlay]): shows the sidebar button only while the
 * `regional_supply` rule is on, and keeps a compact legend in the map's top-left corner while the
 * shading is drawn.
 *
 * The legend names the four bands and says what they are NOT: the share the route lets through,
 * before the hex's own terrain, ground and adjacent enemies, and before a depot alongside restores
 * the full refill. For a selected own ground formation it quotes both numbers -- the route share
 * and the refill the supply action would actually apply ([SupplyContextRules.getSupplyContext],
 * the explanation the unit card already prints), so the distinction is visible, not just stated.
 *
 * Informational only: `pointer-events: none`, so it never takes a tap or click from the map.
 */
internal object SupplyAreaLegend {
    private const val LEGEND_ID = "osadaSupplyLegend"
    private const val BUTTON_ID = "supplyarea"
    private const val PERCENT = 100

    /** Brings the button and the legend in line with the rule, the toggle and [map]'s selection.
     *  Cheap enough to run every frame: it writes to the DOM only when something changed. */
    fun sync(map: GameMap?) {
        val ruleOn = RegionalSupply.enabled()
        byId(BUTTON_ID)?.let { button ->
            if (button.hidden == ruleOn) button.hidden = !ruleOn
            toggleButton(button, ruleOn && uiSettings.supplyArea)
        }
        val shown = map != null && SupplyAreaOverlay.active()
        val legend = if (shown) ensureLegend() else byId(LEGEND_ID)
        if (legend == null) return
        if (legend.hidden == shown) legend.hidden = !shown
        if (shown && map != null) setText(legend.querySelector(".osada-supply-legend__unit"), selectedLine(map))
    }

    /** The two numbers for the selected own ground formation, or "" when there is none. */
    private fun selectedLine(map: GameMap): String {
        val side = GameHolder.instance?.spotSide ?: 0
        val unit =
            map.currentUnit
                ?.takeIf { it.player?.side == side && it.getPos() != null }
                ?.takeIf { !UnitPredicates.isAir(it) && !UnitPredicates.isSea(it) }
                ?: return ""
        val route = RegionalSupply.access(map, unit).percent
        val context = SupplyContextRules.getSupplyContext(map, unit)
        val key =
            if (context.source == SupplySource.DEPOT) "hud.supply_legend.unit_depot" else "hud.supply_legend.unit"
        return I18n.t(key, mapOf("route" to route, "refill" to context.efficiencyPercent.coerceAtMost(PERCENT)))
    }

    private fun ensureLegend(): HTMLElement {
        byId(LEGEND_ID)?.let { return it }
        val legend = document.createElement("div") as HTMLElement
        legend.id = LEGEND_ID
        legend.className = "osada-supply-legend"
        legend.setAttribute("aria-live", "polite")
        legend.innerHTML =
            "<div class=\"osada-supply-legend__title\"></div>" +
            "<div class=\"osada-supply-legend__keys\">" +
            SupplyAreaOverlay.Band.entries.joinToString("") { band ->
                val name = band.name.lowercase()
                "<span class=\"osada-supply-legend__key\" data-band=\"$name\">" +
                    "<i class=\"osada-supply-swatch osada-supply-swatch--$name\"></i><span></span></span>"
            } +
            "</div>" +
            "<div class=\"osada-supply-legend__note\"></div>" +
            "<div class=\"osada-supply-legend__unit\"></div>"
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
        byId(LEGEND_ID)?.let { fillLabels(it) }
        sync(GameHolder.instance?.scenario?.map)
    }

    private fun fillLabels(legend: HTMLElement) {
        setText(legend.querySelector(".osada-supply-legend__title"), I18n.t("hud.supply_legend.title"))
        SupplyAreaOverlay.Band.entries.forEach { band ->
            val name = band.name.lowercase()
            setText(legend.querySelector("[data-band=\"$name\"] > span"), bandLabel(band))
        }
        setText(legend.querySelector(".osada-supply-legend__note"), I18n.t("hud.supply_legend.note"))
    }

    private fun bandLabel(band: SupplyAreaOverlay.Band): String =
        when (band) {
            SupplyAreaOverlay.Band.FULL -> I18n.t("hud.supply_legend.full")
            SupplyAreaOverlay.Band.REDUCED ->
                I18n.t("hud.supply_legend.reduced", mapOf("value" to SupplyAreaOverlay.REDUCED_FLOOR))
            SupplyAreaOverlay.Band.LOW -> I18n.t("hud.supply_legend.low")
            SupplyAreaOverlay.Band.CUT ->
                I18n.t("hud.supply_legend.cut", mapOf("value" to RegionalSupply.EMERGENCY_PERCENT))
        }

    private fun setText(
        element: org.w3c.dom.Element?,
        text: String,
    ) {
        if (element != null && element.textContent != text) element.textContent = text
    }
}
