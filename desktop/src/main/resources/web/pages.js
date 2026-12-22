'use strict';
// Dashboard, Local AI, Model Library, Projects, Downloads, Update Center and Diagnostics.
let P = { project: null, data: null };
const page = (title, ...kids) => h('div', { class: 'page' }, h('h1', {}, title), kids);
const card = (...kids) => h('div', { class: 'card' }, kids);
const go = (t) => { tab = t; renderSide(); renderMain(); };
const gb = (mb) => (mb / 1000).toFixed(1) + ' GB';
async function tryApi(path, body) { try { return await api(path, body); } catch (e) { toast(e.message); return null; } }
function show(forTab, node) { if (tab === forTab) $('#main').replaceChildren(node); }

function renderDash() {
  const nothing = !S.accounts.length && !S.readyEngines.length;
  show('dash', page('Dashboard',
    S.update && card(h('strong', {}, 'New version ' + S.update.version), h('span', { class: 'muted' }, S.update.notes), h('div', {}, h('button', { class: 'primary', onclick: updateNow }, 'Update now'))),
    nothing && card(h('strong', {}, 'Start here'), h('span', { class: 'muted' }, 'Pick one: a free AI on this computer, or log in to Claude, Gemini and others.'), h('div', { class: 'row' }, h('button', { class: 'primary', onclick: () => go('models') }, 'Get a free AI (no login)'), h('button', { class: 'ghost', onclick: () => go('login') }, 'Go to Login'))),
    h('div', { class: 'grid' },
      card(h('strong', {}, 'Chats'), h('span', { class: 'muted' }, S.chats.length + ' saved'), h('button', { class: 'primary', onclick: () => { tab = 'chats'; newChat(); } }, '+ New chat')),
      card(h('strong', {}, 'Projects'), h('span', { class: 'muted' }, S.projects.length + ' on this computer'), h('button', { class: 'ghost', onclick: () => go('projects') }, 'Open projects')),
      card(h('strong', {}, 'Connected'), h('span', { class: 'muted' }, [...S.readyEngines.map(e => e.label), ...S.accounts.map(a => a.label)].join(', ') || 'Nothing yet'), h('button', { class: 'ghost', onclick: () => go('login') }, 'Login')),
      card(h('strong', {}, 'Something wrong?'), h('span', { class: 'muted' }, 'Check the app and repair it.'), h('button', { class: 'ghost', onclick: () => go('diag') }, 'Diagnostics')))));
}

async function renderLocal() {
  show('local', page('Local AI', h('div', { class: 'muted' }, 'Loading…')));
  const [hw, x, m] = await Promise.all([tryApi('/api/x/hardware'), tryApi('/api/x/local'), tryApi('/api/local')]); if (!hw || !x || !m) return;
  const ctx = h('select', {}, [2048, 4096, 8192, 16384, 32768].map(n => h('option', { value: n, selected: n === x.ctx }, n + ' tokens')));
  const threads = h('input', { type: 'number', min: 1, max: x.cores, value: x.threads, style: 'width:90px' });
  const gpu = h('input', { type: 'checkbox', checked: x.gpu });
  const path = h('input', { placeholder: 'Full path of a .gguf file', style: 'flex:1' });
  const have = m.models.filter(v => v.installed);
  show('local', page('Local AI',
    card(h('strong', {}, 'This computer'), Object.entries(hw).map(([k, v]) => h('div', { class: 'row' }, h('span', { class: 'muted', style: 'width:130px' }, k), h('span', {}, v)))),
    card(h('strong', {}, 'Your models'), !have.length && h('span', { class: 'muted' }, 'None yet. Get one in the Model Library.'),
      have.map(v => h('div', { class: 'row' }, h('span', { style: 'flex:1' }, v.label + ' · ' + gb(v.sizeMb)), v.account ? h('button', { class: 'primary', onclick: () => chatWith(v.account) }, 'Start a chat') : h('button', { class: 'ghost', onclick: () => api('/api/local/install', { id: v.id }).then(renderLocal) }, 'Use this model'),
        h('button', { class: 'link', onclick: async () => { if (!confirm('Delete ' + v.label + ' from this computer?')) return; await tryApi('/api/local/delete', { id: v.id }); await refresh(); renderLocal(); } }, 'Delete'))),
      h('div', { class: 'row' }, h('button', { class: 'ghost', onclick: () => go('models') }, 'Model Library'), h('button', { class: 'ghost', onclick: () => tryApi('/api/x/local/stop', {}).then(r => r && toast('The model is stopped; memory is free again')) }, 'Stop the running model'))),
    card(h('strong', {}, 'Settings'), h('label', { class: 'row' }, h('span', { style: 'width:130px' }, 'Context length'), ctx), h('label', { class: 'row' }, h('span', { style: 'width:130px' }, 'Processor threads'), threads), h('label', { class: 'row' }, h('span', { style: 'width:130px' }, 'Use graphics card'), gpu),
      h('div', {}, h('button', { class: 'primary', onclick: async () => { if (await tryApi('/api/x/local/settings', { ctx: ctx.value, threads: threads.value, gpu: String(gpu.checked) })) toast('Saved ✓'); } }, 'Save'))),
    card(h('strong', {}, 'Add your own model'), h('span', { class: 'muted' }, 'Copy .gguf files into the models folder, or give the path of one file.'), h('div', { class: 'row' }, path, h('button', { class: 'ghost', onclick: async () => { if (await tryApi('/api/x/local/import', { path: path.value })) { toast('Added ✓'); await refresh(); renderLocal(); } } }, 'Import')), h('div', {}, h('button', { class: 'link', onclick: () => tryApi('/api/x/local/folder', {}) }, 'Open the models folder'))),
    card(h('strong', {}, 'Ollama or LM Studio'), h('span', { class: 'muted' }, 'Already using one of these? Add it in Login.'))));
}

