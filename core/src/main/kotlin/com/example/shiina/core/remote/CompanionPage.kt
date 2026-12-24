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
 * history (runs, span bodies) from the history routes, and task
 * files from the task files route (`limit`+`offset` chunk download).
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
<h2>Running tasks</h2><div id="running">Not loaded.</div>
<h2>Conversations</h2><p class="muted">Open a conversation to read its turns; use History for run detail.</p><div id="conversations">Not loaded.</div>
<h2>History</h2><div id="history">Load first, then open a run from a turn below.</div>
<h2>Task file download</h2>
<p class="muted">Task id <input id="dlTask" style="width:auto" placeholder="task id"> file id <input id="dlFile" style="width:auto" placeholder="file id"> <button id="dl">Download</button></p>
<div id="dlout" class="muted">Files come from the task files route, in chunks.</div>
<script>
const API = "$root";
function token(){ return document.getElementById('t').value.trim(); }
function setStatus(s){ document.getElementById('status').textContent = s || ''; }
async function get(p, accept){
  const t = token();
  const headers = {'Authorization':'Bearer '+t};
  if(accept) headers['Accept'] = accept;
  const r = await fetch(API + p, {headers});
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
async function downloadFile(){
  const task = document.getElementById('dlTask').value.trim();
  const file = document.getElementById('dlFile').value.trim();
  const out = document.getElementById('dlout');
  if(!task || !file){ out.textContent = 'Enter a task id and a file id (from the task status files list).'; return; }
  out.textContent = 'Downloading…';
  try{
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
    const a = document.createElement('a'); a.href = url; a.download = file;
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    out.textContent = 'Downloaded ' + len + ' bytes.';
  }catch(e){ out.textContent = 'Failed: ' + e.message; }
}
document.getElementById('dl').onclick = downloadFile;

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
</script>
</body></html>
""".trimIndent()
    }
}
