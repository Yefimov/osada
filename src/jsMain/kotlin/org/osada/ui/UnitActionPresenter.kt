package org.osada.ui

import org.osada.GameHolder
import org.osada.GroundCondition
import org.osada.i18n.GameText
import org.osada.i18n.I18n
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.TerrainEx
import org.osada.model.getPlayer
import org.osada.rules.ActionAvailability
import org.osada.rules.ActionBlock
import org.osada.rules.ActionEffect
import org.osada.rules.ActionEffectKind
import org.osada.rules.Airbase
import org.osada.rules.LogisticsPolicy
import org.osada.rules.RailTransport
import org.osada.rules.ReserveTerms
import org.osada.rules.SupplyContext
import org.osada.rules.SupplyContextRules
import org.osada.rules.SupplySource
import org.osada.rules.UnitActionId
import org.osada.ui.keyboard.CommandCatalog

/**
 * Localizes one [ActionAvailability] into the chip label and the anchored explanation panel
 * (`docs/design/action-affordances-and-objectives.md` §4).
 *
 * Every number here comes from the availability record, which took it from the command's own rule
 * helper -- nothing is recomputed, so the tooltip cannot claim a value the command will not
 * deliver.
 */
internal object UnitActionPresenter {
    /** One tooltip line: a green effect, a red block, or a neutral rule note. */
    data class Line(
        val kind: String,
        val text: String,
    )

    data class View(
        val label: String,
        val glyph: String,
        val status: String,
        val description: String,
        val lines: List<Line>,
        val enabled: Boolean,
        /** Locale-independent key cap for this action, or `null` when it has no binding. */
        val keyCap: String? = null,
    ) {
        /** Flat text for `aria-describedby`, so the panel's content is not sight-only. */
        fun semanticText(): String = (listOf(label, status, description) + lines.map { it.text }).joinToString(". ")
    }

    /** Effects that state a cost or a caveat rather than a gain -- rendered as neutral notes.
     *  Experience dilution belongs here rather than with the gains: it is what the replacement
     *  costs the formation, and painting it the same green as "+3 strength" would misread it. */
    private val NEUTRAL_EFFECTS =
        setOf(
            ActionEffectKind.ENDS_UNIT_ACTION,
            ActionEffectKind.LIMBER_TOGGLE_FREE,
            // Odds, not a gain: two shots in five fall wide.
            ActionEffectKind.BARRAGE_HIT_CHANCE,
            ActionEffectKind.EXPERIENCE_DILUTION,
            // A failed clearing attempt is a stated risk, not a gain -- painting it the same green
            // as "+3 strength" would read as a benefit.
            ActionEffectKind.CLEAR_MINEFIELD_RISK,
            // Stepping off after the journey costs the rest of the move; a cost, not a gain.
            ActionEffectKind.LEAVE_TRAIN_ENDS_MOVE,
            // When engineering may begin is a condition, not a gain.
            ActionEffectKind.ENGINEERING_START_AFTER_MOVE,
            ActionEffectKind.ENGINEERING_START_UNSPENT,
        )

    /** Effects whose wording agrees with their number ("2 ваших хода" / "5 ваших ходов"). */
    private val PLURAL_EFFECTS = setOf(ActionEffectKind.BUILD_TURNS)

    private const val GOOD = "good"
    private const val BAD = "bad"
    private const val DIM = "dim"

    fun view(
        availability: ActionAvailability,
        unit: GameUnit,
        map: GameMap,
        asleep: Boolean,
    ): View {
        val variant = variantKey(availability.action, unit, asleep)
        return View(
            label = I18n.t("unit_info.action.$variant.label"),
            glyph = UIBuilder.unitContextButtons[availability.action.id] ?: "",
            status =
                I18n.t(
                    if (availability.enabled) {
                        "unit_info.action.status.available"
                    } else {
                        "unit_info.action.status.unavailable"
                    },
                ),
            description = I18n.t("unit_info.action.$variant.help"),
            lines =
                blockLines(availability.reasons) +
                    effectLines(availability.effects) +
                    ruleNotes(availability, map, unit),
            enabled = availability.enabled,
            keyCap = keyCap(availability.action),
        )
    }

