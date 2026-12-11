package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** One category's (i) help, by action id. */
internal abstract class GuideBook {
    abstract val all: Map<String, ActionGuide>

    /** A guide: its short steps, one real example, and an optional tip. */
    protected fun g(vararg steps: String, example: String, tip: String? = null) = ActionGuide(steps.toList(), example, tip)
}
