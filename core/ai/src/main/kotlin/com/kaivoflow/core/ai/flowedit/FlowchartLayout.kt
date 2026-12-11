package com.kaivoflow.core.ai.flowedit

/**
 * How the chat draws a Flow as a vertical list, without ever showing a connection that does not exist.
 *
 * The list follows run order from the Trigger. An arrow between two cards is drawn only when the first really connects to the
 * second; every other connection (a branch, a jump) is written on the card as "goes to …" with its port. Steps the Trigger
 * cannot reach are listed last, under their own heading, and marked as not connected. A person reading the card sees exactly
 * what the engine would run.
 */
object FlowchartLayout {
    data class Target(val id: String, val label: String, val port: String?)

    data class Row(
        val node: MermaidWorkflowCodec.ParsedMermaidNode,
        /** Port label of the real edge to the next row, or "" for an unlabelled edge; null means no arrow. */
        val arrowToNext: String?,
        /** Connections that do not go to the next row. */
        val otherTargets: List<Target>,
        /** Not reachable from a Trigger: it never runs. */
        val unreachable: Boolean,
        /** Has no input at all and is not a Trigger. */
        val noInput: Boolean,
    )

    data class Layout(val rows: List<Row>, val firstUnreachable: Int?)

    /** The Steps of a Flow in run order from its Trigger; Steps it cannot reach come last. */
    fun runOrder(flow: com.kaivoflow.core.model.Flow): List<com.kaivoflow.core.model.StepNode> {
        val reached = LinkedHashSet<String>()
        fun visit(id: String) {
            if (!reached.add(id)) return
            flow.streams.filter { it.fromStepId == id }.forEach { visit(it.toStepId) }
        }
        flow.steps.filter { it.isTrigger }.forEach { visit(it.id) }
        return reached.mapNotNull { flow.step(it) } + flow.steps.filter { it.id !in reached }
    }

    /** True when [from] has a connection to [to]. A list view draws a line between two Steps only then. */
    fun connects(flow: com.kaivoflow.core.model.Flow, from: String, to: String): Boolean =
        flow.streams.any { it.fromStepId == from && it.toStepId == to }

    /** Ids of Steps that can never run because no path leads to them from the Trigger. */
    fun unreachable(flow: com.kaivoflow.core.model.Flow): Set<String> {
        val order = runOrder(flow)
        val reached = HashSet<String>()
        val stack = ArrayDeque(flow.steps.filter { it.isTrigger }.map { it.id })
        while (stack.isNotEmpty()) { val id = stack.removeLast(); if (reached.add(id)) flow.streams.filter { it.fromStepId == id }.forEach { stack.addLast(it.toStepId) } }
        return order.map { it.id }.filter { it !in reached }.toSet()
    }

    fun of(graph: MermaidWorkflowCodec.ParsedMermaidGraph): Layout {
        val nodes = graph.nodes
        val byId = nodes.associateBy { it.id }
        val edges = graph.edges.filter { it.fromId in byId && it.toId in byId }
        val starts = nodes.filter { it.isTrigger }.ifEmpty { nodes.filter { n -> edges.none { it.toId == n.id } }.take(1) }

        // Run order: depth-first from the Trigger, so a chain stays together and branches follow their branch Step.
        val reached = LinkedHashSet<String>()
        fun visit(id: String) {
            if (!reached.add(id)) return
            edges.filter { it.fromId == id }.forEach { visit(it.toId) }
        }
        starts.filter { it.isTrigger }.forEach { visit(it.id) }
        val reachable = reached.toList()
        val rest = nodes.map { it.id }.filter { it !in reached }
        val order = reachable + rest

        val rows = order.mapIndexed { i, id ->
            val node = byId.getValue(id)
            val next = order.getOrNull(i + 1)
            val toNext = edges.firstOrNull { it.fromId == id && it.toId == next }
            val others = edges.filter { it.fromId == id && it !== toNext }.map { e -> Target(e.toId, byId.getValue(e.toId).label, e.portLabel) }
            Row(
                node = node,
                arrowToNext = toNext?.let { it.portLabel.orEmpty() },
                otherTargets = others,
                unreachable = id !in reached,
                noInput = !node.isTrigger && edges.none { it.toId == id },
            )
        }
        return Layout(rows, if (rest.isEmpty()) null else reachable.size)
    }
}
