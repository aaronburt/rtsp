#!/usr/bin/env python3
"""Read-only ONVIF login probe, for working out why a camera refuses the app's ONVIF login.

Usage:
    python probe_onvif.py --host 192.168.5.100 --user <camera account>
    python probe_onvif.py --discover            # list ONVIF cameras on this network first

The password is asked for without echoing and is never printed or saved. Only read operations are
sent (GetSystemDateAndTime, GetCapabilities, GetProfiles, GetStreamUri, GetDeviceInformation).

It tries the WS-Security login in a few variants, one request each, and stops at the first one the
camera accepts. Cameras can lock an account after repeated failures, so --max-attempts caps the
number of refused logins (default 6). Paste the output back; it contains no password, and stream
addresses have any login in them masked.

Python 3.8+, standard library only.
"""
import argparse
import base64
import datetime as dt
import getpass
import gzip
import hashlib
import http.client
import os
import re
import socket
import sys
import urllib.error
import urllib.request
import uuid
import xml.etree.ElementTree as ET
from xml.sax.saxutils import escape

ENVELOPE = (
    '<?xml version="1.0" encoding="UTF-8"?>'
    '<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" '
    'xmlns:tds="http://www.onvif.org/ver10/device/wsdl" '
    'xmlns:trt="http://www.onvif.org/ver10/media/wsdl" '
    'xmlns:tt="http://www.onvif.org/ver10/schema">{header}<s:Body>{body}</s:Body></s:Envelope>'
)
SECEXT = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
UTILITY = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd"
DIGEST = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest"
B64 = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-soap-message-security-1.0#Base64Binary"
PORTS = [2020, 80, 8899, 8000, 8080]


def local(tag):
    return tag.rsplit("}", 1)[-1]


def find_all(root, name):
    return [e for e in root.iter() if local(e.tag) == name]


def find(root, name):
    found = find_all(root, name)
    return found[0] if found else None


def text(root, name):
    e = find(root, name)
    return (e.text or "").strip() if e is not None else ""


def mask(uri):
    return re.sub(r"(://)[^/@]+@", r"\1***:***@", uri)


def header(user, password, created, must_understand=True):
    nonce = os.urandom(16)
    digest = base64.b64encode(hashlib.sha1(nonce + created.encode() + password.encode()).digest()).decode()
    mu = ' s:mustUnderstand="1"' if must_understand else ""
    return (
        f'<s:Header><wsse:Security{mu} xmlns:wsse="{SECEXT}" xmlns:wsu="{UTILITY}"><wsse:UsernameToken>'
        f"<wsse:Username>{escape(user)}</wsse:Username><wsse:Password Type=\"{DIGEST}\">{digest}</wsse:Password>"
        f'<wsse:Nonce EncodingType="{B64}">{base64.b64encode(nonce).decode()}</wsse:Nonce>'
        f"<wsu:Created>{created}</wsu:Created></wsse:UsernameToken></wsse:Security></s:Header>"
    )


def post(url, body, hdr="", timeout=5):
    data = ENVELOPE.format(header=hdr, body=body).encode()
    req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/soap+xml; charset=utf-8"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read().decode("utf-8", "replace"), dict(r.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace"), dict(e.headers)


APP_ENVELOPE = (
    '<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" '
    'xmlns:tds="http://www.onvif.org/ver10/device/wsdl" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" '
    'xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">'
    "{header}<s:Body>{body}</s:Body></s:Envelope>"
)


class AppLikeClient:
    """Sends requests the way the Android app's HttpURLConnection does: one kept-alive connection,
    OkHttp's default headers and the app's envelope."""

    def __init__(self, host, port):
        self.conn = http.client.HTTPConnection(host, port, timeout=5)

    def post(self, url, body, hdr=""):
        path = urllib.request.urlparse(url).path or "/"
        data = APP_ENVELOPE.format(header=hdr, body=body).encode()
        self.conn.request("POST", path, body=data, headers={
            "Content-Type": "application/soap+xml; charset=utf-8",
            "User-Agent": "Dalvik/2.1.0 (Linux; U; Android 14)",
            "Connection": "Keep-Alive",
            "Accept-Encoding": "gzip",
        })
        r = self.conn.getresponse()
        raw = r.read()
        if r.getheader("Content-Encoding", "").lower() == "gzip":
            raw = gzip.decompress(raw)
        return r.status, raw.decode("utf-8", "replace"), dict(r.getheaders())


