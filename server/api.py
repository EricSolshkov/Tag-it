"""Tag-it: a small authenticated inbox. Only the static Web shell is public."""
import asyncio
from contextlib import suppress
from datetime import datetime, timezone
import hashlib
import io
import json
import logging
import os
from pathlib import Path
import re
import secrets
import sqlite3
import sys
import uuid

from aiohttp import web, BodyPartReader
from PIL import Image, ImageOps

BASE = Path(__file__).resolve().parents[1]
MAX_FILE = 16 * 1024 * 1024
MAX_REQUEST = MAX_FILE + 128 * 1024
MAX_PIXELS = 36_000_000
WEB_FILES = {
    "index.html":"text/html", "app.js":"application/javascript", "style.css":"text/css",
    "sw.js":"application/javascript", "drafts.js":"application/javascript",
    "manifest.webmanifest":"application/manifest+json",
    "icon-192.png":"image/png", "icon-512.png":"image/png"
}
log = logging.getLogger("tag-it")


def load_analyzer(art_root):
    """Use the existing Qwen graph and validation rules, never pass user notes to the model."""
    if not (art_root / "art_tags" / "tag.py").is_file():
        raise FileNotFoundError("请设置 TAG_IT_IMAGE_ROOT 指向已有的 Image 工作区，或用 --inbox-only 仅收图。")
    sys.path.insert(0, str(art_root / "art_tags"))
    import tag
    if not (art_root / "models" / "text_encoders" / tag.MODEL).is_file():
        raise FileNotFoundError("找不到 Qwen3-VL 4B，请检查 Image 目录。")
    version = hashlib.sha256((tag.PROMPT + tag.MODEL + "-v1").encode()).hexdigest()[:12]

    def analyze(path):
        im, size = tag.picture(path)
        if not tag.krea.ready():
            tag.krea.start()
        raw = tag.tag_picture(im)
        tags, flags = tag.normalize(raw, size)
        if sum(tags.get(k) not in ("未知", None) for k in tag.VOCAB) < 2:
            raise ValueError("未得到有效标签")
        return tags, flags

    analyze.version = version
    return analyze


class InputError(Exception):
    def __init__(self, status, message):
        self.status = status
        super().__init__(message)


def decode(data):
    try:
        with Image.open(io.BytesIO(data), formats=["JPEG", "PNG", "WEBP", "BMP"]) as src:
            if src.width * src.height > MAX_PIXELS or max(src.size) > 20000:
                raise InputError(413, "请缩小到 3600 万像素以内，长边最多 20000 像素。")
            mime = Image.MIME[src.format]
            src.load()
            image = ImageOps.exif_transpose(src)
            size = image.size
            image.thumbnail((512,512), Image.Resampling.LANCZOS)
            rgba = image.convert("RGBA")
            thumb = Image.new("RGB", image.size, "white")
            thumb.paste(rgba, mask=rgba.getchannel("A"))
            f = io.BytesIO()
            thumb.save(f, "JPEG", quality=87)
            return size, mime, f.getvalue()
    except Image.DecompressionBombError as e:
        raise InputError(413, "图片像素过多，请缩小后上传。") from e
    except (OSError, ValueError, SyntaxError, KeyError, OverflowError) as e:
        raise InputError(415, "请使用可正常打开的 JPG、PNG、WebP 或 BMP 图片。") from e


async def read_upload(request):
    if request.content_type != "multipart/form-data":
        raise InputError(415, "请上传一张图片。")
    if request.content_length and request.content_length > MAX_REQUEST:
        raise InputError(413, "单张图片不能超过 16 MiB。")
    fields = {}
    try:
        reader = await request.multipart()
        async for part in reader:
            if not isinstance(part, BodyPartReader) or part.name not in {"note","id","image"} or part.name in fields:
                raise InputError(400, "上传字段重复或不完整。")
            limit = {"note":8000,"id":40,"image":MAX_FILE}[part.name]
            value = bytearray()
            while chunk := await part.read_chunk(65536):
                if len(value) + len(chunk) > limit:
                    raise InputError(413, "图片上限 16 MiB，笔记上限 2000 字。")
                value.extend(chunk)
            fields[part.name] = value if part.name == "image" else value.decode("utf-8")
        ident = fields["id"]
        parsed = uuid.UUID(ident)
        if parsed.version != 4 or str(parsed) != ident.lower():
            raise ValueError
        note = fields.get("note","").replace("\r\n","\n").replace("\r","\n")
        if len(note) > 2000 or not fields.get("image"):
            raise ValueError
        return ident.lower(), note, fields["image"]
    except (KeyError, ValueError, AssertionError, LookupError) as e:
        raise InputError(400, "请检查图片、记录编号和笔记（最多 2000 字）。") from e


