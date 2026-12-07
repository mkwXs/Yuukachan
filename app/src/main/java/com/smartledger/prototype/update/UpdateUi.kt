package com.smartledger.prototype.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.smartledger.prototype.BuildConfig
import com.smartledger.prototype.R
import com.smartledger.prototype.YuukaMascot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val Context.updatePreferences by preferencesDataStore("app_update_preferences")
private val lastCheckDate = stringPreferencesKey("last_automatic_check_date")
private val updateDateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

internal class UpdateController(context: Context, private val scope: CoroutineScope) {
    private val application = context.applicationContext
    private val repository = UpdateRepository(BuildConfig.RELEASE_REPOSITORY)
    private val downloader = UpdateDownload(File(application.cacheDir, "updates"))
    val installer = UpdateInstaller(application)
    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var openWhenFound = false
    private var hasInterruptedDownload = false

    var available by mutableStateOf<UpdateInfo?>(null)
        private set
    var dialogOpen by mutableStateOf(false)
        private set
    var status by mutableStateOf("当前版本 v${BuildConfig.VERSION_NAME}")
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var downloading by mutableStateOf(false)
        private set
    var cancelling by mutableStateOf(false)
        private set
    var readyFile by mutableStateOf<File?>(null)
        private set
    var automaticInstall by mutableStateOf(false)
        private set
    var installPermissionNeeded by mutableStateOf(false)
        private set
    val progress = MutableStateFlow(0L)

    fun check(manual: Boolean) {
        if (downloading || readyFile != null || manual && available != null && hasInterruptedDownload) {
            if (manual) dialogOpen = true
            return
        }
        if (manual) {
            openWhenFound = true
            status = "正在检查更新…"
        }
        if (checkJob?.isActive == true) return
        checkJob = scope.launch {
            if (!manual && !reserveDailyCheck() && !openWhenFound) return@launch
            val result = repository.check(BuildConfig.VERSION_CODE)
            when (result) {
                UpdateCheck.Current -> {
                    available = null
                    dialogOpen = false
                    status = "已是最新版本 · v${BuildConfig.VERSION_NAME}"
                }
                is UpdateCheck.Available -> {
                    if (available?.sha256 != result.info.sha256) hasInterruptedDownload = false
                    available = result.info
                    status = "发现新版本 v${result.info.versionName}"
                    error = null
                    dialogOpen = true
                }
                is UpdateCheck.Failed -> status = result.problem.message
            }
            openWhenFound = false
        }
    }

    private suspend fun reserveDailyCheck(): Boolean {
        val today = LocalDate.now().toString()
        var reserved = false
        try {
            application.updatePreferences.edit { values ->
                if (values[lastCheckDate] != today) {
                    values[lastCheckDate] = today
                    reserved = true
                }
            }
        } catch (_: IOException) {
            return true
        }
        return reserved
    }

    fun download() {
        val info = available ?: return
        if (downloadJob?.isCompleted == false) return
        error = null
        installPermissionNeeded = false
        downloading = true
        cancelling = false
        progress.value = 0
        downloadJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var file: File? = null
            try {
                file = downloader.download(info) { progress.value = it }
                installer.verify(file, info)
                readyFile = file
                hasInterruptedDownload = false
                automaticInstall = true
            } catch (failure: UpdateException) {
                currentCoroutineContext().ensureActive()
                file?.delete()
                hasInterruptedDownload = true
                error = failure.problem.message
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                file?.delete()
                hasInterruptedDownload = true
                error = UpdateProblem.NETWORK.message
            } catch (_: SecurityException) {
                file?.delete()
                error = UpdateProblem.PACKAGE.message
            } finally {
                cancelling = false
                downloading = false
            }
        }
    }

    fun cancelDownload() {
        if (!downloading || cancelling) return
        cancelling = true
        hasInterruptedDownload = true
        downloadJob?.cancel()
        error = "已取消下载，可以重新下载。"
    }

    fun dismiss() {
        cancelDownload()
        automaticInstall = false
        dialogOpen = false
    }

    fun requestInstallation(launch: (android.content.Intent) -> Unit) {
        automaticInstall = false
        val file = readyFile ?: return
        if (!file.isFile) {
            readyFile = null
            installPermissionNeeded = false
            error = "下载缓存已清理，请重新下载。"
            return
        }
        try {
            installPermissionNeeded = !installer.canInstall()
            if (!installPermissionNeeded) {
                error = null
                launch(installer.systemInstaller(file))
            }
        } catch (_: ActivityNotFoundException) {
            error = UpdateProblem.INSTALLER.message
        } catch (_: IllegalArgumentException) {
            error = UpdateProblem.INSTALLER.message
        } catch (_: SecurityException) {
            error = UpdateProblem.INSTALLER.message
        }
    }

    fun installationResult(resultCode: Int) {
        if (resultCode != Activity.RESULT_OK) error = "安装未完成。APK 已保留，可以再次安装。"
    }

    fun permissionSettingsFailed() {
        error = "无法打开安装授权设置，请在系统设置中允许 Yuukachan 安装应用。"
    }
}

