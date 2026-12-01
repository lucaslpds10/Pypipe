import json
import os
import re
import threading
import urllib.error
import urllib.parse
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import yt_dlp

PORT = 5057
BASE_DIR = os.path.dirname(os.path.abspath(__file__))
_SERVER_STARTED = False

STREAM_CACHE = {}
STREAM_CACHE_LOCK = threading.Lock()
MAX_CACHE = 40

PLAYER_CLIENT_PROFILES = [
    ("default", None),
    ("ios", ["ios"]),
    ("tv_embedded", ["tv_embedded"]),
    ("android", ["android"]),
    ("mweb", ["mweb"]),
    ("android_vr", ["android_vr"]),
]


def register_stream(url, headers):
    if not url:
        return None
    token = uuid.uuid4().hex[:16]
    clean_headers = {}
    if isinstance(headers, dict):
        for k, v in headers.items():
            if k and v and k.lower() not in ("host", "range", "connection", "accept-encoding"):
                clean_headers[str(k)] = str(v)
    if "User-Agent" not in clean_headers:
        clean_headers["User-Agent"] = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36"

    with STREAM_CACHE_LOCK:
        if len(STREAM_CACHE) >= MAX_CACHE:
            oldest = next(iter(STREAM_CACHE))
            STREAM_CACHE.pop(oldest, None)
        STREAM_CACHE[token] = (url, clean_headers)
    return f"/api/stream/{token}"


def format_duration(seconds):
    if not seconds:
        return ""
    seconds = int(seconds)
    h, rem = divmod(seconds, 3600)
    m, s = divmod(rem, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m:02d}:{s:02d}"


def is_direct_http(f):
    proto = f.get("protocol") or ""
    return proto in ("http", "https") and bool(f.get("url"))


