package org.osada.rules.ruleset

/*
 * The typed ruleset model (`docs/design/ruleset-profiles.md` §§2-3).
 *
 * Three different objects, deliberately not collapsed into one "ruleset": a reusable browser-local
 * overlay ([RulesetProfile]), one rule after resolution ([ResolvedRule]), and the complete immutable
 * result the engine actually executes ([ResolvedRuleset]).
 *
 * Every key here steers a branch OSADA already executes. A key for a mechanic the engine does not
 * run is an explicit non-goal (§10) -- it would make this window a list of promises.
 */

/**
 * Bumped when the MEANING of a key changes, never for display copy. Part of the hash (§5).
 *
 * 2 (2026-08-17) added the four weather switches. Additive: a schema-1 profile stays selectable and
 * simply names none of them, so those four keep following the content, which is exactly the
 * behaviour that profile already had.
 *
 * 3 (2026-08-18) added [RuleKey.REPLACEMENT_EXPERIENCE]. Additive on the same terms, but note that
 * its default is ON: a schema-2 profile that names nothing gets dilution, because the owner's
 * decision is that dilution is what OSADA should do. A campaign that wants the old behaviour selects
 * it explicitly.
 *
 * 4 (2026-08-18) added [RuleKey.HEAVY_MOVE_FIRE], [RuleKey.SNOW_FUEL], [RuleKey.SUPPORT_FIRE_FALLOFF],
 * [RuleKey.DRY_UNIT_PENALTIES] and [RuleKey.MINEFIELDS]. Additive, and every one of the five defaults to the behaviour
 * OSADA already ran, so a schema-1..3 profile that names none of them is byte-identical in play to what it was.
 *
 * 5 (2026-08-19) added [RuleKey.AIR_FUEL], [RuleKey.INITIATIVE_MODEL], [RuleKey.SPOTTING_MEMORY],
 * [RuleKey.INSTALLATION_SPOTTING] and [RuleKey.GROUND_AUTO_SUPPLY] -- the last five rules the fidelity plan named.
 * Additive on the same terms as schema 4, and every one of the five again defaults to what OSADA already ran. This is
 * The built-in profiles are Author's Vision and OSADA Default; the third, Open General Fidelity,
 * was retired 2026-08-28.
 *
 * 6 (2026-08-25) added [RuleKey.COUNTERBATTERY], [RuleKey.EXTENDED_LOS],
 * [RuleKey.BUILD_AND_REPAIR] and [RuleKey.EQUIPMENT_TOGGLES] -- three of the five Open General
 * OPTIONAL RULES (manual section 9)
 * that the original fidelity plan never listed at all. Additive on the same terms as
 * schemas 4 and 5, and all three again default to what OSADA already ran, so the 502 shipped
 * scenarios stay arithmetically unchanged until a profile asks otherwise.
 *
 * 7 (2026-08-26) added [RuleKey.BARRAGE] -- the fourth of section 9's optional rules, and the one
 * schema 6 called permanently keyless. It was held back only because §L.6 had filed
 * `Can bombard/barrage` as an undecoded special bit; §Q.2 found it is not a bit at all but the
 * record's Bomber Size, and the rule followed. Additive and defaulted off, on the same terms.
 * The one section-9 rule still missing after this is Triggers (9.10), which has no key because the
 * mechanic does not exist; it is named in the profile's own gap list instead.
 *
 * 8 (2026-08-26) added [RuleKey.CRATERS] -- the first key in this enum that is NOT an Open General
 * rule. See its own documentation for why a house rule is allowed a key at all.
 *
 * 9 (2026-08-27) added [RuleKey.EXTENDED_NAVAL] -- OG 9.6, and by shipped content the largest gap
 * this project had: 238 of the 457 scenarios whose source is readable author it. One key for all
 * four of the manual's bullets, because OG itself has one switch for them. Additive and defaulted
 * off, on the same terms as every schema since 4 -- but note that two of its four bullets take
 * shots AWAY, which is exactly why it is behind a key rather than universal.
 *
 * 10 (2026-08-27) added [RuleKey.AIR_ZOC] -- OG 6.30's own word *"usually"*, and the shortest rule
 * in this enum. The option has been imported since section O and read by nothing; 79 of the 457
 * readable scenarios author it. Additive and defaulted off, on the same terms.
 *
 * 11 (2026-08-28) added [RuleKey.NAVAL_CRITICAL_HITS] -- `critical_hit`, a complete OG combat
 * formula that **`eqp-lxf` has been setting to 2 all along** and nothing read.
 * It is the first key in this enum found by reading an efile
 * key nobody had looked up rather than by working through the manual, and it is behind a key rather
 * than universal for one reason: it SINKS ships outright, so honouring LXF's own value silently
 * would rewrite every naval battle in the campaigns built on it. Additive and defaulted off.
 *
 * 12 (2026-08-28) added `depot_supply` (retired at 22), `rail_transport` (retired at 20) and
 * [RuleKey.CARRIER_DEPLOY] -- the three mechanics §AA built with no key at all, because each was
 * already gated by content that no shipped scenario carries. **That was the wrong reason to skip a
 * key**: the owner's rule is that anything the port can do belongs in the Rules window so a player
 * can choose it, not only where the shipped content happens to ask. All three are additive and
 * defaulted off, and each keeps its content gate on top -- turning one on cannot invent a Depot,
 * a rail pool or a carrier that the scenario does not have.
 *
 * 14 (2026-08-30) added [RuleKey.GREEN_REPLACEMENTS] and [RuleKey.CARRIER_HANGARS] -- the
 * largest and the last of the four mechanics §Y.3 had left unbuilt.
 * Like the schema-12 three it keeps a content gate on top -- the efile's own `green` key -- and
 * unlike them four shipped efiles set it.
 *
 * 13 (2026-08-29) added the former `trigger_hexes` key, OG 9.10.
 *
 * 15 (2026-08-31) retired that key. Trigger hexes are authored scenario content, like escape hexes
 * and MSU designations, and now always execute when present. Stored schema-13/14 profiles and saves
 * may still contain the retired stable key; readers ignore it rather than misclassifying it as an
 * unknown future rule. Multiplayer requires schema 15 so an older client that can suppress the
 * same trigger cannot join while claiming equivalent rules.
 *
 * 16 (2026-09-04) retired `stalin_regime` on the same terms, and for the reason a player gave when
 * they found it here: *"why is this in the ruleset? it belongs in settings"*. It always did -- the
 * key never had a value of its own, it was seeded from the **STALIN REGIME** checkbox at launch and
 * then frozen, which is what made ticking that box mid-battle look broken and needed a whole
 * explanatory note beside it to excuse. A cheat toggle is not a rule of the game, so it is the
 * setting alone again ([org.osada.model.usesStalinRegime]) and takes effect the moment it is
 * ticked, exactly as the units-and-prestige synchronisation it already calls always allowed.
 * Stored schema-<=15 profiles and saves may still carry the key; readers ignore it.
 *
 * 17 (2026-09-20) added [RuleKey.RAIL_DEMOLITION] -- OSADA's second non-OG rule, on the same terms
 * as [RuleKey.CRATERS] -- and gave [RuleKey.BARRAGE] a THIRD value instead of giving its new
 * behaviour a key of its own. Aiming a barrage at an empty hex you can see is not a separate rule:
 * it is the same guns doing the same thing with the crosshair unlocked, so it is grade 2 of the
 * rule that already owns them. Both default to what OSADA ran before, so a schema-<=16 profile is
 * byte-identical in play -- except that `barrage = 1` now means OG's blind fire explicitly rather
 * than by having no alternative.
 *
 * 18 (2026-09-24) added [RuleKey.CAMPAIGN_AUTO_REFIT]: Open General's free refit of the core army
 * between campaign battles, which OSADA had made a paid tray action on 2026-08-01. It defaults to
 * that paid behaviour, so a schema-<=17 profile is byte-identical in play; Author's Vision resolves
 * it on and hands the decision to each campaign's own per-scenario setting. The same schema added
 * `combat_support_min_bar` (retired at 21), OSADA's third non-OG rule and the first that is ON in
 * OSADA Default; Author's Vision resolved it off ([RuleProvenance.NOT_OPEN_GENERAL]).
 *
 * 19 (2026-09-25) added [RuleKey.CAMPAIGN_START_PRESTIGE] and [RuleKey.CAMPAIGN_PRESTIGE_CAP], the two
 * `.xcam` prestige rules OSADA had never read. Both default off, so a schema-<=18 profile is
 * byte-identical in play; Author's Vision resolves both on and hands them to each campaign's record.
 *
 * 20 (2026-09-28) retired `rail_transport` at the owner's request: *"let trains be on by default and
 * let there be no ruleset for it at all"*. The railway is scenario content -- a `railtrans` pool, track
 * and stations -- and now always runs where the scenario grants a pool, exactly as trigger hexes did
 * at schema 15. It was OFF in OSADA Default, so a schema-<=19 game on that profile gains the railway.
 * Stored profiles and saves may still carry the key; readers ignore it.
 *
 * 21 (2026-09-29) retired `combat_support_min_bar` at the owner's request: *"let there not even be a
 * ruleset for it -- otherwise these units are completely useless"*. A Combat Support unit now always
 * lends at least one bar (`UnitCapabilities.lentBars`). It was off in Author's Vision, so a
 * schema-<=20 game on that profile gains the floor. Stored profiles and saves may still carry the
 * key; readers ignore it.
 *
 * 22 (2026-10-08) retired `depot_supply` at the owner's request: *"make it by default and not a
 * ruleset"*. OG's normal supply includes Depots, so a formation beside a friendly Depot always
 * gets its full, penalty-free refill (`rules/DepotSupply`); an efile's `supply_ex` still chooses
 * the restricted modes. It was off in both built-ins, so a schema-<=21 game gains the eight KAISER
 * depots. Stored profiles and saves may still carry the key; readers ignore it.
 *
 * 23 (2026-10-09) added [RuleKey.REGIONAL_SUPPLY], OSADA's third non-OG rule: ground resupply is
 * limited by the route back to a friendly city, port or station (`rules/RegionalSupply`). Off in
 * both built-ins, so a schema-<=22 profile is byte-identical in play. The same day changed
 * [RuleKey.GREEN_REPLACEMENTS]' default to on without a schema change, as `carrier_hangars` did:
 * a save keeps the value it resolved.
 *
 * 24 (2026-10-14) changed the MEANING of [RuleKey.BARRAGE] and the OSADA defaults of it and
 * [RuleKey.CRATERS], at the owner's request. Barrage may now shell any hex in reach, seen or
 * unseen, empty or occupied, so its schema-17 grades collapse back to off/on: a stored 2 still
 * reads as on, and the editor clamps it to 1. OSADA Default now runs barrage and craters; Author's
 * Vision keeps craters off (`RulesetResolver.OSADA_ONLY`). A stored save keeps the values it
 * resolved; a pre-24 block that lacks either key falls back to the old off rather than to the new
 * default ([RulesetDefaults.forSchema]).
 *
 * 25 (2026-10-21) added [RuleKey.LOGISTICS_POLICY], the versioned OSADA logistics policy that sits
 * on top of regional supply: road/field delivery ceilings, depots that help only while connected,
 * and a preparation turn for a captured source (`rules/LogisticsPolicy`). On in OSADA Default, off
 * in Author's Vision; a pre-25 block that lacks the key reads it as off, so an older save keeps the
 * supply it resolved ([RulesetDefaults.forSchema]).
 *
 * 26 (2026-10-21) moved OSADA Default to logistics policy VERSION 2, which adds the distance
 * gradient of enemy interdiction on the regional route. A save keeps the version it resolved; a
 * schema-25 block that lacks the key reads it as version 1.
 *
 * 27 (2026-10-21) moved OSADA Default to logistics policy VERSION 3: finite depot reserves and the
 * sapper-built supply depot (`rules/LogisticsReserves`). A save keeps the version it resolved; a
 * schema-26 block that lacks the key reads it as version 2.
 *
 * 28 (2026-10-22) moved OSADA Default to logistics policy VERSION 4: every friendly airfield with an
 * air corridor clear of known enemy air defence is a supply source, and replacements bought on an
 * operational supply facility cost less (`rules/AirSupply`). A save keeps the version it resolved;
 * a schema-27 block that lacks the key reads it as version 3.
 */
