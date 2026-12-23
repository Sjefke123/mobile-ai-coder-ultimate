"""Runs on a real Windows, Mac or Linux machine after install: start time, a screenshot of the real window, and a real local AI."""
import json, os, platform, re, subprocess, sys, time, urllib.request

home = os.path.expanduser('~')
if sys.platform == 'win32':
    app = os.path.join(os.environ['LOCALAPPDATA'], 'MobileAICoderApp')
elif sys.platform == 'darwin':
    app = os.path.join(home, 'Applications', 'Mobile AI Coder.app', 'Contents', 'Resources')
else:
    app = os.path.join(home, '.local', 'share', 'mobile-ai-coder-app')
java = os.path.join(app, 'runtime', 'bin', 'java.exe' if sys.platform == 'win32' else 'java')
window = sys.platform in ('win32', 'darwin')
url_file = os.path.join(home, '.mobileaicoder', 'running.url')
out = os.path.abspath('shots'); os.makedirs(out, exist_ok=True)


def start(extra):
    if os.path.exists(url_file):
        os.remove(url_file)
    began = time.time()
    p = subprocess.Popen([java, '-jar', os.path.join(app, 'app.jar'), '--keep-running'] + extra, stdout=open('app.log', 'w'), stderr=subprocess.STDOUT)
    while not (os.path.exists(url_file) and '?t=' in open(url_file).read()):
        assert time.time() - began < 90 and p.poll() is None, open('app.log').read()
        time.sleep(0.05)
    url = open(url_file).read().strip()
    base, token = url.split('/?t=')
    return p, base, token, began


def call(base, token, path, body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(base + path, data=data, headers={'Cookie': 'mac=' + token, 'Content-Type': 'application/json'})
    return json.load(urllib.request.urlopen(req, timeout=200))


def screenshot(name):
    path = os.path.join(out, name)
    try:
        if sys.platform == 'darwin':
            subprocess.run(['screencapture', '-x', path], check=True, timeout=30)
        elif sys.platform == 'win32':
            script = ("Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $b=[System.Windows.Forms.Screen]::PrimaryScreen.Bounds; "
                      "$i=New-Object Drawing.Bitmap $b.Width,$b.Height; [Drawing.Graphics]::FromImage($i).CopyFromScreen($b.Location,[Drawing.Point]::Empty,$b.Size); "
                      "$i.Save('%s')" % path)
            subprocess.run(['powershell', '-NoProfile', '-Command', script], check=True, timeout=60)
        print('screenshot', name, os.path.getsize(path), 'bytes')
    except Exception as e:
        print('no screenshot:', e)


system = {'win32': 'windows', 'darwin': 'mac-' + platform.machine()}.get(sys.platform, 'linux')
for turn in ('first', 'second'):
    p, base, token, began = start([] if window else ['--no-browser'])
    marks = []
    for _ in range(200):
        marks = call(base, token, '/api/x/diagnostics')['startup']
        if not window or any(m['name'] == 'First screen drawn' for m in marks):
            break
        time.sleep(0.25)
    seen = not window or any(m['name'] == 'First screen drawn' for m in marks)
    print('START', system, turn, 'run:', ', '.join('%s %.2fs' % (m['name'], m['ms'] / 1000) for m in marks), '| total %.2fs' % (time.time() - began))
    if not seen:
        screenshot(system + '-problem.png')
    assert seen, 'the window never showed the app'
    assert not any('did not show' in l for l in call(base, token, '/api/x/diagnostics')['log']), 'the app window did not show; the normal browser was needed'
    if turn == 'first':
        call(base, token, '/api/quit', {})
        p.wait(timeout=60)
    elif window:          # the second copy stays open for the screenshot and the AI test
        time.sleep(6)
        screenshot(system + '.png')

call(base, token, '/api/local/install', {'id': 'q05'})
began = time.time()
while True:
    row = next(m for m in call(base, token, '/api/local')['models'] if m['id'] == 'q05')
    assert not row['error'], row['error']
    if row['installed'] and not row['status'] and row['account']:
        break
    assert time.time() - began < 900, 'download took too long'
    time.sleep(3)
print('MODEL downloaded in %.0f s' % (time.time() - began))
name = call(base, token, '/api/session/create', {'kind': 'chat'})['name']
began = time.time()
call(base, token, '/api/session/send', {'kind': 'chat', 'name': name, 'text': 'What is the capital of France? Answer with one word.'})
while True:
    time.sleep(1)
    s = call(base, token, '/api/session?kind=chat&name=' + name)
    if not s['running']:
        break
    assert time.time() - began < 400, 'no answer'
answer = [l for l in s['lines'] if l['k'] != 'user']
print('ANSWER after %.0f s:' % (time.time() - began), [(l['k'], l['t'][:200]) for l in answer])
for c in call(base, token, '/api/x/diagnostics')['checks']:
    print('CHECK', 'ok  ' if c['ok'] else 'FAIL', c['title'], '-', c['detail'][:120])
print('GRAPHICS', call(base, token, '/api/x/hardware').get('Graphics'))
call(base, token, '/api/quit', {})
assert answer and answer[0]['k'] == 'ai' and 'Paris' in answer[0]['t'], 'the local AI did not answer correctly'