function renderModels() {
  show('models', page('Model Library', h('div', { class: 'muted' }, 'A download starts only when you click. After that the AI works without internet.'), h('div', { id: 'localai' })));
  paintLocal(); pollLocal();
}

async function renderDownloads() {
  const [m, x] = await Promise.all([tryApi('/api/local'), tryApi('/api/x/local')]); if (!m || !x || tab !== 'downloads') return;
  const act = (path, id) => tryApi(path, { id }).then(() => setTimeout(renderDownloads, 500));
  const busy = m.models.filter(v => v.status || v.error || v.pausedMb);
  show('downloads', page('Downloads',
    !busy.length && card(h('span', { class: 'muted' }, 'Nothing is downloading.')),
    busy.map(v => card(h('strong', {}, v.label), h('span', { class: v.error ? 'warn' : 'muted' }, v.status || v.error || 'Paused · ' + v.pausedMb + ' MB already here'),
      h('div', { class: 'row' }, v.status ? h('button', { class: 'ghost', onclick: () => act('/api/local/cancel', v.id) }, 'Pause') : h('button', { class: 'primary', onclick: () => act('/api/local/install', v.id) }, 'Resume'),
        h('button', { class: 'link', onclick: () => { if (confirm('Cancel and remove what was downloaded?')) act('/api/local/delete', v.id); } }, 'Cancel and remove')))),
    card(h('strong', {}, 'History'), x.history.length ? x.history.map(t => h('span', { class: 'muted' }, t)) : h('span', { class: 'muted' }, 'Empty'))));
  clearTimeout(renderDownloads.t); if (m.models.some(v => v.status)) renderDownloads.t = setTimeout(() => tab === 'downloads' && renderDownloads(), 1500);
}

async function renderUpdates() {
  const u = await tryApi('/api/x/update'); if (!u) return;
  const run = async (mode, ask) => { if (ask && !confirm(ask)) return; if (mode === 'update') return updateNow(); if (await tryApi('/api/x/update', { mode })) updateWait(); };
  show('updates', page('Update Center',
    card(h('strong', {}, 'Version ' + u.version), h('span', { class: 'muted' }, S.update ? 'Version ' + S.update.version + ' is ready. ' + S.update.notes : 'The app looks for new versions by itself.'),
      h('div', { class: 'row' }, S.update ? h('button', { class: 'primary', onclick: () => run('update') }, 'Update now') : h('button', { class: 'primary', onclick: () => checkUpdate().then(renderUpdates) }, 'Check for updates'))),
    card(h('strong', {}, 'Repair'), h('span', { class: 'muted' }, 'Puts all program files back. Your chats, projects, models and keys stay.'), h('div', {}, h('button', { class: 'ghost', onclick: () => run('repair', 'Download the app again and reinstall it?') }, 'Repair / reinstall'))),
    card(h('strong', {}, 'Go back'), h('span', { class: 'muted' }, u.previous ? 'The previous version (' + u.previous + ') is kept.' : 'After the next update the previous version is kept here.'), u.previous && h('div', {}, h('button', { class: 'ghost', onclick: () => run('rollback', 'Go back to version ' + u.previous + '?') }, 'Roll back'))),
    card(h('strong', {}, 'History'), u.history.length ? u.history.map(t => h('span', { class: 'muted' }, t)) : h('span', { class: 'muted' }, 'No updates yet')),
    card(h('span', { class: 'muted' }, 'Does the app not open? Use the shortcut "Update Mobile AI Coder" on your computer; it works on its own.'))));
}

