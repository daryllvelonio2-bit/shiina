package com.example.shiina.core.remote

/**
 * IMP-186: the browser console page served at `/companion` (and
 * `/companion/`). The page itself is static HTML; it talks to the
 * existing authenticated JSON routes with the bearer token the user
 * pastes in — the token lives only in page memory (typed field,
 * never localStorage/sessionStorage, never in a URL), so closing the
 * tab forgets it. Same-origin only: the front door's browser check
 * (see [RemoteAccess]) admits this page and its own API calls and
 * keeps foreign origins out.
 *
 * Data comes from the routes already mounted by the endpoints:
 * conversations/running/turns from [CompanionApi], the detailed
 * history (runs, span bodies) from the top-level history routes
 * (`/history/*`, the alias in [RemoteEndpoints]), and task files
 * from the task files route (`limit`+`offset` chunk download).
 * History paths are same-origin top-level, not under [API] — a
 * `/api/v1/history/...` fetch would only resolve while the page is
 * served under the API root, never from `/companion`.
 * Plain string building only, so `:core` needs no template engine.
 * Every server string is rendered via textContent (never innerHTML),
 * so conversation text cannot inject markup into the page.
 */
object CompanionPage {
    const val PATH = "/companion"

    fun owns(path: String): Boolean = path == PATH || path == "$PATH/"

    /** Content type for the console page. */
    const val CONTENT_TYPE = "text/html; charset=utf-8"

