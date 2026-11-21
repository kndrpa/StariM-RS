# Android 隐藏 API 编译签名

`TaskFpsCallback` 是按 AOSP 接口独立编写的最小签名，仅用于 `compileOnly`。不得将 stub、其副本或运行时替代实现打入 APK。

已对照 Android 16 AOSP 源码：

- [TaskFpsCallback.java](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/android/window/TaskFpsCallback.java)：公开抽象类及 `onFpsReported(float fps)` 回调。
- [WindowManagerImpl.java](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/android/view/WindowManagerImpl.java)：`registerTaskFpsCallback(int, Executor, TaskFpsCallback)` 与 `unregisterTaskFpsCallback(TaskFpsCallback)`，运行时反射调用。

该 API 报告注册 task 及其子 Surface 的 FPS，不是屏幕刷新率。目标 ROM 还需支持此 API、允许隐藏 API 调用并授予 `ACCESS_FPS_COUNTER`；不满足时显示不可用，不影响其他指标。实现不读取 SurfaceFlinger transaction 数，也不注入 native 库或用 Choreographer 伪造 FPS。
