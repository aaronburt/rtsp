"""Fake ONVIF camera for tests: WS-Discovery, the device and media services, and PTZ.

Usage: python fake_onvif.py [--host 10.0.2.2] [--http-port 8080] [--discovery-port 3702]

--host is the address the camera advertises in its WS-Discovery reply, which must be one the app can
reach (10.0.2.2 from the Android emulator). GetCapabilities deliberately reports its services on
127.0.0.1, as cameras behind NAT do, so the app's host rebasing is exercised too. Stream URIs point at
the MediaMTX fixtures, also on 127.0.0.1, which the app swaps for the camera's address.

Every call except GetSystemDateAndTime needs a WS-Security UsernameToken (PasswordDigest) for
viewer / streamtest, the same disposable credentials as the RTSP fixtures.

GET /fixture/state returns the PTZ position and the last PTZ commands as JSON, so tests can check what
the app sent. POST /fixture/reset clears them.
"""
import argparse
import base64
import datetime
import hashlib
import json
import re
import socket
import struct
import threading
import uuid
import xml.etree.ElementTree as ET
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

USERNAME = "viewer"
PASSWORD = "streamtest"
ENDPOINT = "urn:uuid:5f5a6a0e-0000-4000-8000-00000000f1c5"
MANUFACTURER = "Fixture"
MODEL = "FX-100"
NAME = "Fixture Camera"

NS = {
    "s": "http://www.w3.org/2003/05/soap-envelope",
    "a": "http://schemas.xmlsoap.org/ws/2004/08/addressing",
    "wsse": "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd",
    "wsu": "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd",
}

ENVELOPE = (
    '<?xml version="1.0" encoding="UTF-8"?>'
    '<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" '
    'xmlns:tds="http://www.onvif.org/ver10/device/wsdl" '
    'xmlns:trt="http://www.onvif.org/ver10/media/wsdl" '
    'xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl" '
    'xmlns:tt="http://www.onvif.org/ver10/schema" '
    'xmlns:ter="http://www.onvif.org/ver10/error">'
    "<s:Body>{body}</s:Body></s:Envelope>"
)

PROFILES = [
    # token, name, width, height, stream URI, has PTZ
    ("main", "MainStream", 1280, 720, "rtsp://127.0.0.1:18554/camera", True),
    ("sub", "SubStream", 640, 360, "rtsp://127.0.0.1:28554/camera", True),
]

state_lock = threading.Lock()
state = {"position": {"pan": 0.0, "tilt": 0.0, "zoom": 0.0}, "moving": False, "presets": {}, "commands": []}


def reset_state():
    with state_lock:
        state.update(position={"pan": 0.0, "tilt": 0.0, "zoom": 0.0}, moving=False, presets={}, commands=[])


def local(tag):
    return tag.rsplit("}", 1)[-1]


def fault(code, reason):
    return ENVELOPE.format(
        body="<s:Fault><s:Code><s:Value>s:Sender</s:Value><s:Subcode><s:Value>"
        f"{code}</s:Value></s:Subcode></s:Code><s:Reason><s:Text xml:lang=\"en\">{reason}</s:Text>"
        "</s:Reason></s:Fault>"
    )


def authenticated(envelope):
    token = envelope.find(".//wsse:Security/wsse:UsernameToken", NS)
    if token is None:
        return False
    username = token.findtext("wsse:Username", default="", namespaces=NS)
    password = token.findtext("wsse:Password", default="", namespaces=NS)
    nonce = token.findtext("wsse:Nonce", default="", namespaces=NS)
    created = token.findtext("wsu:Created", default="", namespaces=NS)
    try:
        expected = base64.b64encode(
            hashlib.sha1(base64.b64decode(nonce) + created.encode() + PASSWORD.encode()).digest()
        ).decode()
    except ValueError:
        return False
    return username == USERNAME and password == expected


def vector(element):
    """Pan, tilt and zoom from a Velocity, Position or Translation element."""
    values = {}
    if element is None:
        return values
    for child in element:
        name = local(child.tag)
        if name == "PanTilt":
            values["pan"] = float(child.get("x", 0))
            values["tilt"] = float(child.get("y", 0))
        elif name == "Zoom":
            values["zoom"] = float(child.get("x", 0))
    return values


