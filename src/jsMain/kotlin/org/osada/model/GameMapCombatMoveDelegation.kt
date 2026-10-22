package org.osada.model

// Combat/movement delegation for [GameMap] (to [CombatApplication]/[MoveExecutor]), split out
// to keep its function count in bounds.

import org.osada.rules.LogisticsReserves

/**
 * ONE exchange, applied -- not an attack order. An order (support fire, "Attack Stopped", overrun,
 * retreat, surrender) is [executeAttack]; this is the step it is built from, kept for support shots
 * and for tests that pin a single exchange.
 */
fun GameMap.attackUnit(
    attacker: GameUnit,
    defender: GameUnit,
    supportFire: Boolean,
    isOverrun: Boolean = false,
    supportHalfStrength: Boolean = false,
): CombatResults = combatApplication.attackUnit(attacker, defender, supportFire, isOverrun, supportHalfStrength)

internal fun GameMap.retreatUnit(
    unit: GameUnit,
    to: Cell,
): ForcedMove? = combatApplication.retreatUnit(unit, to)

fun GameMap.captureHex(
    hex: Hex,
    unit: GameUnit,
): dynamic = combatApplication.captureHex(hex, unit)

fun GameMap.moveUnit(
    unit: GameUnit,
    row: Int,
    col: Int,
): MovementResults =
    moveExecutor.moveUnit(unit, row, col).also {
        // A move can open a built depot's road (a capture, a blocker stepping off it): its one-time
        // stocking happens now, and Undo of this move takes it back (`rules/LogisticsReserves`).
        undoState.stockedDepots = LogisticsReserves.stockNewDepots(this)
    }

fun GameMap.undoLastMove() = moveExecutor.undoLastMove()

fun GameMap.canUndoMove(unit: GameUnit): Boolean = moveExecutor.canUndoMove(unit)

/** Why [unit]'s last move stopped being undoable, or null when it never had a record or still
 *  has one. Transient: the next recorded move for anybody clears it. */
internal fun GameMap.undoInvalidationFor(unit: GameUnit): UndoInvalidation? =
    undoState.invalidation.takeIf { undoState.invalidatedUnitId == unit.id }
