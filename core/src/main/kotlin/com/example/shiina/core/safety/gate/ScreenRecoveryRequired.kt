package com.example.shiina.core.safety.gate

/** A lock-screen cycle happened while waiting: prepared screen-writing actions were planned against the old screen, so re-read the current screen before deciding. */
class ScreenRecoveryRequired : Exception()
