'use strict';
const $ = (s) => document.querySelector(s);
const OR_MODELS = [['Claude Sonnet','anthropic/claude-sonnet-4.5'],['GPT','openai/gpt-4.1'],['Gemini Flash (cheap)','google/gemini-2.5-flash'],['DeepSeek (cheap)','deepseek/deepseek-chat'],['Llama 3.3 70B (free)','meta-llama/llama-3.3-70b-instruct:free']];
const QUESTIONS = { chat: ['Explain how the internet works in simple words','Help me write a friendly message','Give me 5 ideas for a weekend project'], code: ['Make me a simple website about my hobby','Make a to-do list app I can open in the browser','Explain what is in this project'] };
let S = null;                       // app state from the server
let tab = 'dash';                   // which page is shown
let cur = { chats: null, code: null };
let sess = null, sessJson = '';
let loginProvider = null;
let E = [];                        // code engines (Claude Code, Gemini CLI), loaded when needed
async function loadEngines() { try { E = await api('/api/engines'); } catch (e) { return; } if (tab === 'login') paintEngines(); else if (tab === 'code' && sess) { const sel = $('#engine'); if (sel) fillEngine(sel); } }

function h(tag, attrs, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (k === 'class') e.className = v; else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (v === true) e.setAttribute(k, ''); else if (v !== false && v != null) e.setAttribute(k, v);
  }
  for (const c of kids.flat(Infinity)) if (c != null && c !== false) e.append(c.nodeType ? c : document.createTextNode(String(c)));
  return e;
}
async function api(path, body) {
  const opt = body === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) };
  const r = await fetch(path, opt); const j = await r.json().catch(() => ({})); if (!r.ok) throw new Error(j.error || r.statusText); return j;
}
// Links open in the normal browser, started by the app itself: no pop-up blocker, and it also works in the app's own window.
async function openLink(url) { try { const r = await api('/api/open', { url }); if (!r.opened) window.open(url, '_blank'); } catch (e) { toast(e.message); } }
async function openAsync(getUrl) { try { await openLink(await getUrl()); } catch (e) { toast(e.message); } }
function toast(msg) { const t = $('#toast'); t.textContent = msg; t.style.display = 'block'; clearTimeout(t._t); t._t = setTimeout(() => t.style.display = 'none', 3500); }
function modal(content) { const m = $('#modal'); m.replaceChildren(h('div', { class: 'dialog' }, content)); m.classList.add('on'); }
function closeModal() { $('#modal').classList.remove('on'); }
const kind = () => tab === 'code' ? 'code' : 'chat';

async function refresh() { S = await api('/api/state'); renderSide(); if (['login', 'settings'].includes(tab)) renderMain(); }

// ---- sidebar ----
function renderSide() {
  const side = $('#side'); if (!S) return;
  const nav = h('div', { class: 'nav' }, ['dash:Dashboard', 'chats:Chats', 'code:Code', 'local:Local AI', 'models:Model Library', 'projects:Projects', 'downloads:Downloads', 'create:Create', 'login:Login', 'updates:Update Center', 'diag:Diagnostics', 'settings:Settings'].map(x => { const [id, label] = x.split(':'); return h('button', { class: tab === id ? 'on' : '', onclick: () => { if (id === 'projects') P.project = null; go(id); } }, label); }));
  const kids = [h('div', { class: 'brand' }, 'Mobile AI Coder'), nav];
  if (S.update) kids.push(h('div', { class: 'card', style: 'margin:0 4px 8px' }, h('strong', {}, 'New version ' + S.update.version), h('span', { class: 'muted' }, S.update.notes), h('button', { class: 'primary', onclick: updateNow }, 'Update now')));
  if (tab === 'chats') {
    kids.push(h('button', { class: 'ghost', onclick: newChat }, '+ New chat'));
    kids.push(h('div', { class: 'list' }, S.chats.map(c => h('div', { class: 'item' + (cur.chats === c.name ? ' on' : ''), onclick: () => openSession('chat', c.name) }, h('span', {}, (c.running ? '● ' : '') + c.title), h('span', { class: 'x', onclick: (e) => { e.stopPropagation(); del('chat', c.name); } }, '✕')))));
  } else if (tab === 'code') {
    kids.push(h('button', { class: 'ghost', onclick: newProject }, '+ New project'));
    kids.push(h('div', { class: 'list' }, S.projects.map(p => h('div', { class: 'item' + (cur.code === p ? ' on' : ''), onclick: () => openSession('code', p) }, h('span', {}, p), h('span', { class: 'x', onclick: (e) => { e.stopPropagation(); del('code', p); } }, '✕')))));
  }
  kids.push(h('button', { class: 'ghost update', onclick: updateButton }, '⟳ Update the app · ' + S.version));
  const at = $('#side .list') ? $('#side .list').scrollTop : 0, top = side.scrollTop;      // the list is drawn again every few seconds: stay where the user scrolled to
  side.replaceChildren(...kids); side.scrollTop = top; if ($('#side .list')) $('#side .list').scrollTop = at;
}
async function newChat() { const s = await api('/api/session/create', { kind: 'chat' }); cur.chats = s.name; await refresh(); openSession('chat', s.name); }
async function newProject() { const name = prompt('Name of the new project', 'my-project'); if (!name) return; const s = await api('/api/session/create', { kind: 'code', name }); cur.code = s.name; tab = 'code'; await refresh(); openSession('code', s.name); }
async function del(k, name) { if (!confirm('Delete this ' + (k === 'code' ? 'project and its files' : 'chat') + '?')) return; await api('/api/session/delete', { kind: k, name }); if (cur[k === 'code' ? 'code' : 'chats'] === name) cur[k === 'code' ? 'code' : 'chats'] = null; sess = null; await refresh(); renderMain(); }
function openSession(k, name) { cur[k === 'code' ? 'code' : 'chats'] = name; sess = null; sessJson = ''; renderSide(); renderMain(); poll(); }

