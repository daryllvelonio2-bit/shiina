package com.example.shiina.core.screen.map

/** Storage access for the screen graph. Read/write failure equals "no graph"; the caller only counts it and the task is unaffected (design D8). */
interface ScreenMapStore {
    fun load(app: String): ScreenGraph?
    fun save(app: String, graph: ScreenGraph)
    fun apps(): List<String>
}
