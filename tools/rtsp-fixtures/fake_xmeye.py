"""Fake Xiongmai/XMEye recorder for tests: DVR-IP ("Sofia") login, recording search and playback.

Usage: python fake_xmeye.py [--port 34567] [--user admin] [--password streamtest] [--speed 1]

At startup it encodes a short H.264 test clip with ffmpeg (640x360, 15 fps, a key frame every second)
and serves it as every recording. For any day asked about, channels 1 and 2 have two recordings,
09:00:00-09:00:20 and 12:30:00-12:30:20; other channels have none. Playback sends the clip from the
requested start time in Xiongmai frames (key frames 00 00 01 FC, others FD), split across DVR-IP media
messages of up to 8 KB as real recorders do, at --speed times real time, then the empty end message.
A real recorder cuts its messages at arbitrary bytes, so this one cuts them just before a '{' (0x7B)
whenever it can: nearly every media message starts with the byte that opens a JSON reply, which a client
must not mistake for one. Playback ignores the requested end time, as the app trims the footage itself.

The message ids and fields follow the app's DvripClient and what Aaron's recorder (firmware V4.02.R11)
sends: replies are the request id + 1, and playback media arrives as message 1422.
"""
import argparse
import datetime as dt
import hashlib
import json
import os
import socketserver
import struct
import subprocess
import tempfile
import threading
import time

LOGIN, KEEP_ALIVE, PLAYBACK, PLAYBACK_CLAIM, FILE_QUERY = 1000, 1006, 1420, 1424, 1440
MEDIA_ID = 1422
FPS = 15
WIDTH, HEIGHT = 640, 360
CLIP_SECONDS = 20
CHANNELS = 2
STARTS = [dt.time(9, 0, 0), dt.time(12, 30, 0)]
TIME_FORMAT = "%Y-%m-%d %H:%M:%S"
CHUNK = 8192


def sofia_hash(password):
    md5 = hashlib.md5(password.encode()).digest()
    chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    return "".join(chars[(a + b) % 62] for a, b in zip(md5[::2], md5[1::2]))


def encode_time(t):
    return ((t.year - 2000) << 26) | (t.month << 22) | (t.day << 17) | (t.hour << 12) | (t.minute << 6) | t.second


def make_clip():
    """Encodes the test clip and splits it into access units: (is_key_frame, Annex B bytes)."""
    with tempfile.TemporaryDirectory() as directory:
        path = os.path.join(directory, "clip.h264")
        subprocess.run([
            "ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "lavfi",
            "-i", f"testsrc2=size={WIDTH}x{HEIGHT}:rate={FPS}", "-t", str(CLIP_SECONDS),
            "-c:v", "libx264", "-preset", "ultrafast", "-profile:v", "main", "-bf", "0",
            "-g", str(FPS), "-keyint_min", str(FPS), "-sc_threshold", "0", "-pix_fmt", "yuv420p",
            "-f", "h264", path,
        ], check=True)
        with open(path, "rb") as f:
            data = f.read()

    starts = []
    i = 0
    while i + 3 <= len(data):
        if data[i:i + 3] == b"\x00\x00\x01":
            starts.append(i - 1 if i > 0 and data[i - 1] == 0 else i)
            i += 3
        else:
            i += 1
    units = [data[s:e] for s, e in zip(starts, starts[1:] + [len(data)])]

    frames, pending = [], b""
    for unit in units:
        header = unit[3] if unit[2] == 1 else unit[4]
        kind = header & 0x1F
        pending += unit
        if kind in (1, 5):  # a coded slice ends the access unit (one slice per frame from x264)
            frames.append((kind == 5, pending))
            pending = b""
    return frames


def xm_frame(key, payload, wall_time):
    if key:
        return struct.pack("<4sBBBBII", b"\x00\x00\x01\xfc", 2, FPS, WIDTH // 8, HEIGHT // 8,
                           encode_time(wall_time), len(payload)) + payload
    return struct.pack("<4sI", b"\x00\x00\x01\xfd", len(payload)) + payload


def recordings(day, channel):
    if channel >= CHANNELS:
        return []
    files = []
    for start in STARTS:
        begin = dt.datetime.combine(day, start)
        end = begin + dt.timedelta(seconds=CLIP_SECONDS)
        name = f"/idea0/{day:%Y-%m-%d}/{channel + 1:03d}/{begin:%H.%M.%S}-{end:%H.%M.%S}[R][@{channel + 1:x}][0].h264"
        files.append({"BeginTime": begin.strftime(TIME_FORMAT), "EndTime": end.strftime(TIME_FORMAT),
                      "DiskNo": 0, "SerialNo": 0, "FileLength": "0x%08X" % 1200, "FileName": name})
    return files