// ---- main area ----
function renderMain() {
  if (!S) return;
  const pages = { dash: renderDash, local: renderLocal, models: renderModels, projects: renderProjects, downloads: renderDownloads, updates: renderUpdates, diag: renderDiag };
  if (pages[tab]) return pages[tab]();
  if (tab === 'login') return renderLogin();
  if (tab === 'create') return renderCreate();
  if (tab === 'settings') return renderSettings();
  const name = cur[tab === 'code' ? 'code' : 'chats'];
  const main = $('#main');
  if (!S.accounts.length && !S.readyEngines.length && tab === 'chats') { main.replaceChildren(h('div', { class: 'page' }, h('h1', {}, 'Welcome'), h('p', { class: 'muted' }, 'Pick one: a free AI on this computer, or log in to Claude, Gemini and others.'), h('div', { class: 'row' }, h('button', { class: 'primary', onclick: async () => { tab = 'login'; renderSide(); renderMain(); await pollLocal(); const m = LM && LM.models.find(x => x.best && x.category === 'Chat'); if (m) installLocal(m); } }, 'Download a free AI (no login)'), h('button', { class: 'primary', onclick: () => { tab = 'login'; renderSide(); renderMain(); } }, 'Go to Login')))); return; }
  if (!name) { main.replaceChildren(h('div', { class: 'empty' }, h('h2', {}, tab === 'code' ? 'What do you want to make?' : 'What do you want to talk about?'), h('button', { class: 'primary', onclick: tab === 'code' ? newProject : newChat }, tab === 'code' ? '+ New project' : '+ New chat'))); return; }
  const aiSel = h('select', { id: 'ai', onchange: chooseAi });
  aiSel.append(h('option', { value: '|' }, autoText()));
  S.accounts.forEach(a => { if (a.kind === 'OPENROUTER') OR_MODELS.forEach(([l, m]) => aiSel.append(h('option', { value: a.id + '|' + m }, l + ' (OpenRouter)'))); else aiSel.append(h('option', { value: a.id + '|' }, a.kind === 'LOCAL_PHONE' ? a.label : a.label + ' · ' + a.model)); });
  if (tab === 'chats') S.readyEngines.forEach(e => aiSel.append(h('option', { value: 'engine:' + e.id + '|' }, e.label + ' (your own login)')));
  const head = h('div', { class: 'head' }, h('h2', { id: 'title' }, name), aiSel);
  if (tab === 'code') { const eng = h('select', { id: 'engine', title: 'Which AI tool does the work', onchange: async (e) => { try { await api('/api/session/engine', { kind: 'code', name, engine: e.target.value }); if (sess) { sess.automatic = e.target.value === 'auto'; sess.engine = sess.automatic ? 'builtin' : e.target.value; } fillEngine(e.target); } catch (er) { toast(er.message); } } }); fillEngine(eng); head.append(eng); if (!E.length) loadEngines(); }
  if (tab === 'code') head.append(h('label', { class: 'row muted' }, h('input', { type: 'checkbox', id: 'plan', onchange: (e) => api('/api/session/mode', { kind: 'code', name, plan: e.target.checked }) }), 'Plan only'), h('button', { class: 'ghost', onclick: () => api('/api/folder', { kind: 'code', name }).then(r => toast('Folder: ' + r.path)) }, 'Open folder'));
  if (tab === 'code') head.append(h('button', { class: 'ghost', onclick: () => { P.project = name; go('projects'); } }, 'Files and tools'));
  head.append(h('select', { id: 'team', title: 'Let several AIs work together', onchange: async (e) => { const size = Number(e.target.value); if (size && !confirm('Team of ' + size + '?\n\nA lead divides the work, the helpers work at the same time and the lead checks the result. This uses several times more of your credit or plan. With a small AI on this computer it takes minutes.')) { e.target.value = '0'; return; } await tryApi('/api/x/team', { kind: kind(), name, size }); } }, [[0, 'Team: off'], [2, 'Team of 2'], [3, 'Team of 3'], [4, 'Team of 4']].map(([v, l]) => h('option', { value: v }, l))));
  head.append(h('button', { class: 'ghost', onclick: () => tryApi('/api/x/export', { kind: kind(), name }).then(r => r && toast('Saved: ' + r.path)) }, 'Export'));
  const msgs = h('div', { id: 'msgs' });
  const pick = h('input', { type: 'file', multiple: true, style: 'display:none', accept: '.pdf,image/*,text/*,.md,.json,.js,.ts,.py,.kt,.java,.c,.cpp,.h,.cs,.go,.rs,.php,.rb,.sh,.html,.css,.xml,.yml,.yaml,.toml,.csv,.log,.sql,.swift', onchange: (e) => { addFiles(e.target.files); e.target.value = ''; } });
  const comp = h('div', { id: 'composer' }, pick, h('button', { class: 'ghost', title: 'Add pictures, PDFs or code files (you can also paste or drop them)', onclick: () => pick.click() }, '📎'), h('textarea', { id: 'input', placeholder: tab === 'code' ? 'Describe what to build or fix…' : 'Message…', onkeydown: (e) => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(); } }, oninput: (e) => { e.target.style.height = '46px'; e.target.style.height = Math.min(160, e.target.scrollHeight) + 'px'; } }), h('button', { class: 'primary', id: 'sendbtn', onclick: send }, 'Send'));
  main.replaceChildren(head, h('div', { id: 'board' }), msgs, h('div', { id: 'status', class: 'status' }), h('div', { id: 'attached', class: 'row' }), comp);
  sessJson = ''; paintAttached(); paint(); $('#input').focus();
}
const autoText = () => { const now = sess && !sess.accountOverride && (sess.automatic || sess.engine === 'builtin') && sess.using || S.automatic; return 'AI: Automatic' + (now ? ' · ' + now : ' (recommended)'); };
const engineOf = () => !sess || sess.automatic ? 'auto' : sess.engine;
function fillEngine(sel) {
  const keep = engineOf(); sel.replaceChildren(h('option', { value: 'auto' }, 'Engine: automatic' + (sess && sess.automatic && sess.engine !== 'builtin' ? ' · ' + sess.using : '')), h('option', { value: 'builtin' }, 'Engine: built-in AI'));
  E.forEach(e => sel.append(h('option', { value: e.id, disabled: !e.installed }, 'Engine: ' + e.label + (e.installed ? '' : ' (not installed)'))));
  sel.value = keep; sel.dataset.now = sess ? sess.engine + sess.automatic : ''; const ai = $('#ai'); if (ai) ai.style.display = !sess || sess.engine === 'builtin' ? '' : 'none';
}
async function chooseAi() {
  const [acc, model] = $('#ai').value.split('|'), name = cur[tab === 'code' ? 'code' : 'chats'], eng = acc.startsWith('engine:') ? acc.slice(7) : acc ? 'builtin' : 'auto';
  try {
    if (kind() === 'chat') { await api('/api/session/engine', { kind: 'chat', name, engine: eng }); if (sess) { sess.engine = eng === 'auto' ? 'builtin' : eng; sess.automatic = eng === 'auto'; } }
    if (!acc.startsWith('engine:')) await api('/api/session/choose', { kind: kind(), name, account: acc, model });
  } catch (e) { toast(e.message); }
}
async function send() {
  const name = cur[tab === 'code' ? 'code' : 'chats']; const ta = $('#input'); const text = ta.value.trim(); if ((!text && !attached.length) || !name) return;
  ta.value = ''; ta.style.height = '46px';
  try { await api('/api/session/send', { kind: kind(), name, text, files: attached }); attached = []; paintAttached(); } catch (e) { toast(e.message); ta.value = text; }
  poll();
}
async function stop() { await api('/api/session/stop', { kind: kind(), name: cur[tab === 'code' ? 'code' : 'chats'] }); }

