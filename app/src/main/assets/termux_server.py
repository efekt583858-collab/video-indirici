#!/usr/bin/env python3
"""Video İndirici yerel sunucusu (yt-dlp tabanlı, stdlib HTTP).

APK içindeki arayüz bu sunucuya http://127.0.0.1:8765 üzerinden bağlanır.
Çalıştırma:  python3 Projects/video-indirici/server.py [--port 8765] [--cikti KLASOR]
"""
import argparse
import json
import os
import queue
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

SURUM = "1.0"
MEDYA_UZANTILARI = (".mp4", ".mkv", ".webm", ".mov", ".avi", ".m4v", ".mp3", ".m4a", ".ogg", ".wav", ".flac")
PROG_RE = re.compile(r"^PROG\|(.*?)\|(.*?)\|(.*?)$")


def varsayilan_klasor():
    home = os.path.expanduser("~")
    adaylar = [
        "/storage/emulated/0/Download/VideoIndirici",
        os.path.join(home, "storage", "downloads", "VideoIndirici"),
        os.path.join(home, "VideoIndirici"),
    ]
    for k in adaylar:
        kok = os.path.dirname(k)
        if os.path.isdir(kok):
            try:
                os.makedirs(k, exist_ok=True)
                deneme = os.path.join(k, ".yazma_testi")
                with open(deneme, "w") as f:
                    f.write("ok")
                os.remove(deneme)
                return k
            except OSError:
                continue
    k = os.path.join(os.path.dirname(os.path.abspath(__file__)), "indirilenler")
    os.makedirs(k, exist_ok=True)
    return k


def sayi_ayikla(s):
    """' 12.3%' -> 12.3 ; 'N/A' -> 0"""
    try:
        return max(0.0, min(100.0, float(str(s).strip().replace("%", ""))))
    except (ValueError, TypeError):
        return 0.0


def temiz_alinti(s):
    s = (s or "").strip()
    if not s or s.upper() in ("NA", "N/A", "NONE", "UNKNOWN"):
        return None
    return s


