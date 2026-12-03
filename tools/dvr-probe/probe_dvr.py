#!/usr/bin/env python3
"""Read-only probe of a Xiongmai/XMEye (Floureon) DVR for issue #10, DVR playback.

Standard library only. It never changes anything on the recorder:
  1. finds recorders on the local /24 networks (WS-Discovery + TCP 34567 scan),
  2. checks which ports are open,
  3. asks the ONVIF device service which services it offers (Recording/Search/Replay = Profile G),
  4. logs in over DVR-IP (port 34567) and, if that works, reads SystemInfo and lists
     recordings for the last 24 hours on each channel.

Usage:
  python probe_dvr.py                    # discover, try user "admin" with a blank password
  python probe_dvr.py --host 192.168.1.10
  python probe_dvr.py --host 192.168.1.10 --user admin --ask-password
  python probe_dvr.py --host 192.168.1.10 --ask-password --try-playback
  python probe_dvr.py --subnet 192.168.0.0/16   # networks wider than a /24
The password is never printed. Paste the output (it contains no secrets) into the thread.
"""
import argparse
import concurrent.futures as cf
import datetime as dt
import getpass
import hashlib
import ipaddress
import json
import re
import socket
import struct
import urllib.request
import uuid

DVRIP_PORT = 34567
CHECK_PORTS = [80, 554, 8000, 8080, 8899, 34567, 34568, 34599]


def local_networks():
    nets = set()
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        nets.add(ipaddress.ip_network(s.getsockname()[0] + "/24", strict=False))
        s.close()
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip.startswith(("192.168.", "10.", "172.")):
                nets.add(ipaddress.ip_network(ip + "/24", strict=False))
    except OSError:
        pass
    return sorted(nets, key=str)


def port_open(host, port, timeout=0.6):
    try:
        with socket.create_connection((str(host), port), timeout=timeout):
            return True
    except OSError:
        return False


def ws_discovery(timeout=3.0):
    msg = f"""<?xml version="1.0" encoding="UTF-8"?>
<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing"
 xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
<e:Header><w:MessageID>uuid:{uuid.uuid4()}</w:MessageID><w:To e:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>
<w:Action e:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>
<e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body></e:Envelope>"""
    found = {}
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(timeout)
    try:
        s.sendto(msg.encode(), ("239.255.255.250", 3702))
        while True:
            data, addr = s.recvfrom(65535)
            xaddrs = re.findall(r"<[^>]*XAddrs>([^<]+)<", data.decode(errors="replace"))
            found[addr[0]] = xaddrs[0].split() if xaddrs else []
    except OSError:
        pass
    finally:
        s.close()
    return found