// ---- messages ----
function paint() {
  if (!sess || !$('#msgs')) return;
  const msgs = $('#msgs'); const nearBottom = msgs.scrollHeight - msgs.scrollTop - msgs.clientHeight < 80;
  const kids = [];
  if (!sess.lines.length) kids.push(h('div', { class: 'empty' }, h('h2', {}, sess.kind === 'code' ? 'What do you want to make?' : 'What do you want to talk about?'), QUESTIONS[sess.kind].map(q => h('button', { class: 'ghost', onclick: () => { $('#input').value = q; send(); } }, q))));
  sess.lines.forEach(l => {
    if (l.k === 'tool' && sess.kind !== 'code') return;
    if (l.k === 'summary') { const [entry, files] = [l.t.split('\n')[0], l.t.split('\n')[1].split(',').filter(Boolean)];
      kids.push(h('div', { class: 'summary' }, h('strong', {}, '✓ Done — ' + files.length + ' file' + (files.length === 1 ? '' : 's') + ' in your project'), h('code', {}, files.slice(0, 8).join('\n') + (files.length > 8 ? '\n… and ' + (files.length - 8) + ' more' : '')),
        h('div', { class: 'row' }, entry && h('button', { class: 'primary', onclick: () => openAsync(async () => (await api('/api/website', { name: sess.name, entry })).url) }, 'Open website'), h('button', { class: 'ghost', onclick: () => api('/api/folder', { kind: 'code', name: sess.name }).then(r => toast('Folder: ' + r.path)) }, 'Open folder')),
        h('span', { class: 'muted' }, 'All files are in: ' + S.home + '/projects/' + sess.name))); return; }
    kids.push(l.k === 'ai' ? h('div', { class: 'msg ai' }, markdown(l.t), h('button', { class: 'link copy', onclick: () => copyText(l.t) }, 'Copy')) : h('div', { class: 'msg ' + l.k }, l.k === 'user' ? markdown(l.t) : l.t));
  });
  if (sess.partial) kids.push(h('div', { class: 'msg ai' }, markdown(sess.partial)));
  msgs.replaceChildren(...kids); const tm = $('#team'); if (tm && document.activeElement !== tm) tm.value = String(sess.teamSize || 0);
  const board = $('#board'); if (board) board.replaceChildren(...(sess.running && sess.team.length ? sess.team.map(m => h('div', { class: 'member ' + m.status, title: m.task }, m.status === 'working' ? h('div', { class: 'spin' }) : h('span', {}, m.status === 'done' ? '✓' : m.status === 'failed' ? '✕' : '…'), h('strong', {}, m.name), h('span', { class: 'muted' }, m.task.slice(0, 60)))) : []));
  if (nearBottom) msgs.scrollTop = msgs.scrollHeight;
  const st = $('#status'); if (st) st.replaceChildren(...(sess.running ? [h('div', { class: 'spin' }), sess.action || 'Working…'] : []));
  const b = $('#sendbtn'); if (b) { b.textContent = sess.running ? 'Stop' : 'Send'; b.onclick = sess.running ? stop : send; }
  const eg = $('#engine'); if (eg && document.activeElement !== eg) { if (!E.length || eg.options.length !== E.length + 2 || eg.dataset.now !== sess.engine + sess.automatic) fillEngine(eg); eg.value = engineOf(); }
  const ai = $('#ai'); const byEngine = sess.engine && sess.engine !== 'builtin'; if (ai) ai.style.display = byEngine && sess.kind === 'code' ? 'none' : '';
  if (ai && ai.options[0].textContent !== autoText()) ai.options[0].textContent = autoText();
  if (ai && document.activeElement !== ai) ai.value = sess.automatic ? '|' : byEngine ? 'engine:' + sess.engine + '|' : (sess.accountOverride || '') + '|' + (sess.modelOverride || '');
  const t = $('#title'); if (t) t.textContent = sess.kind === 'code' ? sess.name : sess.title;
  if (sess.approval) showApproval(sess.approval); else if ($('#modal').dataset.approval) { $('#modal').dataset.approval = ''; closeModal(); }
}
function showApproval(a) {
  const m = $('#modal'); if (m.dataset.approval === a.id) return; m.dataset.approval = a.id;
  const answer = async (allow) => { m.dataset.approval = ''; closeModal(); await api('/api/session/approve', { kind: sess.kind, name: sess.name, id: a.id, allow: String(allow) }); poll(); };
  modal([h('h3', {}, 'Allow this action?'), h('pre', {}, a.description), h('div', { class: 'row' }, h('button', { class: 'primary', onclick: () => answer(true) }, 'Allow'), h('button', { class: 'ghost', onclick: () => answer(false) }, 'Deny'))]);
}
async function poll() {
  const name = cur[tab === 'code' ? 'code' : 'chats']; if (!name || !['chats', 'code'].includes(tab)) return;
  try { const text = JSON.stringify(await (await fetch('/api/session?kind=' + kind() + '&name=' + encodeURIComponent(name))).json()); if (text !== sessJson) { sessJson = text; sess = JSON.parse(text); paint(); } } catch (e) { }
}
setInterval(poll, 700); setInterval(() => { if (S) api('/api/state').then(s => { const had = S.accounts.length + S.readyEngines.length; S = s; if (['chats', 'code'].includes(tab)) { renderSide(); if (!had && S.accounts.length + S.readyEngines.length) renderMain(); } }).catch(() => {}); }, 4000);

