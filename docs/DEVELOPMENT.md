# 开发者文档

本文说明当前单 APK 项目的目录、运行路径和主要功能实现。`protocol/monitor.proto` 是跨语言数据结构的唯一来源；修改协议时须同时核对 Rust 与 Android 消费者。

## 项目结构

| 路径 | 用途 |
| --- | --- |
| `android/` | 独立 Android Gradle 工程，含 Wrapper、构建配置、App 和 framework stubs |
| `android/app/` | Android App、Root Binder/RootService、SystemUI 适配、诊断、应用内预览和单元测试 |
| `android/app/src/main/.../ui/` | Compose/Miuix 页面、交互和指标格式化 |
| `android/app/src/main/.../data/` | App 到后端的连接、订阅和状态归并 |
| `android/app/src/main/.../root/` | libsu、Binder 身份检查、匿名 FD 和 JNI 封装 |
| `android/app/src/main/.../systemui/` | libxposed 入口、SystemUI 窗口、轻量 View、FPS 回调 |
| `android/framework-stubs/` | 仅编译使用的 Android 隐藏 API 签名；禁止打进 APK |
| `crates/protocol/` | 用唯一 proto 文件生成 Rust 消息类型 |
| `crates/core/` | 默认配置、校验、JSON 备份及 CPU/GPU/电池等同步读取器 |
| `crates/daemon/` | 会话协议、授权、订阅调度、持久化及 Android JNI 入口 |
| `protocol/` | 唯一的 protobuf schema |
| `.tools/` | 项目本地 protoc；不提交工具缓存 |
| `scripts/` | Protoc 引导、完整构建、APK 校验和打包 |
| `docs/` | 本文及 GPU、诊断、截图和验证资料 |
| `releases/` | [发行说明](../releases/README.md)，本地构建产物按公开版本号存放 |

Android 与 Rust 的 `build/`、`target/`、`.gradle/`、`.kotlin/` 是生成物或缓存。不要在这些目录维护源码；`android/local.properties` 是本机 SDK 路径，不提交。

Android 代码集中在 `android/app/src/main/`。`MonitorViewModel.kt` 串行处理设置写入，`ProtocolFrames.kt` 为 App 和 SystemUI 连接提供统一的帧读写。`RootBackendManager.kt` 管理 Root 绑定，`BackendRootService.kt` 检查 Binder 调用身份并交接文件描述符。`HostController.kt` 管理显示和订阅，`MonitorStrip.kt` 负责测量与绘制。Rust 的 `crates/core/src/readers/` 按指标采样，`service.rs` 管理会话，`service/settings.rs` 处理配置请求与修订检查，`service/sampler.rs` 调度采样，`service/fps.rs` 处理帧率，`storage.rs` 持久化，`android.rs` 接收 Root Binder 转交的文件描述符。

## 运行路径

```mermaid
flowchart LR
  App[Compose App] <-->|AIDL 授权 + 匿名 socket FD| Root[libsu RootService / Rust]
  Host[SystemUI / libxposed] <-->|Binder + 匿名 socket FD| Root
  Root --> Service[会话与配置服务]
  Service --> Worker[有界采样 worker]
  Worker --> Nodes[proc / sysfs]
  Service --> Store[Root 私有配置]
  Host --> FPS[TaskFpsCallback]
```

App 通过 libsu 启动 UID 0 的 daemon `RootService`，Rust 动态库在该服务的 Android 运行时进程内加载。SystemUI 入口只在 SystemUI 进程运行，不加载 Rust；通过 ContentProvider 获取 Binder，再以自己的 UID 申请 socket FD，遥测不经过 App 转发。Binder 服务每次核验调用 UID：Root、本 App 或 PackageManager 确认的 SystemUI 实际 UID。客户端自报名称不授予权限。

每个客户端在自身进程创建 socketpair，经 Binder 把一端交给 Root。Rust 接管收到的 FD 和真实 UID；无需命名 Root socket、HTTP 服务或安装 SELinux 规则。流帧是 4 字节大端长度加 protobuf 消息，单帧上限 256 KiB。协议先进行 Hello/version 检查，再发送 State；请求 ID 用于配对响应，推送消息使用 ID 0。App、SystemUI 与后端须使用同一构建的 Binder 接口。

后端最多同时处理 16 个会话，握手有超时。连接写入和待发消息有界；慢客户端只保留最新遥测，不累积无限历史。Root 数据目录使用进程锁，同一安装身份只启动一个后端。Rust 二进制 `main.rs` 只用于桌面 stdio 集成测试；Android APK 只打包 `cdylib`，由 RootService 的 Android 运行时加载 JNI，因此 Rust 后端不是独立的无 JVM 原生进程。

