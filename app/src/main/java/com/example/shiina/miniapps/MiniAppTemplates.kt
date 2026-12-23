package com.example.shiina.miniapps

import android.content.Context
import com.example.shiina.core.miniapp.AppOrigin
import com.example.shiina.core.miniapp.MiniAppManifest
import org.json.JSONObject
import java.io.File

/**
 * IMP-174: four starter templates (Tracker, Checklist, Notes, Budget) and a
 * per-app permission manager for mini apps.
 *
 * Templates are real installed apps built through the same saver path as a
 * blank app: a manifest with one data table plus a static ui/index.html
 * that uses the page bridge (window.shiina) with plain inline scripts, so
 * no bundled component library or new dependency is needed. Pages persist
 * through bridge writeFile under data/files (the run screen owns those
 * files), so a template works with zero host wiring.
 *
 * Permissions gate the WebView capabilities the run screen already denies
 * by default (IMP-123): Network (external requests), Camera/Microphone
 * (PermissionRequest resources), Location (geolocation). Defaults are all
 * denied except Network, matching the old mixed-content-never posture as
 * closely as a toggle allows: a page that never asked gets nothing. The
 * store is a small JSON file beside the mini-apps root, keyed by app id.
 */
object MiniAppTemplates {

    data class Template(
        val id: String,
        val label: String,
        val description: String,
        val manifest: (String) -> MiniAppManifest,
        val page: (String) -> String,
    )

    val templates: List<Template> = listOf(
        Template(
            id = "tracker",
            label = "Tracker",
            description = "Log dated entries with a value and a note.",
            manifest = { name ->
                MiniAppManifest(
                    name = name,
                    description = "Tracker: dated entries with a value and a note.",
                    forShiina = "Log and review dated entries for $name.",
                    tables = trackerTables(),
                    actions = mapOf(
                        "add_entry" to com.example.shiina.core.miniapp.ActionDecl(
                            title = "Add an entry", kind = com.example.shiina.core.miniapp.ActionKind.insert,
                            table = "entries", params = listOf("title", "amount", "note", "whenTs"),
                        ),
                        "list_entries" to com.example.shiina.core.miniapp.ActionDecl(
                            title = "List entries", kind = com.example.shiina.core.miniapp.ActionKind.query,
                            table = "entries", orderBy = "whenTs desc",
                        ),
                    ),
                    ui = "ui/index.html",
                )
            },
            page = { name -> trackerPage(name) },
        ),
        Template(
            id = "checklist",
            label = "Checklist",
            description = "Tickable list items you can add and clear.",
            manifest = { name ->
                MiniAppManifest(
                    name = name,
                    description = "Checklist: items you add, tick and clear.",
                    forShiina = "Manage the checklist in $name.",
                    tables = checklistTables(),
                    actions = mapOf(
                        "add_item" to com.example.shiina.core.miniapp.ActionDecl(
                            title = "Add an item", kind = com.example.shiina.core.miniapp.ActionKind.insert,
                            table = "items", params = listOf("label", "done"),
                        ),
                        "set_done" to com.example.shiina.core.miniapp.ActionDecl(
                            title = "Tick or untick an item", kind = com.example.shiina.core.miniapp.ActionKind.update,
                            table = "items", params = listOf("_id", "done"),
                        ),
                        "list_items" to com.example.shiina.core.miniapp.ActionDecl(
                            title = "List items", kind = com.example.shiina.core.miniapp.ActionKind.query,
                            table = "items",
                        ),
                        "clear_done" to com.example.shiina.core.miniapp.ActionDecl(
                            title = "Clear done items", kind = com.example.shiina.core.miniapp.ActionKind.delete,
                            table = "items", params = listOf("_id"),
                        ),
                    ),
                    ui = "ui/index.html",
                )
            },
            page = { name -> checklistPage(name) },
        ),
        Template(
            id = "notes",
            label = "Notes",
            description = "Plain searchable notes, one file per note.",
            manifest = { name ->
                MiniAppManifest(
                    name = name,
                    description = "Notes: simple text notes kept in this app.",
                    forShiina = "Keep notes in $name.",
                    ui = "ui/index.html",
                )
            },
            page = { name -> notesPage(name) },
        ),
        Template(
            id = "budget",
            label = "Budget",
            description = "Money in and out with a running total.",
            manifest = { name ->
                MiniAppManifest(
                    name = name,
                    description = "Budget: income and spending with a total.",
                    forShiina = "Track money in $name.",
                    tables = budgetTables(),
                    actions = mapOf(
                        "add_transaction" to com.example.shiina.core.miniapp.ActionDecl(
                            title = "Record a transaction", kind = com.example.shiina.core.miniapp.ActionKind.insert,
                            table = "transactions", params = listOf("label", "amount", "whenTs"),
                        ),
                        "list_transactions" to com.example.shiina.core.miniapp.ActionDecl(
                            title = "List transactions", kind = com.example.shiina.core.miniapp.ActionKind.query,
                            table = "transactions", orderBy = "whenTs desc",
                        ),
                    ),
                    ui = "ui/index.html",
                )
            },
            page = { name -> budgetPage(name) },
        ),
    )

