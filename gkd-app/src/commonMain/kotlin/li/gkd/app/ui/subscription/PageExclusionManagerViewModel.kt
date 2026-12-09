package li.gkd.app.ui.subscription

import kotlinx.coroutines.flow.combine
import li.gkd.app.rule.RuleGroupConfigService
import li.gkd.app.rule.RuleGroupTarget
import li.gkd.app.subscription.RawSubscription
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.app.ui.state.BaseViewModel
import li.gkd.db.SubscriptionConfigStore

// Each record retains its originating subscription and rule-group target for safe restoration.
data class PageExclusionRecord(
    val subscription: RawSubscription,
    val target: RuleGroupTarget,
    val appId: String,
    val activityId: String,
    val appName: String,
    val groupName: String,
)

class PageExclusionManagerViewModel : BaseViewModel() {
    val records = combine(
        SubscriptionRepository.snapshotFlow,
        SubscriptionConfigStore.observe(),
    ) { loadable, configs ->
        val subscriptions = loadable.value?.subscriptions?.values.orEmpty()
        buildList {
            subscriptions.forEach { subscription ->
                configs.globalGroupConfigs
                    .filter { it.subsId == subscription.id }
                    .forEach groupLoop@{ config ->
                        val group = subscription.globalGroups.find { it.key == config.groupKey }
                            ?: return@groupLoop
                        val excluded = li.gkd.app.model.ExcludeData.parse(config.exclude)
                        excluded.activityIds.forEach { (appId, activityId) ->
                            val appName = subscription.apps.find { it.id == appId }?.name ?: appId
                            add(
                                PageExclusionRecord(
                                    subscription,
                                    RuleGroupTarget.Global(subscription.id, group.key),
                                    appId,
                                    activityId,
                                    appName,
                                    group.name,
                                ),
                            )
                        }
                    }
                configs.appGroupConfigs
                    .filter { it.subsId == subscription.id }
                    .forEach appGroupLoop@{ config ->
                        val group = subscription.getAppGroups(config.appId)
                            .find { it.key == config.groupKey } ?: return@appGroupLoop
                        val excluded = li.gkd.app.model.ExcludeData.parse(config.exclude)
                        excluded.activityIds
                            .filter { it.first == config.appId }
                            .forEach { (_, activityId) ->
                                val appName = subscription.apps.find { it.id == config.appId }?.name
                                add(
                                    PageExclusionRecord(
                                        subscription,
                                        RuleGroupTarget.App(subscription.id, config.appId, group.key),
                                        config.appId,
                                        activityId,
                                        appName ?: config.appId,
                                        group.name,
                                    ),
                                )
                            }
                    }
            }
        }.distinctBy { listOf(it.subscription.id, it.target, it.appId, it.activityId) }
            .sortedWith(compareBy<PageExclusionRecord>({ it.appName.lowercase() }, { it.activityId }))
    }

    suspend fun restore(record: PageExclusionRecord) {
        RuleGroupConfigService.setActivityExclusion(
            record.subscription,
            record.target,
            record.appId,
            record.activityId,
            expectedExcluded = true,
            excluded = false,
        )
    }

    suspend fun restoreAll(items: List<PageExclusionRecord>): RestoreSummary {
        var restored = 0
        var failed = 0
        items.forEach { item ->
            try {
                restore(item)
                restored++
            } catch (_: Exception) {
                failed++
            }
        }
        return RestoreSummary(restored, failed)
    }
}


data class RestoreSummary(val restored: Int, val failed: Int)