async function renderDiag() {
  show('diag', page('Diagnostics', h('div', { class: 'row' }, h('div', { class: 'spin' }), 'Checking…')));
  const d = await tryApi('/api/x/diagnostics'); if (!d) return;
  show('diag', page('Diagnostics',
    d.checks.map(c => card(h('div', { class: 'row' }, h('span', { class: c.ok ? 'good' : 'warn' }, c.ok ? '✓' : '✕'), h('strong', {}, c.title), h('span', { style: 'flex:1' }), c.fix && h('button', { class: 'primary', onclick: async () => { if (c.ask && !confirm(c.fixLabel + '?')) return; const r = await tryApi('/api/x/fix', { id: c.fix }); if (r) { toast(r.message); renderDiag(); } } }, c.fixLabel)), h('span', { class: 'muted' }, c.detail))),
    card(h('strong', {}, 'How long starting took'), d.startup.map(s => h('div', { class: 'row' }, h('span', { class: 'muted', style: 'width:220px' }, s.name), h('span', {}, 'after ' + (s.ms / 1000).toFixed(2) + ' s')))),
    card(h('strong', {}, 'Error log'), d.log.length ? h('pre', { class: 'log' }, d.log.join('\n')) : h('span', { class: 'muted' }, 'No errors recorded'), h('span', { class: 'muted' }, 'Stays on this computer. Keys are blanked.'), d.log.length ? h('div', {}, h('button', { class: 'link', onclick: () => copyText(d.log.join('\n')) }, 'Copy log')) : null)));
}

