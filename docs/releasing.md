# CI/CD 与发布

[GitHub Actions 工作流](../.github/workflows/ci.yml)并行构建三端。Pull Request、推送 `main` 和 `workflow_dispatch` 只生成测试产物。手动选择标签运行也只做验证。三端均通过且触发事件为推送版本标签时，发布任务才有仓库写入权限。

| 任务 | 验证范围 | 产物 |
| --- | --- | --- |
| Server | Windows、Python 3.13，接口、收图队列、配对、静态路由、解压后启动器 | `Tag-it-server.zip`，含配套网页和服务端说明 |
| Web | Node.js 24，语法、草稿、重试、PWA 缓存、分享入口 | `Tag-it-web.zip`，根目录为网页文件 |
| Android APK | Windows、JDK 17，JVM 同步与配对、multipart、打包和 v2/v3 签名 | 测试包 `Tag-it-test.apk` 或正式包 `Tag-it.apk` |

CI 不连接私人服务、模型或手机。网页测试使用模拟浏览器环境。APK 测试使用 JVM 和打包工具，没有启动 Android 模拟器。测试包每次更换签名，请勿用它覆盖装有草稿的正式版本。

## 本地验证

在仓库根目录使用 PowerShell，先按[服务端说明](../server/README.md)安装依赖，再准备 Node.js 24、JDK 17 和 PATH 中的 Python。

```powershell
.\.venv\Scripts\python.exe -X utf8 -m unittest discover -s tests -v
node --test tests/web-*.test.cjs
python scripts/package.py server
python scripts/package.py web
.\android\build.ps1 -CI
```

两个 ZIP 输出到 `dist/`。打包脚本只读取列出的文件，会根据网页内容更新离线缓存版本。Android 脚本写入 `android/Tag-it.apk`，会覆盖该路径下的旧包。需要保留旧包时先另存。

## 正式发布

1. 在仓库的 **Settings → Secrets and variables → Actions** 添加 `TAGIT_KEYSTORE_BASE64` 和 `TAGIT_KEYSTORE_PASSWORD`。两者分别是 PKCS#12 密钥库的单行 Base64 和口令，私钥别名为 `tag-it`。已有用户需要覆盖安装时，必须沿用原签名。详见 [Android 签名说明](../android/README.md)。不要提交密钥库、令牌或 DPAPI 文件。
2. 更新 [AndroidManifest.xml](../android/AndroidManifest.xml) 中的 `versionName` 并递增 `versionCode`。合并到 `main` 后确认 CI 成功。建议限制 `v*` 标签的创建和修改权限。
3. 从待发布的提交创建并推送与 `versionName` 对应的标签。例如版本 `0.1.2` 使用 `git tag -a v0.1.2 -m "Tag-it 0.1.2"` 和 `git push origin v0.1.2`。
4. 检查 [Releases](https://github.com/EricSolshkov/Tag-it/releases) 中的三个正式包和 `SHA256SUMS`。可用 `Get-FileHash -Algorithm SHA256 .\Tag-it.apk` 比对 APK 摘要。

标签不匹配、缺少签名材料或任一验证失败都会阻止正式发布。流水线交付到 GitHub Releases，用户自行选择升级时间。它不会连接或重启个人电脑上的服务，也不会更改隧道配置。
