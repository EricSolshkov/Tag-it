"""Tag-it Windows launcher. The pairing file and database are never web routes."""
from __future__ import annotations
import argparse
import asyncio
import html
import json
import logging
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import webbrowser
from urllib.request import build_opener, ProxyHandler

HERE = Path(__file__).resolve().parent
BASE = HERE.parent
sys.path[:0]=[str(BASE),str(BASE/"vendor"/"segno.whl")]
import segno
import psutil
from aiohttp import web
from server.api import create_app, load_analyzer, atomic_write

HOST = "127.0.0.1"
PORT = 8191
LOCAL = f"http://{HOST}:{PORT}"
DATA=BASE/"data"
PAIR=DATA/"Pair-Tag-it.html"
PID=DATA/"run.json"
STOP=DATA/"stop"
TOKEN="TAG-IT_CF_TUNNEL_TOKEN"
local=build_opener(ProxyHandler({}))


def device_key():
    path=DATA/"device.key"
    if not path.exists():
        with path.open("x",encoding="ascii") as f:
            f.write(secrets.token_urlsafe(24))
    key=path.read_text("ascii").strip()
    if not re.fullmatch("[a-zA-Z0-9_-]{32}",key):
        raise RuntimeError("data/device.key 格式不正确。请恢复备份后重启。")
    return key


def public_url():
    url = os.getenv("TAG_IT_PUBLIC_URL", "").strip().removesuffix("/")
    if url:
        from urllib.parse import urlsplit
        if not re.fullmatch(r"https://[a-zA-Z0-9.-]+(?::[0-9]+)?", url) or urlsplit(url).port == 0:
            raise ValueError("TAG_IT_PUBLIC_URL 必须是 HTTPS 根地址，例如 https://tag.example.com")
    return url


def pairing(key, origin):
    remote = origin + "/#key=" + key if origin else ""
    qr = segno.make_qr(remote, error="m").png_data_uri(scale=7) if origin else ""
    body = (HERE / "pair-template.html").read_text("utf-8")
    values = {"QR": qr, "LOCAL": LOCAL + "/#key=" + key, "REMOTE": origin,
              "PAIR_URL": remote, "KEY": key, "VISIBILITY": "" if origin else "hidden"}
    for k,v in values.items():
        body=body.replace("{{"+k+"}}",html.escape(v,quote=True))
    atomic_write(PAIR,body.encode("utf-8"))


def tunnel_token():
    value=os.environ.get(TOKEN,"")
    if not value and sys.platform=="win32":
        import winreg
        locations=[(winreg.HKEY_CURRENT_USER,r"Environment"),
                   (winreg.HKEY_LOCAL_MACHINE,r"SYSTEM\CurrentControlSet\Control\Session Manager\Environment")]
        for hive,subkey in locations:
            try:
                with winreg.OpenKey(hive,subkey) as env:
                    value=winreg.QueryValueEx(env,TOKEN)[0]
                if value:
                    break
            except OSError:
                continue
    return value.strip()


def service_running():
    try:
        return psutil.win_service_get("Cloudflared").status() in {"running","start_pending"}
    except (AttributeError,psutil.Error,OSError):
        return any(p.info.get("name","") == "cloudflared.exe" for p in psutil.process_iter(["name"]))


def start_tunnel(mode):
    if mode=="off":
        return None
    if mode=="auto" and service_running():
        print("检测到现有 Cloudflared 服务，沿用该服务，不重复启动。")
        return None
    exe=shutil.which("cloudflared") or r"C:\Program Files (x86)\cloudflared\cloudflared.exe"
    token=tunnel_token()
    if not Path(exe).is_file() or not token:
        print("未找到 cloudflared 或 TAG-IT_CF_TUNNEL_TOKEN，仅启动本机服务。")
        return None
    env={k:v for k,v in os.environ.items() if k not in (TOKEN,"TUNNEL_TOKEN_FILE")}
    env["TUNNEL_TOKEN"]=token
    # The token is passed only through the child environment, never an argument, URL or log.
    proc=subprocess.Popen([exe,"tunnel","--no-autoupdate","--metrics","127.0.0.1:20248","run"],
                          stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,
                          creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0),env=env)
    print("已启动独立的 Cloudflared 连接器，等待收到公开域名路由。")
    return proc


