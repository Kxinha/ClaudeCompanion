#!/usr/bin/env python3
"""Tiny offline-mode Minecraft client for testing. Usage: mcclient.py host port name proto packets.json|- cmdfile
Lines appended to cmdfile are sent: '/cmd' as a command, '!sneak' taps the sneak key (needs packets.json),
anything else as chat.
Prints readable text from chat packets."""
import json, socket, struct, sys, threading, time, uuid, zlib, hashlib, os, re

host, port, name, proto, pk, cmdfile = sys.argv[1], int(sys.argv[2]), sys.argv[3], int(sys.argv[4]), sys.argv[5], sys.argv[6]

if pk != '-':
    P = json.load(open(pk))
    def pid(state, direction, n):
        return P[state][direction]['minecraft:' + n]['protocol_id']
    CB = {k: {v['protocol_id']: n.split(':')[1] for n, v in P[k]['clientbound'].items()} for k in P if 'clientbound' in P[k]}
else:  # 1.20.1, protocol 763
    SB = {('play', 'accept_teleportation'): 0x00, ('play', 'chat_command'): 0x04, ('play', 'chat'): 0x05,
          ('play', 'keep_alive'): 0x12, ('login', 'hello'): 0x00, ('handshake', 'intention'): 0x00}
    CBT = {'login': {0x00: 'login_disconnect', 0x02: 'game_profile', 0x03: 'login_compression', 0x04: 'custom_query'},
           'play': {0x1A: 'disconnect', 0x23: 'keep_alive', 0x3C: 'player_position', 0x64: 'system_chat', 0x35: 'player_chat', 0x1B: 'disguised_chat'}}
    def pid(state, direction, n):
        return SB[(state, n)]
    CB = CBT

def varint(v):
    out = b''
    v &= 0xFFFFFFFF
    while True:
        b = v & 0x7F
        v >>= 7
        if v:
            out += bytes([b | 0x80])
        else:
            return out + bytes([b])

def rvarint(buf, i):
    n = s = 0
    while True:
        b = buf[i]; i += 1
        n |= (b & 0x7F) << s
        s += 7
        if not b & 0x80:
            break
    if n & 0x80000000:
        n -= 1 << 32
    return n, i

def string(s):
    b = s.encode()
    return varint(len(b)) + b

sock = socket.create_connection((host, port))
lock = threading.Lock()
threshold = -1

def send(packet_id, data=b''):
    body = varint(packet_id) + data
    with lock:
        if threshold >= 0:
            if len(body) >= threshold:
                c = zlib.compress(body)
                body = varint(len(body)) + c
            else:
                body = varint(0) + body
        sock.sendall(varint(len(body)) + body)

rbuf = b''
def recv_exact(n):
    global rbuf
    while len(rbuf) < n:
        d = sock.recv(65536)
        if not d:
            raise EOFError
        rbuf += d
    out, rbuf = rbuf[:n], rbuf[n:]
    return out

def read_packet():
    # length varint
    n = s = 0
    while True:
        b = recv_exact(1)[0]
        n |= (b & 0x7F) << s
        s += 7
        if not b & 0x80:
            break
    data = recv_exact(n)
    if threshold >= 0:
        dl, i = rvarint(data, 0)
        data = zlib.decompress(data[i:]) if dl else data[i:]
    p, i = rvarint(data, 0)
    return p, data[i:]

def texts(data):
    out = []
    for m in re.finditer(rb'[\x20-\x7e\xc2-\xf4][\x20-\x7e\x80-\xbf\xc2-\xf4]{2,}', data):
        t = m.group().decode('utf-8', 'replace')
        if t in ('text', 'color', 'extra', 'translate', 'with', 'bold', 'italic', 'insertion', 'clickEvent', 'hoverEvent'):
            continue
        out.append(t)
    return ' | '.join(out)

state = 'login'
send(pid('handshake', 'serverbound', 'intention') if pk != '-' else 0, varint(proto) + string(host) + struct.pack('>H', port) + varint(2))
u = uuid.UUID(bytes=hashlib.md5(('OfflinePlayer:' + name).encode()).digest(), version=3)
if proto >= 764:
    send(pid('login', 'serverbound', 'hello'), string(name) + u.bytes)
else:
    send(0x00, string(name) + b'\x01' + u.bytes)

def log(*a):
    print(time.strftime('%H:%M:%S'), *a, flush=True)

