<div align="center">

<img src="docs/app-icon.png" width="96" height="96" alt="StariM RS">

# StariM RS

**新一代性能功耗状态栏监视器**

`Android 13+` · `arm64-v8a` · `Root + libxposed API 102+` · `GPL-3.0-only`

[下载安装包](https://github.com/kndrpa/StariM-RS/releases) · [2.0 RC1 更新日志](docs/CHANGELOG.md) · [问题反馈](https://github.com/kndrpa/StariM-RS/issues)

</div>

---

StariM RS 是一个单 APK 的 Root 性能监视器，不用额外刷 Magisk / KernelSU 模块。App 首页可以看实时硬件负载，在 Xposed 里勾选「系统界面」后，就能把 CPU、GPU、帧率、温度、网速和功耗直接挂到状态栏或悬浮条上，显示内容和排版全按自己的习惯来。

2.0 用 Rust 重写了采样和配置后端，界面基于 KernelSU Style UI Kit 做了 Miuix 和 Material 3 两套，还补上了热重载、多来源帧率对照和现场日志导出，算是一次彻底翻新。

> [!IMPORTANT]
> 当前为 **2.0.0-rc.1** 候选版，使用独立包名 `com.stari.monitor.rs`，**与 1.x 不兼容也不继承旧配置**，老用户升级前请先看[安装与升级](#安装与升级)。试用中遇到读数或显示问题，欢迎带诊断包到 [Issues](https://github.com/kndrpa/StariM-RS/issues) 反馈。

[界面预览](#界面预览) · [功能概览](#功能概览) · [安装与升级](#安装与升级) · [帧率与数据源](#帧率与数据源) · [诊断与反馈](#诊断与反馈) · [常见问题](#常见问题) · [构建](#从源码构建)

## 界面预览

以下截图均来自 `2.0.0-rc.1` 真机，点击可看原图。

### Miuix

<p align="center">
  <a href="docs/screenshots/miuix-home.jpg"><img src="docs/screenshots/miuix-home.jpg" width="31%" alt="Miuix 首页监视器与状态栏实时数据"></a>
  <a href="docs/screenshots/miuix-status-bar-items.jpg"><img src="docs/screenshots/miuix-status-bar-items.jpg" width="31%" alt="Miuix 状态栏显示项目与开关设置"></a>
  <a href="docs/screenshots/miuix-status-bar-layout.jpg"><img src="docs/screenshots/miuix-status-bar-layout.jpg" width="31%" alt="Miuix 状态栏显示位置与分行布局设置"></a>
</p>
<p align="center">
  <a href="docs/screenshots/miuix-settings.jpg"><img src="docs/screenshots/miuix-settings.jpg" width="31%" alt="Miuix 监视器与界面风格设置"></a>
  <a href="docs/screenshots/miuix-status-bar-item-settings.jpg"><img src="docs/screenshots/miuix-status-bar-item-settings.jpg" width="31%" alt="Miuix 状态栏单个项目设置"></a>
  <a href="docs/screenshots/miuix-theme-settings.jpg"><img src="docs/screenshots/miuix-theme-settings.jpg" width="31%" alt="Miuix 主题配色设置"></a>
</p>

### Material 3

<p align="center">
  <a href="docs/screenshots/material3-home.jpg"><img src="docs/screenshots/material3-home.jpg" width="31%" alt="Material 3 首页监视器与状态栏实时数据"></a>
  <a href="docs/screenshots/material3-status-bar-items.jpg"><img src="docs/screenshots/material3-status-bar-items.jpg" width="31%" alt="Material 3 状态栏显示项目与开关设置"></a>
  <a href="docs/screenshots/material3-item-position.jpg"><img src="docs/screenshots/material3-item-position.jpg" width="31%" alt="Material 3 单个项目的水平与垂直偏移设置"></a>
</p>
<p align="center">
  <a href="docs/screenshots/material3-settings.jpg"><img src="docs/screenshots/material3-settings.jpg" width="31%" alt="Material 3 监视器与界面风格设置"></a>
  <a href="docs/screenshots/material3-status-bar-item-settings.jpg"><img src="docs/screenshots/material3-status-bar-item-settings.jpg" width="31%" alt="Material 3 状态栏单个项目设置"></a>
  <a href="docs/screenshots/material3-theme-settings.jpg"><img src="docs/screenshots/material3-theme-settings.jpg" width="31%" alt="Material 3 主题配色设置"></a>
</p>

## 功能概览

**能看哪些数据**（首页和监视条共用同一套采样，刷新间隔 `250–60000 ms` 可调）：

| 类别 | 项目 |
| --- | --- |
| 处理器与显卡 | CPU 各核负载、最小/最大频率、柱状图；GPU 占用、频率、柱状图 |
| 帧率与内存 | 前台应用 FPS、可用内存、Swap |
| 网络与温度 | 上传/下载网速、CPU 温度、电池温度 |
| 电源与时间 | 电池电压、电流、功耗（可调倍率）、时间、日期 |

**监视条排版**
- 横竖屏分开排，支持一键把一侧的布局复制到另一侧。
- 在「状态栏」页按住六点手柄拖着排序，点齿轮改单项目的标签、字号、偏移、单位、格式和 CPU/GPU 柱状图配色；「布局设置」里调显示位置（状态栏 / 悬浮窗）、多行上限、行间距、左右安全区和息屏显示，拖滑块时监视条实时跟着变。
- 深色/浅色下可以各选一套字色，也可以跟随系统。
- 支持「仅充电时显示」：充电时自动多出一条数据，或者直接临时顶替掉某个常驻项（比如平时看内存，插上电源变成电流，拔掉恢复）。

**界面与备份**
- Miuix 和 Material 3 两套风格可选，支持 Monet 取色、自定义强调色、纯黑背景、手势切页和界面缩放。Miuix 带贴底、纯色悬浮和液态玻璃三种底栏；Material 3 宽屏切侧栏。
- 外观、首页卡片和监视器配置可以按组导出成 JSON 备份，也能单独恢复默认。
- 支持启动时或到「设置 → 关于 → 检查更新」里检查 GitHub 正式版与预发布版更新。

## 安装与升级

要求 **Android 13+**、`arm64-v8a`：
- 只用 App 首页看板：给 Root 权限就行。
- 要在状态栏 / 悬浮窗显示监视条，或用「系统任务」FPS：还需要支持 **libxposed API 102+** 的 Xposed 框架，作用域勾选「系统界面」。

> GPU、温度和部分帧率节点取决于具体芯片和内核有没有开放接口，装好后在诊断页就能看到实际支持情况。

### 首次安装

1. 到 [Releases](https://github.com/kndrpa/StariM-RS/releases) 下载 `StariM-RS-<版本>.apk`（同页有源码包和 `SHA256SUMS.txt`）。
2. 安装后打开 App 授 Root 权限；只看首页的话，打开「设置 → 主页监视器」即可。
3. 需要全局监视条，就去 Xposed 管理器里启用 **StariM RS**，作用域**只勾** `com.android.systemui`（系统界面），重启手机。
4. 进 App 打开「设置 → 开启监视器」，在「状态栏」页打开想看的项目，再去「布局设置 → 显示位置」选状态栏或悬浮窗。

### 升级说明

- **从 1.x 换过来**：不兼容。如果手机上还留着 1.x，先在 Xposed 管理器里把 1.x 停用（不然状态栏会叠两层），再装 2.0、重新授 Root 和开作用域、重启，配置需要重新调。
- **2.0 测试版之间覆盖安装**：装前可以在「设置 → 备份与恢复」先导出一份配置。装完新版打开 App，进「设置 → 诊断信息」看 SystemUI 里加载的版本：
  - 支持热重载且 Root 已连上时，直接点运行状态旁的**「重新加载」**就能让新版接管，不用重启手机。
  - 首次跨入热重载版本或重载超时，点「设置 → 重启 SystemUI」恢复。

## 帧率与数据源

「设置 → 数据来源与校准」里可以切 GPU 来源（自动 / 联发科 / 高通）、帧率来源和电池功耗倍率，GPU 读取差异见 [GPU 读取说明](docs/GPU.md)。

| 帧率来源 | 读的是什么 | 什么时候用 |
| --- | --- | --- |
| **自动** | 优先读当前应用图层，读不到再依次试系统任务、匹配前台的 FPSGO | 日常和测游戏默认选这个 |
| **应用图层** | SurfaceFlinger 中当前应用图层的实际渲染帧率 | 看画面真实更新频率（静止画面读到 `0` 是正常的） |
| **系统任务** | 系统上报的前台任务帧率（需 SystemUI 接入） | 图层读不到时作补充 |
| **联发科 FPSGO** | 联发科内核暴露的前台应用帧率节点 | 联发科设备且内核支持时可用 |
| **屏幕节奏** | 面板刷新节点，没有就读当前显示模式刷新率 | 看 LTPO 刷新率变化，**测游戏帧率别选这个** |

读数变成 `--` 可能是静止画面、刚切应用等新样本，或者当前 ROM 没开放对应接口。在诊断页点开那一项，能直接看到实际来源、采样时间和原因。

## 诊断与反馈

「设置 → 诊断信息」把排障东西都放一页里了：
- 上面可以一键保存/分享日志、复制摘要，或直接跳转提 Issue。
- 中间看 Root 连接、SystemUI 加载版本和挂载状态，下面可以「自选指标」盯盘，或者展开「全部读数」看每一项的原始来源。
- 复现 Bug 前点「开始详细记录」（`1–30 分钟`）或「开始帧率记录」（`10–600 秒`），切进游戏或目标 App 复现完回来点「标记问题」，然后导出 ZIP 诊断包即可（没连 Root 也能导出基础日志）。

提 [Issue](https://github.com/kndrpa/StariM-RS/issues) 前可以先搜下有没有人报过；附诊断 ZIP 或截图前记得看一眼包内内容，里面会带上设备信息、前台包名和原始样本。

<details>
<summary>相关文档：诊断文件格式、开发架构与验证记录</summary>

- [诊断文件说明](docs/DIAGNOSTICS.md)
- [帧率实现细节](docs/DEVELOPMENT.md#诊断与-fps)
- [已覆盖与待测场景记录](docs/VALIDATION.md)

</details>

## 常见问题

| 现象 | 排查办法 |
| --- | --- |
| 首页一直等待 Root | 检查 Root 管理器是否已授权，再点「设置 → 重试 Root 连接」。 |
| 状态栏 / 悬浮窗不显示 | 检查 Xposed 启用状态、API 102+ 支持与「系统界面」作用域；去诊断页看挂载状态，并确认总开关、当前方向开关和显示项都开了。 |
| 覆盖安装后还是旧版在跑 | 打开新版 App 等 Root 连上，在诊断页点「重新加载」；不行就「设置 → 重启 SystemUI」。 |
| GPU 或 FPS 显示 `--` | 在诊断页点开对应项看原因，先把来源切回「自动」；手动选「系统任务」需 SystemUI 连上，手动选「FPSGO」需匹配前台应用。 |
| 游戏锁 30/60 帧但显示 120 | 检查是不是误选了「屏幕节奏」，改回「自动」即可。 |
| 功耗读数翻倍或偏小 | 部分机器内核上报电流/电压单位不标准，到「设置 → 数据来源与校准 → 电池功耗倍率」调倍率。 |

## 从源码构建

[`android/`](android/) 是 Kotlin + Jetpack Compose（App 与 libxposed 宿主），[`crates/`](crates/) 是 Rust（核心配置、内核采样与后台服务，编译成 JNI 动态库打进 APK），[`protocol/`](protocol/) 放 `.proto` 定义。

按[开发者文档](docs/DEVELOPMENT.md)配好 JDK、Android SDK/NDK、Rust 和 Python 后，在 Windows PowerShell 仓库根目录运行：

```powershell
./scripts/build.ps1
```

构建产物会生成在 `releases/<版本>/`（含 APK、源码包和校验文件，见 [发行说明](releases/README.md)）。没有真机时可以用 App 内的「应用内预览」配合模拟数据调布局。

## 团队与许可

- 团队：**@Token至上** · [酷安：纸梦Kndrpa](https://www.coolapk.com/u/33377402)
- 协议：[GPL-3.0-only](LICENSE)
- 致谢：界面导航、主题与设置组件改编自 [KernelSU Style UI Kit](https://github.com/chenaizhang/KernelSU-Style-UI-Kit)（GPL-3.0），详见 [第三方许可证与版权声明](android/app/src/main/assets/licenses/THIRD_PARTY_NOTICES.txt)。
