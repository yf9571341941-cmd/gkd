package li.gkd.app.ui.subscription

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.share.launchUi
import li.gkd.app.util.ToastUtils

@Composable
fun PageExclusionManagerPage() {
    val mainVm = MainViewModel.requireCurrent()
    val vm = viewModel { PageExclusionManagerViewModel() }
    val records by vm.records.collectAsStateWithLifecycle(emptyList())
    var query by remember { mutableStateOf("") }
    val visible = remember(records, query) {
        records.filter {
            it.appName.contains(query, true) ||
                it.appId.contains(query, true) ||
                it.activityId.contains(query, true) ||
                it.groupName.contains(query, true) ||
                it.subscription.name.contains(query, true)
        }
    }
    GkScaffold(
        topBar = {
            GkTopAppBar(
                navigationIcon = {
                    TextButton(onClick = mainVm.navigator::pop) { Text("返回") }
                },
                title = { Text("排除页面管理") },
                actions = {
                    Row {
                        TextButton(
                            enabled = visible.isNotEmpty(),
                            onClick = {
                                vm.scope.launchUi {
                                    runCatching { vm.restoreAll(visible) }
                                        .onSuccess { ToastUtils.show("恢复成功 ${it.restored} 条，失败 ${it.failed} 条") }
                                        .onFailure { ToastUtils.show("恢复失败：${it.message ?: "未知错误"}") }
                                }
                            },
                        ) { Text("恢复筛选结果") }
                        TextButton(
                            enabled = records.isNotEmpty(),
                            onClick = {
                                vm.scope.launchUi {
                                    runCatching { vm.restoreAll(records) }
                                        .onSuccess { ToastUtils.show("恢复成功 ${it.restored} 条，失败 ${it.failed} 条") }
                                        .onFailure { ToastUtils.show("恢复失败：${it.message ?: "未知错误"}") }
                                }
                            },
                        ) { Text("全部恢复") }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("搜索应用、页面、规则组或订阅") },
            )
            Text("共 ${records.size} 条排除记录")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(visible, key = { "${it.subscription.id}:${it.target}:${it.appId}/${it.activityId}" }) { item ->
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(item.appName, style = MaterialTheme.typography.titleMedium)
                        Text(item.activityId, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${item.subscription.name} · ${item.groupName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            Button(onClick = {
                                vm.scope.launchUi {
                                    runCatching { vm.restore(item) }
                                        .onSuccess { ToastUtils.show("已恢复该页面排除") }
                                        .onFailure { ToastUtils.show("恢复失败：${it.message ?: "配置已变化"}") }
                                }
                            }) { Text("恢复") }
                        }
                    }
                }
            }
        }
    }
}
