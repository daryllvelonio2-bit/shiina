package com.example.shiina.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** IMP-192: recent clipboard texts kept (newest first) so the + sheet can re-paste older copies and offer quick-ask chips. Plain text prefs, capped. */
object Clipbo

[tool argument clipped when replayed: middle omitted]

 fun clear(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY).apply()
    }
}
