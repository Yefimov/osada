package org.osada.model

import org.osada.i18n.I18n
import org.osada.rules.LogisticsPolicy

/**
 * OSADA's logistics equipment (owner, 2026-10-21): supply wagons, Tabor/Oboz-type columns, pack
 * trains and supply lorries that carry the `Supply Unit` special for real, plus the imported
 * dedicated supply records that act as depots under the OSADA logistics policy.
 *
 * ### Where the records come from
 *
 * `equipment/eqp-united/osada-logistics.json` -- an OSADA-AUTHORED file that no `eqp-merge` step
 * writes, so regenerating the imported equipment never erases it. Each variant names a `source`
 * record (an existing transport of the same country file and efile); when that country file is
 * parsed, the variant is built from the source's own JSON row (its icon, sounds, movement,
 * vulnerability and dates), then the authored `set` fields, then:
 *
 * - the **`Supply Unit` special** ([ATTR_EX_MASK_SUPPLY_UNIT]) -- the real capability
 *   `rules/DepotSupply` reads, not a label;
 * - OG's **No AI buy** ([ATTR_MASK_NO_AI_BUY]) -- AI logistics is deferred;
 * - its en/ru name from `equipment.osada_logistics.<eqid>.name`, re-read on a language change.
 *
 * Ids are a block of OSADA's own, 900001 upward, far outside the merged range, so a re-merge that
 * renumbers every imported record cannot collide with them.
 *
 * ### What it never does
 *
 * - The imported source transport is left exactly as it was: a gun's horse team stays a horse
 *   team, and a variant is never offered as anybody's ORGANIC transport ([isOrganicTransportChoice]),
 *   because OG's rule makes a unit carried by a `Supply Unit` transport a depot itself.
 * - Nothing here is offered outside the OSADA logistics policy ([offered]); Author's Vision sees
 *   neither the variants nor the [policyDepots]. The variant RECORDS still load everywhere, so a
 *   save holding one restores under any profile.
 */
object LogisticsEquipment {
    /** One authored variant. */
    class Variant(
        val eqid: Int,
        val source: Int,
        val efiles: Set<String>,
        val name: String,
        val sets: Map<String, Int>,
        /** The authored kind: `horse`, `pack` or `motor` (`rules/LogisticsReserves.Kind`). */
        val kind: String = "",
    )

    private const val FILE = "osada-logistics.json"

    private var variants: Map<Int, Variant>? = null
    private var bySource: Map<Int, List<Variant>> = emptyMap()
    private var policyDepotIds: Set<Int> = emptySet()
    private var languageHooked = false

    val isLoaded: Boolean
        get() = variants != null

    private val path: String
        get() = "${Equipment.EQUIPMENT_PATH}${Equipment.UNITED_NAME}/$FILE"

    /** Fetches the authored file unless it is already held, then runs [onReady] -- whether or not
     *  the file could be read: a missing file means "no logistics equipment", not a failed load. */
    fun ensureLoaded(onReady: () -> Unit) {
        if (variants != null) {
            onReady()
            return
        }
        Equipment.transport.fetch(path) { result ->
            when (result) {
                is EquipmentFetch.Loaded -> {
                    // A `dynamic` result: an extension like `let` would silently not run on it.
                    val json = parseCatalog(result.text)
                    if (json != null) install(json)
                }
                is EquipmentFetch.Failed -> console.warn("[osada] $FILE unavailable (${result.reason})")
            }
            onReady()
        }
    }

    private fun install(json: dynamic) {
        val list = parseVariants(json)
        variants = list.associateBy { it.eqid }
        bySource = list.groupBy { it.source }
        policyDepotIds =
            json.policyDepots
                .unsafeCast<Array<Int>?>()
                ?.toSet()
                .orEmpty()
        if (!languageHooked) {
            languageHooked = true
            I18n.onLanguageChanged {
                variants?.values?.forEach { Equipment.getEquipment(it.eqid)?.name = displayName(it) }
            }
        }
    }

    /** Whether [eqid] is an OSADA logistics variant. */
    fun isVariant(eqid: Int): Boolean = variants?.containsKey(eqid) == true

    /** The authored variant [eqid], or null for any other record. */
    internal fun variantOf(eqid: Int): Variant? = variants?.get(eqid)

    /**
     * Whether a player may BUY [eqid] now: an OSADA logistics variant authored for the battle's
     * efile, while the logistics policy runs. Read by the purchase allowlist
     * ([applyAvailabilityFilter]) in place of `availability.json`, which knows only imported ids.
     */
    fun offered(eqid: Int): Boolean {
        val variant = variants?.get(eqid) ?: return false
        return LogisticsPolicy.enabled() && Equipment.name in variant.efiles
    }

    /** An imported dedicated supply record (Supply Depot, Supply Base, Fuel Depot...) acting as a
     *  `Supply Unit` -- under the OSADA logistics policy only. An explicit reviewed id list,
     *  never a name match. */
    fun isPolicyDepot(eqid: Int): Boolean = eqid in policyDepotIds && LogisticsPolicy.enabled()