def child(element, name):
    return next((c for c in element.iter() if local(c.tag) == name), None)


def ptz_status():
    with state_lock:
        p = state["position"]
        moving = "MOVING" if state["moving"] else "IDLE"
    now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    return (
        f'<tt:Position><tt:PanTilt x="{p["pan"]}" y="{p["tilt"]}"/><tt:Zoom x="{p["zoom"]}"/></tt:Position>'
        f"<tt:MoveStatus><tt:PanTilt>{moving}</tt:PanTilt><tt:Zoom>{moving}</tt:Zoom></tt:MoveStatus>"
        f"<tt:UtcTime>{now}</tt:UtcTime>"
    )


def clamp(value, low=-1.0, high=1.0):
    return max(low, min(high, value))


class Camera:
    def __init__(self, port):
        self.base = f"http://127.0.0.1:{port}/onvif"

    def handle(self, operation, request):
        handler = getattr(self, operation, None)
        if handler is None:
            return None
        return handler(request)

    # Device service

    def GetSystemDateAndTime(self, _):
        now = datetime.datetime.now(datetime.timezone.utc)
        return (
            "<tds:GetSystemDateAndTimeResponse><tds:SystemDateAndTime>"
            "<tt:DateTimeType>NTP</tt:DateTimeType><tt:DaylightSavings>false</tt:DaylightSavings>"
            "<tt:UTCDateTime>"
            f"<tt:Time><tt:Hour>{now.hour}</tt:Hour><tt:Minute>{now.minute}</tt:Minute><tt:Second>{now.second}</tt:Second></tt:Time>"
            f"<tt:Date><tt:Year>{now.year}</tt:Year><tt:Month>{now.month}</tt:Month><tt:Day>{now.day}</tt:Day></tt:Date>"
            "</tt:UTCDateTime></tds:SystemDateAndTime></tds:GetSystemDateAndTimeResponse>"
        )

    def GetDeviceInformation(self, _):
        return (
            f"<tds:GetDeviceInformationResponse><tds:Manufacturer>{MANUFACTURER}</tds:Manufacturer>"
            f"<tds:Model>{MODEL}</tds:Model><tds:FirmwareVersion>1.0.0</tds:FirmwareVersion>"
            "<tds:SerialNumber>FIXTURE0001</tds:SerialNumber><tds:HardwareId>FX100</tds:HardwareId>"
            "</tds:GetDeviceInformationResponse>"
        )

    def GetCapabilities(self, _):
        return (
            "<tds:GetCapabilitiesResponse><tds:Capabilities>"
            f"<tt:Device><tt:XAddr>{self.base}/device_service</tt:XAddr></tt:Device>"
            f"<tt:Media><tt:XAddr>{self.base}/media_service</tt:XAddr>"
            "<tt:StreamingCapabilities><tt:RTPMulticast>false</tt:RTPMulticast><tt:RTP_TCP>true</tt:RTP_TCP>"
            "<tt:RTP_RTSP_TCP>true</tt:RTP_RTSP_TCP></tt:StreamingCapabilities></tt:Media>"
            f"<tt:PTZ><tt:XAddr>{self.base}/ptz_service</tt:XAddr></tt:PTZ>"
            "</tds:Capabilities></tds:GetCapabilitiesResponse>"
        )

    def GetServices(self, _):
        services = [
            ("http://www.onvif.org/ver10/device/wsdl", "device_service"),
            ("http://www.onvif.org/ver10/media/wsdl", "media_service"),
            ("http://www.onvif.org/ver20/ptz/wsdl", "ptz_service"),
        ]
        body = "".join(
            f"<tds:Service><tds:Namespace>{ns}</tds:Namespace><tds:XAddr>{self.base}/{path}</tds:XAddr>"
            "<tds:Version><tt:Major>2</tt:Major><tt:Minor>0</tt:Minor></tds:Version></tds:Service>"
            for ns, path in services
        )
        return f"<tds:GetServicesResponse>{body}</tds:GetServicesResponse>"

    # Media service

    def GetProfiles(self, _):
        profiles = "".join(
            f'<trt:Profiles token="{token}" fixed="true"><tt:Name>{name}</tt:Name>'
            f'<tt:VideoEncoderConfiguration token="enc_{token}"><tt:Name>{name}</tt:Name>'
            f"<tt:Encoding>H264</tt:Encoding><tt:Resolution><tt:Width>{w}</tt:Width><tt:Height>{h}</tt:Height></tt:Resolution>"
            "<tt:RateControl><tt:FrameRateLimit>15</tt:FrameRateLimit></tt:RateControl></tt:VideoEncoderConfiguration>"
            + ('<tt:PTZConfiguration token="ptz0"><tt:Name>PTZ</tt:Name><tt:NodeToken>node0</tt:NodeToken></tt:PTZConfiguration>' if ptz else "")
            + "</trt:Profiles>"
            for token, name, w, h, _, ptz in PROFILES
        )
        return f"<trt:GetProfilesResponse>{profiles}</trt:GetProfilesResponse>"

    def GetStreamUri(self, request):
        token = child(request, "ProfileToken")
        profile = next((p for p in PROFILES if token is not None and p[0] == (token.text or "").strip()), None)
        if profile is None:
            return fault("ter:InvalidArgVal", "No such profile")
        return (
            f"<trt:GetStreamUriResponse><trt:MediaUri><tt:Uri>{profile[4]}</tt:Uri>"
            "<tt:InvalidAfterConnect>false</tt:InvalidAfterConnect><tt:InvalidAfterReboot>false</tt:InvalidAfterReboot>"
            "<tt:Timeout>PT0S</tt:Timeout></trt:MediaUri></trt:GetStreamUriResponse>"
        )

    # PTZ service

    def record(self, command, **details):
        with state_lock:
            state["commands"].append({"command": command, **details})
            del state["commands"][:-50]

    def GetNodes(self, _):
        return (
            '<tptz:GetNodesResponse><tptz:PTZNode token="node0" FixedHomePosition="false"><tt:Name>PTZ</tt:Name>'
            "<tt:SupportedPTZSpaces>"
            "<tt:ContinuousPanTiltVelocitySpace><tt:URI>http://www.onvif.org/ver10/tptz/PanTiltSpaces/VelocityGenericSpace</tt:URI>"
            "<tt:XRange><tt:Min>-1</tt:Min><tt:Max>1</tt:Max></tt:XRange><tt:YRange><tt:Min>-1</tt:Min><tt:Max>1</tt:Max></tt:YRange>"
            "</tt:ContinuousPanTiltVelocitySpace>"
            "<tt:ContinuousZoomVelocitySpace><tt:URI>http://www.onvif.org/ver10/tptz/ZoomSpaces/VelocityGenericSpace</tt:URI>"
            "<tt:XRange><tt:Min>-1</tt:Min><tt:Max>1</tt:Max></tt:XRange></tt:ContinuousZoomVelocitySpace>"
            "</tt:SupportedPTZSpaces><tt:MaximumNumberOfPresets>32</tt:MaximumNumberOfPresets>"
            "<tt:HomeSupported>true</tt:HomeSupported></tptz:PTZNode></tptz:GetNodesResponse>"
        )

    def GetConfigurations(self, _):
        return (
            '<tptz:GetConfigurationsResponse><tptz:PTZConfiguration token="ptz0"><tt:Name>PTZ</tt:Name>'
            "<tt:NodeToken>node0</tt:NodeToken><tt:DefaultPTZTimeout>PT5S</tt:DefaultPTZTimeout>"
            "</tptz:PTZConfiguration></tptz:GetConfigurationsResponse>"
        )

    def ContinuousMove(self, request):
        velocity = vector(child(request, "Velocity"))
        self.record("ContinuousMove", velocity=velocity)
        with state_lock:
            p = state["position"]
            for axis, speed in velocity.items():
                p[axis] = clamp(p[axis] + speed * 0.1, 0.0 if axis == "zoom" else -1.0)
            state["moving"] = any(velocity.values())
        return "<tptz:ContinuousMoveResponse/>"

    def RelativeMove(self, request):
        translation = vector(child(request, "Translation"))
        self.record("RelativeMove", translation=translation)
        with state_lock:
            p = state["position"]
            for axis, delta in translation.items():
                p[axis] = clamp(p[axis] + delta, 0.0 if axis == "zoom" else -1.0)
        return "<tptz:RelativeMoveResponse/>"

    def AbsoluteMove(self, request):
        position = vector(child(request, "Position"))
        self.record("AbsoluteMove", position=position)
        with state_lock:
            state["position"].update({k: clamp(v, 0.0 if k == "zoom" else -1.0) for k, v in position.items()})
        return "<tptz:AbsoluteMoveResponse/>"

    def Stop(self, request):
        self.record("Stop", panTilt=(child(request, "PanTilt") is None or child(request, "PanTilt").text != "false"),
                    zoom=(child(request, "Zoom") is None or child(request, "Zoom").text != "false"))
        with state_lock:
            state["moving"] = False
        return "<tptz:StopResponse/>"

    def GetStatus(self, _):
        return f"<tptz:GetStatusResponse><tptz:PTZStatus>{ptz_status()}</tptz:PTZStatus></tptz:GetStatusResponse>"

    def GetPresets(self, _):
        with state_lock:
            presets = dict(state["presets"])
        body = "".join(
            f'<tptz:Preset token="{token}"><tt:Name>{preset["name"]}</tt:Name>'
            f'<tt:PTZPosition><tt:PanTilt x="{preset["pan"]}" y="{preset["tilt"]}"/><tt:Zoom x="{preset["zoom"]}"/></tt:PTZPosition>'
            "</tptz:Preset>"
            for token, preset in presets.items()
        )
        return f"<tptz:GetPresetsResponse>{body}</tptz:GetPresetsResponse>"

    def SetPreset(self, request):
        name_element = child(request, "PresetName")
        token_element = child(request, "PresetToken")
        with state_lock:
            token = (token_element.text if token_element is not None else None) or str(len(state["presets"]) + 1)
            name = (name_element.text if name_element is not None else None) or f"Preset {token}"
            state["presets"][token] = {"name": name, **state["position"]}
        self.record("SetPreset", token=token, name=name)
        return f"<tptz:SetPresetResponse><tptz:PresetToken>{token}</tptz:PresetToken></tptz:SetPresetResponse>"

    def GotoPreset(self, request):
        token = (child(request, "PresetToken").text or "").strip() if child(request, "PresetToken") is not None else ""
        self.record("GotoPreset", token=token)
        with state_lock:
            preset = state["presets"].get(token)
            if preset is None:
                return fault("ter:NoToken", "No such preset")
            state["position"].update(pan=preset["pan"], tilt=preset["tilt"], zoom=preset["zoom"])
        return "<tptz:GotoPresetResponse/>"

    def RemovePreset(self, request):
        token = (child(request, "PresetToken").text or "").strip() if child(request, "PresetToken") is not None else ""
        self.record("RemovePreset", token=token)
        with state_lock:
            if state["presets"].pop(token, None) is None:
                return fault("ter:NoToken", "No such preset")
        return "<tptz:RemovePresetResponse/>"

    def GotoHomePosition(self, _):
        self.record("GotoHomePosition")
        with state_lock:
            state["position"].update(pan=0.0, tilt=0.0, zoom=0.0)
        return "<tptz:GotoHomePositionResponse/>"


