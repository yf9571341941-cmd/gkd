package li.gkd.app.ui.upload

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import li.gkd.app.error.displayMessage
import li.gkd.app.network.GithubAppConfig
import li.gkd.app.network.GithubAppDeviceFlow
import li.gkd.app.network.GithubAppTokenStore
import li.gkd.app.network.GithubDeviceAuthorization
import li.gkd.app.network.GithubSnapshotUnauthorizedException
import li.gkd.app.network.GithubSnapshotUploadService
import li.gkd.app.network.GithubUserToken
import li.gkd.app.snapshot.SnapshotStore
import li.gkd.app.ui.component.GkAlertDialog
import li.gkd.app.ui.navigation.AppNavigator
import li.gkd.db.Snapshot

private sealed interface GithubAppSnapshotUploadDialog {
    data class Authorizing(
        val authorization: GithubDeviceAuthorization,
        val pollingIntervalSeconds: Int,
    ) : GithubAppSnapshotUploadDialog

    data class Uploading(
        val index: Int,
        val total: Int,
        val label: String,
    ) : GithubAppSnapshotUploadDialog

    data class Finished(
        val links: List<String>,
        val failures: List<Pair<String, String>>,
    ) : GithubAppSnapshotUploadDialog
}

/** Snapshot-only uploader. It never uses the legacy GKD Cookie uploader. */
class GithubAppSnapshotUploadState(
    private val scope: CoroutineScope,
    private val navigator: AppNavigator,
) {
    private val dialog = MutableStateFlow<GithubAppSnapshotUploadDialog?>(null)
    private var uploadJob: Job? = null
    private var finishedCallback: (() -> Unit)? = null

    fun startTask(snapshot: Snapshot): Boolean = start(listOf(snapshot))

    fun startBatchTask(snapshots: List<Snapshot>, onFinished: (() -> Unit)? = null): Boolean =
        start(snapshots, onFinished)

    private fun start(
        snapshots: List<Snapshot>,
        onFinished: (() -> Unit)? = null,
    ): Boolean {
        if (snapshots.isEmpty() || uploadJob != null || dialog.value != null) return false
        finishedCallback = onFinished
        uploadJob = scope.launch {
            val links = mutableListOf<String>()
            val failures = mutableListOf<Pair<String, String>>()
            try {
                val deviceFlow = GithubAppDeviceFlow()
                val storedToken = try {
                    GithubAppTokenStore.load()
                } catch (_: Exception) {
                    GithubAppTokenStore.clear()
                    null
                }
                var token: GithubUserToken
                if (storedToken == null) {
                    val authorization = deviceFlow.requestDeviceCode()
                    dialog.value = GithubAppSnapshotUploadDialog.Authorizing(
                        authorization,
                        authorization.pollingIntervalSeconds,
                    )
                    token = deviceFlow.awaitUserAuthorization(authorization) { interval ->
                        dialog.value = GithubAppSnapshotUploadDialog.Authorizing(authorization, interval)
                    }
                    GithubAppTokenStore.save(token)
                } else {
                    token = storedToken
                }

                val service = GithubSnapshotUploadService()
                snapshots.forEachIndexed { index, snapshot ->
                    dialog.value = GithubAppSnapshotUploadDialog.Uploading(
                        index = index + 1,
                        total = snapshots.size,
                        label = snapshot.appId,
                    )
                    val archive = SnapshotStore.createUploadArchive(snapshot.id)
                    try {
                        val bytes = withContext(Dispatchers.IO) { archive.file.readBytes() }
                        val archiveName = "snapshot-${snapshot.id}-${archive.screenshotModifiedAt}-${System.currentTimeMillis()}.zip"
                        val result = try {
                            service.upload(token.accessToken, archiveName, bytes)
                        } catch (_: GithubSnapshotUnauthorizedException) {
                            token = try {
                                deviceFlow.refresh(token)
                            } catch (refreshError: Exception) {
                                GithubAppTokenStore.clear()
                                throw refreshError
                            }
                            GithubAppTokenStore.save(token)
                            service.upload(token.accessToken, archiveName, bytes)
                        }
                        if (
                            !SnapshotStore.markPrivateRepoUploaded(
                                snapshotId = snapshot.id,
                                path = result.path,
                                sha = result.sha,
                                htmlUrl = result.htmlUrl,
                                screenshotModifiedAt = archive.screenshotModifiedAt,
                            )
                        ) {
                            throw IOException("快照在上传期间发生变化，已上传文件但未关联到本地记录")
                        }
                        links += result.htmlUrl ?: "https://github.com/${GithubAppConfig.PRIVATE_OWNER}/${GithubAppConfig.PRIVATE_SNAPSHOT_REPOSITORY}/blob/HEAD/${result.path}"
                    } finally {
                        SnapshotStore.deleteArchive(archive.file)
                    }
                }
                dialog.value = GithubAppSnapshotUploadDialog.Finished(links, failures)
            } catch (e: CancellationException) {
                dialog.value = null
                throw e
            } catch (e: Exception) {
                failures += ("上传失败" to e.displayMessage())
                dialog.value = GithubAppSnapshotUploadDialog.Finished(links, failures)
            } finally {
                uploadJob = null
            }
        }
        return true
    }

    private fun cancel() {
        uploadJob?.cancel()
        dialog.value = null
    }

    private fun close() {
        val completed = dialog.value is GithubAppSnapshotUploadDialog.Finished
        dialog.value = null
        if (completed) {
            finishedCallback?.invoke()
            finishedCallback = null
        }
    }

    @Composable
    fun Render() {
        val state by dialog.collectAsStateWithLifecycle()
        val clipboard = LocalClipboardManager.current
        when (val visible = state) {
            null -> Unit
            is GithubAppSnapshotUploadDialog.Authorizing -> {
                GkAlertDialog(
                    title = { Text("使用 GitHub 账号授权") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("请打开 GitHub 授权页面，并输入下面的一次性验证码：")
                            Text(
                                visible.authorization.userCode,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text("授权页面：${visible.authorization.verificationUri}")
                            Text("等待授权中，每 ${visible.pollingIntervalSeconds} 秒检查一次。")
                        }
                    },
                    onDismissRequest = ::cancel,
                    confirmButton = {
                        Row {
                            TextButton(onClick = {
                                clipboard.setText(AnnotatedString(visible.authorization.userCode))
                            }) { Text("复制验证码") }
                            TextButton(onClick = {
                                navigator.openWebPage(visible.authorization.verificationUri)
                            }) { Text("打开 GitHub") }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = ::cancel) { Text("取消") }
                    },
                )
            }
            is GithubAppSnapshotUploadDialog.Uploading -> {
                GkAlertDialog(
                    title = { Text("正在上传私有快照") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator()
                            Text("进度：${visible.index} / ${visible.total}")
                            Text(visible.label)
                        }
                    },
                    onDismissRequest = {},
                    confirmButton = {
                        TextButton(onClick = ::cancel) { Text("停止") }
                    },
                )
            }
            is GithubAppSnapshotUploadDialog.Finished -> {
                GkAlertDialog(
                    title = { Text(if (visible.failures.isEmpty()) "上传完成" else "上传结果") },
                    text = {
                        Column(
                            modifier = Modifier.padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (visible.links.isNotEmpty()) {
                                Text("成功上传：${visible.links.size} 个")
                                Text(visible.links.joinToString("\n"))
                            }
                            visible.failures.forEach { (label, message) ->
                                Text("$label：$message")
                            }
                        }
                    },
                    onDismissRequest = ::close,
                    confirmButton = {
                        Row {
                            if (visible.links.isNotEmpty()) {
                                TextButton(onClick = {
                                    clipboard.setText(AnnotatedString(visible.links.joinToString("\n")))
                                }) { Text("复制链接") }
                            }
                            TextButton(onClick = ::close) { Text("关闭") }
                        }
                    },
                )
            }
        }
    }
}
