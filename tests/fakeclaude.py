#!/usr/bin/env python3
"""Stand in for `claude -p` in tests, so bot behavior can be checked without a model.

Point claudeCommand at this file and set FAKE_CLAUDE_DIR in the server's environment.
Every run (one bot turn) takes the lowest numbered file from $FAKE_CLAUDE_DIR/turns/*.json,
a JSON list of {"tool": name, "args": {...}}, calls those MCP tools in order through the
mod's bridge, and moves the file to done/. With no file it does nothing, like a turn that
only thinks. Prompts and tool results are appended to $FAKE_CLAUDE_DIR/log.txt."""
import json, os, sys, time, urllib.request

d = os.environ.get('FAKE_CLAUDE_DIR', '/tmp/fakeclaude')
os.makedirs(os.path.join(d, 'turns'), exist_ok=True)
os.makedirs(os.path.join(d, 'done'), exist_ok=True)
args = sys.argv[1:]

def arg(name):
    return args[args.index(name) + 1] if name in args else None

sid = arg('--session-id') or arg('--resume') or 'fake'
prompt = sys.stdin.read()
log = open(os.path.join(d, 'log.txt'), 'a')
log.write('=== turn %s\n%s\n' % (time.strftime('%H:%M:%S'), prompt))
log.flush()

calls = []
turns = sorted(f for f in os.listdir(os.path.join(d, 'turns')) if f.endswith('.json'))
if turns and arg('--mcp-config'):
    path = os.path.join(d, 'turns', turns[0])
    calls = json.load(open(path))
    os.rename(path, os.path.join(d, 'done', turns[0]))
    srv = json.loads(arg('--mcp-config'))['mcpServers']['minecraft']
    for i, c in enumerate(calls):
        body = json.dumps({'jsonrpc': '2.0', 'id': i + 1, 'method': 'tools/call',
                           'params': {'name': c['tool'], 'arguments': c.get('args', {})}}).encode()
        req = urllib.request.Request(srv['url'], data=body, headers=dict(srv['headers'], **{'Content-Type': 'application/json'}))
        try:
            res = json.load(urllib.request.urlopen(req, timeout=180))
            text = res.get('result', {}).get('content', [{}])[0].get('text', res)
        except Exception as e:
            text = 'ERROR %r' % e
        log.write('--- %s %s\n%s\n' % (c['tool'], json.dumps(c.get('args', {})), text))
        log.flush()

uses = [{'type': 'tool_use', 'id': 't%d' % i, 'name': 'mcp__minecraft__' + c['tool'], 'input': c.get('args', {})}
        for i, c in enumerate(calls)]
if uses:
    print(json.dumps({'type': 'assistant', 'message': {'content': uses}}))
print(json.dumps({'type': 'result', 'subtype': 'success', 'is_error': False, 'session_id': sid, 'result': ''}))
