"""Golden samples: record / check. Called by bin/samples, which resets the tables first so ids are stable."""
import json, pathlib, re, sys, urllib.error, urllib.request
from decimal import Decimal

SERVICES = {'legacy': 'http://127.0.0.1:18011', 'modern': 'http://127.0.0.1:18025'}
VOLATILE = {'timestamp'}  # only in the framework's own error bodies
TIMESTAMP = re.compile(r'"timestamp":"[^"]*"')

def call(base, r):
    data = json.dumps(r['body']).encode() if 'body' in r else None
    req = urllib.request.Request(base + r['path'], data, {'Content-Type': 'application/json'}, method=r['method'])
    try:
        with urllib.request.urlopen(req, timeout=15) as x: return x.status, x.read().decode()
    except urllib.error.HTTPError as e: return e.code, e.read().decode()

def flat(v, path='$'):
    """{'$.offers[0].price': value}; numbers keep their exact decimal text."""
    if isinstance(v, dict):
        return {k2: x for k in v if k not in VOLATILE for k2, x in flat(v[k], f'{path}.{k}').items()} or {path: '{}'}
    if isinstance(v, list):
        return {k2: x for i, e in enumerate(v) for k2, x in flat(e, f'{path}[{i}]').items()} or {path: '[]'}
    return {path: v}

def view(status, body):
    return {'$status': status} | flat(json.loads(body, parse_float=Decimal))

def diff(a, b):
    """Paths whose value differs. A different status makes comparing the bodies pointless."""
    if a['$status'] != b['$status']: return {'$status': (a['$status'], b['$status'])}
    miss = '<absent>'
    return {k: (a.get(k, miss), b.get(k, miss)) for k in {**a, **b} if repr(a.get(k, miss)) != repr(b.get(k, miss))}

def main():
    mode, root = sys.argv[1], pathlib.Path(sys.argv[2])
    if mode not in ('record', 'check'): sys.exit('usage: bin/samples [record|check]')
    known = json.loads((root / 'known-differences.json').read_text()) if (root / 'known-differences.json').exists() else {}
    bad = same_bytes = 0
    requests = json.loads((root / 'requests.json').read_text())
    for r in requests:
        got = {s: call(base, r) for s, base in SERVICES.items()}
        problems = []
        for s, (status, body) in got.items():
            f = root / 'golden' / s / (r['name'] + '.txt')
            if mode == 'record':
                f.parent.mkdir(parents=True, exist_ok=True); f.write_text(f'{status}\n{TIMESTAMP.sub(chr(34) + "timestamp" + chr(34) + ":null", body)}\n')
            else:
                st, old = f.read_text().rstrip('\n').split('\n', 1)
                problems += [f'{s} no longer matches its golden sample at {k}: {v[0]!r} -> {v[1]!r}' for k, v in diff(view(int(st), old), view(status, body)).items()]
        d = diff(view(*got['legacy']), view(*got['modern']))
        paths = {re.sub(r'\[\d+\]', '[]', k): v for k, v in d.items()}
        allowed = set(known.get(r['name'], {}).get('paths', []))
        problems += [f'unexpected difference {k}: legacy {v[0]!r}, modern {v[1]!r}' for k, v in paths.items() if k not in allowed]
        problems += [f'known difference is gone: {k}' for k in allowed - paths.keys()]
        same_bytes += got['legacy'] == got['modern']
        print(('FAIL ' if problems else 'ok   ') + r['name'] + (f"  (known: {', '.join(sorted(allowed))})" if allowed else ''))
        for p in problems: print('       ' + p)
        bad += bool(problems)
    print(f'{len(requests)} requests, {bad} with problems, {same_bytes} byte-identical')
    sys.exit(bad > 0 and mode == 'check')

main()