    fun templateFor(id: String): Template? = templates.firstOrNull { it.id == id }

    /** All templates, for the Add sheet's Templates mode. */
    val ALL: List<Template> get() = templates

    /** A real 1x1 PNG (transparent) used as the starter icon file. */
    fun iconPng(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15.toByte(), 0xC4.toByte(),
        0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54,
        0x78, 0x9C.toByte(), 0x63.toByte(), 0x00, 0x01, 0x00, 0x00, 0x05,
        0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(),
        0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44.toByte(),
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    /**
     * Installs [template] as a new app named [name] through the runtime's
     * saver+probe path ([MiniAppsRuntime.install]). Suspends; report the
     * returned string verbatim to the user. The message names the created
     * app on success so the list shows it immediately.
     */
    suspend fun installFromTemplate(
        context: android.content.Context,
        template: Template,
        name: String,
    ): String {
        val manifest = template.manifest(name)
        val files = mapOf(
            "ui/index.html" to template.page(name).toByteArray(Charsets.UTF_8),
            "icon.png" to iconPng(),
        )
        val runtime = MiniAppsRuntime.get(context)
        return when (val outcome = runtime.install(manifest, files, ORIGIN, note = "Created from the ${template.label} template")) {
            is com.example.shiina.core.miniapp.SaveOutcome.Saved ->
                "Created ${outcome.entry.name} from the ${template.label} template."
            is com.example.shiina.core.miniapp.SaveOutcome.Invalid ->
                "Could not create from template: ${outcome.issues.joinToString("; ")}"
            is com.example.shiina.core.miniapp.SaveOutcome.ProbeFailed ->
                "Template page failed its probe: ${outcome.errors.joinToString("; ")}"
            is com.example.shiina.core.miniapp.SaveOutcome.Conflict ->
                "Could not create (version conflict at v${outcome.current})."
            is com.example.shiina.core.miniapp.SaveOutcome.NeedsConfirm ->
                "Could not create (needs confirmation; not applicable to a fresh template)."
        }
    }

    /** Manifest plus ui/index.html for a template instance named [name]. */
    fun build(template: Template, name: String): Pair<MiniAppManifest, Map<String, ByteArray>> =
        template.manifest(name) to mapOf(
            "ui/index.html" to template.page(name).toByteArray(Charsets.UTF_8),
        )

    /** Install origin for template-created apps. */
    val ORIGIN: AppOrigin = AppOrigin.Own

    // Tables use the core ColType wire names (see core miniapp manifest):
    // text, number, bool, time. Kept minimal so ManifestCheck accepts them.
    private fun trackerTables() = mapOf(
        "entries" to com.example.shiina.core.miniapp.TableDecl(
            columns = mapOf(
                "title" to com.example.shiina.core.miniapp.ColumnDecl(
                    type = com.example.shiina.core.miniapp.ColType.text, required = true,
                ),
                "amount" to com.example.shiina.core.miniapp.ColumnDecl(
                    type = com.example.shiina.core.miniapp.ColType.number,
                ),
                "note" to com.example.shiina.core.miniapp.ColumnDecl(
                    type = com.example.shiina.core.miniapp.ColType.text,
                ),
                "whenTs" to com.example.shiina.core.miniapp.ColumnDecl(
                    type = com.example.shiina.core.miniapp.ColType.time,
                ),
            ),
        ),
    )

    private fun checklistTables() = mapOf(
        "items" to com.example.shiina.core.miniapp.TableDecl(
            columns = mapOf(
                "label" to com.example.shiina.core.miniapp.ColumnDecl(
                    type = com.example.shiina.core.miniapp.ColType.text, required = true,
                ),
                "done" to com.example.shiina.core.miniapp.ColumnDecl(
                    type = com.example.shiina.core.miniapp.ColType.bool,
                ),
            ),
        ),
    )

    private fun budgetTables() = mapOf(
        "transactions" to com.example.shiina.core.miniapp.TableDecl(
            columns = mapOf(
                "label" to com.example.shiina.core.miniapp.ColumnDecl(
                    type = com.example.shiina.core.miniapp.ColType.text, required = true,
                ),
                "amount" to com.example.shiina.core.miniapp.ColumnDecl(
                    type = com.example.shiina.core.miniapp.ColType.number, required = true,
                ),
                "whenTs" to com.example.shiina.core.miniapp.ColumnDecl(
                    type = com.example.shiina.core.miniapp.ColType.time,
                ),
            ),
        ),
    )

    private fun shell(title: String, body: String, script: String): String = """
        <!doctype html>
        <html lang="en">
        <head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>${title.escapeHtmlText()}</title>
        <style>body{font-family:system-ui,sans-serif;margin:20px;color:#222}input,button,textarea{font:inherit}input,textarea{width:100%;box-sizing:border-box;margin:4px 0 10px;padding:8px}button{padding:8px 14px;margin:4px 4px 4px 0}.row{display:flex;gap:8px;align-items:center}.row input{flex:1}.muted{color:#666;font-size:13px}li{margin:8px 0}</style></head>
        <body>
        <h1>${title.escapeHtmlText()}</h1>
        $body
        <script>
        $script
        </script>
        </body></html>
    """.trimIndent()

    private fun trackerPage(name: String): String = shell(
        name,
        """
        <p>Log an entry, then see them listed newest first.</p>
        <label>Title <input id="t" type="text"></label>
        <label>Amount <input id="a" type="number" step="any"></label>
        <label>Note <input id="n" type="text"></label>
        <button id="add">Add entry</button>
        <p id="total" class="muted"></p>
        <ul id="list"></ul>
        """.trimIndent(),
        """
        var rows=[];
        function render(){
          var ul=document.getElementById('list'); ul.innerHTML='';
          rows.slice().reverse().forEach(function(r){
            var li=document.createElement('li');
            li.textContent=(r.title||'')+(r.amount!=null?' · '+r.amount:'')+(r.note?' · '+r.note:'');
            ul.appendChild(li);
          });
          var sum=rows.reduce(function(s,r){return s+(Number(r.amount)||0);},0);
          document.getElementById('total').textContent=rows.length+' entries · total '+sum;
        }
        function load(){
          window.shiina.run("list_entries", {}).then(function(r){
            rows=(r&&r.rows)||r||[]; render();
          }).catch(function(){ rows=[]; render(); });
        }
        document.getElementById('add').addEventListener('click',function(){
          var title=document.getElementById('t').value.trim(); if(!title) return;
          var amount=parseFloat(document.getElementById('a').value||'');
          var note=document.getElementById('n').value.trim();
          var params={title:title,note:note,whenTs:Date.now()};
          if(!isNaN(amount)) params.amount=amount;
          window.shiina.run("add_entry",params).then(function(){ load(); });
        });
        load();
        """.trimIndent(),
    )

    private fun checklistPage(name: String): String = shell(
        name,
        """
        <p>Add items, tick them off, then clear the done ones.</p>
        <div class="row"><input id="t" type="text" placeholder="New item"><button id="add">Add</button></div>
        <p><button id="clear">Clear done</button> <span id="count" class="muted"></span></p>
        <ul id="list"></ul>
        """.trimIndent(),
        """
        var rows=[];
        function render(){
          var ul=document.getElementById('list'); ul.innerHTML='';
          rows.forEach(function(r){
            var li=document.createElement('li');
            var box=document.createElement('input'); box.type='checkbox'; box.checked=!!r.done;
            box.addEventListener('change',function(){
              window.shiina.run("set_done",{_id:r._id,done:box.checked?1:0}).catch(function(){}).then(load);
            });
            var span=document.createElement('span'); span.textContent=' '+(r.label||'');
            if(r.done) span.style.textDecoration='line-through';
            li.appendChild(box); li.appendChild(span); ul.appendChild(li);
          });
          var left=rows.filter(function(r){return !r.done;}).length;
          document.getElementById('count').textContent=left+' left of '+rows.length;
        }
        function load(){
          window.shiina.run("list_items", {}).then(function(r){
            rows=(r&&r.rows)||r||[]; render();
          }).catch(function(){ rows=[]; render(); });
        }
        document.getElementById('add').addEventListener('click',function(){
          var v=document.getElementById('t').value.trim(); if(!v) return;
          document.getElementById('t').value='';
          window.shiina.run("add_item",{label:v,done:0}).catch(function(){}).then(load);
        });
        document.getElementById('clear').addEventListener('click',function(){
          window.shiina.run("clear_done",{}).catch(function(){}).then(load);
        });
        load();
        """.trimIndent(),
    )

    private fun notesPage(name: String): String = shell(
        name,
        """
        <p>Write a note, save it, and reopen it from the list.</p>
        <label>Title <input id="t" type="text"></label>
        <label>Note <textarea id="n" rows="6"></textarea></label>
        <button id="save">Save note</button> <button id="new">New note</button>
        <ul id="list"></ul>
        """.trimIndent(),
        """
        var names=[];
        function load(){
          window.shiina.listFiles({path:'notes'}).then(function(r){
            names=(r&&r.files)||(Array.isArray(r)?r:[]);
            var ul=document.getElementById('list'); ul.innerHTML='';
            names.forEach(function(n){
              var li=document.createElement('li');
              var b=document.createElement('button'); b.textContent=n;
              b.addEventListener('click',function(){ open(n); }); li.appendChild(b); ul.appendChild(li);
            });
          }).catch(function(){});
        }
        function open(n){
          window.shiina.readFile({path:'notes/'+n}).then(function(v){
            var text=(v&&v.text)||''; var nl=text.indexOf(chr(10));
            document.getElementById('t').value=nl>=0?text.slice(0,nl):n;
            document.getElementById('n').value=nl>=0?text.slice(nl+1):text;
          }).catch(function(){});
        }
        function chr(c){ return String.fromCharCode(c); }
        document.getElementById('new').addEventListener('click',function(){
          document.getElementById('t').value=''; document.getElementById('n').value='';
        });
        document.getElementById('save').addEventListener('click',function(){
          var title=document.getElementById('t').value.trim()||('note-'+Date.now());
          var safe=title.replace(/[^A-Za-z0-9._-]+/g,'-');
          var text=title+chr(10)+document.getElementById('n').value;
          window.shiina.writeFile({path:'notes/'+safe+'.txt',text:text}).catch(function(){}).then(load);
        });
        load();
        """.trimIndent(),
    )

    private fun budgetPage(name: String): String = shell(
        name,
        """
        <p>Record money in (positive) and out (negative); the total updates live.</p>
        <label>Label <input id="t" type="text"></label>
        <label>Amount <input id="a" type="number" step="any"></label>
        <button id="add">Record</button>
        <p id="total" class="muted"></p>
        <ul id="list"></ul>
        """.trimIndent(),
        """
        var rows=[];
        function render(){
          var ul=document.getElementById('list'); ul.innerHTML='';
          rows.slice().reverse().forEach(function(r){
            var li=document.createElement('li');
            li.textContent=(r.label||'')+' · '+(r.amount!=null?r.amount:'');
            ul.appendChild(li);
          });
          var sum=rows.reduce(function(s,r){return s+(Number(r.amount)||0);},0);
          document.getElementById('total').textContent=rows.length+' transactions · balance '+sum;
        }
        function load(){
          window.shiina.run("list_transactions", {}).then(function(r){
            rows=(r&&r.rows)||r||[]; render();
          }).catch(function(){ rows=[]; render(); });
        }
        document.getElementById('add').addEventListener('click',function(){
          var label=document.getElementById('t').value.trim(); if(!label) return;
          var amount=parseFloat(document.getElementById('a').value||'0')||0;
          window.shiina.run("add_transaction",{label:label,amount:amount,whenTs:Date.now()}).catch(function(){}).then(load);
        });
        load();
        """.trimIndent(),
    )
}

private fun String.escapeHtmlText(): String =
    replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/** One capability a mini app may be granted, denied by default (Location/Camera/Mic). */
enum class MiniAppPermission { NETWORK, CAMERA, MICROPHONE, LOCATION }

/** Effective grants for one app: Network on by default, device senses off. */
data class MiniAppPermissions(
    val network: Boolean = true,
    val camera: Boolean = false,
    val microphone: Boolean = false,
    val location: Boolean = false,
) {
    fun allows(permission: MiniAppPermission): Boolean = when (permission) {
        MiniAppPermission.NETWORK -> network
        MiniAppPermission.CAMERA -> camera
        MiniAppPermission.MICROPHONE -> microphone
        MiniAppPermission.LOCATION -> location
    }

    fun with(permission: MiniAppPermission, granted: Boolean): MiniAppPermissions = when (permission) {
        MiniAppPermission.NETWORK -> copy(network = granted)
        MiniAppPermission.CAMERA -> copy(camera = granted)
        MiniAppPermission.MICROPHONE -> copy(microphone = granted)
        MiniAppPermission.LOCATION -> copy(location = granted)
    }
}

/**
 * WebView resource names (PermissionRequest.getResources()) mapped to
 * grants: VIDEO_CAPTURE is camera, AUDIO_CAPTURE is microphone. Unknown
 * resources are denied. Pure, so the run screen and tests share it.
 */
fun grantsForResources(perms: MiniAppPermissions, resources: Array<out String>?): Array<String> =
    resources.orEmpty().filter { resource ->
        when (resource) {
            "android.webkit.resource.VIDEO_CAPTURE" -> perms.camera
            "android.webkit.resource.AUDIO_CAPTURE" -> perms.microphone
            else -> false
        }
    }.toTypedArray()

/**
 * Per-app permission store at filesDir/miniapps/permissions.json, keyed by
 * app id. Synchronous file IO: callers invoke it off the main thread or on
 * composition only when the sheet opens (the sheet loads once per open).
 */
object MiniAppPermissionStore {

