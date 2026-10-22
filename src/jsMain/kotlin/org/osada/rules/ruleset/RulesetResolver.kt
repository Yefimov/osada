package org.osada.rules.ruleset

import org.osada.model.EfileConfig
import org.osada.multiplayer.sync.Sha256

/**
 * Turns a chosen profile into the complete, immutable set of values the engine executes
 * (`docs/design/ruleset-profiles.md` §4).
 *
 * The order is fixed: content baseline, then the profile's overlay, then availability reduction,
 * then the hash. Nothing downstream re-derives a value, which is what lets a save reproduce a
 * battle after its profile has been renamed, edited or deleted.
 */
object RulesetResolver {
    /**
     * Resolves [profile] against the content configuration currently loaded.
     *
     * Must be called only once that configuration is known: resolving before the efile is loaded
     * would record OSADA's defaults as though the author had chosen them.
     */
    fun resolve(profile: RulesetProfile): ResolvedRuleset {
        val reduced =
            RuleKey.entries.associateWith { rule ->
                reduceForAvailability(rule, requestedRule(profile, rule))
            }
        // Last of the value steps: a rule another one pins (`RULE_FORCED`) runs pinned, whatever
        // the profile asked, which `requested` keeps.
        val rules =
            reduced.mapValues { (rule, resolved) ->
                forcedValue(rule) { other -> reduced.getValue(other).effective }
                    ?.let { resolved.copy(effective = it) } ?: resolved
            }
        return ResolvedRuleset(
            id = profile.id,
            name = profile.name,
            source = profile.source,
            schemaVersion = RULESET_SCHEMA_VERSION,
            rules = rules,
            deterministicHash = hash(RULESET_SCHEMA_VERSION, rules.mapValues { (_, r) -> r.effective }),
        )
    }

    private fun requestedRule(
        profile: RulesetProfile,
        rule: RuleKey,
    ): ResolvedRule {
        val override = profile.overrides[rule]
        return when {
            profile.source == RulesetSource.OSADA_DEFAULT ->
                RulesetDefaults.OSADA.getValue(rule).let { ResolvedRule(it, it, RuleProvenance.OSADA_DEFAULT) }

            // The editor's bounds are the only place a value is narrowed; a stored override has
            // already been through them.
            override != null ->
                rule.clampForEditor(override).let { ResolvedRule(it, it, RuleProvenance.CUSTOM_OVERRIDE) }

            else -> authorsVisionRule(rule)
        }
    }

    /**
     * What the selected content actually runs for [rule].
     *
     * Deliberately unclamped: `flak_range = 4` in LXF is the author's air war, not an out-of-range
     * value to be corrected (§2).
     */
    fun authorsVisionRule(rule: RuleKey): ResolvedRule =
        when {
            rule == RuleKey.ATTACHMENTS -> authorsVisionAttachments()
            rule.efileKey == null -> ownedRule(rule)
            else -> efileBackedRule(rule, rule.efileKey)
        }

    /** The `equip.cfg`-backed half of [authorsVisionRule], split out to keep that one a plain
     *  three-way choice rather than a ladder of early returns. */
    private fun efileBackedRule(
        rule: RuleKey,
        efileKey: String,
    ): ResolvedRule {
        val value = EfileConfig.intKey(efileKey, RulesetDefaults.OSADA.getValue(rule))
        val provenance =
            if (EfileConfig.hasIntKey(efileKey)) RuleProvenance.EFILE_EXPLICIT else RuleProvenance.EFILE_DEFAULT
        return ResolvedRule(value, value, provenance)
    }

    /**
     * `attach_on` never appears as a plain `equip.cfg` int key: `equip_cfg_to_json.py` always emits
     * it as the nested `attachments.on` block together with the slot table, never into `keys`/`raw`.
     * Reading it through [EfileConfig.intKey] (as every other efile-backed rule does) therefore
     * always misses, and Author's Vision resolved every attachment-using efile (LXF, ATOMIC, GCE,
     * BASEKORP) to "off" -- silently turning off attachments for campaigns whose OG source has them.
     * [EfileConfig.attachments] is the one accessor that actually parses that block, so it is the
     * only correct source of truth here.
     */
    private fun authorsVisionAttachments(): ResolvedRule {
        val on = EfileConfig.attachments() != null
        val value = if (on) 1 else 0
        val provenance = if (on) RuleProvenance.EFILE_EXPLICIT else RuleProvenance.EFILE_DEFAULT
        return ResolvedRule(value, value, provenance)
    }

