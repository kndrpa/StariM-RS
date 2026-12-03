# 发行文件

构建产物按 `releases/<版本>/` 保存。GitHub 仓库提供源码、构建配置、文档和许可证，GitHub Releases 提供以下三个附件。

| 文件 | 用途 |
| --- | --- |
| `StariM-RS-<版本>.apk` | 正式签名的 Android ARM64 安装包 |
| `StariM-RS-<版本>-source.zip` | 与发行提交对应的源码、构建脚本和许可 |
| `SHA256SUMS.txt` | 上述 APK 和源码包的 SHA-256 校验值 |

构建目录也保存 `manifest.json`、图标和模拟器工具，供本地核对和测试。

StariM RS 2.0 正式版的发行版本为 **2.0.1**，对应标签 `v2.0.1`。

## 构建发行文件

在 `release.properties` 更新版本号和 `versionCode`，同步 `Cargo.toml` 的工作区版本与 `Cargo.lock`，更新 [README](../README.md) 和 [更新日志](../docs/CHANGELOG.md)，再提交对应源码。创建与实际版本一致的标签，传给构建脚本。

```powershell
$releaseInfo = ConvertFrom-StringData (Get-Content release.properties -Raw)
$releaseTag = 'v' + $releaseInfo.versionName
git tag -a $releaseTag -m "StariM RS $($releaseInfo.versionName)"
./scripts/build.ps1 -Tag $releaseTag
```

验证本地构建时运行 `./scripts/build.ps1 -VerifyOnly`。未签名 APK 位于 `android/app/build/outputs/apk/release/app-release-unsigned.apk`。[构建环境](../docs/DEVELOPMENT.md#构建与验证)

## 准备附件与发布

构建脚本会为安装包和源码包生成 `SHA256SUMS.txt`。发布前核对标签、Git 提交、APK 版本以及附件校验值。2.0 正式版的发布说明正文包含升级方式、相对 RC1 的变化和完整的 2.0 更新内容。[2.0 更新日志](../docs/CHANGELOG.md)

1. 推送发行提交和对应 Git 标签。标签须指向与源码 ZIP 一致的提交。
2. 进入仓库的 **Releases**，点击 **Draft a new release**，选择该版本的标签。
3. 上传表中列出的三个附件。RC、预览或公测选 **Set as a pre-release**。2.0 正式版使用标题「StariM RS 2.0 正式版」，发布时设为 **Latest**。

## 签名与校验

2.0 正式版使用项目专用证书与 APK 签名方案 v3。APK 内含从 RC1 到正式版的签名沿袭，供 Android 覆盖安装时验证。后续正式版沿用正式证书和签名沿袭。发布说明中的证书 SHA-256 以 `release.properties` 为准。

在附件目录运行以下命令，输出应与 `SHA256SUMS.txt` 中对应文件的值一致。

```powershell
Get-FileHash -Algorithm SHA256 -Path *.apk, *-source.zip
```

有 Android SDK Build Tools 时，可用 `apksigner verify --print-certs <APK文件路径>` 查看签名证书 SHA-256。签名构建可通过 `STARI_SIGNING_KEYSTORE`、`STARI_SIGNING_LINEAGE` 和 `STARI_SIGNING_PASSWORD` 配置本地签名材料。
