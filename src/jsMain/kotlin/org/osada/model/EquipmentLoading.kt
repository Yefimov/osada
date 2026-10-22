package org.osada.model

import org.osada.rules.Airbase

/** Equipment DB loading (network/XHR), split out of [Equipment] to keep its function count in bounds. */
fun Equipment.resetEquipment() {
    equipmentMap.clear()
    equipmentIndexes.clear()
    equipmentToLoadSet.clear()
}

/**
 * Loads every merged country file this scenario needs, then runs [onComplete] -- or, when a file
 * cannot be read even after one automatic retry, [onFailure] instead. Exactly one of the two runs,
 * once, unless a later call or [cancelEquipmentLoad] superseded this one first: then neither does.
 *
 * Two independent sources decide which files those are, and both are required:
 *
 * * **The player list** -- each player's own `country` plus its declared `support` nations. This
 *   is what the game may BUY and UPGRADE, so it has to be loaded whether or not anything from
 *   those nations is on the map.
 * * **[requiredEqids]** -- the equipment ids the scenario (or the save, or the campaign core)
 *   actually references, resolved through [EquipmentCountryIndex]. A placed formation's `flag` is
 *   its nationality and does **not** have to be the country its equipment record was merged under,
 *   so the player list alone silently misses records: 820 references across 131 deployed scenarios,
 *   of which Falciu 2's invisible Tiganca garrison was the reported one.
 *
 * The second source is deliberately kept out of [Player.supportCountries]: that list is what the
 * purchase catalogue and the side's country banner read, so widening it to satisfy a fetch would
 * change what the player may buy and how the side is labelled. Nothing here changes a unit's
 * nationality either -- only which files are fetched.
 *
 * With no index available (a build without the sidecar, or a Karma run with no served resources)
 * [requiredEqids] resolves to nothing and this is exactly the player-list-only loader it replaced.
 */
fun Equipment.addPlayersEquipment(
    players: List<Player>,
    requiredEqids: Set<Int> = emptySet(),
    onFailure: (EquipmentLoadFailure) -> Unit,
    onComplete: () -> Unit,
) {
    cancelEquipmentLoad()
    resetEquipment()
    val generation = loadGeneration
    val fromPlayers = mutableSetOf(-1)
    val support = mutableSetOf<Int>()
    players.forEach { player ->
        fromPlayers.add(player.country)
        player.supportCountries.forEach { sc ->
            if (sc > 0) support.add(sc - 1)
        }
    }
    // The index is a one-off fetch cached for the session, so this is synchronous after the first
    // scenario; the callback shape is what keeps the very first load correct.
    EquipmentCountryIndex.ensureLoaded {
        // OSADA's authored logistics variants are built while their source's country file is
        // parsed, so the file has to be held first (`LogisticsEquipment`).
        LogisticsEquipment.ensureLoaded {
            if (generation != loadGeneration) return@ensureLoaded
            // A support nation is a NATIONALITY, and a restore also adds every saved unit's flag
            // (`GameStateRestore.addSavedUnitEquipmentCountries`): 16 scenarios author `flag="362"`,
            // a nation with no equipment of its own, so its file does not exist and fetching it
            // failed the whole load of every save or room snapshot of those battles. A nation the
            // index says owns nothing has nothing to load; a player's own country is still fetched
            // unconditionally, so a genuinely missing file keeps failing loudly.
            support.filterTo(fromPlayers) { EquipmentCountryIndex.hasCountryFile(it + 1) }
            // `countryFilesFor` answers in FILE numbers and the load set holds the 0-based country
            // id it derives them from, hence the -1. See [Equipment.EQUIPMENT_PATH].
            EquipmentCountryIndex.countryFilesFor(requiredEqids).forEach { fromPlayers.add(it - 1) }
            equipmentToLoadSet.addAll(fromPlayers)
            EquipmentLoadOperation(generation, equipmentToLoadSet.toList(), onFailure, onComplete).start()
        }
    }
}

/** Why a load failed: the 1-based country files that could not be read, and the first reason. */
class EquipmentLoadFailure(
    val files: List<Int>,
    val reason: String,
)

/**
 * Abandons the load in progress, if any: its requests are aborted, and a response that still
 * arrives is ignored BEFORE it touches the equipment tables. `Game.cleanup` calls this so no
 * response of a torn-down battle's load can complete into the next one.
 */
fun Equipment.cancelEquipmentLoad() {
    loadGeneration++
    val pending = inFlightRequests.toList()
    inFlightRequests.clear()
    pending.forEach { it() }
}