    /**
     * OG rules whose MASTER switch Author's Vision turns on so that each scenario's own authored
     * bit decides — `Scenario.extendedLos`, `.airZoc`, `.extendedNaval`, `.barrageAllowed` and the
     * `.canBuild`/`.canBlow`/`.canRepair` trio, all imported by §O into 397 scenario XMLs.
     *
     * **The key is not the author here; the scenario is.** Every rule in this set already ANDs the
     * key with its own scenario flag at read time — `ExtendedLos.enabled()`, `AirZoneOfControl`,
     * `ExtendedNaval`, `Barrage.enabled()` and `Engineering`'s per-work check — and each of those
     * reads `?: true`, so a scenario whose source could not be read is unaffected either way.
     *
     * Resolving these to 1 is therefore not "switch the rule on": it is *stop overriding the
     * author*. Until 2026-08-28 Author's Vision resolved them to OSADA's off, which silently
     * discarded every one of those imported bits and made the profile's own name untrue.
     *
     * The rules with no per-scenario content gate — `counterbattery`, `minefields`,
     * `naval_critical_hits` — are deliberately NOT here: nothing in the content asks for them, so
     * Author's Vision has nobody to defer to and OSADA's default stands. (`depot_supply` was in
     * this list until schema 22 made Depot supply unconditional.)
     *
     * ### `CAMPAIGN_AUTO_REFIT` joined on 2026-09-24
     *
     * Its gate is the CAMPAIGN's per-scenario record rather than the scenario XML: OG stores
     * "no auto-refit" in the `.xcam`, and `CampaignAutoRefit.authoredFor` ANDs the key with it. A
     * standalone battle has no campaign and is unaffected either way.
     *
     * ### `CAMPAIGN_START_PRESTIGE` and `CAMPAIGN_PRESTIGE_CAP` joined on 2026-09-25
     *
     * On the same terms: both read the campaign record (`aiprestige`, `prestigecap`) and do nothing
     * where it carries none.
     */
    private val SCENARIO_AUTHORED =
        setOf(
            RuleKey.EXTENDED_LOS,
            RuleKey.AIR_ZOC,
            RuleKey.EXTENDED_NAVAL,
            RuleKey.BARRAGE,
            RuleKey.BUILD_AND_REPAIR,
            RuleKey.CAMPAIGN_AUTO_REFIT,
            RuleKey.CAMPAIGN_START_PRESTIGE,
            RuleKey.CAMPAIGN_PRESTIGE_CAP,
        )

    /**
     * A rule OSADA owns outright.
     *
     * Everything in [SCENARIO_AUTHORED] defers to the scenario; the rest gets OSADA's documented
     * baseline.
     *
     * Nothing here reads a UI preference any more. `stalin_regime` used to: it was seeded from the
     * old checkbox and then frozen for the operation, which is the arrangement schema 16 retired
     * (see [RULESET_SCHEMA_VERSION]). A settings toggle is not content, and resolution reads
     * content.
     */
    private fun ownedRule(rule: RuleKey): ResolvedRule =
        when (rule) {
            in SCENARIO_AUTHORED -> ResolvedRule(1, 1, RuleProvenance.SCENARIO_AUTHORED)
            in OSADA_ONLY -> ResolvedRule(0, 0, RuleProvenance.NOT_OPEN_GENERAL)
            in OPEN_GENERAL_VALUES ->
                OPEN_GENERAL_VALUES.getValue(rule).let { ResolvedRule(it, it, RuleProvenance.OPEN_GENERAL_RULE) }
            in EARLIER_BASELINE ->
                EARLIER_BASELINE.getValue(rule).let { ResolvedRule(it, it, RuleProvenance.EARLIER_BASELINE) }
            else -> RulesetDefaults.OSADA.getValue(rule).let { ResolvedRule(it, it, RuleProvenance.OSADA_DEFAULT) }
        }