// ---- login ----
function renderLogin() {
  const main = $('#main'); const kids = [h('h1', {}, 'Login'), h('div', { class: 'muted' }, 'Choose what you want to log in with. You can add more than one; the one with the dot is used when the app picks automatically.')];
  kids.push(h('h3', {}, 'Connected'));
  if (!S.accounts.length && !S.readyEngines.length) kids.push(h('div', { class: 'muted' }, 'Nothing connected yet.'));
  S.readyEngines.forEach(e => kids.push(h('div', { class: 'card' }, h('div', { class: 'row' }, h('strong', {}, e.label), h('span', { class: 'good' }, 'Logged in ✓ · works in Chats and Code'), h('span', { style: 'flex:1' }), h('button', { class: 'primary', onclick: () => { tab = 'chats'; renderSide(); newChat(); } }, 'Start a chat')))));
  S.accounts.filter(a => a.kind !== 'LOCAL_PHONE').forEach(a => kids.push(h('div', { class: 'card' }, h('div', { class: 'row' }, h('input', { type: 'radio', name: 'act', checked: S.activeId === a.id, onchange: () => api('/api/active', { id: a.id }).then(refresh) }), h('strong', {}, a.label), h('span', { class: 'muted' }, a.model), h('span', { style: 'flex:1' }), h('button', { class: 'link', onclick: () => { api('/api/accounts/delete', { id: a.id }).then(refresh); } }, 'Log out / remove')),
    a.problem && h('div', { class: 'row' }, h('span', { class: 'warn' }, '⚠ Skipped when automatic: ' + a.problem), h('button', { class: 'link', onclick: () => api('/api/accounts/retry', { id: a.id }).then(refresh) }, 'Try again')))));
  kids.push(h('h3', {}, 'Free AI on this computer'), h('div', { class: 'muted' }, 'One click downloads it. After that it is free, private and works without internet. It is simpler than Claude or GPT.'), h('div', { id: 'localai' }));
  kids.push(h('h3', {}, 'Code engines'), h('div', { class: 'muted' }, 'The real Claude Code or Gemini CLI can do the work in Code projects and answer in Chats. These are the official tools; you log in with your own account and their own terms apply.'), h('div', { id: 'engines' }));
  kids.push(h('h3', {}, 'Log in or add a key'));
  kids.push(h('div', { class: 'card' + (loginProvider === 'router' ? ' open' : ''), onclick: () => { loginProvider = loginProvider === 'router' ? null : 'router'; renderLogin(); } }, h('strong', {}, 'Log in with Google, GitHub or e-mail'), h('span', { class: 'muted' }, 'One login for Claude, GPT, Gemini, DeepSeek and more (via OpenRouter). You pay per use from your own credit; some models are free.'),
    loginProvider === 'router' && h('div', { onclick: (e) => e.stopPropagation(), style: 'display:flex;flex-direction:column;gap:8px' }, h('span', { class: 'muted' }, 'A browser tab opens for the login. The app then gets its own key automatically. This is not your Claude or ChatGPT subscription — those do not allow other apps to use them.'),
      h('div', {}, h('button', { class: 'primary', onclick: async () => { try { const r = await api('/api/login/openrouter', {}); if (!r.opened) window.open(r.url, '_blank'); } catch (e) { toast(e.message); } await refresh(); watchLogin(); } }, S.loginBusy ? 'Open the login page again' : 'Log in with the browser')), S.loginStatus && h('span', { class: S.loginStatus.startsWith('Logged') ? 'good' : 'muted' }, S.loginStatus))));
  S.providers.forEach(p => kids.push(h('div', { class: 'card' + (loginProvider === p.id ? ' open' : ''), onclick: () => { loginProvider = loginProvider === p.id ? null : p.id; renderLogin(); } }, h('strong', {}, p.label), h('span', { class: 'muted' }, p.needsKey ? 'Your own API key' : 'Runs on a computer in your network — no key'),
    loginProvider === p.id && providerForm(p))));
  main.replaceChildren(h('div', { class: 'page' }, kids)); paintEngines(); if (!E.length) loadEngines(); paintLocal(); pollLocal();
}
let LM = null, localAll = false;
async function installLocal(m) { if (!m.fits && !confirm(m.label + ' is too big for this computer: it needs about ' + (m.ramMb / 1000).toFixed(1) + ' GB of memory and will be very slow or not start.\n\nDownload anyway?')) return; try { await api('/api/local/install', { id: m.id }); } catch (e) { toast(e.message); } pollLocal(); }
async function chatWith(account) { tab = 'chats'; const s = await api('/api/session/create', { kind: 'chat' }); await api('/api/session/choose', { kind: 'chat', name: s.name, account, model: '' }); await refresh(); openSession('chat', s.name); }
async function pollLocal() {
  let n; try { n = await api('/api/local'); } catch (e) { return; }
  const had = LM ? LM.models.filter(m => m.installed && m.account).length : -1; if (JSON.stringify(n) !== JSON.stringify(LM)) { LM = n; paintLocal(); }
  if (had >= 0 && n.models.filter(m => m.installed && m.account).length > had) { toast('The AI is ready ✓'); S = await api('/api/state'); renderSide(); }
  clearTimeout(pollLocal.t); if (n.models.some(m => m.status)) pollLocal.t = setTimeout(pollLocal, 1000);
}
function paintLocal() {
  const box = $('#localai'); if (!box || !LM) return;
  if (!LM.supported) { box.replaceChildren(h('span', { class: 'muted' }, 'Not available for this kind of computer yet. Ollama (below) may work.')); return; }
  const rows = LM.models.filter(m => localAll || m.best || m.installed || m.status || m.error);
  box.replaceChildren(...rows.map(m => h('div', { class: 'card' }, h('div', { class: 'row' }, h('strong', {}, m.label), h('span', { class: 'muted' }, (m.sizeMb / 1000).toFixed(1) + ' GB disk · about ' + (m.ramMb / 1000).toFixed(1) + ' GB memory · for ' + (m.category === 'Code' ? 'code' : m.category === 'Chat' ? 'chatting' : 'your own use')), m.best && h('span', { class: 'good' }, '★ Best for this computer'), !m.fits && h('span', { class: 'warn' }, 'Too big for this computer')),
    m.status ? h('div', { class: 'row' }, h('div', { class: 'spin' }), h('span', {}, m.status), h('button', { class: 'link', onclick: () => api('/api/local/cancel', { id: m.id }).then(pollLocal) }, 'Stop'))
      : m.installed && m.account ? h('div', { class: 'row' }, h('span', { class: 'good' }, 'Ready ✓'), h('button', { class: 'primary', onclick: () => chatWith(m.account) }, 'Start a chat'), h('button', { class: 'link', onclick: async () => { if (!confirm('Delete ' + m.label + ' from this computer?')) return; await api('/api/local/delete', { id: m.id }); await refresh(); pollLocal(); } }, 'Delete'))
      : h('div', { class: 'row' }, h('button', { class: m.best ? 'primary' : 'ghost', onclick: () => installLocal(m) }, m.installed ? 'Use this AI' : 'Download')),
    m.error && h('span', { class: 'warn' }, m.error))), h('div', {}, h('button', { class: 'link', onclick: () => { localAll = !localAll; paintLocal(); } }, localAll ? 'Show less' : 'Show all models')));
}
let L = { state: 'none' };   // the login of a code engine that is going on now
const installBusy = (e) => e.install && e.install !== 'done' && !String(e.install).startsWith('failed');
function paintEngines() {   // only this part of the page is redrawn, so a key you are pasting below stays
  const box = $('#engines'); if (!box) return;
  if (!E.length) { box.replaceChildren(h('div', { class: 'muted' }, 'Looking for installed tools…')); return; }
  const missing = E.filter(e => !e.installed), kids = [];
  if (missing.length > 1 && !missing.some(installBusy)) kids.push(h('div', { class: 'row' }, h('button', { class: 'primary', onclick: async () => { try { for (const e of missing) await api('/api/engine/install', { id: e.id }); } catch (er) { toast(er.message); } watchInstall(); } }, 'Install everything'), h('span', { class: 'muted' }, 'Claude Code + Gemini CLI, and Node.js if you do not have it. Goes in the app’s own folder.')));
  E.forEach(e => {
    const l = L.id === e.id ? L : { state: 'none' }, waiting = l.state === 'waiting';
    const code = h('input', { id: 'logincode', placeholder: 'Only if the page shows a code: paste it here', style: 'flex:1' });
    kids.push(h('div', { class: 'card' }, h('div', { class: 'row' }, h('strong', {}, e.label), e.installed ? h('span', { class: 'good' }, 'Installed') : h('span', { class: 'muted' }, 'Not installed'),
        e.installed && (e.loggedIn ? h('span', { class: 'good' }, '· Logged in ✓') : h('span', { class: 'warn' }, '· Not logged in')), h('span', { style: 'flex:1' }), h('button', { class: 'link', onclick: () => openLink(e.site) }, 'About')),
      h('div', { class: 'row' }, !e.installed && h('button', { class: 'primary', disabled: !!installBusy(e), onclick: async () => { try { await api('/api/engine/install', { id: e.id }); watchInstall(); } catch (er) { toast(er.message); } } }, installBusy(e) ? 'Installing…' : 'Install'),
        e.installed && !waiting && h('button', { class: e.loggedIn ? 'ghost' : 'primary', onclick: () => startLogin(e) }, e.loggedIn ? 'Log in again' : e.ownLogin ? 'Log in' : 'Add Google key'),
        e.installed && !waiting && h('button', { class: 'ghost', onclick: async (ev) => { ev.target.disabled = true; ev.target.textContent = 'Testing…'; const r = await tryApi('/api/x/engine/test', { id: e.id }); if (r) toast(r.message); await loadEngines(); await refresh(); } }, 'Test the login')),
      waiting && h('div', { class: 'row' }, h('div', { class: 'spin' }), h('span', {}, l.message)),
      waiting && l.url && h('div', { class: 'row' }, h('span', { class: 'muted' }, 'No page opened?'), h('button', { class: 'ghost', onclick: () => openLink(l.url) }, 'Open login page'), h('button', { class: 'link', onclick: () => api('/api/engine/login/cancel', {}).then(pollEngineLogin) }, 'Cancel')),
      waiting && l.url && h('div', { class: 'row' }, code, h('button', { class: 'ghost', onclick: () => api('/api/engine/login/code', { code: code.value }).then(pollEngineLogin).catch(er => toast(er.message)) }, 'Send code')),
      ['failed', 'cancelled'].includes(l.state) && h('span', { class: 'warn' }, l.message),
      e.install && e.install !== 'done' && h('span', { class: String(e.install).startsWith('failed') ? 'warn' : 'muted' }, e.install)));
  });
  const old = $('#logincode'), typed = old ? old.value : ''; box.replaceChildren(...kids); const now = $('#logincode'); if (now && typed) now.value = typed;
}
async function startLogin(e) {
  if (!e.ownLogin) { loginProvider = 'GEMINI'; renderLogin(); const c = [...document.querySelectorAll('.card.open')].pop(); if (c) c.scrollIntoView({ block: 'center' }); return; }
  try { await api('/api/engine/login', { id: e.id }); } catch (er) { return toast(er.message); }
  clearInterval(startLogin.t); startLogin.t = setInterval(pollEngineLogin, 1000); pollEngineLogin();
}
async function pollEngineLogin() {
  let n; try { n = await api('/api/engine/login'); } catch (e) { return; }
  if (JSON.stringify(n) === JSON.stringify(L)) return; L = n; paintEngines();
  if (n.state !== 'waiting') { clearInterval(startLogin.t); if (n.state === 'ok') { toast('Logged in ✓'); await loadEngines(); await refresh(); } }
}
function providerForm(p) {
  const key = h('input', { type: 'password', placeholder: 'Paste key here', style: 'width:100%' }); const url = h('input', { value: p.baseUrl, style: 'width:100%' }); const model = h('input', { value: p.model, style: 'width:100%' }); const msg = h('span', { class: 'muted' });
  return h('div', { onclick: (e) => e.stopPropagation(), style: 'display:flex;flex-direction:column;gap:8px' }, h('span', { class: 'muted', style: 'white-space:pre-wrap' }, p.info),
    p.keyUrl && h('div', {}, h('button', { class: 'ghost', onclick: () => openLink(p.keyUrl) }, 'Log in and create a key ↗')),
    p.needsKey && key, h('details', {}, h('summary', { class: 'muted' }, 'Advanced (server address, model)'), h('div', { style: 'display:flex;flex-direction:column;gap:6px;margin-top:6px' }, url, model)),
    h('div', {}, h('button', { class: 'primary', onclick: async (ev) => { ev.target.disabled = true; msg.textContent = 'Checking…'; try { await api('/api/accounts', { kind: p.id, key: key.value, baseUrl: url.value, model: model.value }); toast('Connected ✓'); loginProvider = null; await refresh(); } catch (e) { msg.className = 'warn'; msg.textContent = e.message; ev.target.disabled = false; } } }, 'Connect')), msg);
}
function watchInstall() { const t = setInterval(async () => { await loadEngines(); if (!E.some(e => e.install && e.install !== 'done' && !String(e.install).startsWith('failed'))) clearInterval(t); }, 2000); }
function watchLogin() {
  clearInterval(watchLogin.t);
  watchLogin.t = setInterval(async () => { let n; try { n = await api('/api/state'); } catch (e) { return; } if (n.loginBusy) return; clearInterval(watchLogin.t); await refresh(); if (S.loginStatus) toast(S.loginStatus); }, 1000);
}
async function updateNow() {
  try { await api('/api/update', {}); } catch (e) { return toast(e.message); }
  updateWait();
}
function updateWait() {
  modal([h('h3', {}, 'Working…'), h('div', { class: 'row' }, h('div', { class: 'spin' }), h('span', { id: 'upd' }, 'The new version is being downloaded. The app closes and opens again by itself.'))]);
  const start = Date.now(), t = setInterval(async () => {
    try { await api('/api/state'); if (Date.now() - start > 240000) { clearInterval(t); closeModal(); toast('The update did not work. Check your internet and try again.'); } }
    catch (e) { clearInterval(t); $('#upd').textContent = 'Almost done: the new version opens in a new window. You can close this one.'; window.close(); }
  }, 1500);
}
async function updateButton() {
  try { const r = await api('/api/update/check', {}); await refresh(); if (!r.ok) return toast('Could not check. Is there internet?'); if (r.newer) return updateNow(); toast('You have the newest version ✓'); } catch (e) { toast(e.message); }
}
async function checkUpdate() { try { const r = await api('/api/update/check', {}); await refresh(); toast(!r.ok ? 'Could not check. Is there internet?' : r.newer ? 'There is a new version' : 'You have the newest version ✓'); } catch (e) { toast(e.message); } }