    /** The key cap the fixed command catalog declares for this action, so the panel and the F1 card
     *  can never advertise a key the router does not dispatch. */
    fun keyCap(action: UnitActionId): String? =
        CommandCatalog.unitActionFor
            .entries
            .firstOrNull { it.value == action.id }
            ?.let { CommandCatalog.byId(it.key)?.capLabel }

    /** The chip's label/help vary with the unit's state, not just the action id. */
    fun variantKey(
        action: UnitActionId,
        unit: GameUnit,
        asleep: Boolean,
    ): String =
        when {
            action == UnitActionId.MOUNT && unit.isMounted -> "dismount"
            action == UnitActionId.EMBARK && unit.carrier != 0 -> "disembark"
            action == UnitActionId.RAIL_MOVE && RailTransport.isEntrained(unit) -> "rail_leave"
            action == UnitActionId.SLEEP && asleep -> "wake"
            else -> action.id
        }

    private fun blockLines(reasons: List<ActionBlock>): List<Line> =
        reasons.map { block ->
            val key = "unit_info.action.reason.${block.reason.name.lowercase()}"
            Line(BAD, I18n.t(key, mapOf("amount" to block.amount)))
        }

    private fun effectLines(effects: List<ActionEffect>): List<Line> =
        effects.map { effect ->
            val key = "unit_info.action.effect.${effect.kind.name.lowercase()}"
            val args = mapOf("amount" to effect.amount, "detail" to effect.detail)
            Line(
                if (effect.kind in NEUTRAL_EFFECTS) DIM else GOOD,
                if (effect.kind in PLURAL_EFFECTS) I18n.plural(key, effect.amount, args) else I18n.t(key, args),
            )
        }

    /**
     * The neutral factor lines behind a supply/reinforcement percentage. Only the terms that
     * actually participated are rendered -- road and rail never both appear, and a zero ground
     * modifier is omitted rather than shown as "+0%" (§4 point 3).
     */
    private fun ruleNotes(
        availability: ActionAvailability,
        map: GameMap,
        unit: GameUnit,
    ): List<Line> {
        val usesSupply =
            availability.action == UnitActionId.RESUPPLY ||
                availability.action == UnitActionId.REINFORCE ||
                availability.action == UnitActionId.OVERSTRENGTH
        if (!usesSupply) return emptyList()
        // The discount is already in the quoted price; this line says where it came from.
        val repairs = availability.action != UnitActionId.RESUPPLY
        val lines = supplyFactorLines(SupplyContextRules.getSupplyContext(map, unit, repairs)).toMutableList()
        if (repairs && Airbase.servicing(unit, map) != null) {
            val note = I18n.t("unit_info.supply_factor.airbase", mapOf("percent" to Airbase.REPAIR_COST_PERCENT))
            lines += Line(GOOD, note)
        }
        return lines
    }

    /** [withTotal] false leaves out the closing "Effective supply" line, for a caller that already
     *  states the number in its own heading (the Supply map legend). */
    fun supplyFactorLines(
        context: SupplyContext,
        withTotal: Boolean = true,
    ): List<Line> {
        val lines = mutableListOf<Line>()
        when (context.source) {
            SupplySource.AIRFIELD_CARRIER -> lines += Line(DIM, I18n.t("unit_info.supply_factor.airfield"))
            SupplySource.NAVAL -> lines += Line(DIM, I18n.t("unit_info.supply_factor.naval"))
            SupplySource.DEPOT ->
                depotLines(context, withTotal).forEach { (tone, text) -> lines += Line(tone, text) }
            SupplySource.NONE -> return lines
            SupplySource.GROUND -> lines += groundFactorLines(context, withTotal)
        }
        return lines
    }

