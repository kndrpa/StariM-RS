# 开发者文档

本文说明当前单 APK 项目的目录、运行路径和主要功能实现。`protocol/monitor.proto` 是跨语言数据结构的唯一来源；修改协议时须同时核对 Rust 与 Android 消费者。

## 项目结构

| 路径 | 用途 |
| --- | --- |
| `android/` | 独立 Android Gradle 工程，含 Wrapper、构建配置、App 和 framework stubs |
| `android/app/` | Android App、Root Binder/RootService、SystemUI 适配、诊断、测试和 debug-only 预览入口 |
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

主要 Android 入口位于 `android/app/src/main/`：`ui/NextApp.kt` 组装页面和系统文件选择器；`ui/MonitorViewModel.kt` 串行处理设置写入；`data/MonitorRepository.kt` 管理状态与需求；`data/DaemonClient.kt` 负责 App 侧帧传输；`root/BackendRootService.java` 实施 Binder 权限和 FD 交接；SystemUI 侧由 `systemui/HostController.java` 管生命周期，`MonitorStrip.java` 绘制。Rust 中 `crates/core/src/readers.rs` 读取指标，`crates/daemon/src/service.rs` 处理会话/配置/调度，`storage.rs` 持久化，`android.rs` 接收 Root Binder 转交的 FD。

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

后端最多同时处理 16 个会话，握手有超时。连接写入和待发消息有界；慢客户端只保留最新遥测，不累积无限历史。Root 私有目录另用进程锁避免旧后端与新后端同时运行。Rust 二进制 `main.rs` 只用于桌面 stdio 集成测试；Android APK 只打包 `cdylib`，由 RootService 的 Android 运行时加载 JNI，因此 Rust 后端不是独立的无 JVM 原生进程。

## 采样与指标

App 在 Activity 可见时运行连接；离开监测页或后台时释放自己的订阅。SystemUI 生命周期独立，只在显示表面挂载且存在当前方向可见项目时订阅。订阅整体替换，客户端每 10 秒续租 30 秒；断开或租约到期后需求释放。后端对每个指标聚合最短周期。

节点读取在单个有界 worker 执行，不阻塞 Android 主线程或 Tokio 会话循环。CPU 和网络采用两次计数器快照做差；没有足够基线时不伪造有效值。无订阅时不采样，遥测不写磁盘。固定节点适配器和 GPU 路径缓存见 [GPU 读取说明](GPU.md)。

| 指标 | 读取与单位约定 |
| --- | --- |
| CPU | `/proc/stat` 差分；每核使用率放入 `values`，频率单位按来源换算为 MHz |
| GPU | MTK GED / 已识别 devfreq / Qualcomm KGSL；频率与占用分别检测，合法 0 与缺失分开 |
| RAM / swap | `MemAvailable`、`SwapFree`；关闭的 swap 是有效 0 |
| 电池 | power_supply 节点；统一转换为 °C、V、A、W，电流正值充电、负值放电；功率按电压、电流和用户倍率计算 |
| CPU 温度 | 已识别的 CPU/SoC thermal zone；不以电池或机身温度替代 |
| 网络 | 物理接口 RX/TX 差分，排除 loopback、VPN 和已知汇总接口；单位 B/s |
| FPS | 优先用 SystemUI 的前台 task `TaskFpsCallback`；Root 读取联发科 FPSGO，并以旧版 `measured_fps` 面板节点兜底。面板来源标记为“屏”，不使用 Choreographer 刷新率伪装应用帧率 |
| 时间 / 日期 | Android 显示层本地格式化，不请求后端采样 |

`Sample.quality` 表示总体质量；CPU/GPU 还必须检查 `has_usage` 与 `has_frequency`。缺失、预热、过期、读取错误与数值 0 是不同状态。新增指标时同步扩展 Rust ID 白名单、读取器、默认配置、proto 语义、Android 格式化/页面、能力诊断和测试。

## 配置与显示

Rust core 创建和验证完整配置；Android 发送完整配置及 `expected_revision`。revision 不匹配时返回冲突，客户端刷新后要求用户重新提交，避免旧页面覆盖新值。后端按 Android userId 隔离配置，存于 `/data/adb/starim-rs`；写入采用临时文件、同步和原子替换。损坏配置会显式报错，不静默恢复默认值。实时指标不落盘。

