# GPU 读取方法

## 当前实现

RootService 在独立 Root 进程中加载 Rust，`crates/core/src/readers.rs` 使用 `File::open` 和 `Read` 直接读取内核节点。每次是 open/read/close，没有常驻文件描述符缓存；稳定采样不启动 su、cat 或其他子进程，也不经过 shell 管道。

频率和占用分别缓存成功路径。两项可用时，稳定轮次各读一次选定节点；某项缺失不会影响另一项。缓存节点失效立即尝试候选，全部不可用后每 30 秒重试一次。GPU 模式变化清除选择，无订阅时不采样。devfreq 目录在采样器初始化时有限枚举，不在每轮扫描。

联发科和高通模式优先尝试各自的节点，两种模式都可以使用通用 devfreq 或 Mali 节点补齐缺失的读数。自动模式按候选顺序检测，并优先使用已识别的厂商节点。devfreq 检测排除 GPU 总线和带宽节点。

| 适配器 | 节点／格式 |
| --- | --- |
| MTK GED 频率 | `/sys/kernel/ged/hal/current_freqency`，按两列 OPP 索引、频率 kHz 解析并换算 MHz |
| MTK GED 占用 | `gpu_utilization`、`/sys/module/ged/parameters/gpu_loading`，以及 GED debug 候选；首字段百分比 |
| Mali 占用回退 | `/proc/mali/utilization`、`/proc/mtk_mali/utilization`；仅接受符合百分比格式的首字段 |
| 已识别 GPU devfreq | `cur_freq` 按 Hz 换算 MHz，`load`／`utilization`／`gpu_loading` 读取占用 |
| Qualcomm KGSL | `clock_mhz` 或按 Hz 的 devfreq／`cur_gpu_clock_freq`；`gpu_busy_percentage`／`gpu_load` |

频率和占用独立标记可用性，合法 0 保留。拒绝 NaN、越界值和不符合格式的频率，避免按数值大小猜单位。不会把 OPP 表或任意文件中的最后一个数字冒充当前频率。诊断里的 source 提供真正选中的路径。

GED 诊断样本的频率为 `44 130000`，占用为 `34 0 66`，符合上述解析格式。节点按顺序读取，各项数值对应不同采样时刻。实际显示和持续采样仍待真机验证。

## 与原版比较

已核对旧项目 `GpuRootReader.java`、`GpuCollectorWorker.java`、`RootShell.java` 的实际代码。

| 项目 | 原版 | 当前版 |
| --- | --- | --- |
| 首选读取 | Java FileReader 直接读节点 | Root 进程 Rust 直接读节点 |
| 受限节点 | 常驻 su + shell 内置 read，无需每次启动 cat | Root 进程直接读，无 shell 管道往返 |
| 路径选择 | 缓存成功节点及 direct/su 标记 | 分别缓存频率／占用节点；全失败时退避探测 |
| 单位／错误 | 部分频率按数值猜单位，缺失频率可能返回 0 | 按适配器固定单位；有效 0 与缺失分别标记 |
| 数据送到显示 | 可在 SystemUI 本地读取 | 经已认证的匿名 FD 传 protobuf；显示不加载 Rust |

原版确实做了有效优化。RootShell 提供 readMany 批读，但 GPU worker 实际依次调用 readFreqMhz 和 readUsagePercent，不能据接口说明断言 GPU 两项每轮合并为一次管道往返。

新版保留了直接读节点与缓存路径的优点，并减少受限节点读取时的 shell 通信；但多了独立服务、序列化及传输，RootService 也需要 Android 运行时。**没有真机功耗或端到端性能测试，不能声称整体必然更快或更省电。** 当前优先让读取格式可核查、需求可释放、故障可恢复。