## 采样与指标

App 在 Activity 可见时运行连接。首页按可见指标订阅采样，诊断页的「实时读数」默认折叠，展开时订阅所有硬件指标并复用已有采样。离开对应页面或进入后台时释放订阅。SystemUI 生命周期独立，只在显示表面挂载且存在当前方向可见项目时订阅。订阅整体替换，客户端每 10 秒续租 30 秒；断开或租约到期后需求释放。后端对每个指标聚合最短周期，按实际到期时间调度，空闲时等待订阅或配置变化。

CPU、GPU、电池与温度共享一个工作线程，内存与网络共享另一个，帧率内核节点单独读取。图层命令独立执行，解析完成后再短暂持有会话锁发布结果。CPU 和网络以两次计数器快照的差值计算，首轮标记预热。常规采样按有效订阅运行，短时帧率诊断有独立时限，遥测保留在内存。固定节点适配器和 GPU 路径缓存见 [GPU 读取说明](GPU.md)。

| 指标 | 读取与单位约定 |
| --- | --- |
| CPU | `/proc/stat` 差分；每核使用率放入 `values`，频率单位按来源换算为 MHz |
| GPU | MTK GED / 已识别 devfreq / Qualcomm KGSL；频率与占用分别检测，合法 0 与缺失分开 |
| RAM / swap | `MemAvailable`、`SwapFree`；关闭的 swap 是有效 0 |
| 电池 | `power_supply` 的主电池、BMS 和标为 `Battery` 的内置电池节点。统一转换为 %、°C、V、A、W。电流按配置的原始单位（微安或毫安）换算，再按对应电池状态确定方向。功率按同一电池的电压、电流和用户倍率计算 |
| CPU 温度 | 优先取已识别的 CPU 热区最高温度，其次使用明确标注的 SoC 热区。样本记录所选节点和热区类型 |
| 网络 | 物理接口 RX/TX 差分，排除 loopback、VPN 和已知汇总接口。接口重建或计数归零后重新建立基线，缺少可识别的接口时显示暂不可用。单位 B/s |
| FPS | 自动模式使用前台应用的 FPSGO、SurfaceFlinger 应用图层或系统任务回调。屏幕节奏通过独立模式选择 |
| 时间 / 日期 | Android 显示层本地格式化，不请求后端采样 |

`Sample.quality` 表示总体质量；CPU/GPU 还必须检查 `has_usage` 与 `has_frequency`。缺失、预热、过期、读取错误与数值 0 是不同状态。新增指标时同步扩展 Rust ID 白名单、读取器、默认配置、proto 语义、Android 格式化/页面、能力诊断和测试。

## 配置与显示

Rust core 创建和验证完整配置。Android 提交配置时带上 `expected_revision`，版本冲突会提示重新确认。后端按 Android userId 隔离配置，存于 `/data/adb/com.stari.monitor.rs`，写入采用临时文件、同步和原子替换。主配置损坏时可从上一份有效配置恢复，诊断会显示恢复原因。导入和重置前留下可手动恢复的配置，正常编辑保留该恢复点。监视器备份操作由 App 发起。

设置页的监视器总开关 `enabled` 控制 SystemUI 表面与采样订阅。 `home_enabled` 单独控制 App 首页监测。SystemUI 重启按钮始终独立显示。显示模式、屏幕方向、息屏显示、粗体、采样周期和数值格式分别由配置字段控制。文字颜色按深浅场景分别保存，留空时跟随 SystemUI。

普通竖屏和横屏分别存于 `Configuration.portrait_profile` 与 `landscape_profile`。每个方向另有通知中心布局，默认跟随普通，可独立编辑或隐藏。独立布局包含缩放、位置、安全区、项目开关与顺序、分行和对齐、文字与图标标签开关，以及 CPU/GPU 频率括号和子项间距。频率单位格式、范围分隔符、文字粗细、标签素材和数值颜色按指标共用。旧布局缺少标签开关时沿用先前的共用值。SystemUI 只订阅当前显示场景所需的指标，首页只订阅页面用到的指标。

默认布局参考原版配置。竖屏默认 6 项，横屏多显示时间和交换空间，电流默认关闭。每行可以单独设置项目上限，首行默认最多 13 项，后续各行默认 7 项。各行使用固定数值列宽，超出可用宽度时按整行收紧。频率用固定宽度容纳所选格式。自动单位为同一频率范围使用统一单位，GHz 至少保留一位小数。CPU、GPU 柱状图可分别切换彩色，GPU 0% 仍显示底柱。

