package com.example.shiina.core.screen.map

/**
 * Grow the graph at the end: merge this run's screen/edge fragments (the product of [ScreenMapBuilder.apply]) into the stored graph by screen id.
 * Per app: read the old graph -> merge with [ScreenGraph.mergedWith] -> write back; read/write failures propagate and are guarded by the caller (design D4: failure does not affect the task).
 */
object ScreenMapGrower {
    fun grow(store: ScreenMapStore, fragments: Map<String, ScreenGraph>) {
        for ((app, fragment) in fragments) {
            if (fragment.nodes.isEmpty()) continue
            val existing = store.load(app) ?: ScreenGraph(app, emptyMap())
            store.save(app, existing.mergedWith(fragment))
        }
    }
}