class Indirici:
    def __init__(self, klasor):
        self.klasor = klasor
        os.makedirs(self.klasor, exist_ok=True)
        self.kilit = threading.Lock()
        self.isler = {}
        self.sira = queue.Queue()
        self.ffmpeg = bool(shutil.which("ffmpeg"))
        threading.Thread(target=self._isci, daemon=True).start()

    # ---------- iş yönetimi ----------
    def is_ekle(self, veri):
        url = str(veri.get("url") or "").strip()
        if not url:
            return None, "Link boş."
        if not re.match(r"^https?://", url, re.I):
            return None, "Geçerli bir http(s) linki gir."
        mod = veri.get("mode") if veri.get("mode") in ("video", "audio") else "video"
        kalite = str(veri.get("quality") or "1080")
        if kalite not in ("1080", "720", "480", "360", "en"):
            kalite = "1080"
        is_ = {
            "id": uuid.uuid4().hex[:10],
            "url": url,
            "mode": mod,
            "quality": kalite,
            "subtitles": bool(veri.get("subtitles")),
            "playlist": bool(veri.get("playlist")),
            "title": None,
            "status": "queued",
            "progress": 0.0,
            "speed": None,
            "eta": None,
            "file": None,
            "filename": None,
            "error": None,
            "created": int(time.time() * 1000),
            "_iptal": False,
            "_surec": None,
        }
        with self.kilit:
            self.isler[is_["id"]] = is_
        self.sira.put(is_["id"])
        return self._kopya(is_), None

    def is_listesi(self):
        with self.kilit:
            hepsi = list(self.isler.values())[-50:]
            return [self._kopya(i) for i in hepsi]

    def iptal(self, id_):
        with self.kilit:
            is_ = self.isler.get(id_)
            if not is_:
                return True
            is_["_iptal"] = True
            surec = is_.get("_surec")
            if is_["status"] == "queued":
                is_["status"] = "canceled"
        if surec and surec.poll() is None:
            try:
                surec.terminate()
            except OSError:
                pass
        return True

    @staticmethod
    def _kopya(is_):
        return {k: v for k, v in is_.items() if not k.startswith("_")}

    def _guncelle(self, id_, **alanlar):
        with self.kilit:
            is_ = self.isler.get(id_)
            if is_:
                is_.update(alanlar)

    # ---------- işçi ----------
    def _isci(self):
        while True:
            id_ = self.sira.get()
            with self.kilit:
                is_ = self.isler.get(id_)
                if not is_ or is_.get("_iptal"):
                    if is_:
                        is_["status"] = "canceled"
                    continue
            try:
                self._calistir(id_)
            except Exception as e:  # noqa: BLE001
                self._guncelle(id_, status="error", error=f"Beklenmeyen hata: {e}")
            finally:
                self.sira.task_done()

    def _komut(self, is_):
        cmd = [
            "yt-dlp", "--no-warnings", "--ignore-config", "--newline", "--progress",
            "--retries", "5", "--fragment-retries", "5",
            "--no-playlist" if not is_["playlist"] else "--yes-playlist",
            "-o", os.path.join(self.klasor, "%(title).180B [%(id)s].%(ext)s"),
            "--progress-template", "download:PROG|%(progress._percent_str)s|%(progress._speed_str)s|%(progress._eta_str)s",
            "--print", "before_dl:TITLE|%(title)s",
            "--print", "after_move:FINAL|%(filepath)s",
            "--no-simulate",
        ]
        if is_["mode"] == "audio":
            if self.ffmpeg:
                cmd += ["-f", "ba/b", "-x", "--audio-format", "mp3", "--audio-quality", "0"]
            else:
                cmd += ["-f", "ba/b"]
        else:
            q = is_["quality"]
            if self.ffmpeg:
                if q == "en":
                    fmt = "bv*[ext=mp4]+ba[ext=m4a]/bv*+ba/b"
                else:
                    fmt = (f"bv*[height<={q}][ext=mp4]+ba[ext=m4a]/"
                           f"bv*[height<={q}]+ba/b[height<={q}]/b")
                cmd += ["-f", fmt, "--merge-output-format", "mp4/mkv"]
            else:
                fmt = f"b[height<={q}][ext=mp4]/b[height<={q}]/b" if q != "en" else "b[ext=mp4]/b"
                cmd += ["-f", fmt]
        if is_["subtitles"]:
            cmd += ["--write-subs", "--write-auto-subs", "--sub-langs", "tr,en"]
        cmd.append(is_["url"])
        return cmd

    def _calistir(self, id_):
        with self.kilit:
            is_ = self.isler[id_]
            if is_["_iptal"]:
                is_["status"] = "canceled"
                return
            is_["status"] = "downloading"
        cmd = self._komut(is_)
        env = dict(os.environ)
        env["PYTHONUNBUFFERED"] = "1"
        for deneme in range(3):
            son_hata = []
            try:
                surec = subprocess.Popen(
                    cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                    stdin=subprocess.DEVNULL, text=True, bufsize=1,
                    encoding="utf-8", errors="replace", env=env,
                )
            except FileNotFoundError:
                self._guncelle(id_, status="error", error="yt-dlp bulunamadı. Kurulum: pkg install yt-dlp")
                return
            with self.kilit:
                is_["_surec"] = surec
            for satir in surec.stdout:
                satir = satir.rstrip("\r\n")
                if not satir:
                    continue
                m = PROG_RE.match(satir)
                if m:
                    yuzde = sayi_ayikla(m.group(1))
                    guncelle = {
                        "progress": yuzde,
                        "speed": temiz_alinti(m.group(2)),
                        "eta": temiz_alinti(m.group(3)),
                    }
                    if yuzde >= 100:
                        guncelle["status"] = "processing"
                    self._guncelle(id_, **guncelle)
                    continue
                if satir.startswith("TITLE|"):
                    baslik = temiz_alinti(satir[6:])
                    if baslik:
                        self._guncelle(id_, title=baslik)
                    continue
                if satir.startswith("FINAL|"):
                    yol = satir[6:].strip()
                    if yol:
                        self._guncelle(id_, file=yol, filename=os.path.basename(yol))
                    continue
                if "[Merger]" in satir or "[ExtractAudio]" in satir or "[VideoConvertor]" in satir:
                    self._guncelle(id_, status="processing")
                if "ERROR:" in satir:
                    son_hata.append(satir)
                    if len(son_hata) > 4:
                        son_hata.pop(0)
            rc = surec.wait()
            with self.kilit:
                is_["_surec"] = None
                iptal = is_.get("_iptal")
            if iptal:
                self._guncelle(id_, status="canceled", speed=None, eta=None)
                return
            # Site ara sıra JS doğrulama sayfası (PhantomJS) döndürebiliyor; taze istek at
            if rc != 0 and deneme < 2 and any("PhantomJS not found" in h for h in son_hata):
                self._guncelle(id_, progress=0.0, speed=None, eta=None)
                time.sleep(1.0 * (deneme + 1))
                continue
            break
        if rc == 0:
            guncelle = {"status": "done", "progress": 100.0, "speed": None, "eta": None}
            if not is_.get("filename"):
                # FINAL satırı gelmediyse klasördeki en yeni medya dosyasını bul
                dosya = self._en_yeni_dosya(is_.get("created", 0))
                if dosya:
                    guncelle.update(file=dosya, filename=os.path.basename(dosya))
            self._guncelle(id_, **guncelle)
            return
        # yt-dlp başarısız: doğrudan medya linki dene
        if self._dogrudan_indir(is_):
            self._guncelle(id_, status="done", progress=100.0, speed=None, eta=None)
            return
        hata = " ".join(son_hata).replace("ERROR:", "").strip() or "İndirme başarısız oldu."
        if len(hata) > 400:
            hata = hata[:400] + "…"
        self._guncelle(id_, status="error", error=hata, speed=None, eta=None)

    def _en_yeni_dosya(self, since_ms):
        en_yeni, en_zaman = None, 0
        try:
            for ad in os.listdir(self.klasor):
                if not ad.lower().endswith(MEDYA_UZANTILARI):
                    continue
                yol = os.path.join(self.klasor, ad)
                zm = os.path.getmtime(yol)
                if zm >= since_ms / 1000 - 5 and zm > en_zaman:
                    en_yeni, en_zaman = yol, zm
        except OSError:
            pass
        return en_yeni

    def _dogrudan_indir(self, is_):
        link = is_["url"]
        yol = urllib.parse.urlparse(link).path
        ad = urllib.parse.unquote(os.path.basename(yol)) or "video"
        if not ad.lower().endswith(MEDYA_UZANTILARI):
            return False
        ad = re.sub(r"[^\w.\- ()\[\]]+", "_", ad)
        hedef = os.path.join(self.klasor, ad)
        if os.path.exists(hedef):
            kok, uzanti = os.path.splitext(ad)
            hedef = os.path.join(self.klasor, f"{kok}_{int(time.time())}{uzanti}")
        istek = urllib.request.Request(link, headers={"User-Agent": "Mozilla/5.0"})
        try:
            with urllib.request.urlopen(istek, timeout=60) as yanit:
                tur = (yanit.headers.get("Content-Type") or "").lower()
                if not (tur.startswith(("video/", "audio/", "application/octet-stream")) or tur == ""):
                    return False
                toplam = int(yanit.headers.get("Content-Length") or 0)
                indi = 0
                with open(hedef, "wb") as f:
                    while True:
                        with self.kilit:
                            if is_.get("_iptal"):
                                break
                        parca = yanit.read(1024 * 128)
                        if not parca:
                            break
                        f.write(parca)
                        indi += len(parca)
                        if toplam:
                            self._guncelle(is_["id"], progress=round(indi * 100 / toplam, 1))
            if is_.get("_iptal"):
                os.remove(hedef)
                self._guncelle(is_["id"], status="canceled")
                return True
            self._guncelle(is_["id"], file=hedef, filename=os.path.basename(hedef))
            return os.path.exists(hedef) and os.path.getsize(hedef) > 0
        except Exception:  # noqa: BLE001
            if os.path.exists(hedef):
                try:
                    os.remove(hedef)
                except OSError:
                    pass
            return False

    # ---------- geçmiş ----------
    def gecmis(self):
        dosyalar = []
        try:
            for ad in os.listdir(self.klasor):
                if not ad.lower().endswith(MEDYA_UZANTILARI):
                    continue
                yol = os.path.join(self.klasor, ad)
                try:
                    st = os.stat(yol)
                except OSError:
                    continue
                dosyalar.append({"name": ad, "size": st.st_size, "mtime": int(st.st_mtime)})
        except OSError:
            pass
        dosyalar.sort(key=lambda d: d["mtime"], reverse=True)
        return dosyalar[:100]


