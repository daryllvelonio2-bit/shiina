package com.example.shiina.core.screen.uistate

/** What `pace` in site knowledge or app knowledge requires of browsing speed for this site or app (in-app pacing is in [com.example.shiina.core.cap.phone.AppPacing]). */
enum class PlacePace {
    /** Nothing special. */
    NORMAL,
    /** This site or app limits browsing speed (looking too fast or too much gets blocked): dwell longer per page, and view fewer pages/screens per task. */
    CAREFUL;

    companion object {
        /** The value in the site-knowledge header (`careful`; null when not written). */
        fun of(value: String?): PlacePace = if (value == "careful") CAREFUL else NORMAL
    }
}