    /**
     * OSADA inventions that OSADA Default runs and Author's Vision must not.
     *
     * [RuleKey.CRATERS] since schema 24, when OSADA Default turned it on: Open General has no
     * crater, so following the content means not having one. [RuleKey.REGIONAL_SUPPLY] since
     * 2026-10-16, on the same terms: Open General has no route-limited supply, and
     * [RuleKey.RAIL_DEMOLITION] the same day: its railways are map data nothing can touch. A custom profile
     * that names no value for one follows Author's Vision here too; one that sets it keeps what it
     * set. [RuleKey.LOGISTICS_POLICY] since schema 25: Author's Vision keeps the OG depot.
     * (`combat_support_min_bar` was the first member, until schema 21 retired it.)
     */
    private val OSADA_ONLY =
        setOf(RuleKey.CRATERS, RuleKey.REGIONAL_SUPPLY, RuleKey.RAIL_DEMOLITION, RuleKey.LOGISTICS_POLICY)

    /**
     * Rules OSADA Default turned on on 2026-10-16 (owner) that Author's Vision -- the launch
     * default -- keeps at the value it ran before, until that profile is decided on its own. All
     * three are Open General's own rules (6.23, and owned installations spotting), so this is a
     * hold, not a claim about Open General.
     */
    private val EARLIER_BASELINE =
        mapOf(
            RuleKey.SNOW_FUEL to 0,
            RuleKey.DRY_UNIT_PENALTIES to 0,
            RuleKey.INSTALLATION_SPOTTING to 0,
        )

    /**
     * Open General rules with no efile key whose value OSADA Default has changed, so Author's
     * Vision has to name Open General's value instead of inheriting OSADA's.
     *
     * [RuleKey.WEATHER_GROUNDS_AIRCRAFT] since 2026-10-16: OSADA Default lets aircraft attack in
     * bad weather; Open General's manual keeps them grounded. [RuleKey.MINEFIELDS] the same day:
     * OSADA Default lays them; in Open General they are an optional rule (9.9), off unless asked.
     */
    private val OPEN_GENERAL_VALUES =
        mapOf(
            RuleKey.WEATHER_GROUNDS_AIRCRAFT to 1,
            RuleKey.MINEFIELDS to 0,
        )

    /**
     * "On" means "allow the slots this efile defines" and can never invent definitions the content
     * does not have (§2). The request is kept so the window can say *unavailable* rather than
     * silently reporting Off, which would read as the player's own choice.
     */
    private fun reduceForAvailability(
        rule: RuleKey,
        requested: ResolvedRule,
    ): ResolvedRule {
        val honourable =
            rule != RuleKey.ATTACHMENTS || requested.effective == 0 || EfileConfig.attachments() != null
        return if (honourable) {
            requested
        } else {
            requested.copy(
                effective = 0,
                provenance = RuleProvenance.CONTENT_UNAVAILABLE,
                availability = RuleAvailability.CONTENT_UNAVAILABLE,
            )
        }
    }

    /**
     * Deterministic fingerprint over semantics only (§5): the schema plus every effective key in
     * lexical order, newline-separated, SHA-256.
     *
     * Excludes profile id, name and provenance, so a rename can never block a join; includes the
     * schema, so an older client cannot claim compatibility with a ruleset it does not understand.
     */
    fun hash(
        schemaVersion: Int,
        effective: Map<RuleKey, Int>,
    ): String =
        Sha256.digest(
            (
                listOf("ruleset-schema=$schemaVersion") +
                    RuleKey.entries
                        .sortedBy { it.key }
                        .map { rule -> "${rule.key}=${effective[rule] ?: RulesetDefaults.OSADA.getValue(rule)}" }
            ).joinToString("\n"),
        )

    /**
     * Rebuilds a resolved ruleset from stored effective values -- a save, a restart checkpoint, a
     * campaign export or a multiplayer room block.
     *
     * The hash is RECOMPUTED rather than trusted (§5); a stored one is only ever diagnostic. This
     * deliberately does not consult the profile store: the named profile may have been renamed,
     * edited or deleted, and a save has to reproduce the battle it recorded.
     */
    fun fromEffective(
        id: String,
        name: String,
        source: RulesetSource,
        schemaVersion: Int,
        effective: Map<RuleKey, Int>,
    ): ResolvedRuleset {
        val rules =
            RuleKey.entries.associateWith { rule ->
                val value = effective[rule] ?: RulesetDefaults.forSchema(rule, schemaVersion)
                ResolvedRule(value, value, RuleProvenance.CUSTOM_OVERRIDE)
            }
        return ResolvedRuleset(
            id = id,
            name = name,
            source = source,
            schemaVersion = schemaVersion,
            rules = rules,
            deterministicHash = hash(schemaVersion, rules.mapValues { (_, r) -> r.effective }),
        )
    }
}
