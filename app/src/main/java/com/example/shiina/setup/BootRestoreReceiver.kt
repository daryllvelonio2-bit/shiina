package com.example.shiina.setup

import android.content.Context
import android.content.Intent
import com.example.shiina.cap.phone.setup.BootRestoreHandler

/** Boot/update entry point: manifest registers this class name; impl in phone-setup. */
class BootRestoreReceiver : BootRestoreHandler() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
    }
}
