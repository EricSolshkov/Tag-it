# Tag-it · 收下一张喜欢的图

[![CI/CD](https://github.com/EricSolshkov/Tag-it/actions/workflows/ci.yml/badge.svg)](https://github.com/EricSolshkov/Tag-it/actions/workflows/ci.yml)
[![License MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](LICENSE)

在手机或网页上保存一张参考图，记下喜欢的细节，再手动上传到自己的电脑。原图、笔记和机器初标分开保存。接入本地 ComfyUI 和 Qwen3-VL 后可以按画面内容自动打标，笔记不会进入模型提示词。

**只有点上传才会发送。** 网络恢复时不会自动重发，丢失回执后可按原编号查询。同一张图可以记下不同感想。

## 从本机开始

使用 Windows 和 Python 3.13。在仓库根目录打开 PowerShell，创建独立环境并启动仅收图模式。

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r server/requirements.txt
.\Start-Tag-it.bat --inbox-only --tunnel off
```

1. 在自动打开的私人配对页点「打开 Tag-it」，以后可直接访问 [本机网页](http://127.0.0.1:8191/)。
2. 选图，在「喜欢哪里」写下感想，点「上传并打标」。仅收图模式会保存原图和笔记，状态保持「排队中」。接入打标环境后，重启服务会继续处理。
3. 在「已上传」查看最近 30 条记录。用完后双击 `Stop-Tag-it.bat`。

[服务端部署说明](server/README.md)介绍如何接入本地打标、配置 HTTPS 远程配对、备份与升级。已有完整打标环境时，可以直接双击 `Start-Tag-it.bat`。

## 网页与 Android

- **网页**支持离线草稿。在自己的 HTTPS 站点完成首次加载后，可安装到主屏幕。通过其他应用分享图片到网页需要浏览器支持系统分享入口。
- **Android 8.0+** 可从 [Actions](https://github.com/EricSolshkov/Tag-it/actions/workflows/ci.yml) 中成功的 `main` 构建下载 `apk` 产物，也可以[自行构建](android/README.md)。粘贴完整配对链接后，在应用内选图，或从其他应用分享一张图片。
- **上传限制**为单张 JPG、PNG、WebP 或 BMP，最多 16 MiB、3600 万像素，长边不超过 20000 像素，笔记不超过 2000 字。Android 会尝试转换部分其他格式或超限图片。动图只分析第一帧。

原图可能包含 EXIF。网页草稿依赖 IndexedDB，清除站点数据或设备回收存储可能丢失草稿。Android 卸载后会清除本机记录。客户端删除不会移除电脑中的原图。**不要分享 `data/`、配对页、二维码或连接密钥。**

## 开发与发布

| 目录 | 用途 |
| --- | --- |
| [server/](server/) | aiohttp 服务、SQLite 队列、配对页模板和启动器 |
| [web/](web/) | 原生 JavaScript、离线缓存和分享入口 |
| [android/](android/) | Java 客户端、构建与签名工具 |
| [tests/](tests/) | 服务端接口、打包、网页状态与 PWA 测试 |
| [scripts/](scripts/) | 生成服务端和网页 ZIP |
| [.github/workflows/](.github/workflows/) | 三端验证与个人更新包 |

推送 `main` 或在 `main` 手动运行工作流时，CI 生成固定签名的开发版 APK、版本清单和 SHA-256 校验文件。PR 使用临时签名。所有产物只存放在 Actions 中，当前不创建 GitHub Release。详见 [CI 与签名配置](docs/releasing.md)。

## 许可

本项目使用 [MIT + NO CLAUDE License 1.0](LICENSE)（`LicenseRef-MITNC-1.0`）。[上游说明](https://github.com/the-shop/mitnc)将其归类为源码可用许可，其中包含对指定主体的使用限制。第三方依赖和模型保留各自的许可。
