package io.stari.monitor.next.diagnostics

import android.content.Context
import android.os.Bundle
import io.github.libxposed.service.HookedTarget
import io.github.libxposed.service.HotReloadResult
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import io.stari.monitor.next.BuildConfig
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.root.SystemUiIdentity
import io.stari.monitor.next.systemui.HostDisplayState
import io.stari.monitor.next.systemui.ReloadContract
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

internal data class SystemUiModuleStatus(
    val label: String = "等待框架状态",
    val canReload: Boolean = false,
    val restartSuggested: Boolean = false,
    val reloading: Boolean = false,
    val pid: Int? = null,
)

internal fun Monitor.State.isReloadBackendReady(): Boolean =
    backendVersion == BuildConfig.VERSION_NAME && sessionId.isNotBlank() && hasConfig()

/** The service SDK requires one listener for the entire app process. */
internal object SystemUiModule : XposedServiceHelper.OnServiceListener {
    private val services = MutableStateFlow<Set<XposedService>>(emptySet())

    init {
        XposedServiceHelper.registerListener(this)
    }

    override fun onServiceBind(service: XposedService) { services.update { it + service } }
    override fun onServiceDied(service: XposedService) { services.update { it - service } }

    private data class Running(val service: XposedService, val target: HookedTarget)

    private data class Observation(
        val framework: String,
        val frameworkBuild: Long,
        val pid: Int,
        val state: HookedTarget.State,
        val moduleBuild: Long,
    )

    private fun lookup(context: Context): Pair<SystemUiModuleStatus, Running?> {
        val connectedServices = services.value
        if (connectedServices.isEmpty()) return SystemUiModuleStatus("框架服务未连接") to null
        val systemUiUid = SystemUiIdentity.resolve(context)
        if (systemUiUid <= 0) return SystemUiModuleStatus("无法识别系统界面进程") to null
        var api102 = false
        var oldApi: Int? = null
        var failed = false
        val running = mutableMapOf<Observation, Running>()
        for (service in connectedServices) {
            try {
                val api = service.apiVersion
                if (api < XposedService.API_102) {
                    oldApi = maxOf(oldApi ?: api, api)
                    continue
                }
                val targets = service.runningTargets.filter {
                    it.processName == ReloadContract.PROCESS && it.uid == systemUiUid
                }
                api102 = true
                if (targets.isEmpty()) continue
                val framework = service.frameworkName
                val frameworkBuild = service.frameworkVersionCode
                for (target in targets) {
                    // Vector can repeat the same report through multiple service connections.
                    // Keep the service and handle from the same call.
                    val observation = Observation(framework, frameworkBuild, target.pid, target.state, target.loadedVersionCode)
                    running[observation] = Running(service, target)
                }
            } catch (error: RuntimeException) {
                failed = true
                DiagnosticLog.error("xposed-service", "Reading running targets failed", error)
            }
        }
        if (running.size > 1) return SystemUiModuleStatus("框架报告的 SystemUI 状态不一致") to null
        val selected = running.values.singleOrNull()
        if (selected == null) {
            val label = when {
                failed -> "框架状态读取失败"
                api102 -> "框架未报告已加载的 SystemUI 模块"
                oldApi != null -> "框架 API $oldApi，最低需要 API 102"
                else -> "框架服务未连接"
            }
            return SystemUiModuleStatus(label) to null
        }
        val target = selected.target
        val loaded = target.loadedVersionCode
        val status = when (target.state) {
            HookedTarget.State.UP_TO_DATE -> SystemUiModuleStatus("已加载当前版本 · $loaded")
            HookedTarget.State.RELOADING -> SystemUiModuleStatus("框架正在重新加载 · $loaded", reloading = true)
            HookedTarget.State.FAILED -> SystemUiModuleStatus("上次重新加载失败 · $loaded", restartSuggested = true)
            HookedTarget.State.STALE -> when {
                loaded < ReloadContract.FIRST_RELOADABLE_BUILD ->
                    SystemUiModuleStatus("仍在运行旧版 · $loaded · 需重启 SystemUI", restartSuggested = true)
                loaded > BuildConfig.VERSION_CODE ->
                    SystemUiModuleStatus("需重启系统界面 · $loaded", restartSuggested = true)
                loaded == BuildConfig.VERSION_CODE.toLong() ->
                    SystemUiModuleStatus("同版本已重新安装 · $loaded", canReload = true)
                else -> SystemUiModuleStatus("仍在运行旧版 · $loaded", canReload = true)
            }
        }
        return status.copy(pid = target.pid) to selected
    }

    suspend fun status(context: Context): SystemUiModuleStatus = withContext(Dispatchers.IO) { lookup(context).first }

    fun observeStatus(context: Context, poll: Boolean) = if (poll) {
        // The service can stay bound while SystemUI exits and reloads the module.
        combine(services, flow {
            while (true) {
                emit(Unit)
                delay(3_000)
            }
        }) { _, _ -> status(context) }.distinctUntilChanged()
    } else {
        services.map { status(context) }.distinctUntilChanged()
    }

    suspend fun reload(
        context: Context,
        token: String,
        checkBackend: () -> Boolean,
        onRequest: (Int) -> Unit,
    ) {
        val result = CompletableDeferred<HotReloadResult>()
        withContext(Dispatchers.IO) {
            val (status, running) = lookup(context)
            if (!status.canReload || running == null) throw IOException("SystemUI 加载状态已变化")
            if (!checkBackend()) throw IOException("请先连接当前版本的 Root 后端")
            val extras = Bundle().apply { putString(ReloadContract.TOKEN, token) }
            running.service.hotReloadModule(running.target, extras) { _, outcome -> result.complete(outcome) }
            onRequest(running.target.pid)
        }
        val outcome = result.await()
        val error = when (outcome.status()) {
            HotReloadResult.Status.SUCCEEDED -> return
            HotReloadResult.Status.FAILED -> if (outcome.message() == null) "旧模块拒绝重新加载" else "框架重新加载失败"
            HotReloadResult.Status.UNSUPPORTED -> "当前框架无法热重载此目标"
            HotReloadResult.Status.IN_PROGRESS -> "框架已有重新加载请求"
            HotReloadResult.Status.PROCESS_DIED -> "重新加载期间 SystemUI 进程退出"
        }
        DiagnosticLog.event("xposed-service", "Reload ${outcome.status()}: ${outcome.message().orEmpty()}")
        throw IOException(error)
    }
}

internal fun confirmsReload(
    backend: Monitor.State,
    host: Monitor.HostReport?,
    session: String,
    token: String,
    requestedAt: Long,
    now: Long,
): Boolean {
    if (host == null || host.reloadToken != token || host.boottimeMs !in requestedAt..now ||
        host.version != "${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}" ||
        backend.backendVersion != BuildConfig.VERSION_NAME || backend.sessionId != session ||
        !backend.hasConfig() || !host.hasDisplay()
    ) return false
    val report = host.display
    if (report.appliedRevision != backend.revision || host.mode != backend.config.displayMode) return false
    val display = HostDisplayState.resolve(backend.config, null, report.landscape, report.charging)
    if (display.expectedItems != report.expectedItemsList) return false
    return if (display.hiddenReason(report.interactive) != null) {
        !host.attached && report.displayedItemsCount == 0
    } else {
        host.attached && report.displayedItemsList.toSet() == display.expectedItems.toSet()
    }
}
