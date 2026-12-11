package com.kaivoflow.feature.rpa

/**
 * The RPA feature's entry points for the app's navigation. The designer reads its flow id from the
 * "flowId" route argument (SavedStateHandle), so routes must use that name.
 */
object RpaRoutes {
    const val Home = "rpa"
    const val Designer = "rpa/flow/{flowId}?run={run}&record={record}"
    fun designer(flowId: String, run: Boolean = false, record: Boolean = false) = "rpa/flow/$flowId?run=$run&record=$record"
}