def app_mode(url, user, password):
    parsed = urllib.request.urlparse(url)
    client = AppLikeClient(parsed.hostname, parsed.port or 80)
    print("\nApp-like run (one kept-alive connection, Android headers):")
    code, payload, _ = client.post(url, "<tds:GetSystemDateAndTime/>")
    print(f"  GetSystemDateAndTime -> {describe(code, payload)}")
    utc = parse_time(ET.fromstring(payload), "UTCDateTime") if code == 200 else None
    offset = (utc - dt.datetime.now(dt.timezone.utc)) if utc else dt.timedelta(0)

    def auth():
        when = (dt.datetime.now(dt.timezone.utc) + offset).replace(microsecond=0)
        return header(user, password, when.strftime("%Y-%m-%dT%H:%M:%SZ"))

    steps = [
        ("GetCapabilities", url, "<tds:GetCapabilities><tds:Category>All</tds:Category></tds:GetCapabilities>"),
        ("GetProfiles", None, "<trt:GetProfiles/>"),
        ("GetStreamUri", None, "<trt:GetStreamUri><trt:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream><tt:Transport>"
         "<tt:Protocol>RTSP</tt:Protocol></tt:Transport></trt:StreamSetup><trt:ProfileToken>{token}</trt:ProfileToken></trt:GetStreamUri>"),
        ("GetDeviceInformation", url, "<tds:GetDeviceInformation/>"),
    ]
    media, token = url, ""
    for name, target, body in steps:
        try:
            code, payload, headers = client.post(target or media, body.format(token=token), auth())
        except (OSError, http.client.HTTPException) as e:
            print(f"  {name} -> {e.__class__.__name__}: {e}")
            return
        print(f"  {name} -> {describe(code, payload)}")
        if code != 200:
            continue
        root = ET.fromstring(payload)
        if name == "GetCapabilities":
            block = find(root, "Media")
            media = (text(block, "XAddr") if block is not None else "") or url
        elif name == "GetProfiles":
            profiles = find_all(root, "Profiles")
            token = profiles[0].get("token") if profiles else ""
        elif name == "GetStreamUri":
            print(f"    {mask(text(root, 'Uri'))}")


def describe(code, payload):
    try:
        root = ET.fromstring(payload)
    except ET.ParseError:
        return f"HTTP {code}, not XML: {payload[:120]!r}"
    fault = find(root, "Fault")
    if fault is None:
        return f"HTTP {code}, OK"
    codes = " / ".join(v.text.strip() for v in find_all(fault, "Value") if v.text)
    reason = text(fault, "Text") or text(fault, "faultstring")
    return f"HTTP {code}, fault {codes}: {reason}"


def parse_time(root, name):
    block = find(root, name)
    if block is None:
        return None
    try:
        return dt.datetime(
            int(text(block, "Year")), int(text(block, "Month")), int(text(block, "Day")),
            int(text(block, "Hour")), int(text(block, "Minute")), int(text(block, "Second")),
            tzinfo=dt.timezone.utc,
        )
    except ValueError:
        return None