拖动间距和偏移滑条时，App 每隔约 24 ms 把最新布局发给后端。后端校验本次布局，再转发给同一用户的 SystemUI，临时数值只留在内存。松手提交一次正式配置，保存或断开连接后清掉临时布局。保存布局会保留有效读数，更换 GPU 来源、电池电流上报单位或功耗倍率时重新采集对应指标。应用内预览复用相同渲染，只生成当前可见页面或监视条所需的模拟指标。预览配置留在当前会话，页面右下角标注「模拟数据」。

横竖屏各自保存左、右安全区。竖屏默认左右各 17 dp，横屏默认均为 0 dp。监视条按扣除安全区后的宽度测量，每行超出可用宽度时收紧。两套方向布局均为必填，共用标签、字号和数值格式。修改 Rust 默认值后，在仓库根目录执行 `cargo run --locked -q -p stari-daemon -- --write-preview-state android/app/src/main/assets/preview-state.pb`，由 Rust 生成应用内默认配置。桌面测试校验两端一致。监视器配置备份 JSON 上限为 192 KiB。自选图标以裁剪后的 32 × 32 彩色像素存入对应指标，跟随配置备份和恢复。诊断导出会去除图片像素。

首页根据宿主报告显示监视条状态。App 进入前台后，框架报告旧宿主可热重载且当前版本的 Root 后端就绪时，会自动发起热重载。需要重启时，首页和诊断页的「重启 SystemUI」按钮会打开确认框。Root Binder 校验 App 身份后请求重启，由 Android 重新拉起 SystemUI。

`PanelBridge` 将原生通知和快捷设置回调、HyperOS 控制中心插件及窗口可见状态合成一个当前场景。锁屏本身使用普通场景。控制中心的独立设置暂缓，配置字段保留，识别到的控制中心沿用当前方向的普通布局。`HostController` 按场景将同一条监视条挂到对应面板，容器不可用时回到普通场景，并在宿主报告写明原因。SystemUI 热重载会交接已知的面板和插件加载状态，并一次性接入已经存在的控制中心窗口。窗口移除和模块退出时释放对应监听。

`DisplayProfile.backplate` 保存当前场景的底板参数，缺省关闭。跟随普通布局时同时继承底板，独立布局分别保存；复制、预览和备份沿用同一配置路径。`MonitorStrip` 缓存包含行内缩放与单项偏移的内容包围框，用一个圆角矩形绘制底板。测量预留上下留白和指定高度，单项垂直偏移变化时重新测量；防烧屏微移同步更新包围框。底板不新增采样或轮询。

自由移动的指标按场景保存坐标和 `ItemLayout.free_backplate`，单独绘制底板与内容。`DisplayProfile.text_shadow_strength` 接受 0–500，缺省值为 100。阴影开关随场景保存。

`MonitorStrip` 只渲染配置和样本。区间颜色按有效样本判断，过期后恢复普通颜色。功耗区间比较校准后瓦数的绝对值，指定充放电的规则使用采样报告的方向。电池电流区间使用 A，例如 500 mA 填 0.5 A。颜色桥接、窗口 API 和 FPS 回调受 ROM 支持情况影响，诊断页会显示当前挂载或不可用状态。

