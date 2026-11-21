# 发行文件

本地构建按 `releases/<版本>/` 保存。安装包通过 GitHub Releases 分发，Git 只收录源码和发行说明。

| 文件 | 用途 |
| --- | --- |
| `StariM-RS-<版本>.apk` | arm64 安装包 |
| `StariM-RS-<版本>-source.zip` | 对应源码和构建脚本 |
| `StariM-RS-icon.png` | 应用图标，512 × 512 PNG |
| `SHA256SUMS.txt`、`manifest.json` | 文件校验值和构建信息 |

## 首次推送到 GitHub

打开 [GitHub 新建仓库](https://github.com/new)，选择要发布到的个人账号或组织，仓库名可用 `StariM-RS`，可见性选 **Public**。保持 README、`.gitignore` 和许可证的初始化选项关闭，本地仓库已经包含这三个文件。

创建后，在项目根目录运行下面的命令。把第一行的地址换成仓库页面提供的 HTTPS 地址。

```powershell
git remote add origin https://github.com/你的账号/StariM-RS.git
git push -u origin main
git push origin v1.0.0
```

## 创建 Release

1. 首次发布可直接使用准备好的 `releases/1.0.0/`。后续版本按[开发者文档](../docs/DEVELOPMENT.md#构建与验证)构建并校验产物，提交源码并推送对应标签。
2. 进入仓库的 **Releases**，点击 **Draft a new release**。首次发布选择已推送的 `v1.0.0` 标签，标题可用 `StariM RS v1.0.0 公测`。
3. 上传表中列出的五个文件。公测时勾选 **Set as a pre-release**，再点击 **Publish release**。

已有公测使用本地 debug 签名。后续公测继续用同一证书，已有用户才能覆盖升级。决定更换签名前，请在发行说明里写明先导出备份，再卸载旧包并安装新包。
