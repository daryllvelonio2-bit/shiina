package com.example.shiina.core.screen.map

/** Screen recognition result: which screen [id] it was recognized as, the confidence [confidence], and which skeleton anchors matched [matched]. */
data class Recognition(val id: String, val confidence: Double, val matched: Set<String>)

/**
 * Screen recognition: a pure function with zero model calls. Given the current screen's skeleton text set [texts] (reusing the definition of `RouteAnchors.texts`,
 * digits removed, list contents removed, input boxes removed, user-typed text removed), find the most similar screen in [nodes].
 *
 * Ranking uses one score folded from `(overlap count, coverage, rarity)`: `confidence = coverage x mean rarity`.
 * Coverage = |S intersect anchors| / |anchors|; rarity = sum of 1/max(1, how many screens the text appears on).
 * "Confirm/Back" appear everywhere, and rarity pushes confidence below the threshold -> when unsure, return null rather than guessing (design D2).
 */
object ScreenRecognizer {
    fun identify(texts: Set<String>, nodes: List<ScreenNode>, confidenceMin: Double = 0.5): Recognition? {
        if (nodes.isEmpty() || texts.isEmpty()) return null
        // In how many screens' anchors each skeleton text appears (document frequency)
        val df = nodes.flatMap { it.anchors.keys }.groupingBy { it }.eachCount()

        var best: ScreenNode? = null
        var bestScore = -1.0
        var bestMatched: Set<String> = emptySet()
        var bestOverlap = 0

        for (node in nodes) {
            if (node.anchors.isEmpty()) continue
            val matched = node.anchors.keys.filterTo(linkedSetOf()) { it in texts }
            if (matched.isEmpty()) continue
            val coverage = matched.size.toDouble() / node.anchors.size
            val rarityMean = matched.sumOf { 1.0 / maxOf(1, df[it] ?: 1) } / matched.size
            val score = coverage * rarityMean
            // On a tie in score, take the one with more overlaps
            if (score > bestScore || (score == bestScore && matched.size > bestOverlap)) {
                best = node
                bestScore = score
                bestMatched = matched
                bestOverlap = matched.size
            }
        }

        val node = best ?: return null
        if (bestScore < confidenceMin) return null
        return Recognition(node.id, bestScore, bestMatched)
    }
}
