package org.osada.model

/** Why a recorded move stopped being undoable. Kept after the record itself is dropped so the
 *  action strip can explain the disappearance instead of silently removing Undo
 *  (`docs/design/action-affordances-and-objectives.md` §2). */
internal enum class UndoInvalidation {
    /** The move revealed something the player did not previously know. */
    NEW_INTELLIGENCE,

    /** The unit was caught by surprise during the move. */
    SURPRISED,

    /** Anti-air fire intercepted the move. */
    INTERCEPTED,

    /** Combat followed the move. */
    COMBAT,

    /** Another irreversible command followed the move. */
    IRREVERSIBLE_ACTION,
}

/** Stores a single movable snapshot for undo; cleared on any irreversible action. */
internal class UndoState {
    var unit: GameUnit? = null
    var savedUnit: GameUnit? = null
    var oldOwner: Int? = null
    var oldFlag: Int? = null

    /** The captured hex's `Hex.supplyPrepPlayer` before the capture, so Undo takes it back too. */
    var oldSupplyPrep: Int? = null

    /** The built depot's owner before an enemy move took it (`rules/LogisticsReserves.captureBy`). */
    var oldDepotPlayer: Int? = null

    /** Built depots the move's own result stocked (`rules/LogisticsReserves.stockNewDepots`). */
    var stockedDepots: List<org.osada.rules.LogisticsReserves.Stocked> = emptyList()
    var oldVictorySide: Int? = null
    var prestigeGain: Int? = null
    var scoreGain: Int? = null

    /** Id of the unit whose move [invalidation] explains, or -1. Survives [invalidate] on purpose:
     *  the reason is only useful once the record it describes is already gone. */
    var invalidatedUnitId: Int = -1
        private set
    var invalidation: UndoInvalidation? = null
        private set

    /** Drops the undo record for [unit] and records [reason] so the UI can say why. */
    fun invalidate(
        unit: GameUnit?,
        reason: UndoInvalidation,
    ) {
        val target = unit ?: this.unit
        if (target != null) {
            invalidatedUnitId = target.id
            invalidation = reason
        }
        this.unit = null
    }

    fun clear() {
        unit = null
        savedUnit = null
        oldOwner = null
        oldFlag = null
        oldSupplyPrep = null
        oldDepotPlayer = null
        stockedDepots = emptyList()
        oldVictorySide = null
        prestigeGain = null
        scoreGain = null
        invalidatedUnitId = -1
        invalidation = null
    }
}
