# StariM RS

<img src="docs/app-icon.png" width="96" height="96" alt="StariM RS 应用图标">

StariM RS 是一款 Android 性能监视器。首页可以查看各 CPU 核心的负载，游戏或应用运行时也可以在状态栏或悬浮窗里查看帧率、功耗等数据。采样服务和 Xposed 模块都随 APK 安装。

**Android 10+ · arm64-v8a**

## 真机截图

<p align="center">
  <a href="docs/screenshots/home.jpg"><img src="docs/screenshots/home.jpg" width="31%" alt="首页监视器与状态栏实时数据"></a>
  <a href="docs/screenshots/status-bar-items.jpg"><img src="docs/screenshots/status-bar-items.jpg" width="31%" alt="状态栏的 CPU 标签、字号与刷新周期设置"></a>
  <a href="docs/screenshots/status-bar-layout.jpg"><img src="docs/screenshots/status-bar-layout.jpg" width="31%" alt="竖屏布局、行间距和每行项目数设置"></a>
</p>

从左到右是首页监视器、CPU 项目设置和分行布局。点图可看原图。首页截图拍自早期公测版。

## 功能

| 数据 | 显示内容 |
| --- | --- |
| 处理器 | CPU 各核心占用和频率、GPU 占用和频率。CPU、GPU 均可显示柱状图 |
| 帧率与内存 | 前台任务 FPS、内存和交换空间 |
| 网络与温度 | 实时上传和下载速度、CPU 温度、电池温度 |
| 电池与时钟 | 电压、电流、功耗、时间和日期 |

GPU 和 FPS 的可用来源随芯片和 ROM 而异。FPS 优先读取前台任务帧率，部分联发科设备可回退到 FPSGO。显示「屏」时，读数来自面板。[GPU 读取说明](docs/GPU.md) · [FPS 实现](docs/DEVELOPMENT.md#诊断与-fps)

## 安装与启用

安装包适用于 Android 10 及以上的 `arm64-v8a` 设备。首页基础监测需要 Root。状态栏、悬浮窗和系统提供的前台任务 FPS 还需要支持 **libxposed API 101 或更新版本**的 Xposed 框架，例如满足该要求的 LSPosed 版本。

1. 在 [GitHub Releases](https://github.com/kndrpa/StariM-RS/releases) 下载 APK。安装并打开应用，在 Root 管理器里授权。只用首页监测时，打开「设置 → 主页监视器」即可。
2. 要在其他应用上方显示监视器，在 Xposed 管理器中启用 **StariM RS**，作用域只勾选「系统界面」`com.android.systemui`。首次启用后重启手机。
3. 打开「设置 → 开启监视器」，再到「状态栏 → 布局设置 → 显示位置」选择「状态栏」或「悬浮窗」。

覆盖安装后，首页如果一直显示「等待 SystemUI」，点击状态卡并确认「重启 SystemUI」。同一操作也可以从设置页发起。

## 调整布局与备份

- **横竖屏布局**。在「状态栏」顶部选择方向，再开关数据项。按住六点手柄可拖动排序，也可以把另一方向的布局复制过来。
- **分行与安全区**。在「布局设置」调整左右安全区、整体偏移和行间距，也可以为每行单独设置项目数、行内间距和水平偏移。需要重新调整时，可以重置当前方向的布局。
- **单项和显示样式**。点项目右侧的齿轮可调标签、字号、偏移，以及该项支持的刷新周期和数值格式，也可单独重置。CPU 和 GPU 可分别调整柱状图、占用率和频率之间的间距，切换柱图配色或隐藏 MHz。整条监视器的文字颜色、粗体、横竖屏及息屏显示开关在「显示样式」。
- **设置备份**。在「设置」中导出 JSON。导入备份会替换当前设置，切换设备或重新安装前可以先导出一份。
- **仅充电时显示**。启用项目后，在齿轮里打开「仅充电时显示」，选择直接添加或替换当前方向的一个项目。例如让电流占用内存的位置，拔线后恢复内存。
- **应用主题**。默认跟随系统，可在「设置 → 主题」切换浅色或深色。
- **点击音效**。在设置中可开启，默认关闭。
- **应用内预览**。在模拟器中打开「应用内预览」，可用模拟数据在应用顶部预览监视条。

## 排查问题

| 现象 | 可以先检查 |
| --- | --- |
| 首页等待 Root | 在 Root 管理器里确认 StariM RS 已授权，再回到应用重试 |
| 系统界面里没有监视器 | 检查 Xposed 的启用状态和「系统界面」作用域。已连接时，再检查监视器总开关、显示位置、当前方向的显示开关和已启用的数据项 |
| GPU 或 FPS 没有读数 | 先打开「设置 → 诊断信息」查看数据来源。GPU 数据源可选「自动」「联发科」「高通」，优先尝试「自动」。FPS 检查 SystemUI 是否已接入 |
| 电池功耗明显偏高或偏低 | 在「设置 → 电池功耗倍率」按设备读数调整。该倍率只用于电池功耗计算 |

新建 Issue 时可选择「问题反馈」或「功能建议」。反馈故障时请写明机型、ROM、Android 和应用版本，以及 Root 管理器、Xposed 框架版本和复现步骤。能打开诊断页时，可在复现后导出日志 ZIP。公开上传前可以检查内容，日志可能包含前台任务包名。[新建 Issue](https://github.com/kndrpa/StariM-RS/issues/new/choose) · [诊断文件说明](docs/DIAGNOSTICS.md) · [验证记录](docs/VALIDATION.md)

## 从源码构建

Android 界面使用 Kotlin、Compose 和 Miuix，Rust 负责采样和配置，SystemUI 通过 libxposed 接入。源码目录包括 [`android/`](android/)、[`crates/`](crates/) 和 [`protocol/`](protocol/)。

按开发者文档准备 JDK、Android SDK 与 NDK、Rust 和 Python。打开 Windows PowerShell，在仓库根目录执行下面的命令。

```powershell
./scripts/build.ps1
```

完成后可在 `releases/<版本>/` 找到 APK、源码包及校验文件。[开发者文档](docs/DEVELOPMENT.md) · [发行说明](releases/README.md)

## 团队与许可

团队 @Token至上 · [酷安：纸梦Kndrpa](https://www.coolapk.com/u/33377402)

本项目使用 [GPL-3.0-only](LICENSE)。[第三方许可证和版权声明](android/app/src/main/assets/licenses/THIRD_PARTY_NOTICES.txt)