class Recorder(socketserver.BaseRequestHandler):
    session_counter = 0x1000
    lock = threading.Lock()

    def setup(self):
        self.session = 0
        self.sequence = 0
        self.write_lock = threading.Lock()
        self.playing = None

    def log(self, text):
        print(f"{self.client_address[0]}:{self.client_address[1]} {text}", flush=True)

    def send(self, message_id, payload):
        header = struct.pack("<BB2xII2xHI", 0xFF, 1, self.session, self.sequence, message_id, len(payload))
        with self.write_lock:
            self.request.sendall(header + payload)
        self.sequence += 1

    def reply(self, message_id, body):
        self.send(message_id + 1, json.dumps(body).encode() + b"\x0a\x00")

    def read_exact(self, count):
        data = b""
        while len(data) < count:
            chunk = self.request.recv(count - len(data))
            if not chunk:
                raise ConnectionError()
            data += chunk
        return data

    def handle(self):
        try:
            while True:
                header = self.read_exact(20)
                if header[0] != 0xFF:
                    self.log("not a DVR-IP message, closing")
                    return
                _, _, _, _, message_id, length = struct.unpack("<BB2xII2xHI", header)
                payload = self.read_exact(length)
                text = bytes(b for b in payload if b >= 0x20).decode("latin1").strip()
                try:
                    body = json.loads(text) if text else {}
                except ValueError:
                    body = {}
                self.dispatch(message_id, body)
        except (ConnectionError, OSError):
            pass
        finally:
            if self.playing:
                self.playing.set()

    def sid(self):
        return "0x%08X" % self.session

    def dispatch(self, message_id, body):
        server = self.server
        if message_id == LOGIN:
            if body.get("UserName") != server.user or body.get("PassWord") != sofia_hash(server.password):
                self.log(f"login refused for {body.get('UserName')!r}")
                self.reply(LOGIN, {"Ret": 203, "SessionID": "0x00000000"})
                return
            with Recorder.lock:
                Recorder.session_counter += 1
                self.session = Recorder.session_counter
            self.log("logged in")
            self.reply(LOGIN, {"AliveInterval": 20, "ChannelNum": CHANNELS, "DeviceType ": "HVR",
                               "ExtraChannel": 0, "Ret": 100, "SessionID": self.sid()})
        elif self.session == 0:
            self.reply(message_id, {"Ret": 205, "SessionID": self.sid()})
        elif message_id == KEEP_ALIVE:
            self.reply(KEEP_ALIVE, {"Name": "", "Ret": 100, "SessionID": self.sid()})
        elif message_id == FILE_QUERY:
            query = body.get("OPFileQuery", {})
            try:
                begin = dt.datetime.strptime(query["BeginTime"], TIME_FORMAT)
                end = dt.datetime.strptime(query["EndTime"], TIME_FORMAT)
            except (KeyError, ValueError):
                self.reply(FILE_QUERY, {"Ret": 102, "SessionID": self.sid()})
                return
            channel = int(query.get("Channel", 0))
            days = {begin.date() + dt.timedelta(days=n) for n in range((end.date() - begin.date()).days + 1)}
            files = [f for day in sorted(days) for f in recordings(day, channel)
                     if dt.datetime.strptime(f["EndTime"], TIME_FORMAT) > begin
                     and dt.datetime.strptime(f["BeginTime"], TIME_FORMAT) <= end]
            self.log(f"file query channel {channel} {begin} to {end}: {len(files)} files")
            if files:
                self.reply(FILE_QUERY, {"Name": "OPFileQuery", "OPFileQuery": files, "Ret": 100, "SessionID": self.sid()})
            else:
                self.reply(FILE_QUERY, {"Name": "OPFileQuery", "Ret": 119, "SessionID": self.sid()})
        elif message_id == PLAYBACK_CLAIM:
            self.reply(PLAYBACK_CLAIM, {"Name": "OPPlayBack", "Ret": 100, "SessionID": self.sid()})
        elif message_id == PLAYBACK:
            playback = body.get("OPPlayBack", {})
            action = playback.get("Action")
            if action == "Start":
                self.reply(PLAYBACK, {"Name": "OPPlayBack", "Ret": 100, "SessionID": self.sid()})
                self.playing = threading.Event()
                threading.Thread(target=self.stream, args=(playback, self.playing), daemon=True).start()
            elif action == "Stop":
                self.log("playback stopped by the client")
                if self.playing:
                    self.playing.set()
        else:
            self.reply(message_id, {"Ret": 100, "SessionID": self.sid()})

    def stream(self, playback, stop):
        name = playback.get("Parameter", {}).get("FileName", "")
        try:
            begin = dt.datetime.strptime(name.split("/")[2] + " " + name.split("/")[4][:8].replace(".", ":"), TIME_FORMAT)
            start = dt.datetime.strptime(playback["StartTime"], TIME_FORMAT)
        except (IndexError, KeyError, ValueError):
            self.log(f"bad playback request for {name!r}")
            self.send(MEDIA_ID, b"")
            return
        frames = self.server.frames
        offset = int((start - begin).total_seconds() * FPS)
        offset = max(0, min(offset, len(frames)))
        while offset > 0 and offset < len(frames) and not frames[offset][0]:
            offset -= 1  # start on the key frame at or before the requested time
        self.log(f"playing {name} from frame {offset} of {len(frames)}")
        buffer = b""
        interval = 1.0 / (FPS * self.server.speed)
        next_send = time.monotonic()
        try:
            for index in range(offset, len(frames)):
                if stop.is_set():
                    return
                key, payload = frames[index]
                buffer += xm_frame(key, payload, begin + dt.timedelta(seconds=index // FPS))
                while len(buffer) >= CHUNK:
                    cut = buffer.rfind(b"{", CHUNK // 2, CHUNK)
                    cut = cut if cut > 0 else CHUNK
                    self.send(MEDIA_ID, buffer[:cut])
                    buffer = buffer[cut:]
                next_send += interval
                time.sleep(max(0.0, next_send - time.monotonic()))
            if buffer:
                self.send(MEDIA_ID, buffer)
            self.send(MEDIA_ID, b"")
            self.log("playback finished")
        except OSError:
            pass


class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--port", type=int, default=34567)
    parser.add_argument("--user", default="admin")
    parser.add_argument("--password", default="streamtest")
    parser.add_argument("--speed", type=float, default=1.0, help="playback speed relative to real time")
    args = parser.parse_args()

    server = Server(("0.0.0.0", args.port), Recorder)
    server.user, server.password, server.speed = args.user, args.password, args.speed
    server.frames = make_clip()
    keys = sum(1 for key, _ in server.frames if key)
    print(f"Fake XMEye recorder on :{args.port}, clip of {len(server.frames)} frames ({keys} key frames)", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
