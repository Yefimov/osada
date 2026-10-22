package org.osada.rules

import org.osada.MovMethod
import org.osada.TerrainType
import org.osada.UnitClass
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.Hex
import org.osada.model.LogisticsEquipment
import org.osada.model.Player
import org.osada.model.Supply
import org.osada.model.getPlayers
import org.osada.model.kindOf
import org.osada.rules.ruleset.LogisticsPolicyVersions
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * **Finite logistics reserves** -- the OSADA logistics policy's version 3 (owner, 2026-10-21;
 * [LogisticsPolicyVersions.FINITE_RESERVES]). Trial values throughout, not campaign-tested balance.
 *
 * ### What holds a reserve
 *
 * Every depot [DepotSupply.isDepot] (an OSADA supply column, a scenario depot, a reviewed imported
 * supply record) and every sapper-built depot on a hex ([Hex.depotPlayer]) carries ONE shared
 * reserve for all its recipients, in **reserve points (RP)**, separate from its own weapon
 * ammunition and movement fuel. Capacity and per-turn intake by [Kind]:
 *
 * | kind | capacity | intake at 100% |
 * |---|---|---|
 * | [Kind.LIGHT] -- horse wagons, pack trains, bicycles | 30 | 10 |
 * | [Kind.MOTOR] -- lorry columns | 60 | 20 |
 * | [Kind.STATIONARY] -- a fixed depot record or a built depot | 120 | 30 |
 *
 * ### The conversion
 *
 * A delivery costs the share of each of the recipient's own capacities it refills, weighted by
 * what that stock weighs in the trains: a full ammunition load is [AMMO_LOAD] RP, a full fuel load
 * [FUEL_LOAD] RP, and a full load of the organic transport's ammunition or fuel [TRANSPORT_LOAD] RP.
 * So one point is not one point: 3 of a rifle battalion's 10 rounds cost 3 RP, 3 of a tank's 8
 * cost 3.75, 20 of its 50 fuel cost 2.4. The sum is rounded UP once per delivery ([chargeFor]), so
 * nothing is ever delivered free. A light column therefore rearms three empty rifle battalions, or
 * tops up about six at half ammunition, before it must be replenished.
 *
 * ### Delivery ([plan])
 *
 * The recipient first gets the ORDINARY resupply it would get with no depot at all -- its regional
 * share, its emergency floor, nothing if it has moved or fired -- and that is never charged. The
 * depot's reserve then funds the rest of the shortfall, up to a full refill: reserve-funded
 * supplies are already at the depot, so they are not held to the recipient's regional share. When
 * the reserve cannot fund it all, every stock is scaled down by the same fraction and rounded DOWN,
 * so the charge never exceeds what is left. An empty depot helps nobody; a depot with stock may
 * help after the recipient moved or fired (OG's depot exception), whether or not it is connected.
 * Previews ([SupplyRules.getResupplyValue]) only compute; [draw] alone spends, and every real
 * delivery -- the Resupply order, the round's automatic resupply and the refill that comes with
 * Reinforce -- calls it with the plan it applied.
 *
 * ### Replenishment ([beginTurn])
 *
 * Once per own turn, at the owner's turn start, a holder with a route to an operational source of
 * its side ([RegionalSupply.routeCost]) takes in its kind's intake times the route's share
 * ([RegionalSupply.percentFor]), up to its room. No route -- the emergency floor -- means no
 * intake, and another depot is never a source.
 *
 * ### The built depot
 *
 * A sapper builds it (`EngineeringWork.DEPOT`) on a road or railway hex, through the ordinary Build
 * and Repair permissions, cost and countdown. It starts EMPTY. Its one-time initial stocking fills
 * it when a usable ROAD route ([RegionalSupply.routeCostFrom] with `roadOnly`) joins it to an
 * operational source: checked after every committed change that can open one -- each turn hand-over
 * (so a depot finished already connected is stocked in the same end-of-turn step that completes it),
 * each move, attack order and barrage -- and never from a preview; a move's stocking is undone with
 * the move. [Hex.depotStocked] records that this happened and is saved, so a cut and reconnected
 * road, a reload, or a recapture never refills it. Its 24 prestige / 120 RP / 2 turns are a
 * provisional balance choice, not an established one.
 */
@Suppress("TooManyFunctions")
internal object LogisticsReserves {
    /** [GameUnit.logisticsReserve] before anything was drawn: the full initial stock. */
    const val UNSET = -1

    /** RP for one full ammunition load of the recipient. */
    const val AMMO_LOAD = 10

    /** RP for one full fuel load of the recipient. */
    const val FUEL_LOAD = 6

    /** RP for one full load of the recipient's organic transport (ammunition or fuel). */
    const val TRANSPORT_LOAD = 3

    private const val PERCENT = 100.0
    private const val EPSILON = 1e-9

    /** The three reserve classes, with their capacity and full-quality intake per own turn. */
    enum class Kind(
        val capacity: Int,
        val intake: Int,
    ) {
        LIGHT(30, 10),
        MOTOR(60, 20),
        STATIONARY(120, 30),
    }

    private val MOTOR_METHODS =
        setOf(
            MovMethod.TRACKED.value,
            MovMethod.HALF_TRACKED.value,
            MovMethod.WHEELED.value,
            MovMethod.ALL_TERRAIN_TRACKED.value,
            MovMethod.RAIL.value,
        )

    /** Whether finite reserves run: the logistics policy at version 3 or later. */
    fun enabled(): Boolean =
        LogisticsPolicy.enabled() && LogisticsPolicy.version() >= LogisticsPolicyVersions.FINITE_RESERVES

    /**
     * [unit]'s reserve class. An authored OSADA column says what it is; anything else is read from
     * its record -- a fortification or a record that cannot move is a stationary depot, a motor
     * movement method a lorry column, anything else a light one. A depot by virtue of its organic
     * transport is classed by that transport.
     */
    fun kindOf(unit: GameUnit): Kind {
        LogisticsEquipment.kindOf(unit.eqid)?.let { return if (it == "motor") Kind.MOTOR else Kind.LIGHT }
        val own = unit.unitData(true)
        val ownIsDepot = unit.isScenarioDepot || isDepotRecord(unit.eqid, own)
        val data = if (ownIsDepot) own else unit.transport?.unitData() ?: own
        return when {
            data.uclass == UnitClass.FORTIFICATION.value || data.movpoints <= 0 -> Kind.STATIONARY
            data.movmethod in MOTOR_METHODS -> Kind.MOTOR
            else -> Kind.LIGHT
        }
    }

    /** [unit]'s capacity, or 0 when it is no depot. */
    fun capacity(unit: GameUnit): Int = if (DepotSupply.isDepot(unit)) kindOf(unit).capacity else 0

    /** What [unit] carries now: its full capacity until something was drawn. */
    fun reserve(unit: GameUnit): Int {
        val cap = capacity(unit)
        return if (unit.logisticsReserve == UNSET) cap else unit.logisticsReserve.coerceIn(0, cap)
    }

    /** One reserve: a depot formation or a built depot. */
    sealed class Holder {
        abstract val capacity: Int
        abstract var stock: Int
        abstract val kind: Kind

        class OfUnit(
            val unit: GameUnit,
        ) : Holder() {
            override val kind: Kind get() = LogisticsReserves.kindOf(unit)
            override val capacity: Int get() = LogisticsReserves.capacity(unit)
            override var stock: Int
                get() = LogisticsReserves.reserve(unit)
                set(value) {
                    unit.logisticsReserve = value.coerceIn(0, capacity)
                }
        }

        class OfHex(
            val hex: Hex,
        ) : Holder() {
            override val kind: Kind get() = Kind.STATIONARY
            override val capacity: Int get() = Kind.STATIONARY.capacity
            override var stock: Int
                get() = hex.depotReserve.coerceIn(0, capacity)
                set(value) {
                    hex.depotReserve = value.coerceIn(0, capacity)
                }
        }
    }

    /** A delivery as computed, before anything is spent: what the recipient gains, which reserve
     *  pays for which part of it, and whether stock ran short. */
    class Plan(
        val supply: Supply,
        val holder: Holder? = null,
        /** RP this delivery takes from [holder]. */
        val charge: Int = 0,
        /** RP the full top-up would have taken; above [charge] only when [limitedByStock]. */
        val wanted: Int = 0,
        val limitedByStock: Boolean = false,
    ) {
        companion object {
            val NONE: Plan get() = Plan(Supply(0, 0, 0, 0))
        }
    }

    /**
     * The reserve that would serve [unit] where it stands, or null: a friendly depot formation
     * alongside that [DepotSupply.serves], or a friendly built depot on or beside its hex, with
     * stock left. Ground formations only, and never a depot formation itself (OG's "except if unit
     * is also a Depot"). Several candidates: the one with the most stock, ties going to the unit's
     * own hex first and then the neighbours in [HexGeometry.getAdjacent] order, a formation before
     * a built depot on the same hex -- so the choice never depends on list order.
     */
    fun supplierFor(
        map: GameMap,
        unit: GameUnit,
    ): Holder? {
        val pos = unit.getPos()
        val side = unit.player?.side
        val eligible = enabled() && UnitPredicates.isGround(unit) && !DepotSupply.isDepot(unit)
        return if (!eligible || pos == null || side == null) null else supplierAt(map, pos.row, pos.col, side)
    }

    /** [supplierFor]'s answer for a ground formation of [side] (not itself a depot) at ([row],
     *  [col]) -- also the Supply map view's question for an empty hex. */
    fun supplierAt(
        map: GameMap,
        row: Int,
        col: Int,
        side: Int,
    ): Holder? = candidatesAt(map, row, col, side).filter { it.stock > 0 }.maxByOrNull { it.stock }

    /** Whether a friendly depot on or beside ([row], [col]) has nothing left, so it helps nobody. */
    fun emptyDepotAt(
        map: GameMap,
        row: Int,
        col: Int,
        side: Int,
    ): Boolean = enabled() && candidatesAt(map, row, col, side, includeEmpty = true).any { it.stock <= 0 }

    @Suppress("LongParameterList")
    private fun candidatesAt(
        map: GameMap,
        row: Int,
        col: Int,
        side: Int,
        includeEmpty: Boolean = false,
    ): List<Holder> {
        val grid = map.map ?: return emptyList()
        val candidates = mutableListOf<Holder>()
        grid.getOrNull(row)?.getOrNull(col)?.let { here -> hexDepot(map, here, side)?.let { candidates += it } }
        HexGeometry.getAdjacent(row, col).forEach { cell ->
            val hex = grid.getOrNull(cell.row)?.getOrNull(cell.col) ?: return@forEach
            hex.unit
                ?.takeIf { DepotSupply.depotsEnabled() && servesOrEmpty(map, it, side, includeEmpty) }
                ?.let { candidates += Holder.OfUnit(it) }
            hexDepot(map, hex, side)?.let { candidates += it }
        }
        return candidates
    }

    private fun servesOrEmpty(
        map: GameMap,
        depot: GameUnit,
        side: Int,
        includeEmpty: Boolean,
    ): Boolean =
        DepotSupply.serves(map, depot, side, false) ||
            (includeEmpty && !depot.destroyed && depot.player?.side == side && DepotSupply.isDepot(depot))

    /** What the Supply block says about [holder]: its stock, capacity, whether it has a route to a
     *  source and what it would take in at its owner's next turn start. */
    fun terms(
        map: GameMap,
        holder: Holder,
        side: Int,
    ): ReserveTerms {
        val cost = routeCost(map, holder, side)
        return ReserveTerms(
            holder.stock,
            holder.capacity,
            cost != null,
            intakeFor(holder, cost),
            holder is Holder.OfHex,
        )
    }

    /** The built depot on [hex] if it belongs to [side]. */
    private fun hexDepot(
        map: GameMap,
        hex: Hex,
        side: Int,
    ): Holder? = Holder.OfHex(hex).takeIf { hasDepot(hex) && sideOf(map, hex.depotPlayer) == side }

    fun hasDepot(hex: Hex): Boolean = hex.depotPlayer >= 0

    private fun sideOf(
        map: GameMap,
        playerId: Int,
    ): Int? = map.getPlayers().firstOrNull { it.id == playerId }?.side

    /**
     * The delivery to [unit] from [holder] on top of the [base] it gets anyway: the reserve funds
     * the rest of each shortfall, scaled down evenly when it cannot fund it all. Pure.
     */
    fun plan(
        unit: GameUnit,
        base: Supply,
        holder: Holder,
    ): Plan {
        val need = deficits(unit)
        val want =
            Supply(
                (need.ammo - base.ammo).coerceAtLeast(0),
                (need.fuel - base.fuel).coerceAtLeast(0),
                (need.transportAmmo - base.transportAmmo).coerceAtLeast(0),
                (need.transportFuel - base.transportFuel).coerceAtLeast(0),
            )
        val exact = cost(unit, want)
        val wanted = chargeFor(exact)
        val stock = holder.stock
        return when {
            wanted <= 0 -> Plan(base, holder)
            wanted <= stock -> Plan(base + want, holder, wanted, wanted)
            else -> {
                val share = stock / exact
                val part =
                    Supply(
                        floor(want.ammo * share).toInt(),
                        floor(want.fuel * share).toInt(),
                        floor(want.transportAmmo * share).toInt(),
                        floor(want.transportFuel * share).toInt(),
                    )
                Plan(base + part, holder, chargeFor(cost(unit, part)), wanted, limitedByStock = true)
            }
        }
    }

    /** [plan] from the depot that serves [unit] ([supplierFor]), or just [base] when none does. */
    fun planFor(
        map: GameMap,
        unit: GameUnit,
        base: Supply,
    ): Plan = supplierFor(map, unit)?.let { plan(unit, base, it) } ?: Plan(base)

    /** Spends what [plan] charged. The one mutation a delivery makes to a reserve. */
    fun draw(plan: Plan) {
        val holder = plan.holder ?: return
        if (plan.charge > 0) holder.stock = holder.stock - plan.charge
    }

    /** The RP a delivery of [supply] to [unit] costs, unrounded ([AMMO_LOAD], [FUEL_LOAD],
     *  [TRANSPORT_LOAD] per full load of each of the recipient's own capacities). */
    fun cost(
        unit: GameUnit,
        supply: Supply,
    ): Double {
        val transport = unit.transport?.unitData()
        return share(supply.ammo, SupplyRules.maxAmmo(unit), AMMO_LOAD) +
            share(supply.fuel, SupplyRules.maxFuel(unit), FUEL_LOAD) +
            share(supply.transportAmmo, transport?.ammo ?: 0, TRANSPORT_LOAD) +
            share(supply.transportFuel, transport?.fuel ?: 0, TRANSPORT_LOAD)
    }

    /** [exact] RP rounded up: a delivery is never free. */
    fun chargeFor(exact: Double): Int = if (exact <= EPSILON) 0 else ceil(exact - EPSILON).toInt()

    private fun share(
        points: Int,
        capacity: Int,
        load: Int,
    ): Double = if (points <= 0 || capacity <= 0) 0.0 else points.toDouble() * load / capacity

    private fun deficits(unit: GameUnit): Supply {
        val tr = unit.transport
        val trData = tr?.unitData()
        return Supply(
            SupplyGain.deficit(SupplyRules.maxAmmo(unit), unit.ammo),
            SupplyGain.deficit(SupplyRules.maxFuel(unit), unit.fuel),
            if (tr != null && trData != null) SupplyGain.deficit(trData.ammo, tr.ammo) else 0,
            if (tr != null && trData != null) SupplyGain.deficit(trData.fuel, tr.fuel) else 0,
        )
    }

    private operator fun Supply.plus(other: Supply): Supply =
        Supply(
            ammo + other.ammo,
            fuel + other.fuel,
            transportAmmo + other.transportAmmo,
            transportFuel + other.transportFuel,
        )

    // ---- Replenishment ------------------------------------------------------------------------

    /** The route cost from [holder] to an operational source of [side], or null (no intake). */
    fun routeCost(
        map: GameMap,
        holder: Holder,
        side: Int,
    ): Int? =
        when (holder) {
            is Holder.OfUnit -> RegionalSupply.routeCost(map, holder.unit)
            is Holder.OfHex -> {
                val pos = holder.hex.getPos()
                RegionalSupply.routeCostFrom(map, pos.row, pos.col, side)
            }
        }

    /** What [holder] takes in at its owner's next turn start over a route of [cost]: its kind's
     *  intake times the route's share, up to its room. Nothing without a route. */
    fun intakeFor(
        holder: Holder,
        cost: Int?,
    ): Int {
        if (cost == null) return 0
        val amount = (holder.kind.intake * RegionalSupply.percentFor(cost) / PERCENT).roundToInt()
        return amount.coerceIn(0, (holder.capacity - holder.stock).coerceAtLeast(0))
    }

    /**
     * [player]'s turn starts: every built depot connected by road gets its one-time initial stock,
     * then [player]'s own depots take in their intake. Called once per hand-over, after the round's
     * automatic resupply.
     */
    fun beginTurn(
        map: GameMap,
        player: Player,
    ) {
        if (!enabled()) return
        stockNewDepots(map)
        val side = player.side
        map.units
            .filter { !it.destroyed && it.owner == player.id && DepotSupply.isDepot(it) && it.getPos() != null }
            .sortedBy { it.id }
            .forEach { unit -> replenish(map, Holder.OfUnit(unit), side) }
        forEachHex(map) { hex -> if (hex.depotPlayer == player.id) replenish(map, Holder.OfHex(hex), side) }
    }

    private fun replenish(
        map: GameMap,
        holder: Holder,
        side: Int,
    ) {
        val amount = intakeFor(holder, routeCost(map, holder, side))
        if (amount > 0) holder.stock = holder.stock + amount
    }

    /** A built depot that [stockNewDepots] just stocked, with the reserve it held before, so an
     *  Undo of the move that connected it can take the stocking back. */
    class Stocked(
        val hex: Hex,
        val previousReserve: Int,
    )

    /**
     * The one-time initial stocking of every built depot not yet stocked whose hex has a usable road
     * route to an operational source of its owner's side. Returns what it stocked.
     *
     * Run after every COMMITTED change that can open such a route -- each turn hand-over, each move
     * (`GameMap.moveUnit`: a capture, a blocking formation stepping off the road) and each attack
     * order or barrage (an enemy destroyed or driven back) -- never from a preview. A move's stocking
     * is recorded for Undo (`UndoState.stockedDepots`).
     */
    fun stockNewDepots(map: GameMap): List<Stocked> {
        if (!enabled()) return emptyList()
        val stocked = mutableListOf<Stocked>()
        forEachHex(map) { hex ->
            val side = if (hasDepot(hex) && !hex.depotStocked) sideOf(map, hex.depotPlayer) else null
            if (side != null && roadConnected(map, hex, side)) {
                stocked += Stocked(hex, hex.depotReserve)
                hex.depotReserve = Kind.STATIONARY.capacity
                hex.depotStocked = true
            }
        }
        return stocked
    }

    /** Undo of the move that caused [stocked]: the depots are unstocked again, as they were. */
    fun unstock(stocked: List<Stocked>) {
        stocked.forEach {
            it.hex.depotStocked = false
            it.hex.depotReserve = it.previousReserve
        }
    }

    /** Whether [hex] has a usable road route -- road and rail edges only, no geometric shortcut --
     *  to an operational source of [side] ([RegionalSupply.routeCostFrom]). */
    fun roadConnected(
        map: GameMap,
        hex: Hex,
        side: Int,
    ): Boolean {
        val pos = hex.getPos()
        return RegionalSupply.routeCostFrom(map, pos.row, pos.col, side, roadOnly = true) != null
    }

    // ---- The built depot --------------------------------------------------------------------

    /** Whether a sapper may build a depot on [hex]: the policy runs, no depot or source is here
     *  already, dry buildable ground, and a road or railway on the hex itself -- the endpoint its
     *  road route starts from. */
    fun depotSite(hex: Hex): Boolean =
        enabled() &&
            !hasDepot(hex) &&
            (hex.road != 0 || hex.rail != 0) &&
            !hex.station &&
            hex.terrain != TerrainType.CITY.value &&
            hex.terrain != TerrainType.PORT.value &&
            EngineeringWork.isBuildableGround(hex)

    /** A finished depot job: an EMPTY, unstocked depot of [playerId]. Stocking is [stockNewDepots]'s. */
    fun establish(
        hex: Hex,
        playerId: Int,
    ) {
        if (playerId < 0) return
        hex.depotPlayer = playerId
        hex.depotReserve = 0
        hex.depotStocked = false
    }

    /** Demolition: the depot and whatever it still held are gone. Repair does not bring it back. */
    fun destroy(hex: Hex) {
        hex.depotPlayer = -1
        hex.depotReserve = 0
        hex.depotStocked = false
    }

    /**
     * An enemy ground formation of [player] has ended its move on [hex]: the depot passes to it with
     * whatever it still holds, already stocked -- so a capture moves stock, never makes it. Returns
     * the previous owner for Undo, or null when nothing changed.
     */
    fun captureBy(
        map: GameMap,
        hex: Hex,
        player: Player,
    ): Int? {
        val owner = hex.depotPlayer
        val captured = enabled() && hasDepot(hex) && sideOf(map, owner) != player.side
        if (!captured) return null
        hex.depotPlayer = player.id
        return owner
    }

    // ---- Lifecycle of a depot formation ----------------------------------------------------

    /**
     * [unit] has been upgraded from a record that held [oldStock]: it keeps that stock, cut to the
     * new capacity, and gains NONE. The upgrade price buys the vehicle, not supplies: a larger column
     * fills through its intake. Adding the capacity difference (the first version of this rule)
     * manufactured stock -- light -> motor -> light -> motor cost 76 - 29 = 47 prestige net per round
     * trip under OSADA's upgrade penalty (`LogisticsReservesTest`) and added 30 RP each time below
     * 30, cheaper than buying a column. A formation that was no depot starts empty.
     */
    fun afterUpgrade(
        unit: GameUnit,
        oldStock: Int,
    ) {
        if (!enabled()) return
        val newCapacity = capacity(unit)
        unit.logisticsReserve = if (newCapacity <= 0) UNSET else oldStock.coerceIn(0, newCapacity)
    }

    /** Whether [unit] holds less than its capacity -- for the between-battle refit. */
    fun isShort(unit: GameUnit): Boolean = unit.logisticsReserve != UNSET && reserve(unit) < capacity(unit)

    /** The between-battle refit restores the reserve with ammunition and fuel. */
    fun refill(unit: GameUnit) {
        unit.logisticsReserve = UNSET
    }

    private inline fun forEachHex(
        map: GameMap,
        action: (Hex) -> Unit,
    ) {
        val grid = map.map ?: return
        for (row in grid) for (hex in row) action(hex)
    }
}

/** A depot's finite reserve as the Supply block explains it ([LogisticsReserves.terms]): its stock
 *  and capacity in reserve points, whether it has a route to a source and what that route brings in
 *  at its owner's next turn start, whether it is a built depot, and what the delivery being
 *  explained would draw ([charge]) against what a full top-up needs ([wanted]). */
data class ReserveTerms(
    val stock: Int,
    val capacity: Int,
    val connected: Boolean,
    val intake: Int,
    val built: Boolean,
    val charge: Int = 0,
    val wanted: Int = 0,
) {
    val limitedByStock: Boolean get() = wanted > charge
}
