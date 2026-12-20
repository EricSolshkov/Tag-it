"""Offline Tag-it API contract tests.

From the project root, run with the bundled ComfyUI Python:
    python.exe -B -s -X utf8 -m unittest discover -s tests -v

The only HTTP traffic is aiohttp's isolated loopback TestServer. Each test
owns its temporary collection and supplies a stand-in for the model.
"""
import asyncio
from datetime import datetime
import io
from pathlib import Path
import sys
import tempfile
import threading
import unittest
import uuid

from aiohttp import FormData
from aiohttp.test_utils import TestClient, TestServer
from PIL import Image

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from server.api import WEB_FILES, create_app


KEY = "integration-test-key-not-a-real-device-key"
AUTH = {"Authorization": f"Bearer {KEY}"}
NOTE = "喜欢发梢的留白，配色也好看。"
TAGS = {"内容": ["猫耳", "发饰"], "色温": "暖调", "依据": "暖棕色勾线。"}
FLAGS = ["小图，复核线条与纹理"]


def picture(fmt="PNG", color="coral", size=(240, 200)):
    with io.BytesIO() as stream:
        Image.new("RGB", size, color).save(stream, format=fmt)
        return stream.getvalue()


PNG = picture()


class ApiTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        tmp = tempfile.TemporaryDirectory(dir=HERE)
        self.addCleanup(tmp.cleanup)
        self.data = Path(tmp.name)
        self.item_id = str(uuid.uuid4())
        self.calls = []
        self.fail_once = False
        self.allow_result = threading.Event()
        self.allow_result.set()
        self.client = await self.start_client()

    async def start_client(self):
        app = create_app(data_dir=self.data, access_key=KEY, analyze=self.analyze)
        client = TestClient(TestServer(app, host="127.0.0.1"))
        self.addAsyncCleanup(client.close)
        self.addCleanup(self.allow_result.set)
        await client.start_server()
        return client

    def analyze(self, path):
        with Image.open(path) as image:
            image.load()
            self.calls.append(image.size)
        if not self.allow_result.wait(timeout=5):
            raise TimeoutError("The upload handler blocked while waiting for analysis.")
        if self.fail_once:
            self.fail_once = False
            raise RuntimeError("Simulated model failure")
        return TAGS.copy(), FLAGS.copy()

    async def upload(self, note=NOTE, image=PNG, item_id=None, headers=AUTH,
                     filename="art.png", mime="image/png", expect=(200, 202)):
        form = FormData()
        form.add_field("id", self.item_id if item_id is None else item_id)
        form.add_field("note", note)
        form.add_field("image", io.BytesIO(image), filename=filename, content_type=mime)
        async with self.client.post("/api/items", data=form, headers=headers) as response:
            self.assertIn(response.status, expect, await response.text())
            if response.status not in (200, 202):
                return
            obj = await response.json()
            self.assertEqual(obj["id"], self.item_id if item_id is None else item_id)
            self.assertIn(obj["status"], ("queued", "running", "done", "error"))
            return obj

    async def get(self, path):
        async with self.client.get(path, headers=AUTH) as response:
            self.assertEqual(response.status, 200)
            return await response.json()

    async def collection(self):
        return (await self.get("/api/items?limit=30"))["items"]

    async def completed(self, item_id=None, expected="done"):
        async with asyncio.timeout(8):
            while True:
                row = await self.get("/api/items/" + (item_id or self.item_id))
                if row["status"] in ("done", "error"):
                    self.assertEqual(row["status"], expected, row)
                    return row
                self.assertIn(row["status"], ("queued", "running"))
                await asyncio.sleep(0.03)

    async def test_health_public_but_collection_upload_and_assets_are_private(self):
        async with self.client.get("/api/health") as response:
            self.assertEqual(response.status, 200)
            self.assertIs((await response.json())["ok"], True)
        await self.upload(headers={}, expect=(401, 403))
        self.assertEqual(await self.collection(), [])
        await self.upload()
        await self.completed()
        prefix = "/api/items/" + self.item_id
        for path in ("/api/items", prefix, prefix+"/image", prefix+"/thumb"):
            for headers in ({}, {"Authorization": "Bearer wrong-device"}):
                async with self.client.get(path, headers=headers) as response:
                    self.assertIn(response.status, (401, 403), path)

    async def test_public_shell_matches_web_files_and_excludes_private_files(self):
        for path, mime in WEB_FILES.items():
            async with self.client.get("/" + path) as response:
                self.assertEqual(response.status, 200, path)
                self.assertEqual(response.content_type, mime)
                self.assertEqual(await response.read(), (HERE.parent / "web" / path).read_bytes())
        async with self.client.get("/") as response:
            self.assertEqual(await response.read(), (HERE.parent / "web/index.html").read_bytes())
        for path in ("/data/device.key", "/Pair-Tag-it.html", "/server/pair-template.html", "/.env"):
            async with self.client.get(path) as response:
                self.assertEqual(response.status, 404, path)

    async def test_inbox_only_queues_until_the_worker_is_enabled(self):
        await self.client.close()
        app = create_app(self.data, KEY, None)
        async with TestClient(TestServer(app, host="127.0.0.1")) as client:
            self.client = client
            self.assertEqual((await self.upload())["status"], "queued")
            self.assertEqual((await self.collection())[0]["status"], "queued")
            self.assertEqual(self.calls, [])
        self.client = await self.start_client()
        self.assertEqual((await self.completed())["tags"], TAGS)
        self.assertEqual(len(self.calls), 1)

    async def test_completed_record_images_and_restart(self):
        await self.upload()
        row = await self.completed()
        self.assertEqual(row["note"], NOTE)
        self.assertEqual(row["tags"], TAGS)
        self.assertEqual(row["flags"], FLAGS)
        self.assertFalse(row["error"])
        self.assertEqual([row["width"], row["height"]], [240, 200])
        self.assertIsNotNone(datetime.fromisoformat(row["created_at"]).tzinfo)
        await self.client.close()
        self.client = await self.start_client()
        self.assertEqual(await self.completed(), row)
        self.assertEqual([r["id"] for r in await self.collection()], [self.item_id])
        for endpoint in ("image", "thumb"):
            async with self.client.get(f"/api/items/{self.item_id}/{endpoint}", headers=AUTH) as response:
                self.assertEqual(response.status, 200)
                self.assertTrue(response.content_type.startswith("image/"))
                with Image.open(io.BytesIO(await response.read())) as image:
                    image.load()
                    if endpoint == "image":
                        self.assertEqual(image.size, (240, 200))
        await self.upload()
        self.assertEqual(await self.completed(), row)
        self.assertEqual(len(self.calls), 1)

    async def test_repeated_offline_delivery_preserves_one_record_and_one_analysis(self):
        self.allow_result.clear()
        try:
            await asyncio.gather(*(self.upload() for _ in range(3)))
            self.assertEqual(len(await self.collection()), 1)
        finally:
            self.allow_result.set()
        row = await self.completed()
        await self.upload(filename="renamed.png")
        await self.upload(note="另一条笔记", expect=(409,))
        await self.upload(image=picture(color="blue"), expect=(409,))
        self.assertEqual(await self.completed(), row)
        self.assertEqual(len(await self.collection()), 1)
        self.assertEqual(len(self.calls), 1)

    async def test_failed_analysis_can_be_retried_manually(self):
        self.fail_once = True
        await self.upload()
        failed = await self.completed(expected="error")
        self.assertTrue(failed["error"])
        self.assertEqual(failed["note"], NOTE)
        await self.upload()
        row = await self.completed()
        self.assertEqual(row["tags"], TAGS)
        self.assertFalse(row["error"])
        self.assertEqual(len(await self.collection()), 1)
        self.assertEqual(len(self.calls), 2)

    async def test_bad_input_not_added_or_analyzed(self):
        await self.upload(item_id="invalid", expect=(400, 422))
        await self.upload(note="画" * 2001, expect=(400, 413, 422))
        await self.upload(image=b"no picture", expect=(400, 415, 422))
        self.assertEqual(await self.collection(), [])
        self.assertFalse(self.calls)

    async def test_valid_but_oversized_bmp_is_rejected_before_analysis(self):
        image = picture("BMP", size=(2400, 2400))
        self.assertGreater(len(image), 16 * 1024 * 1024)
        await self.upload(image=image, filename="large.bmp", mime="image/bmp", expect=(413,))
        self.assertEqual(await self.collection(), [])
        self.assertFalse(self.calls)

    async def test_identical_picture_can_have_distinct_notes(self):
        await self.upload()
        await self.completed()
        another_id = str(uuid.uuid4())
        await self.upload("只参考发色", item_id=another_id)
        self.assertEqual((await self.completed(another_id))["note"], "只参考发色")
        self.assertEqual((await self.completed())["note"], NOTE)
        self.assertEqual(len(await self.collection()), 2)

    async def test_supported_image_types_and_unicode_notes(self):
        for fmt, mime in (("JPEG", "image/jpeg"), ("WEBP", "image/webp"), ("BMP", "image/bmp")):
            with self.subTest(fmt=fmt):
                ident = str(uuid.uuid4())
                note = "画" * 2000 if fmt == "JPEG" else ""
                await self.upload(note, picture(fmt), ident, filename=f"作品.{fmt.lower()}", mime=mime)
                self.assertEqual((await self.completed(ident))["note"], note)


if __name__ == "__main__":
    unittest.main()