设置页的监视器总开关 `enabled` 控制 SystemUI 表面与采样订阅；`home_enabled` 单独控制 App 首页监测。SystemUI 重启按钮始终独立显示，不受监视器开关影响。显示模式、屏幕方向/息屏条件、自动或手动文字颜色、粗体、采样周期和数值格式分别由配置字段控制。

竖屏和横屏分别存于 `Configuration.portrait_profile` / `landscape_profile`。布局包括每行项目数、整体位置、分行偏移与间距、项目开关与顺序、单项水平和垂直偏移，以及 CPU/GPU 子项显示、间距和 MHz 开关。复制只替换当前方向的布局。SystemUI 只订阅当前方向需要的指标，首页只订阅页面用到的指标。

默认布局参考原版配置。竖屏默认 6 项，横屏多显示时间和电压，电流默认关闭。每行可以单独设置项目上限，旧配置的全局上限用于尚未单独设置的行。各行使用固定数值列宽，超出可用宽度时按整行收紧。CPU 频率的最小值、最大值各有固定宽度。CPU、GPU 柱状图可分别切换彩色，GPU 0% 仍显示底柱。

拖动间距和偏移滑条时，App 每隔约 24 ms 把最新布局发给后端。后端校验后只转发给同一用户的 SystemUI，临时数值不写入磁盘。松手提交一次正式配置，保存或断开连接后清掉临时布局。保存布局会保留有效读数，更换 GPU 来源或电池功耗倍率时重新采集对应指标。应用内预览复用相同渲染，只生成当前可见页面或监视条所需的模拟指标。预览配置留在当前会话，页面右下角标注「模拟数据」。

横竖屏各自保存左、右安全区，默认均为 0 dp。监视条按扣除安全区后的宽度测量，每行超出可用宽度时收紧。Profile 缺失时从旧 `Configuration.items/rows` 恢复。加载或导入旧配置时，`Item.landscape_only` 转为竖屏项目关闭。新安装和恢复默认使用同一套配置，应用内预览及局部重置使用同步的 `preview-state.pb`，桌面集成测试校验两端默认值一致。JSON 导出省略遥测，导入上限 128 KiB，拒绝未知字段。

首页根据当前构建的宿主报告显示工作状态，等待连接、工作中和已关闭时均可点击状态卡确认重启 SystemUI。设置页也有独立的重启按钮。Root Binder 校验 App 身份后请求重启，由 Android 重新拉起 SystemUI。

`HostController` 管理唯一 SystemUI 表面，切换 overlay/status bar 前先移除旧表面。`MonitorStrip` 只渲染配置和样本，不做 I/O。颜色桥接、窗口 API 和 FPS 回调都可能受 ROM 限制；失败应报告不可用或未挂载，不应影响其他指标。

SystemUI 根据 Android 电池状态广播切换当前横竖屏的充电布局。充电中或接电且已充满时，仅充电显示的项目可加入布局，或占用一个常驻项目的位置。目标未显示或已被前一项替换时，充电项目按自己的顺序加入。监视条与采样需求从切换后的布局计算。应用内模拟充电复用相同规则。应用主题独立保存在普通应用偏好中。

## 诊断与 FPS

FPS 需求由后端合并后通过 State 通知 SystemUI。SystemUI 仅在有需求、亮屏且可识别前台任务时注册系统 task FPS callback；切换任务或退出条件时注销。Root 侧优先解析 FPSGO 表头的 `currentFPS` 列，并缓存命中的节点；旧版面板节点只按 `fps:` 字段解析并在界面标记为“屏”。无可用来源时显示不可用，不用 Choreographer 帧回调冒充应用 FPS。后端校验宿主身份、task 来源和回调时间，超时后标记过期。

诊断为用户触发的一次性快照，不新增采样订阅或自动上传。App 日志由 `DiagnosticBundle` 收集；Root 证据使用独立 Binder 方法和有界 pipe/worker，SystemUI 无诊断读取权限。文件内容、大小限制和隐私边界见 [DIAGNOSTICS.md](DIAGNOSTICS.md)。

