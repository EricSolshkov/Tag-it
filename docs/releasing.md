# 个人开发版与 CI 产物

[工作流](../.github/workflows/ci.yml)仅上传 GitHub Actions 产物，仓库权限为只读。推送标签不会触发构建或创建 GitHub Release。使用开发版时需自行下载安装，当前没有接入手机检查更新或服务端分发。

| 触发条件 | Android 构建 | 产物 |
| --- | --- | --- |
| 推送 `main`，或手动选择 `main` | 使用 `android-personal` 环境签名，验证应用身份和版本 | `apk` |
| Pull Request，或手动选择其他分支或标签 | 一次性测试密钥，不使用签名环境 | `apk-test` |

每次运行还会独立测试服务端和网页，生成 `server` 与 `web` 两个 ZIP 产物。服务端包已包含配套网页。测试使用隔离数据库、模拟的打标器、浏览器及 JVM 网络请求，不连接私人服务或手机。

## 下载与核对

1. 登录 GitHub，打开 [Actions](https://github.com/EricSolshkov/Tag-it/actions/workflows/ci.yml)，选取 `main` 上最新成功的构建。下载并解压 `apk`。公开仓库中具有读取权限的已登录用户也能下载未过期的产物。
2. 核对 `latest.json` 中的 `package`、`channel`、`versionCode`、`versionName` 和完整 `commit`。`file` 指向同目录的 `Tag-it.apk`，`sha256` 是 APK 文件摘要，`certificateSha256` 是签名证书摘要。
3. `SHA256SUMS` 列出 APK 和版本清单的 SHA-256。可在解压目录运行 `Get-FileHash Tag-it.apk,latest.json -Algorithm SHA256` 比对。使用 Android SDK 的 `apksigner verify --print-certs Tag-it.apk` 检查签名，确认签名证书与原安装包一致。
4. 只用版本号更高且证书匹配的 `app.tagit` 更新当前安装。`apk-test` 中的 `Tag-it-test.apk` 每次更换签名。卸载会丢失草稿，遇到签名冲突时先核对来源和旧版证书。

## 版本与签名

[更新包脚本](../android/tools/update.ps1)以工作流运行序号 N 生成 `versionCode = 1000 + N` 和 `versionName = <清单基础版本>-dev.N`。aapt2 仅在构建时覆盖版本，保留源码中的 [AndroidManifest.xml](../android/AndroidManifest.xml)。重新运行同一次构建沿用相同序号。需要更高版本号时应在 `main` 新建一次手动运行。将来迁移工作流或恢复正式发布时，确保新版本号高于已安装的个人开发版。

在仓库 **Settings → Environments** 下创建 `android-personal`，将部署规则限定为类型 `branch`、名称 `main`。在该环境设置以下 Secrets。

- `TAGIT_KEYSTORE_BASE64` 为原 PKCS#12 密钥库的单行 Base64，私钥别名为 `tag-it`。
- `TAGIT_KEYSTORE_PASSWORD` 为密钥库与私钥共用的口令。Windows 的 DPAPI 密文只能在原本机账户下使用。

工作流中的 `CertificateSha256` 是公开证书指纹。缺少密钥、证书指纹不符、签名无效或 APK 内版本不符时，任务失败并停止上传。不要在日志或产物中包含密钥、DPAPI 文件或令牌。合并到 `main` 前应检查工作流和签名脚本的改动。

## 本地验证

在仓库根目录使用 PowerShell，按[服务端说明](../server/README.md)安装依赖，再准备 Node.js 24、JDK 17 和 PATH 中的 Python。

```powershell
.\.venv\Scripts\python.exe -X utf8 -m unittest discover -s tests -v
node --test tests/web-*.test.cjs
python scripts/package.py server
python scripts/package.py web
.\android\build.ps1 -CI
```

两个 ZIP 输出到 `dist/`。Android 构建会覆盖 `android/Tag-it.apk`，保留旧安装包时请在独立副本中构建。详见 [Android 构建说明](../android/README.md)。
