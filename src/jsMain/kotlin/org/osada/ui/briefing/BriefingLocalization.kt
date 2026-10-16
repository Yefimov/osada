package org.osada.ui.briefing

import org.osada.i18n.I18n

/** Stable identity and untouched authored data needed to rebuild a briefing in another locale. */
internal data class BriefingSource(
    val campaignFile: String,
    val scenarioFile: String,
    val scenarioTitle: String,
    val rawData: dynamic,
) {
    val domain: String = BriefingLocalization.domain(campaignFile, scenarioFile)
}

/** Resolves one display string while leaving dialogue ids, conditions and effects untouched. */
internal fun interface BriefingTextResolver {
    fun resolve(
        key: String,
        fallback: String,
    ): String
}

internal object BriefingLocalization {
    private val localizedCampaigns = setOf("novemberrevolution", "rhu", "camp6bn4", "camp6bn9", "forward")
    private val sourceText = BriefingTextResolver { _, fallback -> fallback }

    fun sourceTextResolver(): BriefingTextResolver = sourceText

    fun domain(
        campaignFile: String,
        scenarioFile: String,
    ): String = "briefings/${fileStem(campaignFile)}/${fileStem(scenarioFile)}"

    /** How [ensure] fetches a supported source's bundle. A test replaces it to hold the completion
     *  and release it at a moment of its choosing, instead of guessing how long a fetch takes. */
    internal var domainLoader: (domain: String, onReady: () -> Unit) -> Unit = I18n::ensureDomain

    fun ensure(
        source: BriefingSource,
        onReady: () -> Unit,
    ) {
        if (supports(source)) domainLoader(source.domain, onReady) else onReady()
    }

    /** The resolver [parse] reads [source]'s display strings through; [ensure] must have run first. */
    fun textResolver(source: BriefingSource): BriefingTextResolver =
        if (supports(source)) {
            BriefingTextResolver { key, fallback ->
                I18n.tOrNull(key, domain = source.domain) ?: fallback
            }
        } else {
            sourceText
        }

    fun parse(source: BriefingSource): ScenarioBriefing {
        val resolver = textResolver(source)
        val parsed =
            BriefingParser.parse(
                resolver.resolve("scenario.title", source.scenarioTitle),
                source.rawData,
                resolver,
            )
        val shared =
            org.osada.multiplayer.coop.CoopRuntime.state
                ?.takeIf { it.missionFile == source.scenarioFile }
                ?.briefing
        return if (shared != null) {
            val nodes = shared.nodes.associateBy { it.id }
            parsed.copy(
                dialogue =
                    parsed.dialogue.filter { it.id in nodes }.map { line ->
                        line.copy(
                            next = nodes[line.id]?.next,
                            choices =
                                line.choices.map { choice ->
                                    choice.copy(next = nodes[line.id]?.choices?.get(choice.id))
                                },
                        )
                    },
            )
        } else {
            CampaignDialogueFilter.apply(parsed)
        }
    }

    fun localizeFacts(
        source: BriefingSource,
        facts: ScenarioFacts,
    ): ScenarioFacts =
        if (supports(source)) {
            facts.copy(
                title = resolve(source.domain, "scenario.title", facts.title),
                ordersText = resolve(source.domain, "intro.text", facts.ordersText),
            )
        } else {
            facts
        }

    fun resolve(
        domain: String,
        key: String,
        fallback: String,
    ): String = I18n.tOrNull(key, domain = domain) ?: fallback

    private fun fileStem(file: String): String =
        file
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringBeforeLast('.')
            .lowercase()
            .replace(Regex("[^a-z0-9_-]"), "-")

    private fun supports(source: BriefingSource): Boolean = fileStem(source.campaignFile) in localizedCampaigns
}
