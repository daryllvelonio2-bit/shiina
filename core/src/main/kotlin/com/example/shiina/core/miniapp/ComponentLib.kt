package com.example.shiina.core.miniapp

/**
 * Contract for the mini app component library shipped with the APK (design draft §8.2): the version number corresponds to shiina-ui.js and shiina-ui.css under `https://lib.shiina.local/<version>/`,
 * [TAGS] is every custom element defined in this version. Mini app interfaces should only use these tags; the built-in skill miniapp-authoring's examples are checked against it.
 */
object ComponentLib {
    const val VERSION = 1

    val TAGS: Set<String> = setOf(
        "shiina-list",
        "shiina-form",
        "shiina-stat",
        "shiina-chart",
        "shiina-checklist",
        "shiina-calendar",
        "shiina-empty",
        "shiina-ask",
        "shiina-run",
        "shiina-source-badge",
    )
}