UNAUTHENTICATED = {"GetSystemDateAndTime"}


def make_handler(camera):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def send(self, code, body, content_type="application/soap+xml; charset=utf-8"):
            data = body.encode()
            self.send_response(code)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            if self.path == "/fixture/state":
                with state_lock:
                    self.send(200, json.dumps(state), "application/json")
            else:
                self.send(404, "Not found", "text/plain")

        def do_POST(self):
            length = int(self.headers.get("Content-Length", 0))
            raw = self.rfile.read(length)
            if self.path == "/fixture/reset":
                reset_state()
                self.send(200, "{}", "application/json")
                return
            try:
                envelope = ET.fromstring(raw)
                body = envelope.find("s:Body", NS)
                request = next(iter(body))
            except (ET.ParseError, TypeError, StopIteration):
                self.send(400, fault("ter:WellFormed", "Not a SOAP request"))
                return
            operation = local(request.tag)
            if operation not in UNAUTHENTICATED and not authenticated(envelope):
                self.send(400, fault("ter:NotAuthorized", "Sender not authorized"))
                return
            response = camera.handle(operation, request)
            if response is None:
                self.send(400, fault("ter:ActionNotSupported", f"{operation} is not supported"))
            elif response.startswith("<?xml"):
                self.send(400, response)
            else:
                self.send(200, ENVELOPE.format(body=response))

        def log_message(self, fmt, *args):
            print(f"http {self.address_string()} {fmt % args}", flush=True)

    return Handler


