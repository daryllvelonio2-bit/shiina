package com.example.shiina

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.shiina.backup.RestoreGate
import com.example.shiina.diagnostics.CrashGuard

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Host integration (P234/P220): record uncaught crashes to DiagLog
        // before anything composes, and note a boot that sees a pending
        // restore (record-only — RestoreGate applies nothing and never
        // clears itself; the Settings backup page surfaces the follow-up).
        CrashGuard.install(applicationContext)
        RestoreGate.recordBootSeen(applicationContext, intent?.action)
        // Kicked off (share-in / self-screen) before composition: the root
        // consumes this once on its first frame.
        PendingIntents.arrived = intent
        setContent {
            ShiinaRoot()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        PendingIntents.arrived = intent
    }
}