    private fun groundFactorLines(
        context: SupplyContext,
        withTotal: Boolean,
    ): List<Line> {
        val factor = context.terrainFactor ?: return emptyList()
        val lines = mutableListOf<Line>()
        lines +=
            Line(
                DIM,
                I18n.t(
                    "unit_info.supply_factor.terrain",
                    mapOf("terrain" to GameText.terrain(context.terrain), "value" to factor.basePercent),
                ),
            )
        if (factor.roadPercent != 0) {
            val key =
                if (factor.roadKind == TerrainEx.SupplyRoadKind.RAIL) {
                    "unit_info.supply_factor.rail"
                } else {
                    "unit_info.supply_factor.road"
                }
            lines += Line(DIM, I18n.t(key, mapOf("value" to signed(factor.roadPercent))))
        }
        lines += groundConditionLine(context, factor)
        if (context.adjacentEnemies > 0) {
            lines +=
                Line(
                    DIM,
                    I18n.plural(
                        "unit_info.supply_factor.enemies",
                        context.adjacentEnemies,
                        mapOf("divisor" to formatDivisor(context.adjacentEnemyDivisor)),
                    ),
                )
        }
        regionalSupplyLine(context)?.let { (tone, text) -> lines += Line(tone, text) }
        logisticsLines(context).forEach { (tone, text) -> lines += Line(tone, text) }
        if (withTotal) {
            lines += Line(DIM, I18n.t("unit_info.supply_factor.total", mapOf("value" to context.efficiencyPercent)))
        }
        return lines
    }

    /**
     * The ground-condition term, and — when there is none — WHY there is none.
     *
     * Frozen and muddy ground change supply only in the equipment files that ship a
     * `supply_modifiers` entry for it: ATOMIC (frozen -10%, mud -30%) and BASEKORP (-30/-30) of the
     * ten OSADA ships. Everywhere else the ground is genuinely ignored, and staying silent about it
     * is what makes a player on a mud map think the game forgot the mud. Saying so is not a "+0%"
     * line — it names a different fact.
     */
    private fun groundConditionLine(
        context: SupplyContext,
        factor: TerrainEx.SupplyFactorBreakdown,
    ): List<Line> {
        val ground = GameText.ground(context.groundCondition)
        return when {
            // The whole efile-factor model is off, so terrain, road, rail and ground all are.
            !factor.usesEfileFactors -> listOf(Line(DIM, I18n.t("unit_info.supply_factor.flat_model")))

            factor.groundPercent != 0 ->
                listOf(
                    Line(
                        DIM,
                        I18n.t(
                            "unit_info.supply_factor.ground",
                            mapOf("ground" to ground, "value" to signed(factor.groundPercent)),
                        ),
                    ),
                )

            context.groundCondition != GroundCondition.DRY.value ->
                listOf(Line(DIM, I18n.t("unit_info.supply_factor.ground_ignored", mapOf("ground" to ground))))

            else -> emptyList()
        }
    }

    /** `+20` / `-30`, so a modifier reads as a modifier rather than an absolute percentage. */
    private fun signed(value: Int): String = if (value > 0) "+$value" else value.toString()

    private fun formatDivisor(divisor: Double): String =
        if (divisor == divisor.toInt().toDouble()) divisor.toInt().toString() else divisor.toString()
}

/** Regional supply's term for the supply explanation, as (tone, text): the share the route back to
 *  a city, port or station lets through, or that no source is in reach and only the emergency floor
 *  arrives. Null when the rule does not apply. Top-level to keep [UnitActionPresenter] in budget. */
private fun regionalSupplyLine(context: SupplyContext): Pair<String, String>? {
    val percent = context.regionalPercent ?: return null
    return when {
        context.regionalRouteCost == null ->
            "bad" to I18n.t("unit_info.supply_factor.regional_cut", mapOf("value" to percent))
        percent < REGIONAL_FULL_PERCENT ->
            "bad" to I18n.t("unit_info.supply_factor.regional_far", mapOf("value" to percent))
        else -> "dim" to I18n.t("unit_info.supply_factor.regional_ok")
    }
}

private const val REGIONAL_FULL_PERCENT = 100