def probe_match(message_id, host, port):
    scopes = " ".join([
        "onvif://www.onvif.org/type/video_encoder",
        "onvif://www.onvif.org/type/ptz",
        "onvif://www.onvif.org/name/Fixture%20Camera",
        f"onvif://www.onvif.org/hardware/{MODEL}",
        f"onvif://www.onvif.org/mfr/{MANUFACTURER}",
    ])
    return (
        '<?xml version="1.0" encoding="UTF-8"?>'
        '<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" '
        'xmlns:a="http://schemas.xmlsoap.org/ws/2004/08/addressing" '
        'xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" '
        'xmlns:dn="http://www.onvif.org/ver10/network/wsdl">'
        f"<s:Header><a:MessageID>uuid:{uuid.uuid4()}</a:MessageID><a:RelatesTo>{message_id}</a:RelatesTo>"
        "<a:To>http://schemas.xmlsoap.org/ws/2004/08/addressing/role/anonymous</a:To>"
        "<a:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/ProbeMatches</a:Action></s:Header>"
        "<s:Body><d:ProbeMatches><d:ProbeMatch>"
        f"<a:EndpointReference><a:Address>{ENDPOINT}</a:Address></a:EndpointReference>"
        "<d:Types>dn:NetworkVideoTransmitter</d:Types>"
        f"<d:Scopes>{scopes}</d:Scopes>"
        f"<d:XAddrs>http://{host}:{port}/onvif/device_service</d:XAddrs>"
        "<d:MetadataVersion>1</d:MetadataVersion>"
        "</d:ProbeMatch></d:ProbeMatches></s:Body></s:Envelope>"
    )


