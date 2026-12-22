'use strict';
// Markdown to DOM nodes (never innerHTML, so nothing an AI writes can run as code in the app).
const KEYWORDS = 'abstract|async|await|bool|boolean|break|case|catch|class|const|continue|def|default|del|do|elif|else|enum|except|export|extends|false|final|finally|float|fn|for|from|fun|func|function|if|implements|import|in|int|interface|is|lambda|let|match|new|nil|none|None|not|null|or|and|override|package|pass|private|protected|public|return|self|static|struct|super|switch|this|throw|true|True|False|try|type|typeof|val|var|void|while|with|yield|echo|then|fi|done';
function highlight(code, lang) {
  if (code.length > 30000) return [code];
  const hash = /^(py|python|sh|bash|shell|yaml|yml|toml|ruby|rb|powershell|ps1)$/i.test(lang);
  const re = new RegExp('(\\/\\*[\\s\\S]*?\\*\\/|<!--[\\s\\S]*?-->|' + (hash ? '#[^\\n]*' : '\\/\\/[^\\n]*') + ')|("(?:\\\\.|[^"\\\\\\n])*"|\'(?:\\\\.|[^\'\\\\\\n])*\'|`(?:\\\\.|[^`\\\\])*`)|\\b(' + KEYWORDS + ')\\b|\\b(\\d+(?:\\.\\d+)?)\\b', 'g');
  const out = []; let at = 0, m;
  while ((m = re.exec(code))) { if (m.index > at) out.push(code.slice(at, m.index)); out.push(h('span', { class: m[1] ? 'hc' : m[2] ? 'hs' : m[3] ? 'hk' : 'hn' }, m[0])); at = re.lastIndex; }
  out.push(code.slice(at)); return out;
}
function copyText(text) { navigator.clipboard.writeText(text).then(() => toast('Copied ✓'), () => toast('Could not copy. Select the text and press Ctrl+C.')); }
function codeBlock(code, lang) {
  return h('div', { class: 'codebox' }, h('div', { class: 'codehead' }, h('span', {}, lang || 'code'), h('button', { class: 'link', onclick: () => copyText(code) }, 'Copy')), h('pre', {}, highlight(code, lang)));
}
function inline(text) {
  const out = []; const re = /(`[^`\n]+`)|(\*\*[^*\n]+\*\*)|(\*[^*\s][^*\n]*\*)|\[([^\]\n]+)\]\((https?:\/\/[^)\s]+)\)/g; let at = 0, m;
  while ((m = re.exec(text))) {
    if (m.index > at) out.push(text.slice(at, m.index));
    if (m[1]) out.push(h('code', {}, m[1].slice(1, -1))); else if (m[2]) out.push(h('strong', {}, m[2].slice(2, -2))); else if (m[3]) out.push(h('em', {}, m[3].slice(1, -1)));
    else { const url = m[5]; out.push(h('a', { href: '#', title: url, onclick: (e) => { e.preventDefault(); openLink(url); } }, m[4])); }
    at = re.lastIndex;
  }
  out.push(text.slice(at)); return out;
}
function markdown(text) {
  const out = []; const lines = String(text).split('\n'); let i = 0, para = [], list = null;
  const flush = () => { if (para.length) out.push(h('p', {}, inline(para.join('\n')))); para = []; if (list) out.push(list); list = null; };
  while (i < lines.length) {
    const line = lines[i]; const fence = line.match(/^\s*```\s*([\w+#.-]*)/);
    if (fence) { flush(); const code = []; i++; while (i < lines.length && !/^\s*```\s*$/.test(lines[i])) code.push(lines[i++]); i++; out.push(codeBlock(code.join('\n'), fence[1])); continue; }
    let m;
    if ((m = line.match(/^(#{1,4})\s+(.*)/))) { flush(); out.push(h('h' + Math.min(4, m[1].length + 2), {}, inline(m[2]))); }
    else if ((m = line.match(/^\s*([-*]|\d+[.)])\s+(.*)/))) { const tag = /\d/.test(m[1]) ? 'ol' : 'ul'; if (para.length || (list && list.tagName.toLowerCase() !== tag)) flush(); if (!list) list = h(tag, {}); list.append(h('li', {}, inline(m[2]))); }
    else if (!line.trim()) flush();
    else { if (list) flush(); para.push(line); }
    i++;
  }
  flush(); return out;
}
