package com.example.shiina.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Shiina's own outline icon set: 24dp viewport, 1.7 stroke, round caps/joins,
 * tinted by the call site. Paths are simple geometric constructions written
 * for Shiina, matching Shiina's visual weight at 20-22dp.
 *
 * IMP-038 family rule: prefer [ShiinaIcons] over Material `Icons.Filled.*` in
 * app UI so stroke weight stays uniform. Directional glyphs (chevrons,
 * back/forward arrows, undo/send/terminal/retry) set `autoMirror = true` and
 * mirror under RTL layouts (`ar`/`fa`); vertical/horizontal-neutral glyphs
 * (up/down chevrons, play triangle, list rows) do not mirror.
 */
object ShiinaIcons {
    private fun stroke(
        name: String,
        vararg paths: String,
        width: Float = 1.7f,
        // IMP-038: directional glyphs mirror in RTL locales (ar/fa) when the
        // layout direction is Rtl. Non-directional icons keep autoMirror=false.
        autoMirror: Boolean = false,
    ): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = autoMirror).apply {
            paths.forEach {
                addPath(
                    addPathNodes(it),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = width,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    val MenuLines = stroke("menu-lines", "M4 7h16 M4 12h16 M4 17h10")
    val Pencil = stroke(
        "pencil",
        "M16.7 3.8a2 2 0 0 1 2.9 2.9L8 18.3l-4.3 1.2 1.2-4.3z",
        "M14.5 6l3.5 3.5",
        "M13 20.5h7",
    )
    val Waveform = stroke("waveform", "M4 10v4 M8 7v10 M12 4v16 M16 7v10 M20 10v4")
    val MoreDots = stroke("more-dots", "M5 12h.01 M12 12h.01 M19 12h.01", width = 2.6f)
    val Terminal = stroke("terminal", "M4.5 6.5L10 12l-5.5 5.5 M12.5 18H19.5", autoMirror = true)
    val ChevronRight = stroke("chevron-right", "M9 5l7 7-7 7", width = 2f, autoMirror = true)
    val ChevronLeft = stroke("chevron-left", "M15 5l-7 7 7 7", width = 2f, autoMirror = true)
    val Plus = stroke("plus", "M12 5v14 M5 12h14", width = 1.9f)
    val UpArrow = stroke("up-arrow", "M12 20V4 M6 10l6-6 6 6", width = 1.9f)
    val Close = stroke("close", "M6 6l12 12 M18 6L6 18")
    val Home = stroke("home", "M4 11.5L12 4l8 7.5", "M6.5 10v10h11V10", "M10 20v-5h4v5")
    val Power = stroke("power", "M12 3v8", "M6.3 6.5a8 8 0 1 0 11.4 0")
    val Check = stroke("check", "M4.5 12.5l5 5L19.5 7", width = 2f)

    val Sparkles = stroke(
        "sparkles",
        "M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8z",
        "M19 15l.8 2 2 .8-2 .8-.8 2-.8-2-2-.8 2-.8z",
    )
    val Phone = stroke(
        "phone",
        "M7 2.5h10A1.5 1.5 0 0 1 18.5 4v16A1.5 1.5 0 0 1 17 21.5H7A1.5 1.5 0 0 1 5.5 20V4A1.5 1.5 0 0 1 7 2.5z",
        "M11 18.5h2",
    )
    val Grid = stroke("grid", "M4 4h7v7H4z M13 4h7v7h-7z M4 13h7v7H4z M13 13h7v7h-7z")
    val Ripple = stroke(
        "ripple",
        "M3 12a9 9 0 1 0 18 0 9 9 0 1 0-18 0",
        "M7 12a5 5 0 1 0 10 0 5 5 0 1 0-10 0",
        "M12 12h.01",
        width = 1.7f,
    )
    val Link = stroke(
        "link",
        "M10.5 13.5a3.5 3.5 0 0 0 5 0l3-3a3.5 3.5 0 1 0-5-5l-1.7 1.7",
        "M13.5 10.5a3.5 3.5 0 0 0-5 0l-3 3a3.5 3.5 0 1 0 5 5l1.7-1.7",
    )
    val Wrench = stroke(
        "wrench",
        "M14 3.8a5.2 5.2 0 1 0 5.2 5.2l-3.1-1.1-1.1-3.1z",
        "M13.4 8.6L4.9 17.1a2.5 2.5 0 1 0 3.5 3.5l8.5-8.5",
    )
    val Moon = stroke("moon", "M20 13.5A8.5 8.5 0 1 1 10.5 4a6.8 6.8 0 0 0 9.5 9.5z")
    val Monitor = stroke("monitor", "M3.5 5h17v11h-17z M9 20h6 M12 16v4")
    val Shield = stroke(
        "shield",
        "M12 3l7.5 2.8V11c0 4.8-3.2 8.3-7.5 10-4.3-1.7-7.5-5.2-7.5-10V5.8z",
        "M9 11.8l2.2 2.2 4-4.2",
    )
    val Clock = stroke("clock", "M3 12a9 9 0 1 0 18 0 9 9 0 1 0-18 0", "M12 7v5l3 2")
    val Doc = stroke(
        "doc",
        "M7 3h7l4 4v12a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z M14 3v4h4",
        "M9.5 12h5 M9.5 15.5h5",
    )
    val Cube = stroke(
        "cube",
        "M12 3l8 4.5v9L12 21l-8-4.5v-9z",
        "M4 7.5l8 4.5 8-4.5",
        "M12 12v9",
    )
    val Handset = stroke(
        "handset",
        "M5 4h4l2 5-2.5 1.5a12 12 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2.2 2A16.5 16.5 0 0 1 3 6.2A2 2 0 0 1 5 4z",
    )
    val FolderPlus = stroke(
        "folder-plus",
        "M4 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z",
        "M12 11v6 M9 14h6",
    )
    val Folder = stroke(
        "folder",
        "M3.5 7a2 2 0 0 1 2-2h4l2 2h7a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z",
    )
    val Image = stroke(
        "image",
        "M3.5 5.5h17v13h-17z",
        "M3.5 16l4.5-4.5 3 3L15 10.5l5.5 5.5",
        "M8 9h.01",
    )
    val Video = stroke(
        "video",
        "M2.5 8.5h11V16h-11z",
        "M13.5 10.5L21 7v10l-7.5-3.5",
    )
    val Audio = stroke(
        "audio",
        "M9 18.5V6l10-2v11.5",
        "M6.5 18.5a2.5 2.5 0 1 0 5 0 2.5 2.5 0 0 0-5 0z",
        "M16.5 15.5a2.5 2.5 0 1 0 5 0 2.5 2.5 0 0 0-5 0z",
    )
    val Code = stroke(
        "code",
        "M7.5 7L3 12l4.5 5",
        "M16.5 7L21 12l-4.5 5",
        "M13.8 4.5l-3.6 15",
    )
    val Globe = stroke(
        "globe",
        "M3 12a9 9 0 1 0 18 0 9 9 0 1 0-18 0",
        "M3 12h18",
        "M12 3a6 9 0 1 0 0 18 6 9 0 0 0 0-18z",
    )
    val Star = stroke("star", "M12 3.5l2.6 5.3 5.9.9-4.3 4.1 1 5.8-5.2-2.7-5.2 2.7 1-5.8L3.5 9.7l5.9-.9z")
    val Book = stroke(
        "book",
        "M5 4h6a2 2 0 0 1 2 2v14a2 2 0 0 1-2-2H5z",
        "M19 4h-6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h6z",
    )
    val Person = stroke(
        "person",
        "M8 7a4 4 0 1 0 8 0 4 4 0 1 0-8 0",
        "M4.5 21a7.5 7.5 0 0 1 15 0",
    )
    val Gear = stroke(
        "gear",
        "M12 8.5a3.5 3.5 0 1 0 0 7 3.5 3.5 0 0 0 0-7z",
        "M12 2.8v2.7 M12 18.5v2.7 M2.8 12h2.7 M18.5 12h2.7 M5.2 5.2l1.9 1.9 M16.9 16.9l1.9 1.9 M18.8 5.2l-1.9 1.9 M7.1 16.9l-1.9 1.9",
    )
    val Search = stroke("search", "M5 11a6 6 0 1 0 12 0 6 6 0 0 0-12 0", "M15.5 15.5L20 20")
    val SearchMinus = stroke(
        "search-minus",
        "M5 11a6 6 0 1 0 12 0 6 6 0 0 0-12 0",
        "M15.5 15.5L20 20",
        "M8.5 11h5",
    )
    val SearchPlus = stroke(
        "search-plus",
        "M5 11a6 6 0 1 0 12 0 6 6 0 0 0-12 0",
        "M15.5 15.5L20 20",
        "M11 8.5v5 M8.5 11h5",
    )
    val Maximize = stroke(
        "maximize",
        "M4 9V4h5 M15 4h5v5 M20 15v5h-5 M9 20H4v-5",
    )
    val Minimize = stroke(
        "minimize",
        "M4 4h5v5 M20 4h-5v5 M20 20h-5v-5 M4 20h5v-5",
    )
    // IMP-038: vertical expand/collapse chevrons - no mirror.
    val ChevronDown = stroke(
        "chevron-down",
        "M5 8l7 7 7-7",
    )
    val RotateScreen = stroke(
        "rotate-screen",
        "M20 12a8 8 0 1 1-2.34-5.66 M20 3v5h-5",
        "M9.5 6.5h5v11h-5z",
    )
    val Info = stroke(
        "info",
        "M3 12a9 9 0 1 0 18 0 9 9 0 1 0-18 0",
        "M12 11v5.5 M12 7.8h.01",
    )
    val Exclaim = stroke(
        "exclaim",
        "M12 4L21 20H3z",
        "M12 10v4.5 M12 17.3h.01",
    )
    val Ring = stroke(
        "ring",
        "M5 12a7 7 0 1 0 14 0 7 7 0 1 0-14 0",
        "M12 12h.01",
        width = 1.7f,
    )
    val Data = stroke(
        "data",
        "M4 6a8 3 0 1 0 16 0 8 3 0 0 0-16 0",
        "M4 6v12a8 3 0 0 0 16 0V6",
        "M4 12a8 3 0 0 0 16 0",
    )
    val Sliders = stroke(
        "sliders",
        "M4 6h6M16 6h4M4 12h2M12 12h8M4 18h10M18 18h2",
        "M13 4a2 2 0 1 0 0 4 2 2 0 0 0 0-4z",
        "M9 10a2 2 0 1 0 0 4 2 2 0 0 0 0-4z",
        "M16 16a2 2 0 1 0 0 4 2 2 0 0 0 0-4z",
    )
    val Chats = stroke(
        "chats",
        "M4 3h16a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2H9l-5 4v-4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z",
        "M8 10h.01 M12 10h.01 M16 10h.01",
        width = 1.7f,
    )
    // IMP-038: List rows are non-navigation decoration - no mirror.
    val List = stroke(
        "list",
        "M9.5 6H20 M9.5 12H20 M9.5 18H20",
        "M4.5 6h.01 M4.5 12h.01 M4.5 18h.01",
        width = 1.9f,
    )
    val Share = stroke("share", "M12 3v11 M7.5 7.5L12 3l4.5 4.5 M5 13v7h14v-7")
    val Download = stroke(
        "download",
        "M12 3v10.5 M7.2 9.3L12 14l4.8-4.7",
        "M4 16.5v2A2.5 2.5 0 0 0 6.5 21h11a2.5 2.5 0 0 0 2.5-2.5v-2",
    )
    val Hand = stroke(
        "hand",
        "M9 21.3c-1.5-1.7-3-3.9-4.3-5.9-.7-1.1-.2-2.5 1-2.9.9-.3 1.9.1 2.4 1L9 14.8V6a1.4 1.4 0 0 1 2.8 0v4.4V4.3a1.4 1.4 0 0 1 2.8 0v6.1V4.8a1.4 1.4 0 0 1 2.8 0v6.3V6.2a1.4 1.4 0 0 1 2.8 0v6.3c0 4-2.4 7.4-5.9 8.8-1 .4-2.2.7-3.3.4-1-.3-1.6-.5-2-.4z",
    )
    val Bubble = stroke(
        "bubble",
        "M4 5.5A2.5 2.5 0 0 1 6.5 3h11A2.5 2.5 0 0 1 20 5.5v9A2.5 2.5 0 0 1 17.5 17H9.5L4.6 20.8c-.4.3-1 .1-1-.4z",
    )
    val Pause = stroke("pause", "M8.5 5v14 M15.5 5v14", width = 2.2f)
    val Stop = stroke("stop", "M7 7h10v10H7z", width = 2f)
    val Camera = stroke(
        "camera",
        "M4 8.5h3l1.5-2.5h7L17 8.5h3V19H4z",
        "M9 9.3a3.7 3.7 0 1 0 6 4.4 4.4 0 0 0-6-4.4z",
        "M17.2 10.2h.01",
    )
    val Bookmark = stroke(
        "bookmark",
        "M7 3.5h10V21l-5-3.6L7 21z",
    )
    val BookmarkOutline = Bookmark
    val Copy = stroke(
        "copy",
        "M8.5 8.5h11V21h-11z",
        "M15.5 8.5V4A1.5 1.5 0 0 0 14 2.5H5A1.5 1.5 0 0 0 3.5 4v11A1.5 1.5 0 0 0 5 16.5h3.5",
    )
    val Paste = stroke(
        "paste",
        "M6 5h12v16H6z",
        "M9.5 5.5a2.5 2.5 0 1 0 5 0 2.5 2.5 0 0 0-5 0z",
        "M9.5 12h5 M9.5 15.5h5",
    )
    val Archive = stroke(
        "archive",
        "M4 4h16v4H4z M5.5 8v11h13V8",
        "M10 12.5h4 M12 12.5v3 M12 15.5l-1.2-1.2 M12 15.5l1.2-1.2",
    )
    val Pin = stroke(
        "pin",
        "M9 4h6l-1 6 3 3H7l3-3z",
        "M12 13v7",
    )
    val Undo = stroke("undo", "M9 6L5 10l4 4", "M5 10h8a5 5 0 0 1 0 10h-3", autoMirror = true)
    val Brush = stroke(
        "brush",
        "M15.5 3.5l5 5L11 18l-4.5.5L7 14z",
        "M5 20.5c2.5-.5 5-1.8 6-4l-2.5-2.5c-2.2 1-3.5 3.5-4 6z",
    )
    val Crop = stroke(
        "crop",
        "M7 3v14h14 M3 7h14v14",
    )
    val Calendar = stroke(
        "calendar",
        "M4 6h16v14H4z M4 10h16 M8 3.5V7 M16 3.5V7",
    )
    val Description = Doc
    val Chart = stroke(
        "chart",
        "M4 4v16h16",
        "M8 16v-4 M12 16V8 M16 16v-6",
    )
    val Visibility = stroke(
        "visibility",
        "M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z",
        "M9.5 12a2.5 2.5 0 1 0 5 0 2.5 2.5 0 0 0-5 0z",
    )
    val Retry = stroke(
        "retry",
        "M20 12a8 8 0 1 1-2.34-5.66 M20 3v5h-5",
        autoMirror = true,
    )
    // IMP-038: ShiinaIcons replacements for the last Material Filled glyphs.
    val Trash = stroke(
        "trash",
        "M4 6h16 M9 6V4h6v2 M6.5 6l.7 13h9.6l.7-13",
        "M10 10.5v6 M14 10.5v6",
    )
    // IMP-038: Play is a media glyph (points right in every locale) - no mirror.
    val Play = stroke(
        "play",
        "M7 4.5L19 12L7 19.5z",
        width = 1.9f,
    )
    val Send = stroke(
        "send",
        "M3.5 11.5L20 3.5L11.5 20l-2.6-6.3z",
        "M8.9 13.7L20 3.5",
        autoMirror = true,
    )
    val ArrowBack = stroke(
        "arrow-back",
        "M20 12H4 M10 6l-6 6 6 6",
        width = 1.9f,
        autoMirror = true,
    )
    val ArrowForward = stroke(
        "arrow-forward",
        "M4 12h16 M14 6l6 6-6 6",
        width = 1.9f,
        autoMirror = true,
    )
    // IMP-038: vertical expand/collapse chevron - no mirror.
    val ChevronUp = stroke(
        "chevron-up",
        "M5 15l7-7 7 7",
    )
}
