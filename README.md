<div align="center">

<img src="docs/app-icon.png" width="96" height="96" alt="StariM RS">

# StariM RS

**新一代性能功耗状态栏监视器**

`Android 13+` · `arm64-v8a` · `Root` · `GPL-3.0-only`

[下载安装包](https://github.com/kndrpa/StariM-RS/releases) · [更新日志](docs/CHANGELOG.md) · [问题反馈](https://github.com/kndrpa/StariM-RS/issues)

</div>

---

StariM RS 是一款 Android 性能功耗监视器。打开首页就能看实时硬件负载，也可以把应用帧率、CPU/GPU、网速、温度和功耗放到状态栏或悬浮窗，边玩游戏边看读数。横屏、竖屏可以分别排版，从显示顺序、分行、整体大小到单项文字、颜色和偏移都能调整。

2.0 用 Rust 重写了采样和配置后端，基于 KernelSU Style UI Kit 提供 Miuix 和 Material 3 两套界面。想对照游戏帧率、排查功耗或看监视条是否挂载，可以在诊断页查看数据来源、记录现场和导出日志。

> [!IMPORTANT]
> **2.x 使用独立包名 `com.stari.monitor.rs`。** 原版 1.x 用户需要单独安装并重新配置。已安装 2.0 系列（含 RC1）或 2.1 的用户可覆盖升级到 2.1.1 并保留设置。[安装与升级](#安装与升级)

[界面预览](#界面预览) · [功能概览](#功能概览) · [安装与升级](#安装与升级) · [帧率与数据源](#帧率与数据源) · [诊断与反馈](#诊断与反馈) · [常见问题](#常见问题) · [构建](#从源码构建)

## 界面预览

以下是 StariM RS 2.0 正式版的真机截图，点击可看大图。

### Miuix

<p align="center">
  <a href="docs/screenshots/miuix-home.jpg"><img src="docs/screenshots/miuix-home.jpg" width="31%" alt="Miuix 首页监视器与液态玻璃底栏"></a>
  <a href="docs/screenshots/miuix-status-bar-items.jpg"><img src="docs/screenshots/miuix-status-bar-items.jpg" width="31%" alt="Miuix 状态栏显示项目"></a>
  <a href="docs/screenshots/miuix-status-bar-layout.jpg"><img src="docs/screenshots/miuix-status-bar-layout.jpg" width="31%" alt="Miuix 监视条整体缩放与安全区设置"></a>
</p>
<p align="center">
  <a href="docs/screenshots/miuix-settings.jpg"><img src="docs/screenshots/miuix-settings.jpg" width="31%" alt="Miuix 监视器设置与防烧屏微移"></a>
  <a href="docs/screenshots/miuix-status-bar-rows.jpg"><img src="docs/screenshots/miuix-status-bar-rows.jpg" width="31%" alt="Miuix 监视条分行布局"></a>
  <a href="docs/screenshots/miuix-diagnostics.jpg"><img src="docs/screenshots/miuix-diagnostics.jpg" width="31%" alt="Miuix 诊断记录、日志导出与运行状态"></a>
</p>

### Material 3

<p align="center">
  <a href="docs/screenshots/material3-home.jpg"><img src="docs/screenshots/material3-home.jpg" width="31%" alt="Material 3 首页实时读数"></a>
  <a href="docs/screenshots/material3-status-bar-items.jpg"><img src="docs/screenshots/material3-status-bar-items.jpg" width="31%" alt="Material 3 状态栏显示项目"></a>
  <a href="docs/screenshots/material3-status-bar-layout.jpg"><img src="docs/screenshots/material3-status-bar-layout.jpg" width="31%" alt="Material 3 显示位置、整体缩放与安全区设置"></a>
</p>
<p align="center">
  <a href="docs/screenshots/material3-settings.jpg"><img src="docs/screenshots/material3-settings.jpg" width="31%" alt="Material 3 监视器设置与防烧屏微移"></a>
  <a href="docs/screenshots/material3-theme-settings.jpg"><img src="docs/screenshots/material3-theme-settings.jpg" width="31%" alt="Material 3 主题配色设置"></a>
  <a href="docs/screenshots/material3-data-sources.jpg"><img src="docs/screenshots/material3-data-sources.jpg" width="31%" alt="Material 3 数据来源与电池校准"></a>
</p>

[更多实机截图](docs/screenshots/README.md)

## 功能概览

首页和监视条共用采样数据。刷新周期可统一设置，也可按项目调节，范围为 `250–60000 ms`。

| 类别 | 项目 |
| --- | --- |
| 处理器与显卡 | CPU 各核负载、最小/最大频率、柱状图；GPU 占用、频率、柱状图 |
| 帧率与内存 | 前台应用 FPS、可用内存、Swap |
| 网络与温度 | 上传/下载网速、CPU 温度、电池温度 |
| 电源与时间 | 电池电量、电压、电流、功耗（可调倍率）、时间、日期 |

**监视条排版**
- 横竖屏各有普通和通知中心布局。通知中心可以跟随普通布局、单独排版或隐藏监视条，布局也可以互相复制。
- 在「状态栏」页拖动六点手柄排序，点齿轮调整单项的标签、字号、偏移、单位、格式和柱状图配色。「布局设置」可选状态栏或悬浮窗，并调整每行项目数、间距、左右安全区和整体缩放。
- 指标可以自由移动到屏幕指定位置，并单独设置底板。文字与图标标签可以同时显示，图标可选内置样式，也可导入图片后裁剪。
- 「显示样式」可按场景开启监视器底板，调节尺寸、配色和圆角，也可单独调节文字阴影强度。
- 「缩放细调」可以分别调整文字、图形和间距。「重置细调」将当前场景的这三项恢复为 100%，保留整体缩放。每行还可以单独选对齐方式。
- CPU 频率可显示范围、仅最高或仅最低。CPU 和 GPU 都能关掉频率括号并选择 MHz、GHz 或自动。时间可自定义格式并预览。
- 深色和浅色下可以分别选字色，也可以跟随系统。按需开启息屏显示，或在「设置 → 监视器」开启「监视条微移防烧屏」，每 30 秒横向移动 1 像素，左右往返。
- 支持「仅充电时显示」：充电时自动多出一条数据，或者直接临时顶替掉某个常驻项（比如平时看内存，插上电源变成电流，拔掉恢复）。
- 温度、功耗、电量、帧率等指标可按数值范围变色，例如低电量红色或高温橙色。[监视条自定义说明](docs/DISPLAY.md)

**界面与备份**
- Miuix 和 Material 3 两套风格可选，支持 Monet 取色、自定义强调色、纯黑背景、手势切页和界面缩放。Miuix 带贴底、纯色悬浮和液态玻璃三种底栏；Material 3 宽屏切侧栏。
- 外观、首页卡片和监视器配置可以按组导出成 JSON 备份，也能单独恢复默认。
- 支持启动时自动检查，也可在「设置 → 关于」手动检查。发现 GitHub 上有更新的正式版或预发布版时，会弹窗显示更新说明。

## 安装与升级

安装包适用于 **Android 13+** 的 `arm64-v8a` 设备。安装一个 APK 即可，Root 管理器负责授权。

- **只看首页**时，授予 Root 权限后打开「主页监视器」。
- **使用状态栏、悬浮窗或「系统任务」帧率**时，还需支持 **libxposed API 102+** 的 Xposed 框架，作用域勾选「系统界面」。

> GPU、温度和部分帧率节点取决于具体芯片和内核有没有开放接口，装好后在诊断页就能看到实际支持情况。

### 首次安装

1. 下载对应版本的 `StariM-RS-<版本>.apk`。同页提供源码包和 `SHA256SUMS.txt`。[GitHub Releases](https://github.com/kndrpa/StariM-RS/releases)
2. 安装并打开 App，授予 Root 权限。只看首页时，在「设置」开启「主页监视器」即可。
3. 需要全局监视条，就去 Xposed 管理器里启用 **StariM RS**，作用域**只勾** `com.android.systemui`（系统界面），重启手机。
4. 进 App 打开「设置 → 开启监视器」，在「状态栏」页打开想看的项目，再去「普通 → 布局设置 → 全局显示位置」选状态栏或悬浮窗。

### 升级说明

- **从原版 1.x 换到 2.1.1** 时，先在 Xposed 管理器停用 1.x 模块，避免两条监视条同时显示。按首次安装步骤安装 2.1.1、重新授权和启用作用域，重启后重新配置。
- **从 2.0 系列或 2.1 升级到 2.1.1** 时，可覆盖安装并保留设置。正式版采用项目专用签名，并保留从 RC1 延续的签名沿袭。[签名与发行文件](releases/README.md#签名与校验)
- **覆盖升级或重装同版本后**，打开 App，等 Root 连接且框架就绪，监视器会自动重新加载。需要重启时，在首页或诊断页点「重启 SystemUI」并确认。

## 帧率与数据源

「设置 → 数据来源与校准」里可以切 GPU 来源（自动 / 联发科 / 高通）、帧率来源、电流上报单位和电池功耗倍率，GPU 读取差异见 [GPU 读取说明](docs/GPU.md)。

| 帧率来源 | 读的是什么 | 什么时候用 |
| --- | --- | --- |
| **自动** | 优先使用系统任务和单图层时间戳，再尝试匹配前台的 FPSGO 和多图层统计 | 日常和测游戏默认选这个 |
| **应用图层** | SurfaceFlinger 中当前应用图层的实际渲染帧率 | 看画面真实更新频率（静止画面读到 `0` 是正常的） |
| **系统任务** | 系统上报的前台任务帧率（需 SystemUI 接入） | 查看系统上报的整项前台任务帧率 |
| **联发科 FPSGO** | 联发科内核暴露的前台应用帧率节点 | 联发科设备且内核支持时可用 |
| **屏幕节奏** | 面板刷新节点，没有就读当前显示模式刷新率 | 看 LTPO 刷新率变化，**测游戏帧率别选这个** |

应用图层有有效样本且画面无新帧时可显示 `0 FPS`。`--` 表示当前没有可用读数，例如刚切应用正在等待新样本、数据源暂时不可用或 ROM 缺少接口。展开诊断页的「实时读数」，点开相应指标可查看具体来源、采样时间和状态。

## 诊断与反馈

在「设置 → 诊断信息」可以查看 Root、SystemUI 加载版本和监视条挂载状态。「实时读数」默认收起，展开后采集全部指标，点开任一项可查看来源和采样状态。

遇到卡顿时，先点「开始详细记录」，选择「日常性能」后复现问题，记录期间只统计正在进行的采集。回到诊断页点「标记问题」，保存日志即可。展开「采集性能」可以查看刷新前一分钟内各类查询的次数和耗时。

反馈帧率问题时，可先开启「开始帧率记录」（`10–600 秒`），再切进游戏或目标 App。结束后可从「帧率记录摘要」查看各应用、各实际来源的平均和峰值。其他读数或挂载问题可以用「开始详细记录」（`1–30 分钟`），复现后点「标记问题」，再保存或分享诊断 ZIP。

提交问题时附上 App 版本、复现步骤，以及相关截图、诊断摘要或 ZIP。诊断文件可能包含设备信息、前台包名和原始读数，公开前可先查看并去掉无关信息。Root 暂未连接时也可导出基础日志。[GitHub Issues](https://github.com/kndrpa/StariM-RS/issues) · [诊断文件说明](docs/DIAGNOSTICS.md)

<details>
<summary>相关文档：诊断文件格式与开发架构</summary>

- [诊断文件说明](docs/DIAGNOSTICS.md)
- [帧率实现细节](docs/DEVELOPMENT.md#诊断与-fps)

</details>

## 常见问题

| 现象 | 排查办法 |
| --- | --- |
| 首页一直等待 Root | 检查 Root 管理器是否已授权，再点「设置 → 重试 Root 连接」。 |
| 状态栏 / 悬浮窗不显示 | 检查 Xposed 启用状态、API 102+ 支持与「系统界面」作用域；去诊断页看挂载状态，并确认总开关、当前方向开关和显示项都开了。 |
| 覆盖安装后监视条还在运行旧版 | 打开 App 等待自动重载。诊断页可查看加载版本和挂载状态，提示需要重启时再点击「重启 SystemUI」。 |
| 手动检查更新提示失败 | 网络请求超时或 GitHub 接口限流时，可稍后重试，也可直接查看 [GitHub Releases](https://github.com/kndrpa/StariM-RS/releases)。 |
| GPU 或 FPS 显示 `--` | 在诊断页点开对应项看原因，先把来源切回「自动」；手动选「系统任务」需 SystemUI 连上，手动选「FPSGO」需匹配前台应用。 |
| 游戏锁 30/60 帧但显示 120 | 检查是不是误选了「屏幕节奏」，改回「自动」即可。 |
| 功耗总显示 0 或相差约 1000 倍 | 到「设置 → 数据来源与校准 → 电池校准」，将「电流上报单位」设为「自动」。若还有偏差，可以手动选微安或毫安。小幅偏差可单独调功耗倍率。 |

## 从源码构建

[`android/`](android/) 是 Kotlin + Jetpack Compose（App 与 libxposed 宿主），[`crates/`](crates/) 是 Rust（核心配置、内核采样与后台服务，编译成 JNI 动态库打进 APK），[`protocol/`](protocol/) 放 `.proto` 定义。

按[开发者文档](docs/DEVELOPMENT.md)配好 JDK、Android SDK/NDK、Rust 和 Python 后，在 Windows PowerShell 仓库根目录运行：

```powershell
./scripts/build.ps1 -VerifyOnly
```

验证构建生成未签名 APK。正式签名和发行附件的构建方式见 [发行说明](releases/README.md)。没有真机时可以用 App 内的「应用内预览」配合模拟数据调布局。

## 团队与许可

- 团队：**@Token至上** · [酷安：纸梦Kndrpa](https://www.coolapk.com/u/33377402)
- 协议：[GPL-3.0-only](LICENSE)
- 致谢：界面导航、主题与设置组件改编自 [KernelSU Style UI Kit](https://github.com/chenaizhang/KernelSU-Style-UI-Kit)（GPL-3.0），详见 [第三方许可证与版权声明](android/app/src/main/assets/licenses/THIRD_PARTY_NOTICES.txt)。