def soap(url, body, timeout=4):
    env = ('<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" '
           'xmlns:tds="http://www.onvif.org/ver10/device/wsdl"><s:Body>' + body + "</s:Body></s:Envelope>")
    req = urllib.request.Request(url, env.encode(), {"Content-Type": "application/soap+xml; charset=utf-8"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read().decode(errors="replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(errors="replace")
    except OSError as e:
        return None, str(e)


def probe_onvif(host, xaddrs):
    urls = list(xaddrs) or [f"http://{host}:{p}/onvif/device_service" for p in (8899, 80, 8000)]
    for url in urls:
        status, text = soap(url, '<tds:GetServices><tds:IncludeCapability>false</tds:IncludeCapability></tds:GetServices>')
        if status is None:
            continue
        print(f"  ONVIF GetServices {url} -> HTTP {status}")
        ns = sorted(set(re.findall(r"<[^>]*Namespace>([^<]+)<", text)))
        for n in ns:
            print(f"    service: {n}")
        if not ns:
            status2, text2 = soap(url, "<tds:GetCapabilities><tds:Category>All</tds:Category></tds:GetCapabilities>")
            print(f"  ONVIF GetCapabilities -> HTTP {status2}")
            caps = sorted(set(re.findall(r"<(?:\w+:)?(Analytics|Device|Events|Imaging|Media|PTZ|Recording|Search|Replay|Receiver|DeviceIO)>", text2)))
            print(f"    capabilities: {caps or text2[:300]!r}")
            ns = caps
        profile_g = any(re.search(r"recording|search|replay", n, re.I) for n in ns)
        print(f"  ONVIF Profile G services (Recording/Search/Replay) present: {profile_g}")
        return
    print("  ONVIF: no device service answered on the usual ports")


def sofia_hash(password):
    md5 = hashlib.md5(password.encode()).digest()
    chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    return "".join(chars[(a + b) % 62] for a, b in zip(md5[::2], md5[1::2]))


class Dvrip:
    def __init__(self, host):
        self.sock = socket.create_connection((str(host), DVRIP_PORT), timeout=8)
        self.session = 0
        self.seq = 0

    def _recv(self, n):
        buf = b""
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise ConnectionError("connection closed")
            buf += chunk
        return buf

    def send(self, msg, data):
        payload = json.dumps(data).encode()
        self.sock.sendall(struct.pack("<BB2xII2xHI", 255, 0, self.session, self.seq, msg, len(payload) + 2)
                          + payload + b"\x0a\x00")
        self.seq += 1
        head = self._recv(20)
        _, _, session, _, _, length = struct.unpack("<BB2xII2xHI", head)
        body = self._recv(length)
        text = bytes(b for b in body if b >= 32 or b in (9, 10, 13)).decode("latin1")
        return json.loads(text, strict=False)

    def send_only(self, msg, data):
        payload = json.dumps(data).encode()
        self.sock.sendall(struct.pack("<BB2xII2xHI", 255, 0, self.session, self.seq, msg, len(payload) + 2)
                          + payload + b"\x0a\x00")
        self.seq += 1

    def read_packet(self):
        head = self._recv(20)
        _, _, _, _, msgid, length = struct.unpack("<BB2xII2xHI", head)
        return msgid, self._recv(length)

    def sid(self):
        return "0x%08X" % self.session

    def login(self, user, password):
        r = self.send(1000, {"EncryptType": "MD5", "LoginType": "DVRIP-Web",
                             "PassWord": sofia_hash(password), "UserName": user})
        if r.get("Ret") in (100, 515):
            self.session = int(r["SessionID"], 16)
        return r

    def get(self, name, code=1042):
        return self.send(code, {"Name": name, "SessionID": self.sid()})

    def files(self, channel, start, end, ftype):
        return self.send(1440, {"Name": "OPFileQuery", "SessionID": self.sid(), "OPFileQuery": {
            "BeginTime": start, "Channel": channel, "DriverTypeMask": "0x0000FFFF", "EndTime": end,
            "Event": "*", "StreamType": "0x00000000", "Type": ftype}})


def xm_datetime(value):
    try:
        return dt.datetime(((value >> 26) & 0x3F) + 2000, (value >> 22) & 0xF, (value >> 17) & 0x1F,
                           (value >> 12) & 0x1F, (value >> 6) & 0x3F, value & 0x3F).isoformat(sep=" ")
    except ValueError:
        return f"raw {value:#x}"


def try_playback(c, item, seconds=8.0):
    """Plays a few seconds of one recording and reports what arrives. Nothing is saved."""
    begin = dt.datetime.strptime(item["BeginTime"], "%Y-%m-%d %H:%M:%S")
    end = dt.datetime.strptime(item["EndTime"], "%Y-%m-%d %H:%M:%S")
    # Start part-way in, to see whether the recorder honours StartTime inside a file.
    offset_s = int(min(60, (end - begin).total_seconds() / 2))
    start = (begin + dt.timedelta(seconds=offset_s)).strftime("%Y-%m-%d %H:%M:%S")
    params = {"PlayMode": "ByName", "FileName": item["FileName"], "StreamType": 0, "Value": 0, "TransMode": "TCP"}
    body = {"Name": "OPPlayBack", "SessionID": c.sid(),
            "OPPlayBack": {"Action": "Claim", "Parameter": params, "StartTime": start, "EndTime": item["EndTime"]}}
    print(f"  Playback test: {item['FileName']} from {start} (file starts {item['BeginTime']})")
    r = c.send(1424, body)
    print(f"    Claim -> Ret {r.get('Ret')}")
    body["OPPlayBack"]["Action"] = "Start"
    c.send_only(1420, body)
    import time as _t
    deadline = _t.time() + seconds
    msgids, media, buf = {}, 0, bytearray()
    c.sock.settimeout(4)
    try:
        while _t.time() < deadline:
            msgid, payload = c.read_packet()
            msgids[msgid] = msgids.get(msgid, 0) + 1
            # Media is told apart by message id: a media chunk can start with "{" like a JSON reply.
            if payload[:1] == b"{" and msgid not in (1422, 1426):
                text = bytes(b for b in payload if b >= 32).decode("latin1")
                print(f"    JSON reply (msg {msgid}): {text[:200]}")
                continue
            if not payload:
                print(f"    Empty message (msg {msgid}), media so far: {media} bytes")
                if media or msgid != 1421:
                    break
                continue
            media += len(payload)
            if len(buf) < 2_000_000:
                buf += payload
    except OSError as e:
        print(f"    read stopped: {e}")
    print(f"    message ids seen: {msgids}, media bytes: {media}")
    counts, first_i, i = {}, None, 0
    while i + 16 <= len(buf):
        if buf[i:i + 3] == b"\x00\x00\x01" and buf[i + 3] in (0xF9, 0xFA, 0xFC, 0xFD, 0xFE):
            kind = buf[i + 3]
            counts[hex(kind)] = counts.get(hex(kind), 0) + 1
            if kind in (0xFC, 0xFE):
                codec, fps, w, h, stamp, length = struct.unpack("<BBBBII", buf[i + 4:i + 16])
                if first_i is None:
                    first_i = dict(codec={1: "mpeg4", 2: "h264", 3: "h265"}.get(codec, codec), fps=fps,
                                   width=w * 8, height=h * 8, time=xm_datetime(stamp), offset=i)
                i += 16 + length
            elif kind == 0xFD:
                (length,) = struct.unpack("<I", buf[i + 4:i + 8])
                i += 8 + length
            else:
                (length,) = struct.unpack("<H", buf[i + 6:i + 8])
                i += 8 + length
        else:
            i += 1
    print(f"    frame headers: {counts}")
    print(f"    first I-frame: {first_i}")
    print(f"    first bytes: {bytes(buf[:24]).hex()}")
    try:
        body["OPPlayBack"]["Action"] = "Stop"
        c.send_only(1420, body)
    except OSError:
        pass


def probe_dvrip(host, user, password, playback=False):
    try:
        c = Dvrip(host)
    except OSError as e:
        print(f"  DVR-IP: cannot connect to {host}:{DVRIP_PORT}: {e}")
        return
    r = c.login(user, password)
    login_info = {k: v for k, v in r.items() if k not in ("SessionID",)}
    print(f"  DVR-IP login as {user!r} -> Ret {r.get('Ret')} {login_info}")
    if r.get("Ret") in (106, 203):
        print("  Wrong user name or password (Ret 106/203).")
    if r.get("Ret") not in (100, 515):
        print("  Login failed. Re-run with --user and --ask-password to type the recorder's password locally.")
        return
    info = c.get("SystemInfo", 1020)
    si = info.get("SystemInfo", info)
    keep = ("DeviceModel", "HardWare", "SoftWareVersion", "BuildTime", "VideoInChannel", "DigChannel",
            "ExtraChannel", "VideoOutChannel", "AudioInChannel", "EncryptVersion")
    print("  SystemInfo: " + json.dumps({k: si.get(k) for k in keep if k in si}))
    channels = int(si.get("VideoInChannel", 0) or 0) + int(si.get("DigChannel", 0) or 0) or 4
    for name in ("SystemFunction",):
        sf = c.get(name, 1360)
        fn = sf.get(name, {})
        if isinstance(fn, dict):
            print(f"  {name} keys: {sorted(fn.keys())}")
            for k in ("CommFunction", "OtherFunction", "NetServerFunction"):
                if k in fn:
                    print(f"    {k}: {json.dumps({kk: vv for kk, vv in fn[k].items() if vv})}")
    now = dt.datetime.now()
    start = (now - dt.timedelta(hours=24)).strftime("%Y-%m-%d %H:%M:%S")
    end = now.strftime("%Y-%m-%d %H:%M:%S")
    try:
        t = c.get("OPTimeQuery", 1452)
        print(f"  Recorder clock: {t.get('OPTimeQuery')}  (PC clock: {end})")
    except Exception as e:  # noqa: BLE001
        print(f"  OPTimeQuery failed: {e}")
    latest = None
    for ch in range(min(channels, 16)):
        for ftype in ("h264", "h265"):
            try:
                fr = c.files(ch, start, end, ftype)
            except Exception as e:  # noqa: BLE001
                print(f"  ch{ch} {ftype}: query failed: {e}")
                continue
            items = fr.get("OPFileQuery") or []
            if fr.get("Ret") != 100 or not items:
                print(f"  ch{ch} {ftype}: Ret {fr.get('Ret')}, 0 files")
                continue
            print(f"  ch{ch} {ftype}: {len(items)} files (first query page, max 64). First 3:")
            for it in items[:3]:
                print("    " + json.dumps(it))
            if playback and latest is None:
                # The longest file on the first page, so starting part-way in stays inside it.
                def span(it):
                    return (dt.datetime.strptime(it["EndTime"], "%Y-%m-%d %H:%M:%S")
                            - dt.datetime.strptime(it["BeginTime"], "%Y-%m-%d %H:%M:%S")).total_seconds()
                latest = max(items, key=span)
            break
    if playback:
        if latest is None:
            print("  Playback test skipped: no recordings found in the last 24 hours")
        else:
            try_playback(c, latest)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", help="recorder IP; skip discovery")
    ap.add_argument("--user", default="admin")
    ap.add_argument("--ask-password", action="store_true", help="prompt for the password (blank otherwise)")
    ap.add_argument("--try-playback", action="store_true",
                    help="also play ~8 seconds of the newest recording and report its format (nothing is saved)")
    ap.add_argument("--subnet", action="append", default=[],
                    help="extra network to scan, e.g. 192.168.0.0/16 (the default scans the /24 around each local IP)")
    a = ap.parse_args()
    password = getpass.getpass("Recorder password: ") if a.ask_password else ""

    xaddrs = {}
    if a.host:
        hosts = [a.host]
    else:
        print("WS-Discovery (ONVIF)...")
        xaddrs = ws_discovery()
        for ip, xa in xaddrs.items():
            print(f"  {ip}: {xa}")
        nets = local_networks() + [ipaddress.ip_network(n, strict=False) for n in a.subnet]
        print(f"Scanning {', '.join(map(str, nets)) or 'no networks found'} for TCP {DVRIP_PORT}...")
        cands = [h for n in nets for h in n.hosts()]
        with cf.ThreadPoolExecutor(128) as ex:
            hits = [str(h) for h, ok in zip(cands, ex.map(lambda h: port_open(h, DVRIP_PORT), cands)) if ok]
        hosts = sorted(set(hits) | set(xaddrs), key=lambda s: tuple(int(x) for x in s.split(".")))
        print(f"  candidates: {hosts}")
    for host in hosts:
        print(f"\n=== {host} ===")
        print("  open ports: " + str([p for p in CHECK_PORTS if port_open(host, p, 1.0)]))
        probe_onvif(host, xaddrs.get(host, []))
        probe_dvrip(host, a.user, password, a.try_playback)


if __name__ == "__main__":
    main()