## 构建与验证

完整构建脚本适用于 Windows PowerShell。准备以下工具。

| 工具 | 构建所用版本或组件 |
| --- | --- |
| JDK | 使用 JDK 25，当前验证版本为 25.0.5 |
| Android SDK | platform `android-37.0`、build-tools `37.0.0`、NDK `30.0.16248370` |
| Rust | Rustup 的 stable 工具链，最低 1.99，Android 目标为 `aarch64-linux-android` |
| Python | 3.11 或更新版本 |

Gradle 走项目的 Wrapper，Rust 依赖使用 `Cargo.lock`。构建脚本会下载并校验 Protoc，存于 `.tools/`。Gradle、AGP 和 Kotlin 版本由 [Wrapper 配置](../android/gradle/wrapper/gradle-wrapper.properties)和 [Android 构建文件](../android/build.gradle.kts)指定。

```powershell
./scripts/build.ps1
```

脚本默认从 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT` 查找 SDK，也可以传 `-AndroidSdk '<SDK 路径>'`。使用独立安装的 NDK 时传 `-AndroidNdk '<NDK 路径>'` 或设置 `ANDROID_NDK_HOME`。脚本检查 Rust 格式、测试和 Clippy，构建 arm64 Rust 库，再运行 Android Release 构建、Lint、单测和打包校验。

常用独立检查如下。单独运行 Android 构建前，先用完整脚本准备 Protoc 和 Rust 动态库。

```powershell
cargo fmt --all --check
cargo test --workspace --locked
cargo clippy --workspace --all-targets --locked -- -D warnings
./android/gradlew.bat -p ./android :app:assembleRelease :app:lintRelease :app:testDebugUnitTest
```

`versionCode` 与打包脚本的 `VERSION_CODE` 在交付时同步递增，用于 Android 升级和内部匹配。发行目录、文件名与 Git 标签使用公开版本号。打包脚本核验 Xposed 元数据、arm64、16 KiB 对齐和内置许可，检查编译签名与调试入口的隔离，再生成 APK、源码包和校验文件。[GitHub Releases 发行步骤](../releases/README.md)

### 清理生成物

```powershell
./android/gradlew.bat -p ./android --stop
./android/gradlew.bat -p ./android :app:clean
cargo clean
```

这些命令清理 `android/app/build/` 与 Rust `target/`；下次构建会重新生成，首次构建时间会变长。项目级 `.gradle/`、`.kotlin/` 和 `android/build/` 也存放缓存或临时检查文件。保留 `.tools/protoc.exe` 以便生成协议代码，发行文件位于 `releases/<版本>/`。

单元与打包检查不能证明设备兼容。目标手机仍需核验 Root 授权与开机恢复、SystemUI 注入和 Binder/SELinux、目标 GPU 节点、两种显示模式、真实 FPS、旋转和长期功耗；只记录实际完成的结果。最新自动检查见 [VALIDATION.md](VALIDATION.md)。

## 代码变更入口

提交改动时，请说明设备影响和完成的测试。采样、布局或协议有变化时，同步更新相应文档和受影响的测试。

- 新增/修改传输字段：编辑 `protocol/monitor.proto`，同时检查 Rust `stari-protocol` 与 Java/Kotlin 生成代码消费者。
- 新增/修改指标：先实现 `crates/core/src/readers.rs` 并补解析/无效/有效零测试，再更新配置默认值、订阅需求、UI 格式化、能力诊断和文档。
- 修改显示设置：检查 `DisplayPage.kt`、`DisplayProfiles.kt`、Rust profile 校验/备份 DTO、`HostController` 与 `MonitorStrip`；竖屏和横屏的每行项目数分别保存在各自的 `DisplayProfile` 中。项内偏移使用水平/垂直有符号 dp 值，旧方向字段在读取时合并并清空；横竖屏 fallback 必须继续通过测试。
- 修改 Root IPC 或权限：同步 AIDL、Root Binder 与 Provider、`CallerPolicy`、Rust Android FD 入口及 `docs/VALIDATION.md`；拒绝路径也需测试。
- Release 前运行完整 `scripts/build.ps1` 并检查 manifest。不要恢复旧 ZIP 后端代码到当前安装流程。