    /** The page; [apiRoot] is where the task/companion API lives. Escaped by construction (no interpolation of user data). */
    fun html(apiRoot: String = RemoteTaskApi.ROOT): String {
        val root = apiRoot.trimEnd('/')
        // IMP-186: history lives at the top-level `/history` alias (RemoteEndpoints), not under the
        // API root. When the caller passes a custom apiRoot, history stays beside it under `$root/history`;
        // with the default console mount historyPath() maps to the top-level `/history`.
        val histRoot = if (root == RemoteTaskApi.ROOT) "" else root
        return """
<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer">
<title>Shiina companion</title>
<style>
body{font-family:system-ui,sans-serif;margin:16px;line-height:1.45}
input{width:100%;box-sizing:border-box;padding:8px}
.card{border:1px solid #888;border-radius:10px;padding:10px;margin:8px 0;white-space:pre-wrap;word-break:break-word}
button{padding:8px 12px;margin:2px 0}
.muted{color:#666;font-size:.9em}
.turn{border:1px solid #bbb;border-radius:10px;padding:10px;margin:8px 0}
.turn .q{font-weight:600;white-space:pre-wrap;word-break:break-word}
.turn .a{white-space:pre-wrap;word-break:break-word}
</style>
</head><body>
<h1>Shiina companion</h1>
<p>Read-only view of this phone's conversations, history and running tasks, plus task file downloads.
Paste the companion bearer token from the phone's CLI companion page. It stays in this page's memory only
(never saved, never put in a URL) and is forgotten when the tab closes.</p>
<label>Bearer token <input id="t" type="password" autocomplete="off" spellcheck="false"></label>
<p><button id="load">Load</button> <span id="status" class="muted"></span></p>
<p class="muted">Re-loading re-fetches running tasks, conversations, history list and task files — handy while a run is in flight;
call Load again for a fresh snapshot. The poll below refreshes running tasks every 10 seconds when they are loaded.</p>
<h2>Running tasks</h2><div id="running">Not loaded.</div>
<h2>Conversations</h2><p class="muted">Open a conversation to read its turns; use History for run detail.</p><div id="conversations">Not loaded.</div>
<h2>History</h2><div id="history">Load first, then open a run from a turn below.</div>
<h2>Task file download</h2>
<p class="muted">Pick a task, then its files appear here with a download button each
(chunked via the files route). Or enter ids manually below.</p>
<p><button id="refreshFiles">Load task files</button> <span id="dlout" class="muted">Files come from the task files route, in chunks.</span></p>
<div id="taskFiles">Not loaded.</div>
<p class="muted">Task id <input id="dlTask" style="width:auto" placeholder="task id"> file id <input id="dlFile" style="width:auto" placeholder="file id"> <button id="dl">Download</button></p>
<p class="muted">Upload a file to this phone, then start a task naming the returned upload id in its attachments.
<input id="upName" style="width:auto" placeholder="file name"> <input id="upFile" type="file"> <button id="up">Upload</button> <span id="upout" class="muted"></span></p>
<script>
const API = "$root";
const HIST = "$histRoot";
function historyPath(p){ return HIST + p; }
function token(){ return document.getElementById('t').value.trim(); }
function setStatus(s){ document.getElementById('status').textContent = s || ''; }
async function get(p, accept){
  const t = token();
  const headers = {'Authorization':'Bearer '+t};
  if(accept) headers['Accept'] = accept;
  // IMP-186: history paths are top-level, not under the API root; everything else rides API.
  const url = p.startsWith('/history') ? historyPath(p) : API + p;
  const r = await fetch(url, {headers});
  if(!r.ok){ let m = 'HTTP '+r.status; try{ const e = await r.json(); if(e && e.error && e.error.message) m += ' '+e.error.message; }catch(_){} throw new Error(m); }
  return r.json();
}
// All server text goes through textContent: conversation text is data, never markup.
function el(tag, cls, text){ const d = document.createElement(tag); if(cls) d.className = cls; if(text != null) d.textContent = text; return d; }
function card(lines){ return el('div','card', lines.filter(x => x != null && x !== '').join(' — ')); }
function btn(label, fn){ const b = document.createElement('button'); b.textContent = label; b.onclick = fn; return b; }
function br(){ return document.createElement('br'); }

async function loadRunning(){
  const runEl = document.getElementById('running'); runEl.textContent = 'Loading…';
  const r = await get('/running');
  runEl.textContent = '';
  const list = r.running || [];
  list.forEach(x => runEl.appendChild(card([x.goal || '(task)', x.status, x.progress, x.question, x.needs_you ? 'needs you' : ''])));
  if(!list.length) runEl.textContent = 'No tasks running.';
}

async function loadConversations(){
  const convEl = document.getElementById('conversations'); convEl.textContent = 'Loading…';
  const c = await get('/conversations?limit=50');
  convEl.textContent = '';
  const list = c.conversations || [];
  list.forEach(x => {
    const wrap = el('div');
    const b = btn((x.title || x.conversation) + ' (' + (x.turn_count || 0) + ' turns)', async () => {
      try{
        const p = await get('/conversations/' + encodeURIComponent(x.conversation) + '?limit=10');
        renderTurns(convEl, p, x.conversation);
      }catch(e){ setStatus('Failed: ' + e.message); }
    });
    wrap.appendChild(b); wrap.appendChild(br());
    convEl.appendChild(wrap);
  });
  if(!list.length) convEl.textContent = 'No conversations yet.';
}

function renderTurns(convEl, p, convId){
  convEl.textContent = '';
  convEl.appendChild(el('h3', null, (p.title || convId) + ' — ' + (p.total || 0) + ' turns, showing ' + ((p.turns || []).length) + ' (latest page)'));
  const back = btn('Back to conversations', loadConversations);
  convEl.appendChild(back); convEl.appendChild(br());
  (p.turns || []).forEach(t => {
    const box = el('div','turn');
    box.appendChild(el('div','q', 'You: ' + (t.user_text || '')));
    box.appendChild(el('div','a', (t.outcome || '') + (t.note ? '\n' + t.note : '')));
    const meta = [t.status, t.run_id ? 'run ' + t.run_id : ''].filter(Boolean).join(' · ');
    if(meta) box.appendChild(el('div','muted', meta));
    if(t.truncated) box.appendChild(el('div','muted', 'Text truncated for the console; use History for run detail.'));
    if(t.run_id){
      const hb = btn('History: run detail', async () => {
        try{ await loadRunHistory(convId, t.run_id); }
        catch(e){ setStatus('Failed: ' + e.message); }
      });
      box.appendChild(hb);
    }
    convEl.appendChild(box);
  });
}

// History sync: the detailed read model (turns with run ids, run events/rows, span bodies).
// Paths mirror the top-level history alias: conversations, turns, runs, bodies.
async function loadRunHistory(convId, runId){
  const h = document.getElementById('history'); h.textContent = 'Loading…';
  const r = await get('/history/conversations/' + encodeURIComponent(convId) + '/runs/' + encodeURIComponent(runId) + '?limit=50');
  h.textContent = '';
  h.appendChild(el('h3', null, 'Run ' + runId + ' in ' + convId));
  h.appendChild(el('div','muted', 'recording: ' + (r.recording ? 'yes' : 'no') + ' · trace: ' + (r.trace_available ? 'yes' : 'no') + ' · record: ' + (r.record_available ? 'yes' : 'no')));
  const events = r.events || [];
  if(r.trace_status) h.appendChild(el('div','muted', 'trace status: ' + r.trace_status));
  events.forEach(ev => h.appendChild(card([ev.type, ev.detail])));
  if(!events.length) h.appendChild(el('div', null, 'No events.'));
  const rows = r.rows || [];
  rows.forEach(row => {
    const box = el('div','card');
    box.appendChild(el('div', null, (row.name || row.id || 'step') + ' — ' + (row.status || '') + (row.duration_ms != null ? ' · ' + row.duration_ms + ' ms' : '')));
    if(row.input) box.appendChild(el('div','muted', 'in: ' + row.input));
    if(row.difference) box.appendChild(el('div','muted', 'diff: ' + row.difference));
    box.appendChild(el('div','muted', 'id: ' + (row.id || '')));
    const bodyId = (row.id || '');
    if(bodyId.length === 16 && !/[^a-f0-9]/.test(bodyId)){
      const bodyOut = el('div','muted','');
      box.appendChild(bodyOut);
      box.appendChild(btn('Body', async () => {
        try{
          const parts = []; let off = 0;
          for(;;){
            const bp = await get('/history/conversations/' + encodeURIComponent(convId) + '/runs/' + encodeURIComponent(runId) + '/bodies/' + encodeURIComponent(bodyId) + '?offset=' + off + '&limit=3000');
            parts.push(bp.text || '');
            if(bp.next_offset == null) break;
            off = bp.next_offset;
          }
          bodyOut.textContent = parts.join('');
        }catch(e){ setStatus('Failed: ' + e.message); }
      }));
    }
    h.appendChild(box);
  });
  if(!rows.length) h.appendChild(el('div','muted', 'No trace rows.'));
}

async function loadHistoryList(){
  const h = document.getElementById('history'); h.textContent = 'Loading…';
  const r = await get('/history/conversations?limit=50');
  h.textContent = '';
  const list = r.conversations || [];
  list.forEach(x => {
    const wrap = el('div');
    const b = btn((x.title || x.id) + ' — history turns', async () => {
      try{
        const p = await get('/history/conversations/' + encodeURIComponent(x.id) + '?limit=10');
        renderHistoryTurns(h, p);
      }catch(e){ setStatus('Failed: ' + e.message); }
    });
    wrap.appendChild(b); wrap.appendChild(br());
    h.appendChild(wrap);
  });
  if(!list.length) h.textContent = 'No history yet.';
}

function renderHistoryTurns(h, p){
  h.textContent = '';
  h.appendChild(el('h3', null, 'History: ' + (p.conversation || '') + ' — ' + (p.total || 0) + ' turns'));
  const lb = btn('History list', loadHistoryList); h.appendChild(lb); h.appendChild(br());
  (p.turns || []).forEach(t => {
    const box = el('div','turn');
    box.appendChild(el('div','q', 'You: ' + (t.goal || '')));
    box.appendChild(el('div','a', t.answer || ''));
    const meta = [t.status, t.run_id ? 'run ' + t.run_id : '', t.reason ? 'reason: ' + t.reason : ''].filter(Boolean).join(' · ');
    if(meta) box.appendChild(el('div','muted', meta));
    if(t.run_id){
      box.appendChild(btn('Run detail', async () => {
        try{ await loadRunHistory(p.conversation, t.run_id); }
        catch(e){ setStatus('Failed: ' + e.message); }
      }));
    }
    h.appendChild(box);
  });
  if(!(p.turns || []).length) h.appendChild(el('div', null, 'No turns.'));
}

// Task file download: GET /api/v1/tasks/{task}/files/{file}?offset=N returns base64 chunks.
async function downloadChunked(task, file, name, out){
  out.textContent = 'Downloading ' + (name || file) + '…';
  const parts = []; let offset = 0; let total = null;
  for(;;){
    const r = await get('/tasks/' + encodeURIComponent(task) + '/files/' + encodeURIComponent(file) + '?offset=' + offset);
    const data = r.data || '';
    const bin = atob(data);
    const bytes = new Uint8Array(bin.length);
    for(let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    parts.push(bytes);
    if(typeof r.size === 'number') total = r.size;
    const next = (r.next_offset == null ? null : r.next_offset);
    if(next == null) break;
    offset = next;
    if(total != null && offset >= total) break;
  }
  let len = 0; parts.forEach(p => len += p.length);
  const all = new Uint8Array(len); let at = 0;
  parts.forEach(p => { all.set(p, at); at += p.length; });
  const url = URL.createObjectURL(new Blob([all]));
  const a = document.createElement('a'); a.href = url; a.download = name || file;
  document.body.appendChild(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
  out.textContent = 'Downloaded ' + len + ' bytes.';
}

async function downloadFile(){
  const task = document.getElementById('dlTask').value.trim();
  const file = document.getElementById('dlFile').value.trim();
  const out = document.getElementById('dlout');
  if(!task || !file){ out.textContent = 'Enter a task id and a file id (or pick a file above).'; return; }
  try{ await downloadChunked(task, file, file, out); }
  catch(e){ out.textContent = 'Failed: ' + e.message; }
}
document.getElementById('dl').onclick = downloadFile;

// IMP-186 (verify): upload (POST /api/v1/uploads, then chunked appends) so
// the console honors the full "view history, stream runs, upload/download
// files cleanly" expansion instead of download-only. Chunks are base64;
// the server caps each at 128 KiB raw and keeps uploads owner-scoped.
async function uploadFile(){
  const nameEl = document.getElementById('upName');
  const fileEl = document.getElementById('upFile');
  const out = document.getElementById('upout');
  const file = fileEl.files && fileEl.files[0];
  const name = (nameEl.value.trim() || (file && file.name) || '');
  if(!file || !name){ out.textContent = 'Pick a file (and a name if it has none).'; return; }
  try{
    const reg = await postJson('/uploads', {name: name, size: file.size});
    const id = reg.upload_id;
    let offset = 0;
    const CHUNK = 128 * 1024;
    while(offset < file.size){
      const part = await file.slice(offset, Math.min(offset + CHUNK, file.size)).arrayBuffer();
      const bytes = new Uint8Array(part);
      let bin = '';
      for(let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
      const b64 = btoa(bin);
      const r = await postJson('/uploads/' + encodeURIComponent(id), {offset: offset, data: b64});
      offset = r.next_offset;
    }
    out.textContent = 'Uploaded ' + file.size + ' bytes as upload ' + id + ' — start a task with this id in attachments.';
  }catch(e){ out.textContent = 'Failed: ' + e.message; }
}
async function postJson(p, obj){
  const t = token();
  const r = await fetch(API + p, {method:'POST', headers:{'Authorization':'Bearer '+t, 'Content-Type':'application/json', 'Accept':'application/json'}, body: JSON.stringify(obj)});
  if(!r.ok){ let m = 'HTTP '+r.status; try{ const e = await r.json(); if(e && e.error && e.error.message) m += ' '+e.error.message; }catch(_){} throw new Error(m); }
  return r.json();
}
document.getElementById('up').onclick = uploadFile;

// IMP-186: the task list (GET /tasks?limit=50) carries each task's files
// (id/name/size in the task status), so the console offers a picker with a
// download button per file instead of asking the user to type ids by hand.
// The manual ids above stay as a fallback.
async function loadTaskFiles(){
  const box = document.getElementById('taskFiles');
  const out = document.getElementById('dlout');
  box.textContent = 'Loading tasks…';
  try{
    const r = await get('/tasks?limit=50');
    const tasks = r.tasks || [];
    box.textContent = '';
    let any = false;
    tasks.forEach(t => {
      const files = t.files || [];
      if(!files.length) return;
      any = true;
      box.appendChild(el('div', null, 'Task ' + (t.task_id || '') + ' — ' + (t.goal || '') + ' (' + (t.status || '') + ')'));
      files.forEach(f => {
        const row = el('div');
        row.appendChild(el('span', null, (f.name || f.id) + ' (' + (f.size != null ? f.size + ' bytes' : '') + ') '));
        row.appendChild(btn('Download', async () => {
          document.getElementById('dlTask').value = t.task_id || '';
          document.getElementById('dlFile').value = f.id || '';
          try{ await downloadChunked(t.task_id, f.id, f.name || f.id, out); }
          catch(e){ out.textContent = 'Failed: ' + e.message; }
        }));
        box.appendChild(row);
      });
    });
    if(!any) box.textContent = 'No task files yet. (Generated/downloadable files appear on the task once it finishes.)';
  }catch(e){ box.textContent = 'Failed: ' + e.message; }
}
document.getElementById('refreshFiles').onclick = loadTaskFiles;

async function loadAll(){
  setStatus('');
  try{
    await loadRunning();
    await loadConversations();
    const hb = btn('Load history list', loadHistoryList);
    document.getElementById('history').textContent = '';
    document.getElementById('history').appendChild(hb);
    setStatus('Loaded.');
  }catch(e){ setStatus('Failed: ' + e.message); }
}
document.getElementById('load').onclick = loadAll;

// IMP-186: live-refresh of the running list only (no conversation re-render
// while reading), every 10 seconds, guarded so it never overlaps itself and
// never spams status while the user reads. Started once any Load produces a
// running list; a manual Load re-renders it immediately.
let runningTimer = null;
let runningBusy = false;
async function pollRunning(){
  if(runningBusy) return;
  runningBusy = true;
  try{ await loadRunning(); }catch(e){ /* keep last snapshot; next tick retries */ }
  runningBusy = false;
}
function startRunningPoll(){
  if(runningTimer != null) return;
  runningTimer = setInterval(pollRunning, 10000);
}
// loadAll is the loadRunning entry point: start polling once it succeeds.
const _origLoadAll = loadAll;
document.getElementById('load').onclick = async function(){
  await _origLoadAll();
  const box = document.getElementById('running');
  if(box && box.textContent !== 'Not loaded.') startRunningPoll();
};
</script>
</body></html>
""".trimIndent()
    }
}