@Composable
internal fun rememberUpdateController(): UpdateController {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val controller = remember(context, scope) { UpdateController(context, scope) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) controller.check(manual = false)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return controller
}

@Composable
internal fun UpdatePrompt(controller: UpdateController, allowDialog: Boolean) {
    val installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        controller.installationResult(it.resultCode)
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        controller.requestInstallation(installer::launch)
    }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val info = controller.available ?: return
    if (!controller.dialogOpen || !allowDialog || !lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) return

    val context = LocalContext.current
    val progress by controller.progress.collectAsState()
    LaunchedEffect(controller.automaticInstall) {
        if (controller.automaticInstall) controller.requestInstallation(installer::launch)
    }

    AlertDialog(
        onDismissRequest = controller::dismiss,
        shape = MaterialTheme.shapes.large,
        title = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                YuukaMascot(R.drawable.yuuka_seated, Modifier.size(64.dp))
                Column {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium)
                    Text("更新至 v${info.versionName}", color = MaterialTheme.colorScheme.primary)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UpdateDetail("当前版本", "v${BuildConfig.VERSION_NAME}")
                UpdateDetail("最新版本", "v${info.versionName}")
                UpdateDetail("发布时间", updateDateFormat.format(info.publishedAt.atZone(ZoneId.systemDefault())))
                UpdateDetail("APK 大小", Formatter.formatFileSize(context, info.apkSizeBytes))
                HorizontalDivider()
                Text("更新内容", style = MaterialTheme.typography.titleSmall)
                Text(info.releaseNotes.ifBlank { "本次发布未附更新日志。" })
                if (controller.downloading) {
                    val fraction = (progress.toDouble() / info.apkSizeBytes).coerceIn(0.0, 1.0)
                    LinearProgressIndicator(progress = { fraction.toFloat() }, modifier = Modifier.fillMaxWidth())
                    Text(when {
                        controller.cancelling -> "正在取消下载…"
                        progress == info.apkSizeBytes -> "正在验证 APK…"
                        else -> "正在下载 ${(fraction * 100).toInt()}%"
                    })
                }
                if (controller.installPermissionNeeded) {
                    Text("Android 需要你授权 Yuukachan 安装此 APK。授权后，系统仍会询问是否安装。")
                }
                controller.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                controller.downloading -> TextButton(onClick = controller::cancelDownload, enabled = !controller.cancelling) { Text("取消下载") }
                controller.installPermissionNeeded -> Button(onClick = {
                    try {
                        settings.launch(controller.installer.permissionSettings())
                    } catch (_: ActivityNotFoundException) {
                        controller.permissionSettingsFailed()
                    } catch (_: SecurityException) {
                        controller.permissionSettingsFailed()
                    }
                }) { Text("去授权") }
                controller.readyFile != null -> Button(onClick = {
                    controller.requestInstallation(installer::launch)
                }) { Text("安装更新") }
                else -> Button(onClick = controller::download) { Text(if (controller.error == null) "立即更新" else "重新下载") }
            }
        },
        dismissButton = { TextButton(onClick = controller::dismiss) { Text("暂不更新") } },
    )
}

@Composable
private fun UpdateDetail(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value)
    }
}
