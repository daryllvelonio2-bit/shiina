package com.example.shiina.core.screen.visual

/** The grid and thresholds for the coarse comparison of the two frames around an action (corroboration for judging an action's effect). */
object FrameTuning {
    /** The columns and rows of the picture grid. */
    const val GRID_COLS = 24
    const val GRID_ROWS = 48
    /** A cell counts as changed when its brightness difference exceeds this much. */
    const val CELL_DELTA = 16
    /** At least this many cells (about 1%) of the whole screen must change to count as a visible change. */
    const val FRAME_VISIBLE = 0.01
    /** At least this many cells in the target region must change to count as a visible change in the region. */
    const val REGION_VISIBLE = 0.15
    /** This many changed cells across the whole screen count as a large-area change. */
    const val FRAME_LARGE = 0.25
}