def fetch_url_text(url):
    req = urllib.request.Request(
        url,
        headers={"User-Agent": "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36"}
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return resp.read().decode("utf-8", errors="replace")


def translate_batch_to_pt(texts):
    if not texts:
        return texts
    translated = []
    chunk = []
    chunk_len = 0

    def flush(batch):
        joined = "\n|||\n".join(batch)
        url = (
            "https://translate.googleapis.com/translate_a/single"
            "?client=gtx&sl=auto&tl=pt&dt=t&q=" + urllib.parse.quote(joined)
        )
        try:
            raw = fetch_url_text(url)
            data = json.loads(raw)
            full = "".join(part[0] for part in data[0] if part and part[0])
            parts = [p.strip() for p in full.split("|||")]
            if len(parts) == len(batch):
                return parts
        except Exception:
            pass
        return batch

    for t in texts:
        if chunk_len + len(t) > 1200 and chunk:
            translated.extend(flush(chunk))
            chunk = []
            chunk_len = 0
        chunk.append(t)
        chunk_len += len(t) + 6
    if chunk:
        translated.extend(flush(chunk))
    return translated


def normalize_cues(raw_cues):
    """Remove sobreposições de tempo e agrupa fragmentos muito curtos para leitura fluida."""
    if not raw_cues:
        return []

    raw_cues.sort(key=lambda c: c["start"])

    cleaned = []
    for c in raw_cues:
        text = re.sub(r"\s+", " ", str(c.get("text", ""))).strip()
        if not text:
            continue
        start = max(0.0, float(c["start"]))
        end = max(start + 0.4, float(c["end"]))
        if cleaned:
            prev = cleaned[-1]
            if prev["text"] == text or text in prev["text"]:
                prev["end"] = max(prev["end"], end)
                continue
            if text.startswith(prev["text"]) and (start - prev["start"]) < 2.5:
                prev["text"] = text
                prev["end"] = max(prev["end"], end)
                continue
            if prev["end"] > start:
                prev["end"] = round(start, 2)
        cleaned.append({"start": round(start, 2), "end": round(end, 2), "text": text})

    merged = []
    for c in cleaned:
        if merged:
            prev = merged[-1]
            gap = c["start"] - prev["end"]
            prev_dur = prev["end"] - prev["start"]
            combined_dur = c["end"] - prev["start"]
            combined_len = len(prev["text"]) + 1 + len(c["text"])
            ends_sentence = prev["text"].endswith((".", "!", "?", "…"))
            if (
                not ends_sentence
                and gap <= 0.35
                and (prev_dur < 2.0 or len(prev["text"]) < 28)
                and combined_dur <= 6.0
                and combined_len <= 115
            ):
                prev["text"] = f"{prev['text']} {c['text']}".strip()
                prev["end"] = c["end"]
                continue
        merged.append(c)

    for i in range(len(merged) - 1):
        if merged[i]["end"] > merged[i + 1]["start"]:
            merged[i]["end"] = merged[i + 1]["start"]
        if merged[i]["end"] <= merged[i]["start"]:
            merged[i]["end"] = round(merged[i]["start"] + 0.3, 2)

    return merged


def parse_json3_subtitles(raw_text):
    data = json.loads(raw_text)
    cues = []
    for ev in data.get("events", []):
        segs = ev.get("segs")
        if not segs:
            continue
        text = "".join(s.get("utf8", "") for s in segs).replace("\n", " ").strip()
        text = re.sub(r"\s+", " ", text)
        if not text:
            continue
        start = ev.get("tStartMs", 0) / 1000.0
        dur = ev.get("dDurationMs", 3000) / 1000.0
        end = start + max(dur, 1.0)
        cues.append({"start": round(start, 2), "end": round(end, 2), "text": text})
    return normalize_cues(cues)


def vtt_time_to_sec(ts):
    parts = ts.strip().replace(",", ".").split(":")
    if len(parts) == 3:
        return int(parts[0]) * 3600 + int(parts[1]) * 60 + float(parts[2])
    if len(parts) == 2:
        return int(parts[0]) * 60 + float(parts[1])
    return 0.0


def parse_vtt_subtitles(raw_text):
    cues = []
    blocks = re.split(r"\r?\n\r?\n", raw_text)
    for block in blocks:
        lines = [l.strip() for l in block.splitlines() if l.strip()]
        time_idx = next((i for i, l in enumerate(lines) if "-->" in l), None)
        if time_idx is None:
            continue
        times = lines[time_idx].split("-->")
        start = vtt_time_to_sec(times[0].split()[0])
        end = vtt_time_to_sec(times[1].split()[0])
        text = " ".join(lines[time_idx + 1:])
        text = re.sub(r"<[^>]+>", "", text)
        text = re.sub(r"\s+", " ", text).strip()
        if not text:
            continue
        cues.append({"start": round(start, 2), "end": round(end, 2), "text": text})
    return normalize_cues(cues)


def load_tracks_cues(tracks, force_tlang_pt=False):
    for ext in ("json3", "vtt"):
        chosen = next((t for t in tracks if t.get("ext") == ext and t.get("url")), None)
        if not chosen:
            continue
        url = chosen["url"]
        if force_tlang_pt and "tlang=" not in url:
            sep = "&" if "?" in url else "?"
            url = f"{url}{sep}tlang=pt"
        try:
            raw = fetch_url_text(url)
            cues = parse_json3_subtitles(raw) if ext == "json3" else parse_vtt_subtitles(raw)
            if cues:
                return cues
        except Exception:
            continue
    return []


def extract_pt_subtitles(info):
    subs = info.get("subtitles") or {}
    auto = info.get("automatic_captions") or {}

    for lang in ("pt-BR", "pt", "pt-PT"):
        if lang in subs:
            cues = load_tracks_cues(subs[lang])
            if cues:
                return cues, "Legenda oficial PT-BR"

    for lang in ("pt-BR", "pt", "pt-orig"):
        if lang in auto:
            cues = load_tracks_cues(auto[lang])
            if cues:
                return cues, "Tradução automática PT-BR"

    for label, track_dict in (("Traduzido PT-BR", subs), ("Auto-traduzido PT-BR", auto)):
        preferred = ["en", "en-US", "es", "ja", "fr", "de", "ko", "it", "ru"] + list(track_dict.keys())
        seen = set()
        for lang in preferred:
            if lang in seen or lang not in track_dict:
                continue
            seen.add(lang)
            cues = load_tracks_cues(track_dict[lang], force_tlang_pt=True)
            if cues:
                return cues, f"{label} ({lang})"
            raw_cues = load_tracks_cues(track_dict[lang], force_tlang_pt=False)
            if raw_cues:
                tr = translate_batch_to_pt([c["text"] for c in raw_cues])
                for c, t in zip(raw_cues, tr):
                    c["text"] = t
                return raw_cues, f"{label} ({lang})"

    return [], "Indisponível"


def pick_streams(info):
    formats = [f for f in info.get("formats", []) if is_direct_http(f)]

    prog_h264 = [
        f for f in formats
        if f.get("ext") == "mp4"
        and (f.get("vcodec") or "").startswith("avc1")
        and f.get("acodec") not in (None, "none")
    ]
    prog_any = [
        f for f in formats
        if f.get("ext") == "mp4"
        and f.get("vcodec") not in (None, "none")
        and f.get("acodec") not in (None, "none")
    ]
    chosen_prog = sorted(prog_h264 or prog_any, key=lambda f: f.get("height") or 0)
    best_prog = chosen_prog[-1] if chosen_prog else None

    dash_h264 = [
        f for f in formats
        if f.get("ext") == "mp4"
        and (f.get("vcodec") or "").startswith("avc1")
        and f.get("acodec") in (None, "none")
        and (f.get("height") or 0) <= 720
    ]
    chosen_dash = sorted(dash_h264, key=lambda f: f.get("height") or 0)
    best_dash = chosen_dash[-1] if chosen_dash else None

    audio_m4a = [
        f for f in formats
        if f.get("vcodec") in (None, "none")
        and f.get("acodec") not in (None, "none")
        and f.get("ext") == "m4a"
    ]
    audio_any = [
        f for f in formats
        if f.get("vcodec") in (None, "none")
        and f.get("acodec") not in (None, "none")
    ]
    chosen_audio = sorted(audio_m4a or audio_any, key=lambda f: f.get("abr") or 0)
    best_audio = chosen_audio[-1] if chosen_audio else None

    return best_prog, best_dash, best_audio


def extract_video_with_fallback(video_id):
    url = f"https://www.youtube.com/watch?v={video_id}"
    last_error = "Não foi possível carregar o vídeo."

    for profile_name, clients in PLAYER_CLIENT_PROFILES:
        ydl_opts = {
            "quiet": True,
            "no_warnings": True,
            "skip_download": True,
            "noplaylist": True,
            "writesubtitles": True,
            "writeautomaticsub": True,
            "socket_timeout": 15,
            "geo_bypass": True,
        }
        if clients:
            ydl_opts["extractor_args"] = {"youtube": {"player_client": clients}}

        try:
            with yt_dlp.YoutubeDL(ydl_opts) as ydl:
                info = ydl.extract_info(url, download=False)
            best_prog, best_dash, best_audio = pick_streams(info)
            if best_audio or best_prog:
                return info, best_prog, best_dash, best_audio, profile_name
        except Exception as e:
            last_error = str(e)
            continue

    raise RuntimeError(last_error)


def normalize_entry(entry, fallback_channel="", fallback_ch_id="", fallback_ch_url=""):
    vid_id = entry.get("id")
    if not vid_id or len(str(vid_id)) != 11:
        return None
    ch_id = entry.get("channel_id") or fallback_ch_id or ""
    ch_url = entry.get("channel_url") or entry.get("uploader_url") or fallback_ch_url or ""
    if not ch_url and ch_id:
        ch_url = f"https://www.youtube.com/channel/{ch_id}"
    return {
        "id": vid_id,
        "title": entry.get("title", "Sem título"),
        "channel": entry.get("channel") or entry.get("uploader") or fallback_channel or "Canal",
        "channel_id": ch_id,
        "channel_url": ch_url,
        "duration": format_duration(entry.get("duration")),
        "thumbnail": f"https://i.ytimg.com/vi/{vid_id}/hqdefault.jpg",
    }


class PyPipeHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def send_json(self, obj, status=200):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path
        qs = urllib.parse.parse_qs(parsed.query)

        if path == "/api/ping":
            self.send_json({"ok": True})
            return

        if path == "/" or path == "/index.html":
            html_path = os.path.join(BASE_DIR, "index.html")
            with open(html_path, "rb") as f:
                body = f.read()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)
            return

        if path == "/api/search":
            q = (qs.get("q") or [""])[0].strip()
            if not q:
                self.send_json([])
                return
            try:
                limit = int((qs.get("limit") or ["40"])[0])
            except ValueError:
                limit = 40
            limit = max(12, min(200, limit))

            ydl_opts = {
                "quiet": True,
                "no_warnings": True,
                "extract_flat": True,
                "skip_download": True,
                "noplaylist": True,
                "socket_timeout": 20,
            }
            results = []
            seen = set()
            try:
                with yt_dlp.YoutubeDL(ydl_opts) as ydl:
                    info = ydl.extract_info(f"ytsearch{limit}:{q}", download=False)
                    for entry in info.get("entries", []) or []:
                        item = normalize_entry(entry)
                        if item and item["id"] not in seen:
                            seen.add(item["id"])
                            results.append(item)
                self.send_json(results)
            except Exception as e:
                self.send_json({"error": str(e)}, status=500)
            return

        if path == "/api/channel":
            ch_url = (qs.get("url") or [""])[0].strip()
            ch_id = (qs.get("id") or [""])[0].strip()
            try:
                limit = int((qs.get("limit") or ["60"])[0])
            except ValueError:
                limit = 60
            limit = max(12, min(120, limit))

            target = ch_url
            if not target and ch_id:
                target = f"https://www.youtube.com/channel/{ch_id}"
            if not target:
                self.send_json({"error": "Canal inválido"}, status=400)
                return
            if not target.rstrip("/").endswith("/videos"):
                target = target.rstrip("/") + "/videos"

            ydl_opts = {
                "quiet": True,
                "no_warnings": True,
                "extract_flat": True,
                "skip_download": True,
                "playlistend": limit,
                "socket_timeout": 20,
            }
            try:
                with yt_dlp.YoutubeDL(ydl_opts) as ydl:
                    info = ydl.extract_info(target, download=False)
                ch_name = info.get("channel") or info.get("uploader") or info.get("title") or "Canal"
                res_ch_id = info.get("channel_id") or ch_id
                res_ch_url = info.get("channel_url") or ch_url
                videos = []
                seen = set()
                for entry in info.get("entries", []) or []:
                    item = normalize_entry(entry, ch_name, res_ch_id, res_ch_url)
                    if item and item["id"] not in seen:
                        seen.add(item["id"])
                        videos.append(item)
                self.send_json({
                    "channel_name": ch_name,
                    "channel_id": res_ch_id,
                    "channel_url": res_ch_url,
                    "videos": videos,
                })
            except Exception as e:
                self.send_json({"error": str(e)}, status=500)
            return

        if path.startswith("/api/track/"):
            video_id = urllib.parse.unquote(path[len("/api/track/"):]).strip()
            try:
                info, best_prog, best_dash, best_audio, client_used = extract_video_with_fallback(video_id)
                base_headers = info.get("http_headers") or {}

                audio_fmt = best_audio or best_prog
                audio_url = audio_fmt["url"] if audio_fmt else None
                audio_headers = (audio_fmt.get("http_headers") if audio_fmt else None) or base_headers
                audio_ext = (best_audio.get("ext") if best_audio else "m4a") or "m4a"

                video_fmt = best_dash or best_prog
                video_url = video_fmt["url"] if video_fmt else None
                video_headers = (video_fmt.get("http_headers") if video_fmt else None) or base_headers

                audio_proxy = register_stream(audio_url, audio_headers)
                video_proxy = register_stream(video_url, video_headers)

                ch_id = info.get("channel_id") or ""
                ch_url = info.get("channel_url") or info.get("uploader_url") or (f"https://www.youtube.com/channel/{ch_id}" if ch_id else "")

                subtitles, sub_source = extract_pt_subtitles(info)
                self.send_json({
                    "id": video_id,
                    "title": info.get("title", "Sem título"),
                    "channel": info.get("channel") or info.get("uploader") or "Canal",
                    "channel_id": ch_id,
                    "channel_url": ch_url,
                    "audio_proxy_url": audio_proxy,
                    "video_proxy_url": video_proxy,
                    "raw_audio_url": audio_url,
                    "audio_ext": audio_ext,
                    "subtitles": subtitles,
                    "subtitle_source": sub_source,
                    "client_used": client_used,
                })
            except Exception as e:
                self.send_json({"error": str(e)}, status=500)
            return

        if path.startswith("/api/stream/"):
            token = path[len("/api/stream/"):].strip()
            with STREAM_CACHE_LOCK:
                item = STREAM_CACHE.get(token)
            if not item:
                self.send_json({"error": "Stream expirado"}, status=404)
                return

            target, saved_headers = item
            headers = dict(saved_headers)
            rng = self.headers.get("Range")
            if rng:
                headers["Range"] = rng

            req = urllib.request.Request(target, headers=headers)
            try:
                upstream = urllib.request.urlopen(req, timeout=20)
                self.send_response(upstream.status)
                for h in ("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"):
                    val = upstream.headers.get(h)
                    if val:
                        self.send_header(h, val)
                self.end_headers()
                try:
                    while True:
                        chunk = upstream.read(65536)
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                except (BrokenPipeError, ConnectionResetError):
                    pass
                finally:
                    upstream.close()
            except urllib.error.HTTPError as e:
                self.send_response(e.code)
                self.end_headers()
            except Exception as e:
                self.send_json({"error": str(e)}, status=502)
            return

        self.send_json({"error": "Not found"}, status=404)


def start_server_background(files_dir=None):
    global _SERVER_STARTED
    if _SERVER_STARTED:
        return
    _SERVER_STARTED = True

    def run():
        httpd = ThreadingHTTPServer(("127.0.0.1", PORT), PyPipeHandler)
        httpd.serve_forever()

    t = threading.Thread(target=run, daemon=True)
    t.start()


if __name__ == "__main__":
    httpd = ThreadingHTTPServer(("127.0.0.1", PORT), PyPipeHandler)
    print(f"PyPipe Dub rodando em http://127.0.0.1:{PORT}")
    httpd.serve_forever()