def atomic_write(path, data):
    tmp = path.with_name(path.name + "." + uuid.uuid4().hex + ".tmp")
    try:
        tmp.write_bytes(data)
        tmp.replace(path)
    finally:
        tmp.unlink(missing_ok=True)


class Inbox:
    def __init__(self, root, analyze):
        self.root = Path(root)
        self.files = self.root / "images"
        self.files.mkdir(parents=True, exist_ok=True)
        self.analyze = analyze
        self.version = getattr(analyze,"version","default")
        self.pending = asyncio.Event()
        self.upload_slots = asyncio.Semaphore(2)
        self.db = sqlite3.connect(self.root/"tag-it.sqlite3", isolation_level=None)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            PRAGMA journal_mode=WAL;
            PRAGMA synchronous=FULL;
            CREATE TABLE IF NOT EXISTS items(
                id TEXT PRIMARY KEY, created_at TEXT NOT NULL, note TEXT NOT NULL,
                digest TEXT NOT NULL, mime TEXT NOT NULL, width INTEGER, height INTEGER,
                status TEXT NOT NULL, tags TEXT NOT NULL DEFAULT '{}', flags TEXT NOT NULL DEFAULT '[]',
                error TEXT NOT NULL DEFAULT '', version TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS on_image ON items(digest,version,status);
            CREATE INDEX IF NOT EXISTS on_status ON items(status);
            UPDATE items SET status='queued' WHERE status='running';
        """)
        self.pending.set()

    def row(self, ident):
        return self.db.execute("SELECT * FROM items WHERE id=?",(ident,)).fetchone()

    @staticmethod
    def public(row):
        obj = {k:row[k] for k in ("id","created_at","note","width","height","status","error")}
        obj.update(tags=json.loads(row["tags"]), flags=json.loads(row["flags"]))
        return obj

    def paths(self, digest, mime):
        ext = {"image/png":"png","image/jpeg":"jpg","image/webp":"webp","image/bmp":"bmp"}[mime]
        return self.files/f"{digest}.{ext}", self.files/f"{digest}.thumb.jpg"

    async def upload(self, request):
        async with self.upload_slots:
            async with asyncio.timeout(100):
                ident, note, data = await read_upload(request)
            digest = hashlib.sha256(data).hexdigest()
            if not self.row(ident):
                (w,h), mime, thumb = await asyncio.to_thread(decode, data)
                original, preview = self.paths(digest, mime)
                if not original.exists():
                    await asyncio.to_thread(atomic_write, original, data)
                if not preview.exists():
                    await asyncio.to_thread(atomic_write, preview, thumb)
            # No await between the final existence check and the insert, including concurrent retries.
            entry = self.row(ident)
            if entry:
                if entry["digest"] != digest or entry["note"] != note:
                    raise InputError(409, "同一编号已保存其他内容，请另存为新条目。")
                if entry["status"] == "error":
                    self.db.execute("UPDATE items SET error='', status='queued', version=? WHERE id=?",(self.version,ident))
            else:
                now = datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00","Z")
                self.db.execute("""INSERT INTO items
                    (id,created_at,note,digest,mime,width,height,status,version)
                    VALUES(?,?,?,?,?,?,?,'queued',?)""",(ident,now,note,digest,mime,w,h,self.version))
            entry = self.row(ident)
            self.pending.set()
            return web.json_response(self.public(entry),status=200 if entry["status"]=="done" else 202)

    async def get_one(self, request):
        entry = self.row(request.match_info["id"])
        if not entry:
            raise InputError(404,"没有找到这条记录。")
        kind = request.match_info.get("asset")
        if not kind:
            return web.json_response(self.public(entry))
        img, thumb = self.paths(entry["digest"],entry["mime"])
        path = thumb if kind=="thumb" else img
        if not path.is_file():
            raise InputError(404,"找不到图片文件。")
        mime = "image/jpeg" if kind=="thumb" else entry["mime"]
        return web.Response(body=await asyncio.to_thread(path.read_bytes),content_type=mime)

    async def recent(self, request):
        try:
            n = min(100,max(1,int(request.query.get("limit","30"))))
        except ValueError:
            raise InputError(400,"limit 必须是整数。") from None
        rows = self.db.execute("SELECT * FROM items ORDER BY rowid DESC LIMIT ?",(n,))
        return web.json_response({"items":[self.public(r) for r in rows]})

    async def work(self):
        while True:
            await self.pending.wait()
            entry = self.db.execute("SELECT * FROM items WHERE status='queued' ORDER BY rowid LIMIT 1").fetchone()
            if entry is None:
                self.pending.clear()
                continue
            ident, digest = entry["id"],entry["digest"]
            self.db.execute("UPDATE items SET status='running',version=? WHERE id=?",(self.version,ident))
            try:
                cached = self.db.execute("""SELECT tags,flags FROM items WHERE digest=? AND
                                       version=? AND status='done' LIMIT 1""",(digest,self.version)).fetchone()
                if cached:
                    tags, flags = cached
                else:
                    img, _ = self.paths(digest,entry["mime"])
                    obj, warnings = await asyncio.to_thread(self.analyze,img)
                    tags, flags = json.dumps(obj,ensure_ascii=False),json.dumps(warnings,ensure_ascii=False)
                self.db.execute("UPDATE items SET status='done', tags=?, flags=? WHERE id=?",(tags,flags,ident))
            except (Exception,SystemExit) as exc:
                log.warning("Analysis failed %s (%s)",ident,type(exc).__name__)
                self.db.execute("UPDATE items SET status='error',error=? WHERE id=?",
                                ("原图和笔记已保存。请检查本机 ComfyUI 后手动重试。",ident))

    async def lifetime(self, app):
        # A standalone inbox keeps jobs queued until the model is available.
        worker = asyncio.create_task(self.work()) if self.analyze is not None else None
        try:
            yield
        finally:
            if worker is not None:
                worker.cancel()
                with suppress(asyncio.CancelledError):
                    await worker
            self.db.close()


def create_app(data_dir, access_key, analyze):
    if not access_key or not access_key.isascii():
        raise ValueError("缺少有效配对密钥。")
    inbox = Inbox(data_dir, analyze)

    @web.middleware
    async def protect(request, handler):
        try:
            if request.path.startswith("/api/") and request.path!="/api/health":
                actual=request.headers.get("Authorization","").encode()
                if not secrets.compare_digest(actual,b"Bearer "+access_key.encode("ascii")):
                    raise InputError(401, "请先用本机生成的连接密钥配对。")
            result=await handler(request)
        except InputError as e:
            result=web.json_response({"error":str(e)},status=e.status)
        except web.HTTPException as e:
            result=web.json_response({"error":e.reason},status=e.status)
        except TimeoutError:
            result=web.json_response({"error":"请求超时，请保留草稿后重试。"},status=408)
        except Exception as e:
            log.warning("Request failed (%s)",type(e).__name__)
            result=web.json_response({"error":"本机保存失败，请检查服务和剩余空间。"},status=500)
        result.headers.update({
            "Cache-Control":"private, no-store" if request.path.startswith("/api/") else "no-cache",
            "Content-Security-Policy":"default-src 'self'; img-src 'self' data: blob:; object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'; worker-src 'self'",
            "X-Content-Type-Options":"nosniff",
            "Referrer-Policy":"no-referrer",
            "X-Frame-Options":"DENY",
            "Cross-Origin-Resource-Policy":"same-origin"
        })
        return result

    app=web.Application(middlewares=[protect],client_max_size=MAX_REQUEST)
    app.cleanup_ctx.append(inbox.lifetime)

    async def health(request):
        return web.json_response({"ok":True,"service":"Tag-it"})

    async def static(request):
        name=request.match_info.get("name","index.html")
        path=BASE/"web"/name
        if name not in WEB_FILES or not path.is_file():
            raise web.HTTPNotFound
        return web.Response(body=path.read_bytes(),content_type=WEB_FILES[name])

    async def no_share(request):
        raise InputError(405,"请先打开并安装 Tag-it 网页应用，或从应用内选图。")

    app.router.add_get("/api/health",health)
    app.router.add_get("/api/items",inbox.recent)
    app.router.add_post("/api/items",inbox.upload)
    app.router.add_get("/api/items/{id}",inbox.get_one)
    app.router.add_get("/api/items/{id}/{asset:image|thumb}",inbox.get_one)
    app.router.add_post("/share-target",no_share)
    app.router.add_get("/",static)
    app.router.add_get("/{name}",static)
    return app