const val RULESET_SCHEMA_VERSION = 28

/** The [RuleKey.LOGISTICS_POLICY] versions (`rules/LogisticsPolicy`). */
object LogisticsPolicyVersions {
    /** Ceilings, connected depots, source preparation (2026-10-21). */
    const val TRIAL_ONE = 1

    /** Trial 1 plus the distance gradient of enemy interdiction (2026-10-21, schema 26). */
    const val INTERDICTION_GRADIENT = 2

    /** Version 2 plus finite depot reserves and the sapper-built depot (2026-10-21, schema 27). */
    const val FINITE_RESERVES = 3

    /** Version 3 plus airfield sources behind an air corridor and cheaper replacements on a supply
     *  facility (2026-10-22, schema 28). */
    const val AIRFIELD_SOURCES = 4

    const val LATEST = AIRFIELD_SOURCES
}

/** Serialized keys understood historically but no longer configurable or gameplay-relevant. */
internal val RETIRED_RULE_KEYS: Set<String> =
    setOf("trigger_hexes", "stalin_regime", "rail_transport", "combat_support_min_bar", "depot_supply")

/**
 * One configurable rule.
 *
 * [key] is the stable serialized name: it goes into saves, into the multiplayer hash and into the
 * profile store, and is never renamed for display reasons.
 *
 * [efileKey] is the `equip.cfg` name this rule reads, or `null` for a rule OSADA owns outright.
 *
 * [editorMin]/[editorMax] bound the EDITOR only. Resolution never narrows a content value with them
 * (§2): LXF ships `flak_range = 4`, and clamping Author's Vision would silently rewrite that
 * campaign's air war.
 */