async function renderProjects() {
  if (!P.project) {
    show('projects', page('Projects', h('div', {}, h('button', { class: 'primary', onclick: newProject }, '+ New project')),
      !S.projects.length && card(h('span', { class: 'muted' }, 'No projects yet.')),
      S.projects.map(n => card(h('div', { class: 'row' }, h('strong', { style: 'flex:1' }, n), h('button', { class: 'primary', onclick: () => { tab = 'code'; openSession('code', n); } }, 'Work with AI'), h('button', { class: 'ghost', onclick: () => { P.project = n; renderProjects(); } }, 'Files and tools'))))));
    return;
  }
  const name = P.project, d = await tryApi('/api/x/project?name=' + encodeURIComponent(name)); if (!d) return;
  const view = h('div', { id: 'view' }), msg = h('input', { placeholder: 'What did you change?', style: 'flex:1' });
  const open = async (path) => {
    const r = await tryApi('/api/x/project/file?name=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(path)); if (!r) return;
    const ed = h('textarea', { class: 'editor', spellcheck: 'false' }); ed.value = r.text;
    view.replaceChildren(card(h('div', { class: 'row' }, h('strong', { style: 'flex:1' }, path), h('button', { class: 'primary', onclick: async () => { if (await tryApi('/api/x/project/save', { name, path, text: ed.value })) toast('Saved ✓'); } }, 'Save'), h('button', { class: 'link', onclick: () => view.replaceChildren() }, 'Close')), ed)); view.scrollIntoView();
  };
  const diff = async (path) => { const r = await tryApi('/api/x/project/diff?name=' + encodeURIComponent(name) + '&path=' + encodeURIComponent(path)); if (!r) return;
    view.replaceChildren(card(h('strong', {}, 'Changes in ' + path), h('pre', { class: 'log' }, r.diff.split('\n').map(l => h('div', { class: l[0] === '+' ? 'add' : l[0] === '-' ? 'del' : '' }, l))))); view.scrollIntoView(); };
  show('projects', page(name,
    h('div', { class: 'row' }, h('button', { class: 'link', onclick: () => { P.project = null; renderProjects(); } }, '← All projects'), h('button', { class: 'primary', onclick: () => { tab = 'code'; openSession('code', name); } }, 'Work with AI'), h('button', { class: 'ghost', onclick: () => tryApi('/api/folder', { kind: 'code', name }) }, 'Open folder')),
    d.changes && d.changes.length ? card(h('strong', {}, 'Changed since the last backup'), d.changes.map(c => h('div', { class: 'row' }, h('span', { class: 'muted', style: 'width:70px' }, c.what), h('span', { style: 'flex:1' }, c.path), h('button', { class: 'link', onclick: () => diff(c.path) }, 'Compare'))),
      h('div', {}, h('button', { class: 'ghost', onclick: async () => { if (!confirm('Put the project back the way it was before the last change?\n\nThe current files are backed up first.')) return; const r = await tryApi('/api/x/project/undo', { name }); if (r) { toast(r.files + ' files put back'); renderProjects(); } } }, 'Undo these changes'))) : null,
    card(h('strong', {}, 'Files'), !d.files.length && h('span', { class: 'muted' }, 'Empty. Ask the AI to make something.'), d.files.map(f => h('div', { class: 'item', onclick: () => open(f.path) }, h('span', {}, f.path), h('span', { class: 'muted' }, f.size + ' B')))), view,
    terminalCard(name),
    card(h('strong', {}, 'Git' + (d.branch ? ' · ' + d.branch : '')), d.git ? h('pre', { class: 'log' }, d.git.join('\n')) : h('span', { class: 'muted' }, 'Not started yet. The first save starts it.'), h('div', { class: 'row' }, msg, h('button', { class: 'ghost', onclick: async () => { const r = await tryApi('/api/x/project/commit', { name, message: msg.value }); if (r) { toast(r.message); renderProjects(); } } }, 'Save version (commit)'))),
    card(h('strong', {}, 'Backups'), h('span', { class: 'muted' }, d.backups.length + ' kept. One is made before every time the AI works.'), h('div', {}, h('button', { class: 'ghost', onclick: async () => { if (await tryApi('/api/x/project/backup', { name })) { toast('Backup made ✓'); renderProjects(); } } }, 'Back up now')),
      d.backups.map(b => h('div', { class: 'row' }, h('span', { style: 'flex:1' }, b), h('button', { class: 'link', onclick: async () => { if (!confirm('Go back to the backup of ' + b + '?\n\nThe current files are backed up first.')) return; const r = await tryApi('/api/x/project/undo', { name, backup: b }); if (r) { toast(r.files + ' files put back'); renderProjects(); } } }, 'Restore'))))));
}

// ---- files attached to a message ----
let attached = [];
function paintAttached() { const box = $('#attached'); if (box) box.replaceChildren(...attached.map((f, i) => h('button', { class: 'chip', title: 'Remove', onclick: () => { attached.splice(i, 1); paintAttached(); } }, f.name + ' ✕'))); }
function addFiles(list) {
  for (const f of list) {
    if (attached.length >= 6) return toast('At most 6 files at once');
    if (f.size > 8000000) { toast(f.name + ' is too big (8 MB at most)'); continue; }
    const r = new FileReader(); r.onload = () => { attached.push({ name: f.name || 'picture.png', data: String(r.result).split(',')[1] || '' }); paintAttached(); }; r.readAsDataURL(f);
  }
}
// a screenshot can be pasted, and files can be dropped on the window
window.addEventListener('paste', (e) => { if ($('#composer') && e.clipboardData.files.length) { e.preventDefault(); addFiles(e.clipboardData.files); } });
window.addEventListener('dragover', (e) => e.preventDefault());
window.addEventListener('drop', (e) => { e.preventDefault(); if ($('#composer') && e.dataTransfer.files.length) addFiles(e.dataTransfer.files); });

// ---- terminal ----
function terminalCard(name) {
  const screen = h('pre', { class: 'log term' }), line = h('input', { id: 'termline', placeholder: 'Type a command and press Enter', style: 'flex:1', spellcheck: 'false', autocomplete: 'off' });
  let from = 0, past = [], at = 0;
  const read = async () => {
    if (!screen.isConnected) return;
    try { const r = await api('/api/x/term?name=' + encodeURIComponent(name) + '&from=' + from); if (r.text) { screen.append(r.text); if (screen.textContent.length > 120000) screen.textContent = screen.textContent.slice(-80000); screen.scrollTop = screen.scrollHeight; } from = r.next; } catch (e) { }
    setTimeout(read, 400);
  };
  const send = async () => { const v = line.value; line.value = ''; if (v) { past.push(v); at = past.length; screen.append('$ ' + v + '\n'); } await tryApi('/api/x/term/send', { name, line: v }); };
  line.addEventListener('keydown', (e) => { if (e.key === 'Enter') send(); else if (e.key === 'ArrowUp' && at > 0) { line.value = past[--at]; e.preventDefault(); } else if (e.key === 'ArrowDown' && at < past.length) line.value = past[++at] || ''; });
  setTimeout(read, 50);
  return card(h('strong', {}, 'Terminal'), h('span', { class: 'muted' }, 'A shell that stays open in this project folder, on your computer. Only run commands you understand.'), screen,
    h('div', { class: 'row' }, line, h('button', { class: 'ghost', onclick: send }, 'Run'), h('button', { class: 'link', onclick: async () => { if (await tryApi('/api/x/term/restart', { name })) { from = 0; screen.textContent = ''; } } }, 'Stop / restart')));
}
