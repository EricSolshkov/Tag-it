# 运行 Tag-it 服务端

以下命令均在含 `Start-Tag-it.bat` 的根目录运行。可用仓库源码或解压后的 `Tag-it-server.zip`。服务端包已包含配套网页，Python 环境、模型、个人收藏和隧道配置需留在本机。

## 安装与启动

在 Windows 上使用 Python 3.13 和 PowerShell。

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r server/requirements.txt
.\Start-Tag-it.bat --inbox-only --tunnel off
```

启动器监听 `127.0.0.1:8191`。首次启动会在 `data/` 生成连接密钥和 `Pair-Tag-it.html`。用资源管理器打开这份私人文件，点击「打开 Tag-it」。使用 `--no-browser` 可禁止自动打开。再次运行启动器会重开配对页，切换模式或修改配置后应先用 `Stop-Tag-it.bat` 关闭原实例。

仅收图模式保留待处理队列。打标完成前，客户端会显示排队或待查询，已收图的记录无需重新上传。

## 接入本地打标

完整打标依赖独立的 Image 工作区。默认查找与 Tag-it 同级的 `Image` 目录，也可以设置 `TAG_IT_IMAGE_ROOT`。运行环境需提供以下内容。

- `art_tags/tag.py` 和配套词表，包含 `MODEL`、`PROMPT`、`VOCAB`、`picture`、`tag_picture`、`normalize` 及 `krea` 接口。
- `tools/krea.py` 与其依赖的 ComfyUI 安装和工作流。启动器按需调用已有适配器的 `ready()` 与 `start()`。
- `models/text_encoders/` 下与 `tag.MODEL` 同名的 Qwen3-VL 模型文件。

这些外部脚本、模型和 ComfyUI 环境不随仓库分发。只加载自己信任的工作区。使用适配器时需选择能运行该工作区的 Python，安装 `server/requirements.txt` 中的依赖。原有离线环境仍可从 `vendor/segno.whl` 加载 Segno。

用环境变量覆盖默认配置，或在根目录创建被 Git 忽略的 `Tag-it.local.bat`。下面的路径和域名仅供示例，请按需设置。

```bat
@set "TAG_IT_PYTHON=C:\ComfyUI\python_embeded\python.exe"
@set "TAG_IT_IMAGE_ROOT=C:\Pipelines\Image"
@set "TAG_IT_PUBLIC_URL=https://tag.example.com"
```

`TAG_IT_PYTHON` 未设置时优先使用 `.venv\Scripts\python.exe`，其次使用 PATH 中的 `python`。准备好打标环境后运行 `Start-Tag-it.bat`，省略 `--inbox-only`。已有队列会自动继续。单项分析失败时可在客户端手动重试。

## 远程配对

1. 配置自己的 HTTPS 域名，把站点根路径转发到 `http://127.0.0.1:8191`。保留 `/api/` 和 `/share-target` 路径及授权请求头。仅代理这一个服务，切勿将工作目录直接设为公开静态目录。
2. 设置 `TAG_IT_PUBLIC_URL` 为该 HTTPS 根地址并重启。默认不提供手机配对链接。配置后可在私人配对页扫描二维码，或复制完整配对链接到 Android。设备密钥与隧道令牌用途不同。
3. 用 `Check-Tag-it.bat` 检查本机和已配置域名的健康页。此检查不发送图片和连接密钥。

设置公开地址后，启动器默认沿用已运行的 Windows Cloudflared 服务。若没有运行中的服务，且已安装 cloudflared，可通过用户或进程环境变量 `TAG-IT_CF_TUNNEL_TOKEN` 提供隧道令牌。`--tunnel own` 启动独立连接器，`--tunnel off` 禁止新建连接器。既有隧道和反向代理仍会继续转发，应在代理侧另行关闭。停服脚本仅停止 Tag-it 和它自行启动的连接器。

## 备份与升级

- 先停服务，再备份整个 `data/`。`images/` 保存原图和缩略图，`tag-it.sqlite3` 保存笔记、队列和标签。升级时保留 `data/` 和 `Tag-it.local.bat`，用新版本覆盖程序文件，更新依赖后重启。
- 只有网页需要升级时，可将 `Tag-it-web.zip` 解压到 `web/`。网页从站点根路径加载，并通过同源 API 通信。更新后重开网页以加载新缓存。
- 所有配对设备共用一个密钥。密钥泄露时停服务，将 `data/device.key` 和 `data/Pair-Tag-it.html` 移出工作目录，重启后重新配对。妥善保管包含旧密钥的备份。