def commander():
    with open(cmdfile, 'a'):
        pass
    f = open(cmdfile)
    f.seek(0, 2)
    while True:
        line = f.readline()
        if not line:
            time.sleep(0.2)
            continue
        line = line.rstrip('\n')
        if not line or state != 'play':
            continue
        ts = struct.pack('>q', int(time.time() * 1000)) + struct.pack('>q', 0)
        if line == '!sneak':
            # player_command: entity id, action 0 press shift, 1 release, jump boost 0
            send(pid('play', 'serverbound', 'player_command'), varint(eid) + varint(0) + varint(0))
            time.sleep(0.3)
            send(pid('play', 'serverbound', 'player_command'), varint(eid) + varint(1) + varint(0))
            log('SENT', line)
            continue
        if line.startswith('/'):
            cmd = line[1:]
            if proto >= 766:
                send(pid('play', 'serverbound', 'chat_command'), string(cmd))
            else:
                send(pid('play', 'serverbound', 'chat_command'), string(cmd) + ts + varint(0) + varint(0) + b'\x00\x00\x00')
        else:
            send(pid('play', 'serverbound', 'chat'), string(line) + ts + b'\x00' + varint(0) + b'\x00\x00\x00')
        log('SENT', line)

eid = 0
threading.Thread(target=commander, daemon=True).start()

while True:
    try:
        p, data = read_packet()
    except EOFError:
        log('DISCONNECTED')
        break
    n = CB.get(state, {}).get(p, hex(p))
    if state == 'login':
        if n == 'login_compression':
            threshold, _ = rvarint(data, 0)
        elif n == 'game_profile' or n == 'login_finished':
            log('LOGGED IN')
            if proto >= 764:
                send(pid('login', 'serverbound', 'login_acknowledged'))
                state = 'configuration'
            else:
                state = 'play'
        elif n == 'login_disconnect':
            log('LOGIN KICK', texts(data))
            break
        elif n == 'custom_query':
            mid, _ = rvarint(data, 0)
            send(0x02 if proto < 764 else pid('login', 'serverbound', 'custom_query_answer'), varint(mid) + (b'\x00' if proto >= 764 else b'\x00'))
    elif state == 'configuration':
        if n == 'select_known_packs':
            send(pid('configuration', 'serverbound', 'select_known_packs'), data)
        elif n == 'keep_alive':
            send(pid('configuration', 'serverbound', 'keep_alive'), data)
        elif n == 'ping':
            send(pid('configuration', 'serverbound', 'pong'), data)
        elif n == 'finish_configuration':
            send(pid('configuration', 'serverbound', 'finish_configuration'))
            state = 'play'
            log('IN PLAY')
        elif n == 'disconnect':
            log('CONFIG KICK', texts(data))
            break
    else:
        # Skins: a textures property in player info, printed with the skin url and whether Mojang signed it.
        j = data.find(b'\x08textures')
        while j >= 0:
            vl, k = rvarint(data, j + 9)
            value = data[k:k + vl].decode('ascii', 'replace')
            signed = k + vl < len(data) and data[k + vl] == 1
            try:
                import base64
                tex = json.loads(base64.b64decode(value))['textures'].get('SKIN', {}).get('url', '?')
            except Exception:
                tex = '?'
            log('SKIN', tex, 'signed' if signed else 'UNSIGNED')
            j = data.find(b'\x08textures', k + vl)
        if n == 'keep_alive':
            send(pid('play', 'serverbound', 'keep_alive'), data)
        elif n == 'ping':
            send(pid('play', 'serverbound', 'pong'), data)
        elif n == 'player_position':
            i = len(data) - 1
            while i > 0 and data[i - 1] & 0x80:
                i -= 1
            tid, _ = rvarint(data, i)
            send(pid('play', 'serverbound', 'accept_teleportation'), varint(tid))
        elif n == 'login':
            eid = struct.unpack('>i', data[:4])[0]
        elif n == 'set_camera':
            cam, _ = rvarint(data, 0)
            log('CAMERA', 'self' if cam == eid else cam)
        elif n == 'game_event' and data[0] == 3:
            log('GAME MODE', {0: 'survival', 1: 'creative', 2: 'adventure', 3: 'spectator'}.get(int(struct.unpack('>f', data[1:5])[0]), '?'))
        elif n in ('system_chat', 'player_chat', 'disguised_chat'):
            log('CHAT', texts(data))
        elif n == 'disconnect':
            log('KICK', texts(data))
            break