模块要求 libxposed API 102。App 通过 service SDK 查询 SystemUI 当前加载的模块，诊断页分别显示模块、Root 后端和监视条状态。自动热重载使用框架返回的目标句柄。旧代在主线程卸载窗口并停止订阅、后台线程和帧率监听，再交接 SystemUI 的窗口引用和颜色值。新代替换仍需运行的状态栏回调，释放其余旧回调。App 收到框架成功结果后还会核对新版宿主的请求标识、配置版本及显示状态。首次加载具备交接能力的版本需要重启 SystemUI。[libxposed API 102](https://github.com/libxposed/api/pull/62)

SystemUI 根据 Android 电池状态广播切换当前横竖屏的充电布局。充电中或接电且已充满时，仅充电显示的项目可加入布局，或占用一个常驻项目的位置。目标未显示或已被前一项替换时，充电项目按自己的顺序加入。监视条与采样需求从切换后的布局计算。应用内模拟充电复用相同规则。

`AppAppearance.kt` 定义应用外观、首页布局和分组备份。`DocumentActions.kt` 处理文件选择、备份分组确认、恢复和诊断日志保存。界面设置保存在应用偏好中。应用和后端各自校验负责的备份分组。导入仍含旧版单色字段的监视器备份时会提示失败，备份需从当前版本重新导出。

前端以 KernelSU Style UI Kit 的页面结构和组件为基础。`NextApp.kt` 使用 Miuix Scaffold 承载下拉弹层，用 NavDisplay 管理二级页面与预测性返回。`AppNavigation.kt` 提供顶栏、底栏和模糊，`PreferenceGroup.kt` 统一 Miuix 与 Material 3 的设置行。`StariTheme.kt` 负责配色。两种风格共用分页状态和监视器配置。

## 诊断与 FPS

帧率来源随监视器配置保存，新安装默认使用「自动」，更新时保留已有选择。后端合并采样需求，通过 State 通知 SystemUI。可选来源如下。

| 来源 | 读取方式 |
| --- | --- |
| 自动 | 优先使用应用图层的实际呈现帧率，再回退到系统任务回调和匹配前台进程的 FPSGO |
| 系统任务 | SystemUI 识别监视器所在显示器的前台任务，由 Root 后端注册 Android 帧率回调。切换任务、锁屏或停止采样时会注销监听 |
| 应用图层 | 用 SurfaceFlinger TimeStats 计算单个前台图层的呈现帧率，优先取正在出帧的 SurfaceView。TimeStats 没有读数、只有零或只取得普通窗口图层时，可从活动图层的实际呈现时间戳取得帧率。游戏优先取 SurfaceView，普通应用取当前 Activity 的窗口图层。活动图层定位结果复用 2 秒，没有匹配图层时每 4 秒查一次。同一用户的显示和记录共用一次采样。采样命令同时请求保持统计开启，返回空内容时尝试单独启用再读取。仍无输出则退避。显式重新启用或检测到统计起始时间变化时，重建计数基线。参考 [NexusFloat 的 TimeStats 读取](https://github.com/YeLuoYuXiang/NexusFloat/tree/2a305c7f0d37e647fa6eaf2ded8a0f041c1f7db2) |
| 联发科 FPSGO | 通过内核表里的线程 ID 匹配前台应用，再读对应行的 `currentFPS`。缺少匹配行时显示暂不可用 |
| 屏幕节奏 | 优先读取面板节点。设备没有可用节点时，读取 Android 当前显示模式的刷新率 |

系统任务回调报告 Android 前台任务的帧率，应用图层计算选中图层实际呈现的帧率。静止时，系统任务仍可能有较高的读数，单个图层则可能长时间没有新帧。比较时先对齐前台应用、图层和采样时间。屏幕节奏在没有面板节点时显示当前显示模式的刷新率。

新配置中，监视条采样项目默认每 1000 ms 更新一次。可在「设置 → 监视器」统一调整周期，也可针对单个项目设置。应用图层最快每 500 ms 取一次读数，计数法有连续样本时仍用约一秒的滑动窗口计算帧率。

SystemUI 分别上报前台任务的确认时间和帧率采样时间。静止页面没有新回调时，仍继续确认前台任务并保留当前任务的回调订阅。任务切换时，上一任务的结果作废。诊断包含当前设置、前台任务、实际读数来源和 SystemUI 探测状态。

普通 Activity 窗口曾有近期呈现记录，且对同一窗口连续观察至少 750 毫秒没有新呈现时，应用图层可以报告 0 FPS，并记录这个无新帧的时间窗。该判定同样适用于 500 毫秒采样。切换窗口、时序中断和读取失败时重新取样。监视条和诊断都没有图层采样需求时，图层采样器等待需求变化。

诊断导出把默认时间线、手动记录和当时的快照合并到 ZIP。默认时间线复用已有采样，详细记录在开启期间补采硬件和帧率候选。手动记录由 App 提交当前设置中的时长。App 侧由 `DiagnosticBundle` 调度导出，Root 证据通过独立 Binder 接口和有界管道读取，详细记录逐行压缩。文件范围和保留期限见[诊断说明](DIAGNOSTICS.md)。

## 构建与验证

完整构建脚本适用于 Windows PowerShell。准备以下工具。

| 工具 | 构建所用版本或组件 |
| --- | --- |
| JDK | 使用 JDK 25，当前验证版本为 25.0.5 |
| Android SDK | platform `android-37.2`、build-tools `37.0.0`、NDK `30.0.16248370` |
| Rust | Rustup 的 stable 工具链，最低 1.100，Android 目标为 `aarch64-linux-android` |
| Python | 3.11 或更新版本 |

Gradle 走项目的 Wrapper，Rust 依赖使用 `Cargo.lock`。构建脚本通过 SHA-256 校验 `.tools/` 中的 Protoc，缺失或校验失败时重新下载。Gradle、AGP 和 Kotlin 版本由 [Wrapper 配置](../android/gradle/wrapper/gradle-wrapper.properties)和 [Android 构建文件](../android/build.gradle.kts)指定。

```powershell
./scripts/build.ps1 -VerifyOnly
```

上述命令和 GitHub Actions 使用公开源码完成构建与校验，生成未签名 APK。[发行文件说明](../releases/README.md)

脚本默认从 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT` 查找 SDK，也可以传 `-AndroidSdk '<SDK 路径>'`。使用独立安装的 NDK 时传 `-AndroidNdk '<NDK 路径>'` 或设置 `ANDROID_NDK_HOME`。脚本检查 Rust 格式、测试和 Clippy，构建 arm64 Rust 库，再运行 Android Release 构建、Lint、单测和打包校验。

Rust 构建会将仓库、用户及自定义 Cargo／Rustup 目录映射为通用的 `/build` 路径，保留已有编译参数，结束后恢复原有参数环境。打包时检查 DEX 与原生库，发现仍含这些本机路径时拒绝生成发行文件。

常用独立检查如下。单独运行 Android 构建前，先用完整脚本准备 Protoc 和 Rust 动态库。

```powershell
cargo fmt --all --check
cargo test --workspace --locked
cargo clippy --workspace --all-targets --locked -- -D warnings
./android/gradlew.bat -p ./android :app:assembleRelease :app:testDebugUnitTest --no-daemon '-Pkotlin.compiler.execution.strategy=in-process'
./android/gradlew.bat -p ./android :app:lintRelease --no-daemon
```

应用版本和最低 SDK 从 `release.properties` 读取。更新版本时同步 `Cargo.toml` 的工作区版本和 `Cargo.lock`，打包脚本会核对 APK 与 Rust 后端版本一致。发行目录、文件名与 Git 标签使用公开版本号。打包脚本核验 APK 签名、Xposed 元数据、arm64、16 KiB 对齐、内置许可和调试入口隔离。

### 项目发行

本项目的发行包使用专用签名，正式签名私钥由本项目保管。构建环境通过 `STARI_SIGNING_KEYSTORE`、`STARI_SIGNING_LINEAGE` 和 `STARI_SIGNING_PASSWORD` 指定密钥库、签名沿袭文件和密码。发行脚本会校验项目证书及沿袭。

更新 [README](../README.md) 和 [更新日志](CHANGELOG.md)，提交源码后，创建对应版本的标签并构建。

```powershell
$releaseInfo = ConvertFrom-StringData (Get-Content release.properties -Raw)
$releaseTag = 'v' + $releaseInfo.versionName
git tag -a $releaseTag -m "StariM RS $($releaseInfo.versionName)"
./scripts/build.ps1 -Tag $releaseTag
```

`-Tag` 从干净工作区对应的标签生成源码包，构建清单记录提交号、签名摘要和产物校验值。推送发行提交和标签后，在 GitHub Releases 上传 APK、源码包与 `SHA256SUMS.txt`，发布说明包含升级方式和本次改动。RC 与预览版标为预发布，正式版设为 Latest。[发行附件](../releases/README.md)

### 清理生成物

```powershell
./android/gradlew.bat -p ./android --stop
./android/gradlew.bat -p ./android :app:clean
cargo clean
```

这些命令清理 `android/app/build/` 与 Rust `target/`；下次构建会重新生成，首次构建时间会变长。项目级 `.gradle/`、`.kotlin/` 和 `android/build/` 也存放缓存或临时检查文件。保留 `.tools/protoc.exe` 以便生成协议代码，发行文件位于 `releases/<版本>/`。

## 代码变更入口

提交改动时，请说明设备影响和完成的测试。采样、布局或协议有变化时，同步更新相应文档和受影响的测试。

- 新增/修改传输字段：编辑 `protocol/monitor.proto`，同时检查 Rust `stari-protocol` 与 Java/Kotlin 生成代码消费者。
- 新增/修改指标：先实现 `crates/core/src/readers.rs` 并补解析/无效/有效零测试，再更新配置默认值、订阅需求、UI 格式化、能力诊断和文档。
- 修改显示设置时检查 `DisplayPage.kt`、`DisplayProfiles.kt`、Rust 布局校验与配置序列化、`HostController` 与 `MonitorStrip`。行的设置保存在各场景的 `DisplayProfile` 中。项内偏移使用带符号的水平和垂直 dp 值。新增或缺省的行默认居中，最多 7 项，项目间距 2 dp。
- 修改 Root IPC 或权限时，同步 AIDL、Root Binder 与 Provider、`CallerPolicy` 和 Rust Android FD 入口，并验证拒绝路径。
- Release 前运行完整 `scripts/build.ps1` 并检查 manifest。