enum class RuleKey(
    val key: String,
    val efileKey: String?,
    val editorMin: Int,
    val editorMax: Int,
) {
    /** OG's `g2a_intercept_mode` bitmask. 0 is NOT "off": concealed AA already intercepts at 0. */
    AA_INTERCEPT_MODE("aa_intercept_mode", "g2a_intercept_mode", 0, 3),

    /** Hexes an AA gun reaches, for interception and for flak support fire. */
    FLAK_RANGE("flak_range", "flak_range", 1, 4),

    /** Whether content attachments are allowed at all (`attach_on` plus the efile's slot table). */
    ATTACHMENTS("attachments", "attach_on", 0, 1),

    /** 1 = each efile's own per-terrain supply factors, 0 = the flat off-city rule OSADA already
     *  runs for the five efiles that ship no terrain data. */
    SUPPLY_MODEL("supply_model", null, 0, 1),

    // ---- weather (schema 2) ---------------------------------------------------------------
    // Four switches rather than one, because they are four separate branches with four separate
    // call sites -- collapsing them would hide from the player which of the four they turned off.
    // All default ON, so the shipped game is unchanged unless somebody deliberately changes them.

    /** Whether bad weather stops aircraft initiating attacks at all
     *  (`AttackEligibility.airGroundedByWeather`). */
    WEATHER_GROUNDS_AIRCRAFT("weather_grounds_aircraft", null, 0, 1),

    /** Whether bad weather halves the strength points an air<->ground exchange brings to bear
     *  (`WeatherCombatRules.firingStrength`). */
    WEATHER_HALVES_AIR_GROUND("weather_halves_air_ground", null, 0, 1),

    /** Whether rain and snow add +3 to defence (`WeatherCombatRules.defenseBonus`). */
    WEATHER_DEFENSE_BONUS("weather_defense_bonus", null, 0, 1),

    /** Whether bad weather halves spotting range (`WeatherCombatRules.spotRange`). */
    WEATHER_HALVES_SPOTTING("weather_halves_spotting", null, 0, 1),

    /**
     * Whether rain and snow turn the ground to mud and frozen at all
     * (`GroundConditionModel`). Three states rather than a switch, because the scenario author has
     * an opinion of their own here (`weatherchg`) and the honest default is to keep it:
     * 0 = never, 1 = as each scenario authorises, 2 = always.
     */
    GROUND_FOLLOWS_WEATHER("ground_follows_weather", null, 0, 2),

    /** How many continuous turns of one sky it takes to move the ground one step
     *  (`GroundConditionModel.TURNS_TO_CHANGE`). */
    GROUND_CHANGE_TURNS("ground_change_turns", null, 1, 6),

    // ---- replacements (schema 3) ----------------------------------------------------------

    /**
     * Whether ordinary replacements dilute a formation's experience
     * (`rules/ReplacementExperience`). 1 = the strength-weighted average, 0 = the pre-2026-08-18
     * behaviour, which preserved experience completely.
     *
     * OSADA owns this outright: no `equip.cfg` key expresses it, and the fidelity register records
     * nothing about what OG or PM do here, so it must not be presented as content-derived.
     */
    REPLACEMENT_EXPERIENCE("replacement_experience", null, 0, 1),

    // ---- Open General rules OSADA did not execute at all (schema 4) -------------------------
    // Each of these is a BRANCH, not a tuning number, and each defaults to today's behaviour, so
    // selecting nothing leaves all 502 shipped scenarios arithmetically untouched.

    /**
     * Whether artillery and air defence must fire BEFORE moving (OG) or may do either order
     * (OSADA today). 0 = `flexible`, 1 = `og_mechanized`.
     *
     * At 1 the restriction is waived for equipment carrying OG's `Mechanized` attribute
     * (`attr` bit 21) and for a `Mechanized Veteran` commander — the same two-source pattern
     * `Recon Skill` / `Reconnaissance Movement` already use for phased movement.
     * Call site: `rules/AttackEligibility.blockedByMoveThenFire`.
     */
    HEAVY_MOVE_FIRE("heavy_move_fire", null, 0, 1),

    /**
     * Whether snow doubles fuel spent per movement point, quoted verbatim from OG 6.23:
     * *"it spends one point of fuel for each movement point used, except in snow, when it uses two
     * points of fuel for each movement point."* 0 = `normal`, 1 = `double`.
     * Call site: `model/GameUnitActions.move`, previewed by `rules/MovementRules.getUnitMoveRange`.
     */
    SNOW_FUEL("snow_fuel", null, 0, 1),

    /**
     * Whether non-adjacent support fire lands at half strength (OG 6.24: *"units adjacent to the
     * attacked unit give full strength support fire, while others do it with halved strength"*).
     * 0 = `full`, 1 = `og_halved`. Call site: `rules/CombatResolver.calculateCombatResults`.
     */
    SUPPORT_FIRE_FALLOFF("support_fire_range_falloff", null, 0, 1),

    /**
     * Whether an empty unit is penalised as well as prohibited (OG 6.23: no ammo *"defends with
     * halved unsuppressed strength and halved initiative"*, no fuel *"cannot move and have its
     * initiative halved"*). 0 = `off`, 1 = `og`. OSADA already enforces both PROHIBITIONS; this
     * key adds only the halvings. Call site: `rules/AttackCalculation.applyDryUnitPenalties`.
     */
    DRY_UNIT_PENALTIES("dry_unit_penalties", null, 0, 1),

    /**
     * Whether land minefields exist at all — pre-placed by the scenario author, laid by units with
     * OG's `Drop mines` attribute and cleared by engineers (OG 9.9).
     * 0 = `off`, 1 = `og`.
     *
     * **On in OSADA Default since 2026-10-16 (owner)**, reversing the earlier decision to keep it
     * off. That decision's reason still stands as a caution: undetected mines damage a unit mid-move
     * with no visible cause, the failure `docs/design/action-affordances-and-objectives.md` §1.1
     * warns about (*"Movement damage with no visible cause reads as a bug"*). Detected fields are
     * drawn and warn before a route commits; only undetected ones ambush. Author's Vision keeps
     * this optional Open General rule (OG 9.9) off (`RulesetResolver.OPEN_GENERAL_VALUES`).
     */
    MINEFIELDS("minefields", null, 0, 1),

    // ---- the last five named gaps (schema 5) -----------------------------------------------
    // Same admission rule as schema 4: mechanic, typed call site, en/ru copy and serialization
    // first; the key last. All five default to the branch OSADA already took.

    /**
     * Whether aircraft are held to OG's operational fuel model (6.23). 0 = `forgiving`,
     * 1 = `og_operational`.
     *
     * Two rules, one key, because they are one model and neither is playable without the other:
     *
     *  - a sortie spends at least a third of the aircraft's full movement in fuel, however short
     *    the hop ([org.osada.rules.AirOperations.chargedMovePoints], read by
     *    `model/GameUnitActions.move` and previewed by `rules/MovementRules.getUnitMoveRange`);
     *  - an aircraft that ends its owner's turn with no fuel and no airfield or carrier within
     *    reach *"crashes and it is destroyed"* ([org.osada.rules.AirOperations.strandedAircraft],
     *    swept in `model/GameMap.endTurn`). OSADA alone merely stops it moving.
     *
     * Default `forgiving` by an owner decision: the
     * crash rule is genuinely punitive and OSADA Default is deliberately the gentler game. That is
     * why this is a key and not a section-A correction.
     */
    AIR_FUEL("air_fuel", null, 0, 1),

    /**
     * Which inputs decide combat initiative (OG 6.10: *"determined by equipment, terrain and
     * experience of the units; it also it's adjusted by a random value, to simulate combat
     * uncertainty"*). 0 = `equipment_terrain`, 1 = `og_full`.
     *
     * OSADA reads equipment initiative, the attachment penalty and the terrain cap, and nothing
     * else. At 1 both of OG's further inputs join them: the crews' experience, one point per
     * completed bar, and a bounded random swing ([org.osada.rules.InitiativeModel]).
     *
     * **This is the only key in the catalogue that makes combat stochastic, and it is only safe
     * because of two things built alongside it.** The swing is drawn from
     * [org.osada.rules.GameRandomSource] — one seeded stream whose seed and cursor ride in the save
     * envelope, so both multiplayer peers roll identically even though multiplayer REPLAYS combat
     * rather than transmitting its result — and only on the COMMITTED path, so no preview, hover,
     * repaint or AI evaluation can move the cursor. With the key on the combat forecast stops being
     * an exact figure; with it off nothing draws and the forecast is exact, as it always was.
     *
     * **Default `og_full` since 2026-09-02, by owner decision.** It was `equipment_terrain` on the
     * `tools/og-import/OG_REGISTER.md` D§5.10 grounds -- experience re-tunes every imported campaign in the veteran's
     * favour, and both halves change what `First Strike` is worth, since that trait re-signs the
     * initiative difference rather than adding to it. Those consequences are real and unchanged;
     * what changed is which of them is preferred. The owner wants combat to carry OG's uncertainty,
     * so the forecast is now an estimate by default and the swing lands when the attack is made.
     *
     * The determinism this costs is only the PLAYER-FACING kind. Multiplayer still replays combat
     * on both peers rather than transmitting it, because the swing is drawn from the shared seeded
     * stream and only on the committed exchange -- see [org.osada.rules.InitiativeModel] for the
     * whole contract. Setting this back to `equipment_terrain` in a profile restores the exact
     * forecast for anyone who wants it.
     *
     * Call site: `rules/AttackCalculation.applyInitiativeBonus`.
     */
    INITIATIVE_MODEL("initiative_model", null, 0, 1),

    /**
     * Whether a hex a side has spotted stays spotted until that side's turn ends. 0 = `live`,
     * 1 = `until_turn_end`.
     *
     * OSADA's fog is a per-side REFERENCE COUNT that moves with the unit, so a recon element that
     * spots a hex and drives on takes the visibility with it. OG remembers it for the turn. The
     * memory is a separate per-hex layer beside the counters rather than an adjustment to them
     * ([org.osada.model.Hex.spotMemory]) -- the add/remove symmetry of those counters is the whole
     * reason the fog is ever correct, and a turn-scoped rule must not be able to strand one.
     * Call site: `rules/SpottingModel`, read through `model/Hex.isSpotted`.
     */
    SPOTTING_MEMORY("spotting_memory", null, 0, 1),

    /**
     * Whether owned cities, ports and airfields spot their own hex and its neighbours with no unit
     * present. 0 = `off`, 1 = `on`.
     *
     * Kept apart from [SPOTTING_MEMORY] on the precedent the four `weather_*` keys already set: a
     * different branch with a different call site, and a player who turns one off should not
     * silently lose the other. Recomputed wholesale per turn rather than reference-counted, because
     * an installation has no unit to cancel its visibility when the hex changes hands.
     * Call site: `rules/SpottingModel.recomputeInstallations`.
     */
    INSTALLATION_SPOTTING("installation_spotting", null, 0, 1),

    /**
     * How far the once-a-round automatic resupply of an idle GROUND formation reaches.
     * 0 = `city_only` (OSADA today), 1 = `og_anywhere`.
     *
     * OG 6.23 resupplies *"ground units that do nothing in the turn"* and states no terrain
     * condition; OSADA additionally requires a `CITY` hex with no adjacent enemies. That extra
     * condition is a BALANCE decision rather than a defect -- relaxing it hands every idle
     * formation in the field a free full refit -- so it may be relaxed behind a key if at all, never
     * universally. This is that key; the adjacent-
     * enemy condition is untouched by it, because a unit being shot at is idle in neither game.
     * Call site: `rules/SupplyRules.computeResupplyValue`.
     */
    GROUND_AUTO_SUPPLY("ground_auto_supply", null, 0, 1),

    // ---- Open General optional rules, manual section 9 (schema 6) --------------------------
    // Three separate keys rather than one "optional rules" switch, on the precedent the four
    // weather keys set: they are three separate branches with three separate call sites, and OG
    // itself lists them as three independently selectable scenario options.

    /**
     * OG 9.4: artillery carrying `Counter Battery` answers enemy artillery that fires on a
     * friendly unit, once per turn. 0 = off (OSADA today), 1 = `og`.
     *
     * 818 shipped records carry the ability, and it had no call site at all before schema 6 --
     * An early plan mis-filed it inside the extended NAVAL set, which is a different optional rule
     * (9.6) and does not contain it. Call site:
     * `rules/CounterBatteryFire`, reached from `CombatApplication.resolveCombat`.
     */
    COUNTERBATTERY("counterbattery", null, 0, 1),

    /**
     * OG 9.5: closed terrain cuts line of sight, forests hide ground units from all but adjacent
     * observers, and forest/city hexes hide from aircraft beyond 2 hexes. 0 = off (OSADA today),
     * 1 = `og`.
     *
     * This is the key B.5 predicted (*"Extended LOS, if ever built, is a third key and not a value
     * of either"*) -- a third spotting key beside [SPOTTING_MEMORY] and [INSTALLATION_SPOTTING],
     * never a value of them. It also gives the two decoded-but-unread equipment bits
     * `Cut LOS` and `Allow LOF` their first reader. Call site: `rules/ExtendedLos`, read by
     * `SpottingModel` and by `AttackEligibility`'s line-of-fire test.
     */
    EXTENDED_LOS("extended_los", null, 0, 1),

    /**
     * OG 9.3: sappers build bridges, fortifications, airfields, ports and rail stations for
     * prestige and over several turns, and `Can Blow` units demolish bridges. 0 = off (OSADA
     * today), 1 = `og`.
     *
     * The strongest of the three on the argument section C.1 used to promote minefields: this is
     * **authored content OSADA discards**, not a hypothetical. `eqp-lxf`'s own `equip.cfg` ships
     * `build_cost=12,48,60,36,24`, `build_turn=2,3,3,3,2` and `repair_turn=1,2,2,2,1,1`, and LXF
     * backs four deployed campaigns. 1,298 shipped records carry `Build/Repair` and 5,047 carry
     * `Can Blow`. Call site: `rules/Engineering`.
     */
    BUILD_AND_REPAIR("build_and_repair", null, 0, 1),

    /**
     * OG 9.2: a unit with Bomber Size above zero may shell a hex. 0 = off, 1 = on. **Schema 7**;
     * on in OSADA Default since schema 24.
     *
     * ### Any hex in reach, since schema 24
     *
     * Schema 17 graded this rule: 1 opened the crosshair only over hexes the firer's side could
     * not see, 2 also over visible empty ground. The owner asked on 2026-10-14 for barrage on any
     * hex within firing range, so both grades are gone and a stored 2 reads as on. A friendly unit
     * in the target hex is never damaged; see `Barrage.canTarget`.
     *
     * Held back from schema 6 for one reason only, which no longer holds: §L.6 filed Barrage as
     * blocked because the `Can bombard/barrage` ability was *"not among the decoded 52"* special
     * bits. It is not a bit at all — it is the record's **Bomber Size** (`EquipmentData.bombsize`,
     * imported 2026-08-26), which is exactly what OG's own `tips1.txt` tells the player to look for
     * as the `'='` mark. 6,872 merged records carry it.
     *
     * **Authored content, twice over**: the scenario must also allow it, and 356 of the 457 shipped
     * scenarios whose source is readable do (`Scenario.barrageAllowed`, imported with the rest of
     * the option bitfield). Call site: `rules/Barrage`.
     */
    BARRAGE("barrage", null, 0, 1),

    /**
     * OG's `critical_hit`: a naval shot that sinks its target outright. **Schema 11.**
     *
     * > *"0 to disable, 1.. factor N in formula. Chance for critical hit.*
     * > *C(firing) = ( NA(Firing) * (1+bars(Firing)) * SP(Firing) * N - D(Fired) * (1+Bars(Fired)) *
     * > SP(Fired) * N ) / 30*
     * > *NA(Firing) is naval attack of unit firing. SP(Firing/Fired) is unit strength at start of
     * > combat. D(Fired) is GD or AD depending unit firing is Air/Gnd. Submarines always add 10%
     * > when firing (either attacking or defending). If C(firing) > 75 then C(firing)=75. If
     * > C(Firing) < Dice(1,100) then critical hit, fired unit is sunk"*
     * > — `EFILE_NOKORP/equip.cfg` and `OPENTXT_SAMPLE/equip.cfg`, identically
     *
     * **`eqp-lxf` sets `critical_hit = 2`.** It is the efile behind more shipped campaigns than any
     * other with an `equip.cfg`, and this formula has never run. That is why the key exists: the
     * mechanic is the author's, the factor is the efile's, and only the decision to let it loose on
     * an existing campaign is OSADA's.
     *
     * Off by default, which is a description of the shipped game rather than a judgement. A player
     * who wants it turns it on in a custom ruleset, and the efile's own factor then applies. Call
     * site: `rules/CriticalHit`.
     *
     * **`efileKey` is deliberately null**, on [AIR_ZOC]'s precedent: this switch does not carry the
     * value, it says *"honour the value the efile already wrote"*. `critical_hit` is a FACTOR
     * (`1..N`), not a flag, and folding a factor into a 0/1 key would either discard `eqp-lxf`'s
     * chosen 2 or hard-code it into a profile that is meant to work for every efile.
     */
    NAVAL_CRITICAL_HITS("naval_critical_hits", null, 0, 1),

    /**
     * OG's `Carrier Deploy` — *"permits deployment on carriers and dirt airfields"*. **Schema 12.**
     *
     * An aircraft carrying the attribute may be placed onto a friendly carrier during deployment,
     * which it otherwise may not be because a ship at sea is never in a deploy zone
     * (`rules/CarrierDeploy`). Purely additive: no hex that was already a legal target stops being
     * one, and 322 of 56,970 records carry the bit.
     */
    CARRIER_DEPLOY("carrier_deploy", null, 0, 1),

    /**
     * OG's **green replacements** — a second, cheap replacement action that costs veterancy.
     * **Schema 14.**
     *
     * Once the largest unbuilt OG mechanic. It adds an
     * action rather than changing one: the existing Reinforce is untouched, and
     * `rules/GreenReplacements` prices and dilutes the new one from the efile's own
     * `green_cost` / `green_exp` / `green_defexp` / `remove_leader`.
     *
     * **The content gate survives this key**: four of the eighteen shipped `equip.cfg` files set
     * `green = 1`, and turning the key on for an efile that does not cannot invent the action.
     * Additive and defaulted off — a cheaper way to rebuild a formation is a real change to a
     * campaign's economy, and the player should choose it.
     *
     * **2026-10-09, owner's decision: on everywhere.** The efile's `green` is now this key's
     * Author's Vision source rather than a second gate: `eqp-gce`'s `green = 1` turns it on (it did
     * not, which is how the Ejército Popular campaign ran without the choice), and an efile that
     * says nothing falls back to OSADA's default, which is now ON. Where the efile prices nothing,
     * OG's own documented defaults apply (`green_cost` 25%, `elite_cost` 100%). With the key on the
     * Reinforce chip opens a choice between the two (`ui/UnitActionPages`).
     */
    GREEN_REPLACEMENTS("green_replacements", "green", 0, 1),

    /**
     * OG's **carrier hangars** — aircraft carried inside a ship rather than parked on it.
     * **Schema 14**, and the last of §Y.3's four unbuilt mechanics.
     *
     * A contained aircraft is off the map: unspottable, unshootable, and not occupying the hex's
     * air slot. `rules/CarrierHangars` reads capacity from `hangarCap` (916 shipped records carry
     * one) and its permissions from the efile's `ground_carrier` bits.
     *
     * **The content gate survives this key**: a ship whose record gives it no hangar cannot hold
     * anything. Aircraft go into carriers and airbases under this key alone; LAND formations also
     * need the efile's `ground_carrier`. **On by default since 2026-10-07** (owner's decision:
     * carriers and airbases must hold their aircraft), not as a new schema -- see `RulesetDefaults`.
     */
    CARRIER_HANGARS("carrier_hangars", null, 0, 1),

    /**
     * OG 9.6: the four extended naval rules, as one switch. 0 = off (OSADA today), 1 = `og`.
     * **Schema 9**, and the fifth of section 9's optional rules to be built.
     *
     * > *"Ships return fire to artillery and forts. Ships can only attack submarines at range 1.
     * > Destroyers can escort naval transports against submarine attacks, just like fighters escort
     * > bombers. Submarines need direct LOF to attack."*
     *
     * **One key rather than four**: OG treats them as one coherent optional set and the scenario bitfield carries
     * a single `extnaval` bit, so four keys would invent a granularity no author can express.
     *
     * **The largest single gap by content this project had.** 238 of the 457 scenarios whose source
     * is readable author it (`Scenario.extendedNaval`, imported with the rest of the option
     * bitfield in section O) and until schema 9 no rule read the switch at all.
     *
     * Off by default for a stronger reason than the other section-9 keys: two of its four bullets
     * are RESTRICTIONS. 4,129 of the 4,990 shipped ship records have a gun range above one and
     * would lose every long shot at a submarine. Call site: `rules/ExtendedNaval`.
     */
    EXTENDED_NAVAL("extended_naval", null, 0, 1),

    /**
     * OG 6.30's air exemption, made conditional: whether aircraft project a zone of control.
     * 0 = off (OSADA today, and OG's own default), 1 = `og_scenario`. **Schema 10.**
     *
     * > *"The six hexes around a unit are its zone of control... Air units USUALLY don't have a
     * > zone of control."*
     *
     * That one word is a scenario option, authored by 79 of the 457 scenarios whose source is
     * readable. It is the sharpest of the systems the fidelity profile named to the player as
     * missing, because unlike the others the switch WAS imported and simply had no reader.
     *
     * Not one of section 9's optional rules -- it is a section 6 core rule with an authored
     * exception -- so it does not change the count of those. Call site:
     * `UnitCapabilities.projectsZoneOfControl`, through `rules/AirZoneOfControl`.
     */
    AIR_ZOC("air_zoc", null, 0, 1),

    /**
     * **Shell craters — an OSADA rule, not an Open General one.** 0 = off, 1 = on. Schema 8.
     *
     * A barrage that lands on open ground (clear, snow or sand) with nothing to wreck digs craters
     * instead of doing nothing. They cost a movement point to enter, and they give the formation
     * standing in them a FLOOR of one entrenchment level — cover you did not have to dig.
     *
     * **On in OSADA Default (schema 24), off in Author's Vision.** No OG source grants a crater
     * cover of any kind; OG's own barrage takes entrenchment AWAY (`Barrage.ENTRENCHMENT_DAMAGE`).
     * A profile that follows the content must not quietly carry one of ours —
     * `docs/design/ruleset-profiles.md` §2 — so `RulesetResolver.OSADA_ONLY` keeps it off there.
     *
     * **A floor rather than a bonus, and that is the anti-farm design.** If craters ADDED
     * entrenchment, shelling your own front line would be free fortification: artillery in the rear
     * preparing positions for the infantry, at the cost of ammunition nobody else was going to
     * spend. As a floor it can never beat digging in, so it is worth doing where you have no time
     * to dig and worthless where you have. Call site: `rules/Craters`.
     */
    CRATERS("craters", null, 0, 1),

    /**
     * **Regional supply** -- OSADA's own logistics rule, not Open General's (owner's request,
     * 2026-10-09; design `docs/design/regional-supply.md`). **Schema 23.** Ground resupply is
     * capped by how hard the route back to the nearest friendly city, port or station is: roads
     * carry it, swamps and mountains choke it, known enemies make the hexes around them dear and
     * a ring of them closes the way. On in OSADA Default since 2026-10-16 (owner); Author's Vision
     * keeps it off, as Open General has no such rule.
     */
    REGIONAL_SUPPLY("regional_supply", null, 0, 1),

    /**
     * **The OSADA logistics policy** -- the owner's first supply trial (2026-10-21; research
     * `build/reports/supply-economy-2026-10-17/recommendations.md`). **Schema 25.** The value is the
     * policy VERSION, not a plain switch: 0 = none (supply exactly as before), 1 = trial 1. A save
     * keeps the version it resolved, so a later trial 2 cannot silently re-price an old battle.
     *
     * Trial 1, on top of [REGIONAL_SUPPLY] (inert without it, [RULE_REQUIRES]):
     * - a delivery ceiling: 100% on an operational supply facility, 85% in the field on a road or
     *   railway, 70% in the field off them -- the lowest of local, regional and ceiling applies;
     * - a depot helps only while it is connected to an operational source, and then lifts the
     *   field ceiling (and the moved/fired bar) for its neighbours, never the route's own limit;
     * - a captured source, or an unowned station taken by occupation, works from the start of the
     *   capturing player's next turn.
     *
     * **Version 2 (schema 26, owner 2026-10-21)** adds the enemy-interdiction gradient on the
     * regional route: a known enemy closes its own hex and surcharges entry into hexes at distance
     * 1 / 2 / 3 by 4 / 2 / 1, summed over enemies and capped at 8 per hex (`RegionalSupply`).
     * Version 1 keeps the adjacent-only +4 aura it shipped with.
     *
     * **Version 3 (schema 27, owner 2026-10-21)** gives depots and supply columns a finite shared
     * reserve, replenished once per own turn from an operational source, and adds the sapper-built
     * supply depot (`rules/LogisticsReserves`). A reserve-funded delivery no longer needs the depot
     * to be connected; an empty depot gives no help.
     *
     * **Version 4 (schema 28, owner 2026-10-22)** makes every friendly airfield a source while an air
     * corridor clear of known enemy air defence joins it to a map edge or to a working city, port or
     * station (`rules/AirSupply`), and takes 20% off replacements bought on an operational supply
     * facility (`rules/FacilityReplacements`).
     *
     * Trial values, not tuned balance. OSADA Default runs the latest version, Author's Vision none
     * (`RulesetResolver.OSADA_ONLY`). Call site: `rules/LogisticsPolicy`.
     */
    LOGISTICS_POLICY("logistics_policy", null, 0, LogisticsPolicyVersions.LATEST),

    /**
     * **Cutting railway lines — OSADA's rule, not an Open General one.** 0 = off, 1 = on. Schema 17.
     *
     * A demolition unit standing on track can tear up the line, and a barrage that lands on one
     * cuts it. A cut line stops an armoured train and breaks any rail-transport route through the
     * hex; a station on it is destroyed with the rails and has to be rebuilt; sappers relay the
     * track with Repair (9.3.8), which also levels the shell holes and wreckage around it.
     *
     * **Off in Open General Fidelity, deliberately, for the reason [CRATERS] gives.** OG's rail
     * hexes are map data that nothing in play can touch — neither its engineering jobs nor its
     * barrage — so a profile whose whole claim is "these are OG's rules" must not carry this one.
     * It is reachable from OSADA Default and from custom rulesets, where an OSADA invention belongs.
     *
     * **Not in [RULE_REQUIRES], although it is inert with both of its paths off.** That table maps
     * a rule to ONE prerequisite, and this one has two independent ones: a sapper's charge needs
     * [BUILD_AND_REPAIR] (and the scenario's own Blow switch), a shelled line needs [BARRAGE].
     * Naming either would tell the player the wrong half. Call site: `rules/RailDemolition`, through
     * `rules/Barrage` and `rules/EngineeringWork.BLOW_RAIL`.
     */
    RAIL_DEMOLITION("rail_demolition", null, 0, 1),

    /**
     * **Open General's campaign auto-refit.** 0 = off (OSADA since 2026-08-01), 1 = as the campaign
     * authors it. Schema 18.
     *
     * At 1, a core army entering the next battle of a campaign is brought back to full strength
     * with full ammo and fuel, free of charge -- unless that campaign's `.xcam` marks the scenario
     * "no auto-refit" (`@540` bit `0x02`, imported as the scenario record's `autorefit: false`).
     * A Story Mode briefing that offers a `resupply` CHOICE keeps the refit paid before that battle,
     * so the choice is not voided on arrival (`novemberrevolution`'s `n_willhelmsh` and `n_berlin`).
     * An efile that sets `green_autorefit` gets the refit as green intake, diluting experience,
     * exactly as the paid tray pass does (`model/ReserveRefit`).
     *
     * **Why it is a key and not a restoration.** OSADA removed the free refit deliberately: it made
     * losses almost costless and voided the `resupply` rewards of authored dialogue choices. Both
     * objections still hold while this is on, and the rule's help text says so. But OG's campaigns
     * were balanced WITH it -- `forward`'s author tells the player to save prestige for the five
     * scenarios that switch it off, and `forward2` gives the Soviet side no prestige at all -- so
     * Author's Vision, which follows the content, resolves it on.
     *
     * With 0 the paid tray refit is the only way back to strength, as before. Call site:
     * `rules/CampaignAutoRefit`, queued at the campaign transition by `Game.recordCampaignOutcome`.
     */
    CAMPAIGN_AUTO_REFIT("campaign_auto_refit", null, 0, 1),

    /**
     * **Open General's per-scenario starting prestige in a campaign.** 0 = off, 1 = as the
     * campaign authors it. Schema 19.
     *
     * At 1, a battle of the campaign starts with the two `.xcam` budgets OpenSuite calls *"Start AI
     * Prestige"* (`aiprestige`, to every player opposing the human, on top of its turn-1 income --
     * `Manual_OSuite-Basic.pdf` pp.15-16's *"the AI starts with 150 prestige points"*) and *"Start
     * Player Prestige"* (`playerprestige`, to the human, on top of what the core carried in). With
     * 0 neither is paid, as OSADA always did. A record without them -- a hand-written campaign, a
     * Panzer Marshal one, or one of the side-flipped reworks -- is unaffected either way.
     * Call site: `rules/CampaignStartPrestige`.
     */
    CAMPAIGN_START_PRESTIGE("campaign_start_prestige", null, 0, 1),

    /**
     * **Open General's campaign prestige CAP.** 0 = off, 1 = as the campaign authors it. Schema 19.
     *
     * At 1 the completed scenario's award is cut to what fits under the NEXT scenario's cap once the
     * value of the player's purchased army and the prestige in hand are counted -- OG Basic Tutorial
     * p.3 and `luis-tools.open-general.com/OpenGen_Campaigns.html`. Call site: `rules/CampaignPrestigeCap`.
     */
    CAMPAIGN_PRESTIGE_CAP("campaign_prestige_cap", null, 0, 1),

    /**
     * Whether OG's per-record ability TOGGLES decide phased movement and overrun, or the unit's
     * class alone does. 0 = `class` (OSADA today), 1 = `og_record`.
     *
     * **This key exists because §I closed the wrong half of the problem, and a 2026-08-25 review
     * caught it.** That pass changed `UnitCapabilities.hasPhasedMovement` and `canOverrun` to
     * `classDefault xor bit` and called the RCN/OVR badge approximations closed. They were not:
     * both functions were read only by the BADGE and the equipment card. The rules themselves
     * kept testing the class directly (`GameUnitActions`' phased-movement branch,
     * `AttackCalculation.resolveOverrunAndExperienceGain`), so a record carrying either bit wore
     * a badge stating a rule the engine would not apply -- the exact failure §J.4 deleted
     * `isHeadquarters` to prevent, in two more places.
     *
     * **And the fix could not be universal, which is why this is a key rather than a one-line
     * correction.** Measured over the 56,970 shipped records: reading the toggles would hand
     * phased movement to **4,998 non-Recon records** and take overrun off **211 Tank records**.
     * That is not an approximation being made exact, it is the arithmetic of every one of the
     * 502 shipped scenarios changing at once -- the §5.10 hazard this whole catalogue exists to
     * keep out of the default profile.
     *
     * The badge follows the key rather than the other way round: with it off both helpers report
     * the class answer, so what a player is shown is what the engine will do in either profile.
     * Call sites: `UnitCapabilities.hasPhasedMovement` / `canOverrun`, and through them
     * `GameUnitActions.move` and `AttackCalculation.resolveOverrunAndExperienceGain`.
     */
    EQUIPMENT_TOGGLES("equipment_toggles", null, 0, 1),
    ;

    /** Editor-only bounds. Never applied to a value that came from content (§2). */
    fun clampForEditor(value: Int): Int = value.coerceIn(editorMin, editorMax)

    /** The rule this one is inert without, or `null` when it stands on its own. See [RULE_REQUIRES]. */
    val requires: RuleKey? get() = RULE_REQUIRES[this]

    companion object {
        fun byKey(key: String): RuleKey? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Rules that cannot do anything while another rule is off, and the rule each one needs.
 *
 * Only [RuleKey.CRATERS] so far: a crater is dug by `Barrage`'s own miss path and by nothing else
 * (`rules/Craters.dig` has exactly one caller), so with barrage fire off the switch is a promise
 * the engine will never keep -- reported by a player who found it offered as a live choice beside
 * a barrage rule that was switched off.
 *
 * This is a PRESENTATION fact, deliberately not an availability reduction: the effective value is
 * still what the profile asked for, so it stays in the hash, a save reproduces it exactly, and
 * turning barrage back on needs no second visit to this window. The Rules window greys the row and
 * the editor disables the control ([org.osada.ui.RulesText.inert]).
 */
internal val RULE_REQUIRES: Map<RuleKey, RuleKey> =
    mapOf(
        RuleKey.CRATERS to RuleKey.BARRAGE,
        // The policy's ceilings, depot connection and source readiness are all terms of the
        // regional route (`rules/LogisticsPolicy`); without it there is no route to apply them to.
        RuleKey.LOGISTICS_POLICY to RuleKey.REGIONAL_SUPPLY,
    )

/** A rule held at [value] while [trigger] is at [whenValue] ([RULE_FORCED]). */
internal data class ForcedRule(
    val trigger: RuleKey,
    val whenValue: Int,
    val value: Int,
)

/**
 * Rules that another rule's value pins, whatever the profile asks.
 *
 * Only [RuleKey.WEATHER_HALVES_AIR_GROUND] so far (owner, 2026-10-16): letting aircraft attack in
 * bad weather (`weather_grounds_aircraft` off) is only ever offered on the understanding that their
 * fire through the weather is halved, so the halving cannot be switched off beside it.
 *
 * Unlike [RULE_REQUIRES] this IS applied to the effective value, by [RulesetResolver.resolve], so the
 * engine runs it and the hash records it; [ResolvedRule.requested] keeps what the profile asked.
 * The editor shows the pinned value and disables the control; the draft value is left alone.
 */
internal val RULE_FORCED: Map<RuleKey, ForcedRule> =
    mapOf(RuleKey.WEATHER_HALVES_AIR_GROUND to ForcedRule(RuleKey.WEATHER_GROUNDS_AIRCRAFT, 0, 1))

/** The value [rule] is pinned to as the other rules stand ([effective]), or null when it is free. */
internal fun forcedValue(
    rule: RuleKey,
    effective: (RuleKey) -> Int,
): Int? = RULE_FORCED[rule]?.takeIf { effective(it.trigger) == it.whenValue }?.value

/**
 * Where an effective value came from. Lets the window explain a rule truthfully without teaching
 * the UI to read `equip.cfg` itself (§3).
 */
enum class RuleProvenance {
    /** The content's own `equip.cfg` names this key explicitly. */
    EFILE_EXPLICIT,

    /** The content has no opinion, so the documented call-site default stands. */
    EFILE_DEFAULT,

    /** OSADA's own documented baseline. */
    OSADA_DEFAULT,

    /** Author's Vision defers to the SCENARIO's own authored switch for this rule, so the master
     *  key is on and the scenario decides. Distinct from [EFILE_EXPLICIT] because the opinion is
     *  the scenario's rather than the efile's, and from [OSADA_DEFAULT] because OSADA is not the
     *  one choosing (`RulesetResolver.SCENARIO_AUTHORED`). */
    SCENARIO_AUTHORED,

    /** A custom profile asked for this value. */
    CUSTOM_OVERRIDE,

    /** The mechanic does not exist for this content, so the request could not be honoured. */
    CONTENT_UNAVAILABLE,

    /** Author's Vision leaves an OSADA invention OFF although OSADA Default runs it: Open General
     *  has no such rule, so following the content means not having it
     *  (`RulesetResolver.OSADA_ONLY`). */
    NOT_OPEN_GENERAL,

    /** Author's Vision keeps Open General's own setting for a rule OSADA Default changed
     *  (`RulesetResolver.OPEN_GENERAL_VALUES`). */
    OPEN_GENERAL_RULE,

    /** Author's Vision keeps the value it ran before OSADA Default changed this rule
     *  (`RulesetResolver.EARLIER_BASELINE`), pending a decision for that profile. */
    EARLIER_BASELINE,
}

enum class RuleAvailability {
    AVAILABLE,

    /** "On" cannot invent what the content never defined -- KAISER has no attachment slots at all. */
    CONTENT_UNAVAILABLE,
}

/**
 * One rule after resolution. [requested] is what the profile asked for and [effective] is what the
 * engine will run; they differ only when the content cannot honour the request.
 */
data class ResolvedRule(
    val requested: Int,
    val effective: Int,
    val provenance: RuleProvenance,
    val availability: RuleAvailability = RuleAvailability.AVAILABLE,
) {
    val unavailable: Boolean get() = availability == RuleAvailability.CONTENT_UNAVAILABLE
}

/**
 * A reusable browser-local overlay. Omitted keys keep following the selected content, which is what
 * makes one profile meaningful across campaigns built on different efiles.
 *
 * [unknownKeys] preserves keys this build does not understand instead of dropping them (§3):
 * discarding them and then hashing as though both peers agreed would let two clients execute
 * different games. A profile carrying any is unsupported here and is shown disabled.
 */
data class RulesetProfile(
    val id: String,
    val name: String,
    val schemaVersion: Int = RULESET_SCHEMA_VERSION,
    val overrides: Map<RuleKey, Int> = emptyMap(),
    val source: RulesetSource = RulesetSource.CUSTOM,
    val unknownKeys: Set<String> = emptySet(),
) {
    /** A profile from a newer schema, or carrying keys this build cannot execute, is visible but
     *  cannot be selected (§3). */
    val supported: Boolean get() = schemaVersion <= RULESET_SCHEMA_VERSION && unknownKeys.isEmpty()

    companion object {
        const val AUTHORS_VISION_ID = "authors-vision"
        const val OSADA_DEFAULT_ID = "osada-default"
        const val AVIATION_TRIAL_ID = "aviation-trial"
    }
}

enum class RulesetSource {
    /** The effective configuration loaded for the selected content. */
    AUTHORS_VISION,

    /** OSADA's single documented baseline, identical for every content. */
    OSADA_DEFAULT,

    /** A named profile the player saved. */
    CUSTOM,

    /**
     * A built-in overlay on the selected content: aircraft may start attacks in overcast, rain and
     * snow, with their fire through the weather halved ([RULE_FORCED]) and the other weather
     * penalties as they are (2026-09-27, `tools/og-import/OG_REGISTER.md` §2.3; no longer labelled
     * a trial since 2026-10-16, owner). Not a claim about Open General -- whose manual forbids
     * bad-weather air attacks -- and never the default. Retired from the built-in list on
     * 2026-10-22 (owner), once OSADA Default flew aircraft in bad weather; kept so a battle saved
     * under it ([AVIATION_TRIAL_ID][RulesetProfile.AVIATION_TRIAL_ID]) still reads and names it.
     */
    AVIATION_TRIAL,
}

/**
 * The complete, immutable resolution the engine executes. Rule code reads only [effective]; nothing
 * downstream ever re-derives a value from a profile.
 */
data class ResolvedRuleset(
    val id: String,
    val name: String,
    val source: RulesetSource,
    val schemaVersion: Int,
    val rules: Map<RuleKey, ResolvedRule>,
    val deterministicHash: String,
) {
    fun effective(rule: RuleKey): Int = rules[rule]?.effective ?: RulesetDefaults.OSADA.getValue(rule)

    fun flag(rule: RuleKey): Boolean = effective(rule) != 0

    fun rule(rule: RuleKey): ResolvedRule =
        rules[rule] ?: ResolvedRule(
            requested = RulesetDefaults.OSADA.getValue(rule),
            effective = RulesetDefaults.OSADA.getValue(rule),
            provenance = RuleProvenance.OSADA_DEFAULT,
        )

    /** Rules the content cannot honour, for the window's warnings (§7). */
    fun unavailable(): List<RuleKey> = RuleKey.entries.filter { rules[it]?.unavailable == true }
}

/**
 * OSADA's documented baseline, and simultaneously each rule's call-site default -- the value the
 * engine uses when content says nothing. Keeping one table means the window cannot claim a default
 * the engine does not actually apply.
 */
object RulesetDefaults {
    val OSADA: Map<RuleKey, Int> =
        mapOf(
            // Mode 0: concealed AA intercepts a plane flying through or finishing in range; spotted
            // AA never intercepts. `AAInterception`'s own documented default.
            RuleKey.AA_INTERCEPT_MODE to 0,
            // equip.cfg's own comment: "Default all flak-type actions are limited to range 1."
            RuleKey.FLAK_RANGE to 1,
            // `attach_on` absent really does mean off (`EfileConfig`'s trap-4 note).
            RuleKey.ATTACHMENTS to 0,
            // TerrainEx already prefers the efile's own factors and falls back per terrain id to
            // PM's flat formula, so "efile factors" is what OSADA runs today.
            RuleKey.SUPPLY_MODEL to 1,
            // Every weather rule ships on: these are Open General's own rules,
            // and each is already a no-op in Fair weather.
            // Off since 2026-10-16 (owner): aircraft fly in bad weather, their fire through it halved
            // (`RULE_FORCED`). Author's Vision keeps Open General's grounding
            // (`RulesetResolver.OPEN_GENERAL_VALUES`).
            RuleKey.WEATHER_GROUNDS_AIRCRAFT to 0,
            RuleKey.WEATHER_HALVES_AIR_GROUND to 1,
            RuleKey.WEATHER_DEFENSE_BONUS to 1,
            RuleKey.WEATHER_HALVES_SPOTTING to 1,
            // Ground: follow whatever each scenario authorises, and OG's own "several turns".
            RuleKey.GROUND_FOLLOWS_WEATHER to 1,
            RuleKey.GROUND_CHANGE_TURNS to 3,
            // On by owner decision (2026-08-18). This is the one default in this table that
            // deliberately CHANGES shipped behaviour rather than describing it: replacements
            // preserved experience completely before schema 3.
            RuleKey.REPLACEMENT_EXPERIENCE to 1,
            // The five schema-4 keys all default to what OSADA already did, so the shipped game is
            // unchanged until a profile asks otherwise -- except `minefields`, on since 2026-10-16
            // (owner, reversing the earlier keep-it-off decision; see its doc).
            RuleKey.HEAVY_MOVE_FIRE to 0,
            // On since 2026-10-16 (owner), with dry_unit_penalties below: under regional supply a
            // formation can run dry, and both make that cost something. Author's Vision keeps the
            // earlier baseline (`RulesetResolver.EARLIER_BASELINE`).
            RuleKey.SNOW_FUEL to 1,
            RuleKey.SUPPORT_FIRE_FALLOFF to 0,
            RuleKey.DRY_UNIT_PENALTIES to 1,
            RuleKey.MINEFIELDS to 1,
            // The five schema-5 keys, on the same terms: each is what OSADA already did --
            // except `initiative_model`, which is the one entry in this table that is NOT a
            // description of the old behaviour. It is on by owner decision (2026-09-02): OG's
            // uncertainty is wanted in the default game, so combat is stochastic unless a profile
            // says otherwise. Both built-in profiles read this value, since the rule has no efile
            // key and no scenario switch for Author's Vision to defer to.
            RuleKey.AIR_FUEL to 0,
            RuleKey.INITIATIVE_MODEL to 1,
            RuleKey.SPOTTING_MEMORY to 0,
            // On since 2026-10-16 (owner): owned cities are supply nodes, and now watch their own
            // hex and neighbours. Author's Vision keeps the earlier baseline.
            RuleKey.INSTALLATION_SPOTTING to 1,
            RuleKey.GROUND_AUTO_SUPPLY to 0,
            // The three schema-6 keys, on the same terms again: OSADA runs none of these three
            // optional rules today, so off is a description of the shipped game, not a choice.
            RuleKey.COUNTERBATTERY to 0,
            RuleKey.EXTENDED_LOS to 0,
            // On since 2026-10-16 (owner), with rail_demolition: a cut line is relayed by Repair,
            // which is this rule's. Author's Vision still defers to each scenario's own switch.
            RuleKey.BUILD_AND_REPAIR to 1,
            // Schema 7; on since schema 24 (owner, 2026-10-14) so OSADA Default's craters have
            // something to dig them. The scenario's own switch still applies on top.
            RuleKey.BARRAGE to 1,
            // Schema 12. Off is a description of the game before 2026-08-28: OSADA had no railway
            // and no carrier deployment. Each keeps its own content gate on top, so ON is a
            // permission rather than an injection. (Depot supply was here until schema 22.)
            RuleKey.CARRIER_DEPLOY to 0,
            // On since 2026-10-09 (owner): the veterans / recruits choice everywhere, not only under
            // the one efile that authors `green`. A save keeps the value it resolved.
            RuleKey.GREEN_REPLACEMENTS to 1,
            RuleKey.CARRIER_HANGARS to 1,
            // Schema 11. `eqp-lxf` sets `critical_hit = 2`, so this is the one key whose OFF is a
            // divergence from a shipped efile's own instruction -- taken deliberately, because the
            // rule sinks ships outright and no existing campaign was balanced with it running.
            RuleKey.NAVAL_CRITICAL_HITS to 0,
            // OSADA's own rule (schema 8), on since schema 24 (owner, 2026-10-14). Author's Vision
            // does not inherit it: `RulesetResolver.OSADA_ONLY`.
            RuleKey.CRATERS to 1,
            // Schema 23, OSADA's third own rule. On since 2026-10-16 (owner): supply radiates from
            // the side's own cities, ports and stations and fades with the route, so a push needs
            // depots behind it. Author's Vision does not inherit it (`RulesetResolver.OSADA_ONLY`),
            // and a save keeps the value it resolved.
            RuleKey.REGIONAL_SUPPLY to 1,
            // Schema 25: the logistics policy's VERSION (owner, 2026-10-21; trial 1). OSADA's own
            // rule, so Author's Vision leaves it off (`RulesetResolver.OSADA_ONLY`), and a block
            // written before schema 25 reads it as 0 ([forSchema]).
            RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.LATEST,
            // The second one (schema 17). On since 2026-10-16 (owner): stations feed regional supply,
            // so a railway is worth cutting. OSADA's own rule: Author's Vision leaves it off
            // (`RulesetResolver.OSADA_ONLY`).
            RuleKey.RAIL_DEMOLITION to 1,
            // Schema 18. Off is a description of the game since 2026-08-01, when the free refit
            // between battles became the paid tray pass (`model/ReserveRefit`).
            RuleKey.CAMPAIGN_AUTO_REFIT to 0,
            // Schema 19. Off is a description of the game before 2026-09-25: OSADA read neither
            // `.xcam` prestige field.
            RuleKey.CAMPAIGN_START_PRESTIGE to 0,
            RuleKey.CAMPAIGN_PRESTIGE_CAP to 0,
            // Schema 9. Off on the section-9 terms, and additionally because two of its four
            // bullets refuse shots the shipped scenarios currently allow.
            RuleKey.EXTENDED_NAVAL to 0,
            // Schema 10. Off is OG's OWN default here, not merely OSADA's: §6.30 says air units
            // "usually" have no zone of control, and the option is the exception.
            RuleKey.AIR_ZOC to 0,
            // Class defaults, which is what every shipped scenario has always run on.
            RuleKey.EQUIPMENT_TOGGLES to 0,
        )

    /** The schema that turned barrage and craters on in OSADA Default. */
    private const val BARRAGE_DEFAULT_ON_SCHEMA = 24

    /** Defaults that changed at [BARRAGE_DEFAULT_ON_SCHEMA]: the values a block written before it ran. */
    private val BEFORE_SCHEMA_24: Map<RuleKey, Int> = mapOf(RuleKey.BARRAGE to 0, RuleKey.CRATERS to 0)

    /** The schema that added the logistics policy, ON in OSADA Default from its first day. */
    private const val LOGISTICS_POLICY_SCHEMA = 25

    /** The schema whose OSADA Default moved the policy to version 2 (interdiction gradient). */
    private const val LOGISTICS_GRADIENT_SCHEMA = 26

    /** The schema whose OSADA Default moved the policy to version 3 (finite reserves). */
    private const val LOGISTICS_RESERVES_SCHEMA = 27

    /** The schema whose OSADA Default moved the policy to version 4 (airfield sources). */
    private const val LOGISTICS_AIRFIELDS_SCHEMA = 28

    /**
     * The value a stored block written at [schemaVersion] meant by leaving [rule] out. Saves carry
     * every key, so this matters only for a block older than the key itself -- which must not gain
     * a rule its battle never ran merely because OSADA's default changed later.
     */
    fun forSchema(
        rule: RuleKey,
        schemaVersion: Int,
    ): Int =
        when {
            // Born on in OSADA Default, so "absent" in an older block can only mean "not yet a rule".
            rule == RuleKey.LOGISTICS_POLICY && schemaVersion < LOGISTICS_POLICY_SCHEMA -> 0
            rule == RuleKey.LOGISTICS_POLICY && schemaVersion < LOGISTICS_GRADIENT_SCHEMA ->
                LogisticsPolicyVersions.TRIAL_ONE
            rule == RuleKey.LOGISTICS_POLICY && schemaVersion < LOGISTICS_RESERVES_SCHEMA ->
                LogisticsPolicyVersions.INTERDICTION_GRADIENT
            rule == RuleKey.LOGISTICS_POLICY && schemaVersion < LOGISTICS_AIRFIELDS_SCHEMA ->
                LogisticsPolicyVersions.FINITE_RESERVES
            schemaVersion < BARRAGE_DEFAULT_ON_SCHEMA -> BEFORE_SCHEMA_24[rule] ?: OSADA.getValue(rule)
            else -> OSADA.getValue(rule)
        }
}