def discover(timeout=3.0):
    probe = (
        '<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" '
        'xmlns:a="http://schemas.xmlsoap.org/ws/2004/08/addressing" '
        'xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl">'
        f"<s:Header><a:MessageID>uuid:{uuid.uuid4()}</a:MessageID>"
        '<a:To s:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To>'
        '<a:Action s:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action>'
        "</s:Header><s:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></s:Body></s:Envelope>"
    ).encode()
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
    sock.settimeout(0.3)
    for _ in range(2):
        sock.sendto(probe, ("239.255.255.250", 3702))
    seen = set()
    end = dt.datetime.now().timestamp() + timeout
    while dt.datetime.now().timestamp() < end:
        try:
            data, addr = sock.recvfrom(65535)
        except socket.timeout:
            continue
        try:
            root = ET.fromstring(data)
        except ET.ParseError:
            continue
        for match in find_all(root, "ProbeMatch"):
            xaddrs = text(match, "XAddrs")
            if xaddrs in seen:
                continue
            seen.add(xaddrs)
            print(f"\nFrom {addr[0]}")
            print(f"  XAddrs: {xaddrs}")
            for scope in text(match, "Scopes").split():
                if any(k in scope for k in ("/name/", "/hardware/", "/mfr/", "/manufacturer/")):
                    print(f"  Scope:  {scope}")
    if not seen:
        print("No ONVIF cameras answered. Multicast may be blocked; try --host instead.")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host")
    parser.add_argument("--port", type=int, help="ONVIF port (default: try 2020, 80, 8899, 8000, 8080)")
    parser.add_argument("--user")
    parser.add_argument("--discover", action="store_true", help="list ONVIF cameras on the network and exit")
    parser.add_argument("--app", action="store_true", help="also repeat the app's exact request sequence")
    parser.add_argument("--max-attempts", type=int, default=6, help="most refused logins to send (default 6)")
    args = parser.parse_args()

    if args.discover:
        discover()
        return
    if not args.host or not args.user:
        parser.error("--host and --user are needed (or --discover)")

    # 1. Find the device service. GetSystemDateAndTime needs no login.
    url, clock = None, None
    for port in [args.port] if args.port else PORTS:
        candidate = f"http://{args.host}:{port}/onvif/device_service"
        try:
            code, payload, _ = post(candidate, "<tds:GetSystemDateAndTime/>", timeout=3)
        except OSError as e:
            print(f"Port {port}: {e.__class__.__name__}")
            continue
        print(f"Port {port}: GetSystemDateAndTime -> {describe(code, payload)}")
        if code == 200:
            url, clock = candidate, ET.fromstring(payload)
            break
    if url is None:
        sys.exit("No ONVIF device service found. Is ONVIF switched on for this camera?")

    ours = dt.datetime.now(dt.timezone.utc).replace(microsecond=0)
    utc, loc = parse_time(clock, "UTCDateTime"), parse_time(clock, "LocalDateTime")
    print(f"\nOur clock (UTC):     {ours.isoformat()}")
    print(f"Camera UTCDateTime:  {utc.isoformat() if utc else 'missing'}")
    print(f"Camera LocalDateTime: {loc.isoformat() if loc else 'missing'}")
    print(f"Camera TimeZone:     {text(clock, 'TZ') or 'missing'}  DST: {text(clock, 'DaylightSavings') or '?'}")
    print(f"DateTimeType:        {text(clock, 'DateTimeType') or '?'}")

    password = getpass.getpass(f"\nPassword for {args.user} (not shown, not saved): ")

    # 2. Login variants, most likely first. One request each; stop at the first success.
    offsets = []
    for label, cam in (("camera UTC", utc), ("camera local time", loc), ("our clock", ours)):
        if cam is None:
            continue
        offset = cam - ours
        if all(abs((offset - o).total_seconds()) > 120 for _, o in offsets):
            offsets.append((label, offset))
    variants = []
    for label, offset in offsets:
        variants.append((f"{label}, seconds", offset, False, True))
    for label, offset in offsets:
        variants.append((f"{label}, milliseconds", offset, True, True))
    for label, offset in offsets:
        variants.append((f"{label}, no mustUnderstand", offset, False, False))

    print(f"\nTrying the login (GetCapabilities), at most {args.max_attempts} refused attempts:")
    accepted, refused = None, 0
    for name, offset, millis, must_understand in variants:
        when = dt.datetime.now(dt.timezone.utc) + offset
        created = when.strftime("%Y-%m-%dT%H:%M:%S") + (f".{when.microsecond // 1000:03d}" if millis else "") + "Z"
        try:
            code, payload, headers = post(url, "<tds:GetCapabilities><tds:Category>All</tds:Category></tds:GetCapabilities>",
                                          header(args.user, password, created, must_understand))
        except OSError as e:
            print(f"  {name:40s} -> {e.__class__.__name__}: {e}")
            continue
        result = describe(code, payload)
        auth = headers.get("WWW-Authenticate") or headers.get("Www-Authenticate")
        print(f"  {name:40s} Created={created} -> {result}" + (f" [WWW-Authenticate: {auth[:60]}]" if auth else ""))
        if code == 200 and "fault" not in result:
            accepted = (name, offset, millis, must_understand, payload)
            break
        refused += 1
        if refused >= args.max_attempts:
            print("  Stopping so the account is not locked.")
            break
    if not accepted:
        print("\nNo variant was accepted. Check the user is the Camera Account (Tapo app > camera > Settings >"
              " Advanced Settings > Camera Account), not the TP-Link cloud login.")
        return

    name, offset, millis, must_understand, caps = accepted
    print(f"\nAccepted: {name}")
    if args.app:
        app_mode(url, args.user, password)
        return

    def call(target, body):
        when = dt.datetime.now(dt.timezone.utc) + offset
        created = when.strftime("%Y-%m-%dT%H:%M:%S") + (f".{when.microsecond // 1000:03d}" if millis else "") + "Z"
        return post(target, body, header(args.user, password, created, must_understand))

    caps_root = ET.fromstring(caps)
    media = None
    for section in ("Media", "PTZ"):
        block = find(caps_root, section)
        xaddr = text(block, "XAddr") if block is not None else ""
        print(f"{section} service: {xaddr or 'none'}")
        if section == "Media":
            media = xaddr or url

    code, payload, _ = call(url, "<tds:GetDeviceInformation/>")
    print(f"GetDeviceInformation -> {describe(code, payload)}")
    if code == 200:
        root = ET.fromstring(payload)
        print("  " + ", ".join(f"{k}={text(root, k)}" for k in ("Manufacturer", "Model", "FirmwareVersion")))

    code, payload, _ = call(media, "<trt:GetProfiles/>")
    print(f"GetProfiles -> {describe(code, payload)}")
    if code != 200:
        return
    for profile in find_all(ET.fromstring(payload), "Profiles"):
        token = profile.get("token")
        res = find(profile, "Resolution")
        size = f"{text(res, 'Width')}x{text(res, 'Height')}" if res is not None else "?"
        code, uri_payload, _ = call(
            media,
            "<trt:GetStreamUri><trt:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream><tt:Transport>"
            f"<tt:Protocol>RTSP</tt:Protocol></tt:Transport></trt:StreamSetup><trt:ProfileToken>{token}"
            "</trt:ProfileToken></trt:GetStreamUri>",
        )
        uri = text(ET.fromstring(uri_payload), "Uri") if code == 200 else describe(code, uri_payload)
        print(f"  Profile {token} ({text(profile, 'Name')}, {size}, PTZ: {find(profile, 'PTZConfiguration') is not None}): {mask(uri)}")


if __name__ == "__main__":
    main()