class Istek(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    sunucu = None  # type: Indirici

    def log_message(self, fmt, *args):  # sessiz
        pass

    def _cors(self):
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")
        self.send_header("Access-Control-Max-Age", "86400")

    def _json(self, kod, veri):
        govde = json.dumps(veri, ensure_ascii=False).encode("utf-8")
        self.send_response(kod)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(govde)))
        self.send_header("Cache-Control", "no-store")
        self._cors()
        self.end_headers()
        self.wfile.write(govde)

    def _govde_oku(self):
        try:
            n = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            n = 0
        if n <= 0 or n > 1024 * 64:
            return {}
        try:
            return json.loads(self.rfile.read(n).decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return {}

    def do_OPTIONS(self):  # noqa: N802
        self.send_response(204)
        self.send_header("Content-Length", "0")
        self._cors()
        self.end_headers()

    def do_GET(self):  # noqa: N802
        yol = urllib.parse.urlparse(self.path).path
        if yol == "/api/health":
            self._json(200, {
                "ok": True,
                "ytdlp": bool(shutil.which("yt-dlp")),
                "ffmpeg": bool(shutil.which("ffmpeg")),
                "version": SURUM,
                "downloadDir": self.sunucu.klasor,
            })
        elif yol == "/api/jobs":
            self._json(200, {"ok": True, "jobs": self.sunucu.is_listesi()})
        elif yol == "/api/history":
            self._json(200, {"ok": True, "files": self.sunucu.gecmis()})
        else:
            self._json(404, {"ok": False, "error": "Bulunamadı"})

    def do_POST(self):  # noqa: N802
        yol = urllib.parse.urlparse(self.path).path
        veri = self._govde_oku()
        if yol == "/api/download":
            is_, hata = self.sunucu.is_ekle(veri)
            if hata:
                self._json(400, {"ok": False, "error": hata})
            else:
                self._json(200, {"ok": True, "job": is_})
        elif yol == "/api/cancel":
            self.sunucu.iptal(str(veri.get("id") or ""))
            self._json(200, {"ok": True})
        else:
            self._json(404, {"ok": False, "error": "Bulunamadı"})


class Sunucu(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def main():
    p = argparse.ArgumentParser(description="Video İndirici yerel sunucusu")
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=8765)
    p.add_argument("--cikti", default=varsayilan_klasor(), help="Kayıt klasörü")
    a = p.parse_args()
    os.makedirs(a.cikti, exist_ok=True)
    ist = Indirici(a.cikti)
    with kilitli_sunucu(ist, (a.host, a.port)) as s:
        print(f"Video İndirici sunucusu: http://{a.host}:{a.port}  (klasör: {a.cikti})", flush=True)
        print("Durdurmak için Ctrl+C", flush=True)
        try:
            s.serve_forever()
        except KeyboardInterrupt:
            print("\nKapatıldı.")


class kilitli_sunucu:
    """Sunucuyu kurar ve istek işleyicisine Indirici örneğini bağlar."""

    def __init__(self, indirici, adres):
        self.indirici = indirici
        self.adres = adres
        self.s = None

    def __enter__(self):
        istek_sinifi = type("BagliIstek", (Istek,), {"sunucu": self.indirici})
        self.s = Sunucu(self.adres, istek_sinifi)
        return self.s

    def __exit__(self, *exc):
        if self.s:
            self.s.server_close()
        return False


if __name__ == "__main__":
    main()
