package com.example.shiina.assistant

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.example.shiina.MainActivity

/**
 * Assistant entry for systems that launch the assistant by activity
 * (`ACTION_ASSIST` / `VOICE_COMMAND` — power-button long-press, assist
 * key, headset button, and OEMs that never bind a third-party
 * `VoiceInteractionService`). Ported from Mika's `MikaAssistActivity`
 * (package swap only): when the system already has Shiina bound as the
 * voice-interaction service, open the same session panel long-press-power
 * opens; otherwise open the app. The manifest full name is load-bearing
 * (system settings store it) — do not rename.
 */
class ShiinaAssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ShiinaVoiceInteractionService.showSession()) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