/** OG's depot, or under the logistics policy a connected one whose route still caps the refill. */
private fun depotLines(
    context: SupplyContext,
    withTotal: Boolean,
): List<Pair<String, String>> {
    val reserve = context.reserve
    return when {
        context.deliveryCeiling == null -> listOf("good" to I18n.t("unit_info.supply_factor.depot"))
        reserve != null -> reserveLines(reserve) + totalLine(context, withTotal)
        else ->
            listOf("good" to I18n.t("unit_info.supply_factor.depot_connected")) +
                listOfNotNull(regionalSupplyLine(context)) +
                logisticsLines(context) +
                totalLine(context, withTotal)
    }
}

private fun totalLine(
    context: SupplyContext,
    withTotal: Boolean,
): List<Pair<String, String>> =
    if (withTotal) {
        listOf("dim" to I18n.t("unit_info.supply_factor.total", mapOf("value" to context.efficiencyPercent)))
    } else {
        emptyList()
    }

/**
 * A depot's finite reserve (`rules/LogisticsReserves`, policy version 3): what it holds, whether it
 * is replenished and by how much, and what this delivery draws -- or that its stock limits it.
 */
internal fun reserveLines(terms: ReserveTerms): List<Pair<String, String>> {
    val args = mapOf("stock" to terms.stock, "capacity" to terms.capacity)
    val head = if (terms.built) "unit_info.supply_factor.reserve_built" else "unit_info.supply_factor.reserve"
    val lines = mutableListOf("good" to I18n.t(head, args))
    lines +=
        if (terms.connected && terms.stock >= terms.capacity) {
            "dim" to I18n.t("unit_info.supply_factor.reserve_connected_full")
        } else if (terms.connected) {
            "dim" to I18n.t("unit_info.supply_factor.reserve_connected", mapOf("value" to terms.intake))
        } else {
            "bad" to I18n.t("unit_info.supply_factor.reserve_cut_off")
        }
    val drawArgs = mapOf("charge" to terms.charge, "wanted" to terms.wanted, "stock" to terms.stock)
    when {
        terms.limitedByStock -> lines += "bad" to I18n.t("unit_info.supply_factor.reserve_limited", drawArgs)
        terms.charge > 0 -> lines += "dim" to I18n.t("unit_info.supply_factor.reserve_charge", drawArgs)
    }
    return lines
}

/**
 * The logistics policy's terms (`rules/LogisticsPolicy`): the delivery ceiling, a cut-off depot
 * alongside, and a source on this hex that is still preparing. Empty when the policy is off.
 */
private fun logisticsLines(context: SupplyContext): List<Pair<String, String>> {
    val ceiling = context.deliveryCeiling ?: return emptyList()
    val lines = mutableListOf<Pair<String, String>>()
    if (context.source == SupplySource.GROUND) {
        val key =
            when {
                ceiling >= LogisticsPolicy.FACILITY_CEILING -> "unit_info.supply_factor.ceiling_facility"
                ceiling >= LogisticsPolicy.ROAD_FIELD_CEILING -> "unit_info.supply_factor.ceiling_road"
                else -> "unit_info.supply_factor.ceiling_field"
            }
        lines += "dim" to I18n.t(key, mapOf("value" to ceiling))
    }
    if (context.depotCutOff) lines += "bad" to I18n.t("unit_info.supply_factor.depot_cut_off")
    if (context.depotEmpty) lines += "bad" to I18n.t("unit_info.supply_factor.depot_empty")
    if (context.airCorridorBlocked) lines += "bad" to I18n.t("unit_info.supply_factor.air_corridor_blocked")
    if (context.replacementDiscount > 0) {
        lines += "good" to
            I18n.t("unit_info.supply_factor.facility_discount", mapOf("value" to context.replacementDiscount))
    }
    context.preparing?.let { preparing ->
        val player =
            GameHolder.instance
                ?.scenario
                ?.map
                ?.getPlayer(preparing.playerId)
                ?.getCountryName()
                .orEmpty()
        val suffix = if (preparing.needsHolding) "preparing_held" else "preparing"
        val key = "unit_info.supply_factor.$suffix"
        // The local source is inactive, which is not the same as no supply: name the share this
        // hex gets right now, so the line cannot be read as "nothing arrives here".
        lines += "bad" to I18n.t(key, mapOf("player" to player, "value" to context.efficiencyPercent))
    }
    return lines
}
