"""Add dex and the project license without recompressing aapt2 resources."""
from pathlib import Path
import struct
import sys
import zipfile

apk = sys.argv[1]
license_path = Path(__file__).resolve().parents[2] / "LICENSE"
if len(sys.argv) == 3:
    with zipfile.ZipFile(apk, "a", compression=zipfile.ZIP_DEFLATED) as package:
        package.write(sys.argv[2], "classes.dex")
        package.write(license_path, "assets/LICENSE")
with zipfile.ZipFile(apk) as package, open(apk, "rb") as raw:
    assert package.testzip() is None
    assert package.read("classes.dex").startswith(b"dex\n")
    assert package.read("assets/LICENSE") == license_path.read_bytes()
    assert "AndroidManifest.xml" in package.namelist()
    for item in package.infolist():
        if item.filename == "resources.arsc":
            assert item.compress_type == zipfile.ZIP_STORED
        if item.compress_type == zipfile.ZIP_STORED:
            raw.seek(item.header_offset + 26)
            filename, extra = struct.unpack("<HH", raw.read(4))
            assert (raw.tell() + filename + extra) % 4 == 0, item.filename
print("APK contents, license, ZIP CRC and alignment verified")
