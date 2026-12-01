# 发行文件

本地构建按 `releases/<版本>/` 保存。GitHub 仓库保存源码、构建配置、必要文档和许可证，GitHub Releases 提供以下三个附件。

| 文件 | 用途 |
| --- | --- |
| `StariM-RS-<版本>.apk` | arm64 安装包 |
| `StariM-RS-<版本>-source.zip` | 对应源码和构建脚本 |
| `SHA256SUMS.txt` | 上述 APK 和源码包的 SHA-256 校验值 |

本地生成的 `manifest.json`、图标和模拟器脚本保存在构建目录，供核对构建或本地测试使用。

当前候选版为 **2.0.0-rc.1（RC1）**，对应标签为 `v2.0.0-rc.1`。实际发布时标记为预发布，欢迎试用和反馈，后续根据反馈推出正式版。

## 构建发行文件

在 `release.properties` 更新版本号和 `versionCode`，同步 `Cargo.toml` 的工作区版本与 `Cargo.lock`，更新 [README](../README.md) 和 [更新日志](../docs/CHANGELOG.md)，再提交对应源码。创建与实际版本一致的标签，传给构建脚本。

```powershell
$releaseInfo = ConvertFrom-StringData (Get-Content release.properties -Raw)
$releaseTag = 'v' + $releaseInfo.versionName
git tag $releaseTag
./scripts/build.ps1 -Tag $releaseTag
```

本地试用可以直接运行 `./scripts/build.ps1`。本地源码包包含当时的工作区内容，`manifest.json` 记录是否含未提交改动。[构建环境](../docs/DEVELOPMENT.md#构建与验证)

## 准备附件与发布

从版本目录取出 APK 和对应源码包，按实际上传的两个文件生成 `SHA256SUMS.txt`。发布说明使用 [2.0 RC1 更新日志](../docs/CHANGELOG.md)，并核对正文与安装包版本一致。

发布说明保留醒目的升级提醒：**2.0 相比原版 1.x 改动巨大，与 1.x 不兼容，需要单独安装并重新配置。** 同包名的 2.0 测试版可按覆盖升级流程处理。

1. 推送发行提交和对应 Git 标签。
2. 进入仓库的 **Releases**，点击 **Draft a new release**，选择该版本的标签。
3. 上传表中列出的三个附件。RC、预览或公测版本勾选 **Set as a pre-release**，正式版按正式 Release 发布。

现有测试版本使用 debug 签名，RC1 沿用同一证书，支持已有同包名版本覆盖升级。决定更换签名前，请在发行说明里写明先导出备份，再卸载旧包并安装新包。
