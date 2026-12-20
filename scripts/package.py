"""Build distributable files from explicit source lists, never the working directory."""
import argparse
import hashlib
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
WEB = (
    "index.html", "app.js", "drafts.js", "style.css", "sw.js",
    "manifest.webmanifest", "icon-192.png", "icon-512.png",
)
SERVER = (
    "Start-Tag-it.bat", "Stop-Tag-it.bat", "Check-Tag-it.bat",
    "server/__init__.py", "server/api.py", "server/launch.py",
    "server/pair-template.html", "server/requirements.txt", "server/README.md",
)


def build(target, output):
    assets = {name: (ROOT / "web" / name).read_bytes() for name in WEB}
    # A changed worker installs a new cache even if only a CSS file changed.
    version = hashlib.sha256(b"".join(assets.values())).hexdigest()[:16].encode()
    marker = b"tag-it-shell-dev"
    if assets["sw.js"].count(marker) != 1:
        raise ValueError("Expected one cache version in web/sw.js")
    assets["sw.js"] = assets["sw.js"].replace(marker, b"tag-it-shell-" + version)

    files = {"LICENSE": (ROOT / "LICENSE").read_bytes()}
    if target == "server":
        files.update({name: (ROOT / name).read_bytes() for name in SERVER})
        files.update({"web/" + name: content for name, content in assets.items()})
    else:
        files.update(assets)

    output.mkdir(parents=True, exist_ok=True)
    path = output / f"Tag-it-{target}.zip"
    with ZipFile(path, "w") as archive:
        for name, content in files.items():
            info = ZipInfo(name)
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info, content, compress_type=ZIP_DEFLATED)
    with ZipFile(path) as archive:
        if archive.testzip() is not None:
            raise ValueError(f"Corrupt package: {path}")
    return path


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=["server", "web"])
    args = parser.parse_args()
    print(build(args.target, ROOT / "dist"))