def discovery(host, http_port, discovery_port):
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind(("0.0.0.0", discovery_port))
    try:
        membership = struct.pack("4s4s", socket.inet_aton("239.255.255.250"), socket.inet_aton("0.0.0.0"))
        sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, membership)
    except OSError as error:
        print(f"discovery: multicast unavailable ({error}), answering unicast probes only", flush=True)
    while True:
        data, sender = sock.recvfrom(65535)
        text = data.decode("utf-8", "replace")
        if "Probe" not in text or "ProbeMatches" in text:
            continue
        if "NetworkVideoTransmitter" not in text and re.search(r"<\w*:?Types>\s*\S", text):
            continue
        message_id = re.search(r"MessageID[^>]*>([^<]+)<", text)
        reply = probe_match(message_id.group(1) if message_id else "", host, http_port)
        sock.sendto(reply.encode(), sender)
        print(f"discovery: answered probe from {sender[0]}:{sender[1]}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host", default="127.0.0.1", help="address to advertise in WS-Discovery replies")
    parser.add_argument("--http-port", type=int, default=8080)
    parser.add_argument("--discovery-port", type=int, default=3702)
    args = parser.parse_args()

    threading.Thread(target=discovery, args=(args.host, args.http_port, args.discovery_port), daemon=True).start()
    server = ThreadingHTTPServer(("0.0.0.0", args.http_port), make_handler(Camera(args.http_port)))
    print(f"Fake ONVIF camera on :{args.http_port}, WS-Discovery on udp :{args.discovery_port}, advertising {args.host}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