// ---- create: photos and films ----
let mtype = 'image', mediaJson = '';
async function renderCreate() {
  let M; try { M = await api('/api/media'); } catch (e) { return toast(e.message); }
  if (tab !== 'create') return;
  const film = mtype === 'video'; const makers = M.makers.filter(m => m.type === mtype);
  const pick = (t) => h('button', { class: 'chip' + (mtype === t ? ' on' : ''), onclick: () => { mtype = t; renderCreate(); } }, t === 'image' ? 'Photo' : 'Film');
  const kids = [h('h1', {}, 'Create'), h('div', { class: 'row' }, pick('image'), pick('video'))];
  if (!makers.length) kids.push(h('div', { class: 'card' }, h('span', {}, film ? 'Films are made with Google Veo. Add a Google Gemini key first; Google only makes films for keys with billing turned on.' : 'Photos need an OpenAI or Google Gemini key.'), h('div', {}, h('button', { class: 'primary', onclick: () => { tab = 'login'; renderSide(); renderMain(); } }, 'Go to Login'))));
  else {
    const who = h('select', { id: 'mwho', onchange: () => { model.value = makers.find(m => m.id === who.value).model; } }, makers.map(m => h('option', { value: m.id }, m.label)));
    const model = h('input', { id: 'mmodel', value: makers[0].model, style: 'width:100%' });
    const text = h('textarea', { id: 'mprompt', rows: 3, placeholder: film ? 'Describe the film: what happens, where, what style…' : 'Describe the photo…' });
    kids.push(h('div', { class: 'card' }, text, h('details', { open: !makers[0].model }, h('summary', { class: 'muted' }, 'Advanced (login, model)'), h('div', { class: 'row', style: 'margin-top:6px' }, who, model)),
      h('div', { class: 'row' }, h('button', { class: 'primary', onclick: async () => {
        if (!text.value.trim()) return toast('Describe what you want to see first');
        if (film && !confirm('Make this film?\n\nYour provider charges your account for each film, often several dollars. Check the price at your provider.')) return;
        try { await api('/api/media/make', { type: mtype, account: who.value, model: model.value, prompt: text.value }); text.value = ''; pollMedia(); } catch (e) { toast(e.message); }
      } }, film ? 'Make film' : 'Make photo'), h('span', { class: 'muted' }, film ? 'Costs money per film · takes a few minutes' : 'Costs a little of your credit per photo'))));
  }
  kids.push(h('div', { id: 'media' }));
  $('#main').replaceChildren(h('div', { class: 'page' }, kids)); mediaJson = ''; paintMedia(M);
}
function paintMedia(M) {
  const box = $('#media'); const j = JSON.stringify([M.jobs, M.files]); if (!box || j === mediaJson) return; mediaJson = j;
  const src = (f) => '/api/media/file?name=' + encodeURIComponent(f.name);
  box.replaceChildren(...M.jobs.map(x => h('div', { class: 'card' }, h('span', {}, x.prompt), x.error ? h('span', { class: 'warn' }, x.error) : h('div', { class: 'row' }, h('div', { class: 'spin' }), h('span', { class: 'muted' }, x.status), h('button', { class: 'link', onclick: () => api('/api/media/stop', { id: x.id }).then(pollMedia) }, 'Stop')))),
    M.files.length ? h('div', { class: 'row' }, h('h3', { style: 'flex:1' }, 'Your photos and films'), h('button', { class: 'ghost', onclick: () => api('/api/media/folder', {}).then(r => toast('Folder: ' + r.path)) }, 'Open folder')) : h('span', { class: 'muted' }, 'Your photos and films appear here.'),
    h('div', { class: 'grid' }, M.files.map(f => h('div', { class: 'card' }, f.video ? h('video', { src: src(f), controls: true, preload: 'metadata' }) : h('img', { src: src(f), alt: f.name, loading: 'lazy' }), h('button', { class: 'ghost', onclick: () => api('/api/media/save', { name: f.name }).then(r => toast('Saved: ' + r.path)).catch(e => toast(e.message)) }, 'Download')))));
}
async function pollMedia() { if (tab !== 'create') return; try { paintMedia(await api('/api/media')); } catch (e) { } }
setInterval(pollMedia, 2000);

