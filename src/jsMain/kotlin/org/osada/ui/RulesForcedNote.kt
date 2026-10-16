package org.osada.ui

import org.osada.i18n.I18n
import org.osada.rules.ruleset.RULE_FORCED
import org.osada.rules.ruleset.RuleKey
import org.osada.rules.ruleset.forcedValue

/**
 * Why [rule] cannot be changed as the other rules stand (`RULE_FORCED`), or `null` -- the Rules
 * window's and the editor's shared sentence. Beside [RulesText], which is at its function budget.
 */
internal fun forcedRuleNote(
    rule: RuleKey,
    effective: (RuleKey) -> Int,
): String? =
    RULE_FORCED[rule]
        ?.takeIf { forcedValue(rule, effective) != null }
        ?.let { forced -> I18n.t("rules.value.forced_on", mapOf("rule" to RulesText.ruleLabel(forced.trigger))) }