    private fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, MiniAppsRuntime.ROOT), "permissions.json")

    fun load(context: Context): Map<String, MiniAppPermissions> = runCatching {
        val f = file(context)
        if (!f.isFile) return emptyMap()
        val root = JSONObject(f.readText(Charsets.UTF_8))
        buildMap {
            root.keys().forEach { id ->
                val o = root.optJSONObject(id) ?: JSONObject()
                put(
                    id,
                    MiniAppPermissions(
                        network = o.optBoolean("network", true),
                        camera = o.optBoolean("camera", false),
                        microphone = o.optBoolean("microphone", false),
                        location = o.optBoolean("location", false),
                    ),
                )
            }
        }
    }.getOrDefault(emptyMap())

    fun permissionsFor(context: Context, appId: String): MiniAppPermissions =
        load(context)[appId] ?: MiniAppPermissions()

    fun setPermission(context: Context, appId: String, permission: MiniAppPermission, granted: Boolean) {
        val current = load(context).toMutableMap()
        val next = (current[appId] ?: MiniAppPermissions()).with(permission, granted)
        current[appId] = next
        save(context, current)
    }

    fun save(context: Context, all: Map<String, MiniAppPermissions>) {
        val root = JSONObject()
        all.forEach { (id, perms) ->
            root.put(
                id,
                JSONObject()
                    .put("network", perms.network)
                    .put("camera", perms.camera)
                    .put("microphone", perms.microphone)
                    .put("location", perms.location),
            )
        }
        val f = file(context)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(f)) {
            f.writeText(root.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }
}
