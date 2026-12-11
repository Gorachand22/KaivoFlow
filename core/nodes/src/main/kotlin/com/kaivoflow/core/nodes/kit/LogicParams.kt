package com.kaivoflow.core.nodes

import com.kaivoflow.core.model.ParamOption
import com.kaivoflow.core.model.ParamSpec
import com.kaivoflow.core.model.ParamType
import kotlinx.collections.immutable.persistentListOf

internal object LogicParams {
    fun conditionParams() = persistentListOf(
        ParamSpec(
            key = "combinator",
            label = "Match",
            type = ParamType.Select,
            default = "all",
            options = persistentListOf(ParamOption("all", "All conditions"), ParamOption("any", "Any condition")),
        ),
        ParamSpec(
            key = "conditions",
            label = "Conditions",
            type = ParamType.KeyValue,
            // The assistant reads this hint as the setting's contract; an unknown operator silently means "equals".
            hint = "A list of {\"left\": \"{{ ${'$'}json.level }}\", \"operator\": \"less\", \"right\": 20}. Operators: equals, notEquals, contains, " +
                "notContains, startsWith, endsWith, greater, greaterOrEqual, less, lessOrEqual, between (uses right and right2), matches, " +
                "isEmpty, isNotEmpty, isTrue, isFalse, exists, notExists, in, notIn.",
        ),
    )
}