/**
 * One [addPlayersEquipment] call's files. Settles exactly once: [onComplete] after every file
 * parsed, or [onFailure] on the first file that could not be read twice in a row -- equipment that
 * is missing is not a successful load, because what it loses is invisible units (see Falciu 2).
 */
private class EquipmentLoadOperation(
    private val generation: Int,
    private val countries: List<Int>,
    private val onFailure: (EquipmentLoadFailure) -> Unit,
    private val onComplete: () -> Unit,
) {
    private var remaining = countries.size

    fun start() {
        if (countries.isEmpty()) {
            onComplete()
            return
        }
        countries.forEach { fetch(it + 1, AUTOMATIC_RETRIES) }
    }

    private val current: Boolean get() = generation == Equipment.loadGeneration

    private fun fetch(
        file: Int,
        retriesLeft: Int,
    ) {
        // A synchronous failure earlier in [start]'s loop has already settled this load.
        if (!current) return
        val path = "${Equipment.EQUIPMENT_PATH}${Equipment.UNITED_NAME}/${Equipment.FILE_PREFIX}$file.json"
        var settled = false
        var cancel: (() -> Unit)? = null
        cancel =
            Equipment.transport.fetch(path) { result ->
                settled = true
                cancel?.let { Equipment.inFlightRequests.remove(it) }
                if (!current) return@fetch
                val reason = accept(file, result)
                when {
                    reason == null -> fileDone()
                    retriesLeft > 0 -> {
                        console.warn("[osada] equipment file $file: $reason; retrying")
                        fetch(file, retriesLeft - 1)
                    }
                    else -> fail(file, reason)
                }
            }
        // A synchronous transport has already settled, and a settled request has nothing to abort.
        if (!settled) Equipment.inFlightRequests.add(cancel)
    }

    /** Parses a fetched file into the tables. Null on success, otherwise why it is unusable. */
    @Suppress("TooGenericExceptionCaught")
    private fun accept(
        file: Int,
        result: EquipmentFetch,
    ): String? =
        when (result) {
            is EquipmentFetch.Failed -> result.reason
            is EquipmentFetch.Loaded ->
                try {
                    Equipment.parseCountryEquipment(file, JSON.parse(result.text))
                    null
                } catch (e: Throwable) {
                    "malformed equipment file: ${e.message}"
                }
        }

    private fun fileDone() {
        remaining--
        if (remaining == 0) onComplete()
    }

    private fun fail(
        file: Int,
        reason: String,
    ) {
        console.error("[osada] equipment file $file could not be loaded: $reason")
        Equipment.cancelEquipmentLoad()
        Equipment.resetEquipment()
        onFailure(EquipmentLoadFailure(listOf(file), reason))
    }

    private companion object {
        const val AUTOMATIC_RETRIES = 1
    }
}

/**
 * Parses one country file into the tables. All or nothing: every record is built before any is
 * stored, so a file that throws halfway leaves the tables as they were.
 */
fun Equipment.parseCountryEquipment(
    country: Int,
    data: kotlin.js.Json,
) {
    val indexes = data["indexes"]
    val units = data["units"]
    val parseHints = data["parsehints"].unsafeCast<Array<String>>().toList()
    val unitKeys = js("Object.keys")(units).unsafeCast<Array<String>>()
    val unitsDynamic = units.asDynamic()
    val parsed = mutableListOf<EquipmentData>()
    unitKeys.forEach { key ->
        val eqid = key.toIntOrNull()
        val unitJson = unitsDynamic[key]
        if (eqid != null && unitJson != undefined) {
            val equipment = unitJson.unsafeCast<kotlin.js.Json>().toEquipmentData(parseHints)
            equipment.eqid = eqid
            // Per-efile content overrides, applied here so every later reader (combat, purchase
            // window, unit card, AI buy filter) sees one consistent record. `Equipment.name` is
            // set from the scenario's `eqp` before any country file is fetched. See
            // [EquipmentOverrides] for why a shared merged record needs this instead of an edit.
            EquipmentOverrides.apply(eqid, equipment)
            // The UNIT some efiles call "Airfield" is shown as an Airbase, so it cannot be
            // mistaken for the airfield hex (`rules/Airbase`).
            Airbase.applyDisplayName(eqid, equipment)
            parsed += equipment
        }
    }
    // OSADA's logistics variants of this file's transports, filed under their class in `indexes`.
    parsed += LogisticsEquipment.materialize(unitsDynamic, parseHints, indexes)
    equipmentIndexes[country] = indexes
    parsed.forEach { equipmentMap[it.eqid] = it }
    console.log(
        "[osada] parseCountryEquipment country=$country unitsLoaded=${parsed.size} totalEquipment=${equipmentMap.size}",
    )
}
