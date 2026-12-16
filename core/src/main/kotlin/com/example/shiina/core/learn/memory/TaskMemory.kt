package com.example.shiina.core.learn.memory

import kotlinx.serialization.Serializable

/** One step on a task timeline: when it happened, what was done (one human-readable sentence), and the raw text that step read (fetched separately on demand). */
@Serializable
data class TaskMemoryStep(
    val atMs: Long,
    val label: String,
    val detail: String,
)

/**
 * A cross-session summary of one task: the goal, a one-sentence conclusion, the apps (package names) and sites (host names) touched, and the steps on the timeline.
 * Written automatically when the task ends, encrypted at rest; retrieval is layered: first the index (compact goal / conclusion / apps / sites entries),
 * then the timeline (steps' labels), and finally one step's raw text (detail). Apps are stored by package name so they can be filtered and traced stably by app.
 */
@Serializable
data class TaskMemory(
    val id: String,
    val goal: String,
    val conclusion: String,
    val apps: List<String>,
    val sites: List<String>,
    val createdAt: Long,
    val steps: List<TaskMemoryStep>,
)