def active_instance():
    if not PID.is_file():
        return None
    try:
        meta=json.loads(PID.read_text("utf-8"))
        proc=psutil.Process(meta["pid"])
        if abs(proc.create_time()-meta["started"])<0.1:
            with local.open(LOCAL+"/api/health",timeout=2) as response:
                if json.load(response).get("service")=="Tag-it":
                    return meta
    except (OSError,psutil.Error,ValueError,KeyError):
        pass
    return None


def request_stop():
    meta=active_instance()
    if not meta:
        print("没有检测到正在运行的 Tag-it。")
        return
    atomic_write(STOP,str(meta["pid"]).encode("ascii"))
    try:
        psutil.Process(meta["pid"]).wait(timeout=12)
    except psutil.NoSuchProcess:
        pass
    except psutil.TimeoutExpired:
        print("已请求停止，正在收尾。若有尚未打标的记录，下次启动会继续。")
        return
    print("Tag-it 已停止。现有 ComfyUI 和 Windows 隧道服务保持不变。")


async def run(args):
    if active_instance():
        print("工作台已运行",LOCAL,"\n配对文件",PAIR)
        if not args.no_browser:
            webbrowser.open(PAIR.as_uri())
        return
    import socket
    sock=socket.socket(socket.AF_INET,socket.SOCK_STREAM)
    if hasattr(socket,"SO_EXCLUSIVEADDRUSE"):
        sock.setsockopt(socket.SOL_SOCKET,socket.SO_EXCLUSIVEADDRUSE,1)
    sock.bind((HOST,PORT))
    DATA.mkdir(exist_ok=True)
    key=device_key()
    origin = public_url()
    pairing(key, origin)
    analysis = None
    if args.inbox_only:
        print("仅收图模式。新图片和笔记会保存，待启用打标后继续处理。")
    else:
        analysis = load_analyzer(Path(os.getenv("TAG_IT_IMAGE_ROOT", BASE.parent / "Image")))
    runner=web.AppRunner(create_app(DATA,key,analysis),access_log=None,shutdown_timeout=4)
    await runner.setup()
    tunnel=None
    try:
        await web.SockSite(runner,sock).start()
        STOP.unlink(missing_ok=True)
        atomic_write(PID,json.dumps({"pid":os.getpid(),"started":psutil.Process().create_time()}).encode())
        print("\nTag-it   |   本机", LOCAL, "\n配对文件", PAIR)
        if origin:
            print("手机域名", origin)
            tunnel = start_tunnel(args.tunnel)
        print("关闭此窗口或运行 Stop-Tag-it.bat 可停止服务。", flush=True)
        if not args.no_browser:
            webbrowser.open(PAIR.as_uri())
        while True:
            if STOP.exists() and STOP.read_text("ascii").strip()==str(os.getpid()):
                break
            if tunnel and tunnel.poll() is not None:
                print("Cloudflared 连接器已退出，Tag-it 本机服务仍然可用。",flush=True)
                tunnel=None
            await asyncio.sleep(.4)
    finally:
        if tunnel and tunnel.poll() is None:
            tunnel.terminate()
            try:
                tunnel.wait(timeout=5)
            except subprocess.TimeoutExpired:
                tunnel.kill()
        await runner.cleanup()
        PID.unlink(missing_ok=True)
        STOP.unlink(missing_ok=True)


if __name__=="__main__":
    ap=argparse.ArgumentParser()
    ap.add_argument("--tunnel",choices=("auto","off","own"),default="auto")
    ap.add_argument("--inbox-only", action="store_true", help="Store uploads without starting the tagging worker")
    ap.add_argument("--no-browser",action="store_true")
    ap.add_argument("--stop",action="store_true")
    opts=ap.parse_args()
    logging.basicConfig(level=logging.WARNING)
    if opts.stop:
        request_stop()
    else:
        try:
            asyncio.run(run(opts))
        except KeyboardInterrupt:
            pass
