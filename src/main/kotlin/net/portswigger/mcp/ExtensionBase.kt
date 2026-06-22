package net.portswigger.mcp

import burp.api.montoya.BurpExtension
import burp.api.montoya.MontoyaApi
import net.portswigger.mcp.config.ConfigUi
import net.portswigger.mcp.config.Dialogs
import net.portswigger.mcp.config.McpConfig
import net.portswigger.mcp.providers.ClaudeDesktopProvider
import net.portswigger.mcp.providers.ManualProxyInstallerProvider
import net.portswigger.mcp.providers.ProxyJarManager
import net.portswigger.mcp.registry.ToolRegistry
import net.portswigger.mcp.storage.GlobalToolStateStore
import net.portswigger.mcp.storage.ProjectAnalyticsStore
import net.portswigger.mcp.storage.ProjectHistoryStore
import javax.swing.JOptionPane.INFORMATION_MESSAGE
import javax.swing.SwingUtilities

@Suppress("unused")
class ExtensionBase : BurpExtension {

    override fun initialize(api: MontoyaApi) {
        api.extension().setName("Burp MCP Server")

        val projectStorage = api.persistence().extensionData()
        val config = McpConfig(projectStorage, api.logging())
        val globalToolStateStore = GlobalToolStateStore(api.persistence().preferences())
        val historyStore = ProjectHistoryStore(projectStorage)
        val analyticsStore = ProjectAnalyticsStore(projectStorage)
        val registry = ToolRegistry(
            globalStateStore = globalToolStateStore,
            historyStore = historyStore,
            analyticsStore = analyticsStore,
            config = config,
            logging = api.logging(),
            storageWarningSink = { threshold ->
                SwingUtilities.invokeLater {
                    Dialogs.showMessageDialog(
                        null,
                        "MCP History stored size has crossed $threshold GiB. Full inputs and agent-visible outputs are stored in this Burp project.",
                        INFORMATION_MESSAGE
                    )
                }
            }
        )
        val serverManager = KtorServerManager(api) { registry }

        val proxyJarManager = ProxyJarManager(api.logging())

        val configUi = ConfigUi(
            config = config,
            providers = listOf(
                ClaudeDesktopProvider(api.logging(), proxyJarManager),
                ManualProxyInstallerProvider(api.logging(), proxyJarManager),
            ),
            registry = registry,
            historyStore = historyStore,
            analyticsStore = analyticsStore,
            globalToolStateStore = globalToolStateStore
        )

        configUi.onEnabledToggled { enabled ->
            configUi.getConfig()

            if (enabled) {
                serverManager.start(config) { state ->
                    configUi.updateServerState(state)
                }
            } else {
                serverManager.stop { state ->
                    configUi.updateServerState(state)
                }
            }
        }

        api.userInterface().registerSuiteTab("MCP", configUi.component)

        api.extension().registerUnloadingHandler {
            serverManager.shutdown()
            configUi.cleanup()
            config.cleanup()
        }

        if (config.enabled) {
            serverManager.start(config) { state ->
                configUi.updateServerState(state)
            }
        }
    }
}
