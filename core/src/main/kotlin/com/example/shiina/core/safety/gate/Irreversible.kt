package com.example.shiina.core.safety.gate

/** Kinds of irreversible action (shared by confirmation cards, verdicts and declarations). */
@Suppress("EnumEntryName")
enum class IrrevAction { send, pay, delete, order, submit, other }

/**
 * What a tool declares it judged irreversible by: Tap the tapped element or coordinates; FileControl the tapped file control (judged like Tap, but never a point obtained from an image);
 * Enter the Enter key after typing; Key a key press; Swipe a horizontal swipe (swipe-to-delete); Interact web-page key combos, drags and dropdown selections.
 */
enum class GateTarget { Tap, FileControl, Enter, Key, Swipe, Interact }