// ---- settings ----
function renderSettings() {
  $('#main').replaceChildren(h('div', { class: 'page' }, h('h1', {}, 'Settings'),
    h('div', { class: 'card' }, h('div', { class: 'sw' }, h('span', {}, 'Let the AI edit files without asking (you can always look at the files afterwards)'), h('input', { type: 'checkbox', checked: S.autoEdit, onchange: (e) => api('/api/settings', { autoEdit: e.target.checked }).then(refresh) }))),
    h('div', { class: 'card' }, h('div', { class: 'sw' }, h('span', {}, 'Automatic uses only the AI on this computer, never an online AI'), h('input', { type: 'checkbox', id: 'onlylocal', checked: S.onlyLocal, onchange: (e) => api('/api/settings', { onlyLocal: e.target.checked }).then(refresh) })), h('span', { class: 'muted' }, S.accounts.some(a => a.kind === 'LOCAL_PHONE') ? 'Now: Automatic uses ' + (S.automatic || 'nothing yet') + '. In a chat you can always pick another AI at the top.' : 'This works after you download an AI in the Model Library.')),
    h('div', { class: 'card' }, h('strong', {}, 'Your files'), h('span', { class: 'muted' }, 'Everything the AI makes is in this folder: ' + S.home), h('span', { class: 'muted' }, 'Chats: ' + S.home + '/chats · Projects: ' + S.home + '/projects')),
    h('div', { class: 'card' }, h('strong', {}, 'AI on your own computer'), h('span', { class: 'muted' }, 'Download one with one click in the Login tab. Do you already use Ollama or LM Studio? You can add those there too.')),
    h('div', { class: 'card' }, h('strong', {}, 'Mobile AI Coder for desktop ' + S.version + ' · ' + S.os), h('span', { class: 'muted' }, 'Same AI core as the Android app. Your keys are kept encrypted on this computer.'), h('div', { class: 'row' }, S.update ? h('button', { class: 'primary', onclick: updateNow }, 'Update to ' + S.update.version) : h('button', { class: 'ghost', onclick: checkUpdate }, 'Check for updates'), h('button', { class: 'ghost', onclick: () => { if (confirm('Quit Mobile AI Coder?')) api('/api/quit', {}).then(() => document.body.textContent = 'Closed. You can close this window.'); } }, 'Quit the app')))));
}

(async () => { try { await refresh(); renderMain(); requestAnimationFrame(() => api('/api/x/ui-ready', {}).catch(() => {})); } catch (e) { document.body.textContent = 'Could not reach the app: ' + e.message; } })();