    /** Whether [eqid] may be offered as the ORGANIC transport of a unit being bought. A supply
     *  variant is a formation of its own; attached, it would turn its carrier into a depot. */
    fun isOrganicTransportChoice(eqid: Int): Boolean = !isVariant(eqid)

    /** The variant's own description, en/ru, or null for anything else. */
    fun description(eqid: Int): String? =
        if (isVariant(eqid)) I18n.tOrNull("equipment.osada_logistics.$eqid.description") else null

    /**
     * Builds every variant whose source sits in this country [file]'s [units] (its raw JSON rows,
     * read with [parseHints]) and files it under its class in [indexes] -- called by
     * `parseCountryEquipment` with the rows it has just parsed, so the variant is the source plus
     * the authored changes and nothing a later merge could drift from.
     */
    internal fun materialize(
        units: dynamic,
        parseHints: List<String>,
        indexes: dynamic,
    ): List<EquipmentData> {
        if (bySource.isEmpty()) return emptyList()
        val built = mutableListOf<EquipmentData>()
        bySource.forEach { (source, list) ->
            val row = units[source.toString()]
            if (row != null && row != undefined) {
                list.forEach { variant ->
                    val data = row.unsafeCast<kotlin.js.Json>().toEquipmentData(parseHints)
                    data.eqid = variant.eqid
                    variant.sets.forEach { (key, value) -> applyField(data, key, value) }
                    data.attrEx = data.attrEx or ATTR_EX_MASK_SUPPLY_UNIT
                    data.attr = data.attr or ATTR_MASK_NO_AI_BUY
                    data.name = displayName(variant)
                    addToIndex(indexes, data)
                    built += data
                }
            }
        }
        return built
    }

    internal fun installForTest(json: String) {
        variants = null
        install(JSON.parse(json))
    }

    internal fun resetForTest() {
        variants = null
        bySource = emptyMap()
        policyDepotIds = emptySet()
    }
}

/** The authored rows of `osada-logistics.json`. */
private fun parseVariants(json: dynamic): List<LogisticsEquipment.Variant> {
    val raw = json.variants.unsafeCast<Array<dynamic>?>() ?: emptyArray()
    return raw.mapNotNull { row ->
        val eqid = row.eqid as? Int
        val source = row.source as? Int
        if (eqid == null || source == null) {
            null
        } else {
            val efiles =
                row.efiles
                    .unsafeCast<Array<String>?>()
                    ?.toSet()
                    .orEmpty()
            LogisticsEquipment.Variant(
                eqid,
                source,
                efiles,
                (row.name as? String).orEmpty(),
                parseSets(row.set),
                (row.kind as? String).orEmpty(),
            )
        }
    }
}

private fun parseSets(setJson: dynamic): Map<String, Int> {
    if (setJson == null || setJson == undefined) return emptyMap()
    val keys = js("Object.keys")(setJson).unsafeCast<Array<String>>()
    return keys.mapNotNull { key -> (setJson[key] as? Int)?.let { key to it } }.toMap()
}

private fun addToIndex(
    indexes: dynamic,
    data: EquipmentData,
) {
    val byClass = indexes?.unitclass ?: return
    val key = data.uclass.toString()
    if (byClass[key] == null || byClass[key] == undefined) byClass[key] = js("[]")
    val list = byClass[key]
    if (!(list.includes(data.eqid) as Boolean)) list.push(data.eqid)
}

@Suppress("CyclomaticComplexMethod")
private fun applyField(
    data: EquipmentData,
    key: String,
    value: Int,
) {
    when (key) {
        "cost" -> data.cost = value
        "ammo" -> data.ammo = value
        "fuel" -> data.fuel = value
        "movpoints" -> data.movpoints = value
        "grounddef" -> data.grounddef = value
        "closedef" -> data.closedef = value
        "spotrange" -> data.spotrange = value
        "initiative" -> data.initiative = value
        "yearavailable" -> data.yearavailable = value
        "yearexpired" -> data.yearexpired = value
        "monthavailable" -> data.monthavailable = value
        "monthexpired" -> data.monthexpired = value
        else -> console.warn("[osada] osada-logistics.json: unknown field '$key' ignored")
    }
}

/** The imported record [eqid] was built from, or null for anything that is not a variant. */
fun LogisticsEquipment.sourceOf(eqid: Int): Int? = variantOf(eqid)?.source

/** The authored kind of a variant (`horse`, `pack`, `motor`), or null for any other record. */
internal fun LogisticsEquipment.kindOf(eqid: Int): String? = variantOf(eqid)?.kind?.takeIf { it.isNotEmpty() }

internal fun displayName(variant: LogisticsEquipment.Variant): String =
    I18n.tOrNull("equipment.osada_logistics.${variant.eqid}.name") ?: variant.name

/** `osada-logistics.json` parsed, or null (logged) when it is not valid JSON. */
@Suppress("TooGenericExceptionCaught")
private fun parseCatalog(text: String): dynamic =
    try {
        JSON.parse<dynamic>(text)
    } catch (e: Throwable) {
        console.error("[osada] osada-logistics.json is not valid:", e.message)
        null
    }
