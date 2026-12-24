package com.example.shiina.chat

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.shiina.core.chat.EmptyIdeas
import com.example.shiina.device.SystemPackages
import com.example.shiina.settings.SettingsLinks
import com.example.shiina.ui.theme.ShiinaIcons
import kotlin.random.Random

/**
 * One example of the empty chat: the chip shows [title], tapping it fills
 * [prompt] into the composer (which asks first when something is already typed).
 * [scene] keeps two examples of the same kind apart, so the three shown are not
 * all food or all social; [key] names the source the example came from.
 * [url], when set, opens that page instead of filling the composer (the
 * GitHub star chip: starring needs the browser/GitHub app, not a chat prompt).
 */
data class Idea(
    val key: String,
    val title: String,
    val prompt: String,
    val icon: ImageVector,
    val scene: String? = null,
    val url: String? = null,
)

/** How many examples the empty chat shows at most (core's [EmptyIdeas.LIMIT]). */
const val EMPTY_IDEAS = EmptyIdeas.LIMIT

/** One curated case: the scene it belongs to, the packages that can take it, and the words. */
data class CaseEntry(val scene: String, val packages: List<String>, val text: String)

/**
 * The curated case list (upstream `assets/chat/empty_ideas.json`, the non-Chinese
 * set): a short, hand-picked list rather than everything that could be said, each
 * line bound to real package names. A line only shows when one of its apps is
 * installed. Shiina ships the English set inline because the app's UI is English;
 * the Chinese set is apps and wording for a Chinese UI.
 */
val caseLibrary: List<CaseEntry> = listOf(
    CaseEntry("food", listOf("com.ubercab.eats"), "Reorder my last Uber Eats order"),
    CaseEntry("shop", listOf("com.amazon.mShop.android.shopping"), "Compare AirPods 4 on Amazon and eBay"),
    CaseEntry("go", listOf("com.google.android.apps.maps"), "Navigate to the nearest EV charger, no tolls"),
    CaseEntry("go", listOf("com.ubercab"), "Get an Uber to JFK Terminal 4"),
    CaseEntry("fun", listOf("com.spotify.music"), "Play my Discover Weekly on Spotify from the top"),
    CaseEntry("fun", listOf("com.netflix.mediaclient"), "Continue the show I was watching on Netflix"),
    CaseEntry("social", listOf("com.whatsapp"), "Tell the family group on WhatsApp I'll be late tonight"),
    CaseEntry("news", listOf("com.reddit.frontpage"), "Summarize today's top post on r/Android"),
    CaseEntry("news", listOf("com.twitter.android"), "What's trending on X right now? Sum it up"),
)

/**
 * A generic fallback example: the words, plus the system action that finds the app
 * which takes it. Every Android phone has something for these, so they fill in when
 * the curated list cannot (none of its apps installed); a phone without one drops it.
 */
private class Seed(val id: String, val text: String, val intent: () -> Intent, val icon: ImageVector)

private val seeds = listOf(
    Seed("maps", "Navigate to the nearest coffee shop", { Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=coffee")) }, ShiinaIcons.Globe),
    Seed("camera", "Open the camera and take a photo", { Intent(MediaStore.ACTION_IMAGE_CAPTURE) }, ShiinaIcons.Ring),
    Seed("sms", "Text Mom: I'm home", { Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")) }, ShiinaIcons.Chats),
    Seed("news", "Search today's tech news", { Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")) }, ShiinaIcons.Search),
    Seed("dark", "Turn on dark mode", { Intent(Settings.ACTION_SETTINGS) }, ShiinaIcons.Moon),
    Seed("music", "Play some relaxing music", { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC) }, ShiinaIcons.Waveform),
    Seed("email", "What do my latest emails say?", { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL) }, ShiinaIcons.Doc),
    Seed("screenshot", "Find my most recent screenshot", { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY) }, ShiinaIcons.Grid),
    Seed("meeting", "Add a meeting tomorrow at 3 pm", { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR) }, ShiinaIcons.Clock),
)

/**
 * Picks the empty chat's examples (upstream `pickIdeas`): at most [EMPTY_IDEAS], taken
 * from the curated list in a random order but wanting a different scene each time;
 * when the installed apps leave it short, [filler] fills the rest. The rule itself is
 * core's [com.example.shiina.core.chat.EmptyIdeas] (pure, JVM-testable); this wrapper
 * only supplies the app's chip type and scene.
 */
fun pickIdeas(library: List<Idea>, random: Random, filler: () -> List<Idea>): List<Idea> =
    EmptyIdeas.pick(library, random, EMPTY_IDEAS, scene = { it.scene }, filler = filler)

/** The permanent extra choice: open Shiina's GitHub repo so it can be starred. */
val githubStarIdea = Idea(
    "star-github", "Star Shiina on GitHub", "Star Shiina on GitHub",
    ShiinaIcons.Star, scene = "github", url = SettingsLinks.SOURCE_URL,
)

/**
 * Builds this phone's examples: the curated cases whose apps are installed, else the
 * generic ones whose system action finds an app, plus [githubStarIdea] last whenever
 * something can open its URL. Reads PackageManager, so call it off the main thread.
 * A phone with nothing to offer gets an empty list, not invented art.
 */
fun loadEmptyIdeas(context: Context, random: Random): List<Idea> {
    val pm = context.packageManager
    fun installed(pkg: String): Boolean = runCatching { pm.getApplicationInfo(pkg, 0); true }.getOrDefault(false)
    fun handler(intent: Intent): String? = runCatching {
        pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }.firstOrNull { it != SystemPackages.FRAMEWORK && !isOwn(context, it) }
    }.getOrNull()

    val library = caseLibrary.mapIndexedNotNull { i, entry ->
        if (entry.packages.none(::installed)) return@mapIndexedNotNull null
        Idea("case-$i", entry.text, entry.text, sceneIcon(entry.scene), entry.scene)
    }
    val picked = pickIdeas(library, random) {
        seeds.mapNotNull { seed ->
            handler(seed.intent()) ?: return@mapNotNull null
            Idea("seed-${seed.id}", seed.text, seed.text, seed.icon)
        }
    }
    val starUrl = githubStarIdea.url ?: return picked
    // M13: three example chips total; the star chip takes the third slot.
    val capped = picked.take(EMPTY_IDEAS - 1)
    return if (handler(Intent(Intent.ACTION_VIEW, Uri.parse(starUrl))) != null) {
        capped + githubStarIdea
    } else {
        picked
    }
}

/** Shiina itself (and its debug builds) is never the app an example is about. */
private fun isOwn(context: Context, pkg: String): Boolean =
    pkg == context.packageName || pkg.startsWith("com.example.shiina")

/** The icon of a scene, from the app's own outline set. */
fun sceneIcon(scene: String): ImageVector = when (scene) {
    "food" -> ShiinaIcons.Ring
    "shop" -> ShiinaIcons.Cube
    "go" -> ShiinaIcons.Globe
    "fun" -> ShiinaIcons.Waveform
    "social" -> ShiinaIcons.Chats
    "news" -> ShiinaIcons.Search
    else -> ShiinaIcons.Sparkles
}
