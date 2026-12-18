package com.kaivoflow.feature.browser.mcp

import com.kaivoflow.feature.browser.BrowserViewModel
import com.kaivoflow.feature.browser.engine.BrowserEngine
import com.kaivoflow.core.browser.TabsState
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Process-local bridge between the browser UI/ViewModel and the group-scoped Browser MCP host.
 * The server must fail closed while the browser session is detached.
 */
@Singleton
class BrowserMcpSessionRegistry @Inject constructor(
    private val engine: BrowserEngine,
    private val access: BrowserMcpAccessStore,
) {
    @Volatile private var active: BrowserMcpSession? = null
    @Volatile private var owner: BrowserViewModel? = null

    fun attach(viewModel: BrowserViewModel) {
        owner = viewModel
        active = object : BrowserMcpSession {
            override fun snapshot(): TabsState = viewModel.tabs.value
            override suspend fun selectTab(tabId: String): Boolean {
                if (viewModel.tabs.value.tabs.none { it.id == tabId }) return false
                viewModel.selectTab(tabId)
                return true
            }
            override suspend fun closeTab(tabId: String): Boolean {
                if (viewModel.tabs.value.tabs.none { it.id == tabId }) return false
                viewModel.closeTab(tabId)
                return true
            }
            override suspend fun openTab(url: String, groupId: String): String? {
                if (viewModel.tabs.value.groups.none { it.id == groupId && !it.incognito }) return null
                return viewModel.newTab(url = url, incognito = false, select = false, groupId = groupId)
            }
        }
    }

    fun detach(viewModel: BrowserViewModel) {
        if (owner === viewModel) {
            active = null
            owner = null
        }
    }

    fun protocol(): BrowserMcpProtocol? {
        val session = active ?: return null
        return BrowserMcpProtocol(
            host = BrowserMcpController(engine, session),
            enabledGroups = access::enabledGroups,
            permissionMode = access::currentPermissionMode,
            groupSummaries = {
                val enabled = access.enabledGroups()
                val snapshot = session.snapshot()
                org.json.JSONArray().apply {
                    snapshot.groups.filter { !it.incognito && it.id in enabled }.forEach { group ->
                        val count = snapshot.tabs.count { it.groupId == group.id && !it.incognito }
                        put(org.json.JSONObject()
                            .put("groupId", group.id)
                            .put("name", group.displayName(snapshot.tabs.filter { it.groupId == group.id }))
                            .put("tabCount", count))
                    }
                }
            },
        )
    }

    fun isAttached(): Boolean = active != null
}
