package com.example.shiina.core.remote

/**
 * IMP-186: the browser console page served at `/companion` (and
 * `/companion/`). The page itself is static HTML; it talks to the
 * existing authenticated JSON companion API
 * (`/api/v1/conversations`, `/api/v1/running`) with the bearer token
 * the user pastes in — the token never leaves the page. No new API:
 * conversation history sync is the JSON routes already mounted by
 * [RemoteEndpoints]/`CompanionApi`, and file download is the task
 * files route (`/api/v1/tasks/.../files/...`). Plain string building
 * only, so `:core` needs no template engine.
 */
object CompanionPage {
    const val PATH = "/companion"

    fun owns(path: String): Boolean = path == PATH || path == "$PATH/"

    /** Content type for the console page. */
    const val CONTENT_TYPE = "text/html; charset=utf-8"

    /** The page; [apiRoot] is where [CompanionApi] lives. Escaped by construction (no interpolation of user data). */
    fun html(apiRoot: String = RemoteTaskApi.ROOT): String {
        val root = apiRoot.trimEnd('/')
        return """
<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Shiina companion</title>
<style>body{font-family:system-ui,sans-serif;margin:16px}input{width:100%;box-sizing:border-box;padding:8px}
.card{border:1px solid #888;border-radius:10px;padding:10px;margin:8px 0}button{padding:8px 12px}</style>
</head><body>
<h1>Shiina companion</h1>
<p>Read-only view of this phone's conversations and running tasks. Paste the companion bearer token from the phone's CLI companion page; it stays in this page only.</p>
<label>Bearer token <input id="t" type="password" autocomplete="off"></label>
<p><button id="load">Load</button></p>
<h2>Running tasks</h2><div id="running">Not loaded.</div>
<h2>Conversations</h2><div id="conversations">Not loaded.</div>
<script>
const API = "$root";
async function get(p){
  const t = document.getElementById('t').value.trim();
  const r = await fetch(API + p, {headers:{'Authorization':'Bearer '+t}});
  if(!r.ok) throw new Error('HTTP '+r.status+' '+await r.text());
  return r.json();
}
function card(lines){const d=document.createElement('div');d.className='card';d.textContent=lines.join(' — ');return d;}
async function load(){
  const runEl=document.getElementById('running'); runEl.textContent='Loading…';
  const convEl=document.getElementById('conversations'); convEl.textContent='Loading…';
  try{
    const r=await get('/running'); runEl.textContent='';
    (r.running||[]).forEach(x=>runEl.appendChild(card([x.goal||'(task)',x.status,x.progress||x.question||''])));
    if(!(r.running||[]).length) runEl.textContent='No tasks running.';
    const c=await get('/conversations?limit=50'); convEl.textContent='';
    (c.conversations||[]).forEach(x=>{
      const b=document.createElement('button'); b.textContent=(x.title||x.conversation)+' ('+(x.turn_count||0)+' turns)';
      b.onclick=async()=>{ const p=await get('/conversations/'+encodeURIComponent(x.conversation)+'?limit=10');
        convEl.textContent=''; (p.turns||[]).forEach(t=>convEl.appendChild(card([t.user_text,t.outcome,t.status]))); };
      convEl.appendChild(b); convEl.appendChild(document.createElement('br'));
    });
    if(!(c.conversations||[]).length) convEl.textContent='No conversations yet.';
  }catch(e){ runEl.textContent='Failed: '+e.message; convEl.textContent=''; }
}
document.getElementById('load').onclick=load;
</script>
</body></html>
""".trimIndent()
    }
}
