package com.kaivoflow.core.nodes.spark

import com.kaivoflow.core.engine.alwayson.PhoneEventSparks

/** A phone-event Spark (charger, screen, call, app opened, NFC...): its items are the event the Engine delivered. */
class PhoneEventSparkNode(def: PhoneEventSparks.Def) : PassThroughTrigger() {
    override val spec = def.spec
}
