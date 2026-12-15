package com.example.shiina.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * The host file chooser for WebView's onShowFileChooser: launches the
 * system picker with the page's accept types and delivers the real URIs
 * (or null when cancelled). Registered by BrowserRoot for as long as the
 * browser surface is composed; unregistered when it leaves, so page
 * uploads complete with null instead of hanging.
 */
class PickerFileChooser(private val appContext: Context) : BrowserFileChooser {

    /** Set by the composable host that owns the ActivityResult launcher. */
    @Volatile var launcher: ((intent: Intent) -> Unit)? = null

    /** Pending delivery; completed exactly once through [complete]. */
    @Volatile private var pending: ((Array<Uri>?) -> Unit)? = null

    override fun open(acceptTypes: Array<String>, allowMultiple: Boolean, deliver: (Array<Uri>?) -> Unit) {
        pending = deliver
        val launch = launcher
        if (launch == null) {
            complete(null)
            return
        }
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = acceptTypes.firstOrNull() ?: "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, acceptTypes)
            if (allowMultiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        runCatching { launch(intent) }.onFailure { complete(null) }
    }

    /** Called by the launcher result with the picked URIs (null/empty = cancelled). */
    fun onPicked(uris: List<Uri>) {
        complete(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    private fun complete(uris: Array<Uri>?) {
        val deliver = pending ?: return
        pending = null
        deliver(uris)
    }
}

/**
 * Wires [chooser]'s launcher to a real ActivityResult. Call from the
 * browser root composable; the chooser must be the same instance that
 * is registered in [BrowserFileChooserRegistry].
 */
@Composable
fun RememberBrowserFileChooser(): PickerFileChooser {
    val context = androidx.compose.ui.platform.LocalContext.current
    val chooser = remember(context) { PickerFileChooser(context.applicationContext) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uris = mutableListOf<Uri>()
        result.data?.let { data ->
            data.data?.let { uris += it }
            data.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) clip.getItemAt(i)?.uri?.let { uris += it }
            }
        }
        chooser.onPicked(uris)
    }
    androidx.compose.runtime.SideEffect {
        chooser.launcher = { intent -> launcher.launch(intent) }
    }
    androidx.compose.runtime.DisposableEffect(chooser) {
        onDispose { chooser.launcher = null }
    }
    return chooser
}
