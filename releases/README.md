# 发行文件

安装包从本仓库的 [GitHub Releases](https://github.com/kndrpa/StariM-RS/releases) 下载。每个版本提供以下三个附件。

| 文件 | 用途 |
| --- | --- |
| `StariM-RS-<版本>.apk` | 正式签名的 Android ARM64 安装包 |
| `StariM-RS-<版本>-source.zip` | 与发行提交对应的源码、构建脚本和许可 |
| `SHA256SUMS.txt` | 上述 APK 和源码包的 SHA-256 校验值 |

当前发行版本为 **2.1.1**，对应标签 `v2.1.1`。

## 签名与校验

本项目从 2.0 正式版起使用专用证书与 APK 签名方案 v3，并延续 RC1 的签名沿袭。2.0 系列和 2.1 可覆盖升级到 2.1.1 并保留设置。证书 SHA-256 记录在 [release.properties](../release.properties)。

正式版签名私钥由本项目保管。用户可以对照公开的签名证书 SHA-256，辨别本项目发布的安装包。2.0 正式版起使用以下指纹。

```text
b28ad882c757567e977d7e17035bb9789d6d7f0a46f2dd47cb90d8b911a92ba8
```

<details>
<summary>查看文件校验与证书信息</summary>

使用 Android SDK Build Tools 中的以下命令验证 APK 签名，并查看证书指纹。输出中的 `Signer #1 certificate SHA-256 digest` 应与上方一致。RC1 的旧证书指纹保存在 `release.properties` 的 `previousSigningCertificateSha256` 中。

```text
apksigner verify --print-certs <APK文件路径>
```

需要检查下载文件是否完整时，可以在附件目录运行以下命令，并与 `SHA256SUMS.txt` 对照。

```powershell
Get-FileHash -Algorithm SHA256 -Path *.apk, *-source.zip
```

</details>

## 从源码构建

运行 `./scripts/build.ps1 -VerifyOnly` 完成构建与校验，生成的未签名 APK 位于 `android/app/build/outputs/apk/release/app-release-unsigned.apk`。GitHub Actions 也使用该命令。

[构建环境与发行流程](../docs/DEVELOPMENT.md#构建与验证)
