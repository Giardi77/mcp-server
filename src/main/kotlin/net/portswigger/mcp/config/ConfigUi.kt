package net.portswigger.mcp.config

import io.ktor.util.network.UnresolvedAddressException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.portswigger.mcp.ServerState
import net.portswigger.mcp.Swing
import net.portswigger.mcp.config.components.*
import net.portswigger.mcp.providers.Provider
import net.portswigger.mcp.registry.ProviderRuntimeState
import net.portswigger.mcp.registry.ToolDescriptor
import net.portswigger.mcp.registry.ToolRegistry
import net.portswigger.mcp.storage.GlobalToolStateStore
import net.portswigger.mcp.storage.HistoryEvent
import net.portswigger.mcp.storage.ProjectAnalyticsStore
import net.portswigger.mcp.storage.ProjectHistoryStore
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import java.awt.FlowLayout
import java.awt.GridLayout
import javax.swing.*
import javax.swing.Box.createHorizontalStrut
import javax.swing.Box.createVerticalBox
import javax.swing.Box.createVerticalGlue
import javax.swing.Box.createVerticalStrut
import javax.swing.JOptionPane.ERROR_MESSAGE
import javax.swing.JOptionPane.OK_CANCEL_OPTION
import javax.swing.table.DefaultTableModel

class ConfigUi(
    private val config: McpConfig,
    private val providers: List<Provider>,
    private val registry: ToolRegistry,
    private val historyStore: ProjectHistoryStore,
    private val analyticsStore: ProjectAnalyticsStore,
    private val globalToolStateStore: GlobalToolStateStore
) {

    private val panel = JPanel(BorderLayout())
    val component: JComponent get() = panel

    private val listenerHandles = mutableListOf<ListenerHandle>()

    private val enabledToggle: ToggleSwitch = Design.createToggleSwitch(false) { enabled ->
        if (suppressToggleEvents) return@createToggleSwitch

        if (enabled) {
            ConfigValidation.validateServerConfig(hostField.text, portField.text)?.let { error ->
                validationErrorLabel.text = error
                validationErrorLabel.isVisible = true
                suppressToggleEvents = true
                enabledToggle.setState(false, animate = true)
                suppressToggleEvents = false
                return@createToggleSwitch
            }
        }

        validationErrorLabel.isVisible = false
        config.enabled = enabled
        toggleListener?.invoke(enabled)
    }
    private val validationErrorLabel = WarningLabel()
    private val hostField = JTextField(15)
    private val portField = JTextField(5)
    private val maxPageSizeField = JTextField(5)
    private val providerTimeoutField = JTextField(5)
    private val reinstallNotice = WarningLabel("Make sure to reinstall after changing server settings")

    private lateinit var serverConfigurationPanel: ServerConfigurationPanel
    private lateinit var advancedOptionsPanel: AdvancedOptionsPanel
    private lateinit var autoApproveTargetsPanel: AutoApproveTargetsPanel
    private lateinit var installationPanel: InstallationPanel
    private lateinit var toolListPanel: JPanel
    private lateinit var providerListPanel: JPanel
    private lateinit var analyticsPanel: JPanel
    private lateinit var bridgeWarning: WarningLabel
    private lateinit var historyTableModel: DefaultTableModel
    private lateinit var historyTable: JTable
    private lateinit var historyDetail: JTextArea

    private var toggleListener: ((Boolean) -> Unit)? = null
    private var suppressToggleEvents: Boolean = false
    private val selectedHistoryToolIds = linkedSetOf<String>()
    private var loadedHistoryRows = 0
    private val historyPageSize = 50

    private val prettyJson = Json { prettyPrint = true }

    private val dataAccessRefreshListener: () -> Unit = {
        SwingUtilities.invokeLater {
            serverConfigurationPanel.updateDataAccessCheckboxes()
        }
    }

    init {
        enabledToggle.setState(config.enabled, animate = false)
        hostField.text = config.host
        portField.text = config.port.toString()
        maxPageSizeField.text = config.maxPageSize.toString()
        providerTimeoutField.text = config.providerToolTimeoutSeconds.toString()

        initializeComponents()
        buildUi()
        refreshDashboard()
        reloadHistory()
    }

    private fun initializeComponents() {
        serverConfigurationPanel = ServerConfigurationPanel(
            config = config, enabledToggle = enabledToggle, validationErrorLabel = validationErrorLabel
        )

        advancedOptionsPanel = AdvancedOptionsPanel(
            hostField = hostField, portField = portField, reinstallNotice = reinstallNotice
        )

        autoApproveTargetsPanel = AutoApproveTargetsPanel(config = config)

        installationPanel = InstallationPanel(
            config = config, providers = providers, reinstallNotice = reinstallNotice, parentComponent = panel
        )

        toolListPanel = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        providerListPanel = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        analyticsPanel = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        bridgeWarning = WarningLabel()

        setupConfigListeners()
    }

    private fun setupConfigListeners() {
        listenerHandles.add(config.addDataAccessChangeListener(dataAccessRefreshListener))
        listenerHandles.add(registry.addChangeListener {
            SwingUtilities.invokeLater {
                refreshDashboard()
                refreshHistoryFilterDefaults()
            }
        })
    }

    fun cleanup() {
        listenerHandles.forEach { it.remove() }
        listenerHandles.clear()

        if (::autoApproveTargetsPanel.isInitialized) {
            autoApproveTargetsPanel.cleanup()
        }
    }

    fun onEnabledToggled(listener: (Boolean) -> Unit) {
        toggleListener = listener
    }

    fun getConfig(): McpConfig {
        config.host = hostField.text
        portField.text.toIntOrNull()?.let { config.port = it }
        maxPageSizeField.text.toIntOrNull()?.takeIf { it > 0 }?.let { config.maxPageSize = it }
        providerTimeoutField.text.toIntOrNull()?.takeIf { it > 0 }?.let { config.providerToolTimeoutSeconds = it }
        return config
    }

    fun updateServerState(state: ServerState) {
        CoroutineScope(Dispatchers.Swing).launch {
            suppressToggleEvents = true

            val enableAdvancedOptions = state is ServerState.Stopped || state is ServerState.Failed
            if (::advancedOptionsPanel.isInitialized) {
                advancedOptionsPanel.setFieldsEnabled(enableAdvancedOptions)
            }

            when (state) {
                ServerState.Starting, ServerState.Stopping -> {
                    enabledToggle.isEnabled = false
                }

                ServerState.Running -> {
                    enabledToggle.isEnabled = true
                    enabledToggle.setState(true, animate = false)
                }

                ServerState.Stopped -> {
                    enabledToggle.isEnabled = true
                    enabledToggle.setState(false, animate = false)
                }

                is ServerState.Failed -> {
                    enabledToggle.isEnabled = true
                    enabledToggle.setState(false, animate = false)

                    val friendlyMessage = when (state.exception) {
                        is UnresolvedAddressException -> "Unable to resolve address"
                        else -> state.exception.message ?: state.exception.javaClass.simpleName
                    }

                    Dialogs.showMessageDialog(
                        panel, "Failed to start Burp MCP Server: $friendlyMessage", ERROR_MESSAGE
                    )
                }
            }

            suppressToggleEvents = false
            refreshDashboard()
        }
    }

    private fun buildUi() {
        val tabs = JTabbedPane()
        tabs.addTab("Dashboard", createDashboardTab())
        tabs.addTab("History", createHistoryTab())
        tabs.addTab("Docs", createDocsTab())
        panel.add(tabs, BorderLayout.CENTER)
    }

    private fun createDashboardTab(): JComponent {
        val content = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            background = Design.Colors.surface
            border = BorderFactory.createEmptyBorder(Design.Spacing.LG, Design.Spacing.LG, Design.Spacing.LG, Design.Spacing.LG)
        }

        content.add(header("Burp MCP Server", "Dashboard for server settings, tools, providers, and lifetime project analytics."))
        content.add(createVerticalStrut(Design.Spacing.LG))
        content.add(section("Server", serverConfigurationPanel))
        content.add(createVerticalStrut(Design.Spacing.MD))
        content.add(section("Core pagination and provider settings", createRuntimeSettingsPanel()))
        content.add(createVerticalStrut(Design.Spacing.MD))
        content.add(section("Auto-approval targets", autoApproveTargetsPanel))
        content.add(createVerticalStrut(Design.Spacing.MD))
        content.add(section("Advanced", advancedOptionsPanel))
        content.add(createVerticalStrut(Design.Spacing.MD))
        content.add(bridgeWarning)
        content.add(section("Tools", JScrollPane(toolListPanel).apply { preferredSize = Dimension(700, 260) }))
        content.add(createVerticalStrut(Design.Spacing.MD))
        content.add(section("Providers", JScrollPane(providerListPanel).apply { preferredSize = Dimension(700, 180) }))
        content.add(createVerticalStrut(Design.Spacing.MD))
        content.add(section("Analytics", analyticsPanel))
        content.add(createVerticalGlue())
        content.add(reinstallNotice)
        content.add(createVerticalStrut(10))
        content.add(installationPanel)

        return JScrollPane(content).apply {
            border = null
            verticalScrollBar.unitIncrement = 16
        }
    }

    private fun createRuntimeSettingsPanel(): JPanel {
        return JPanel(GridLayout(2, 2, Design.Spacing.SM, Design.Spacing.SM)).apply {
            background = Design.Colors.surface
            add(JLabel("Core max page size"))
            add(maxPageSizeField)
            add(JLabel("Provider timeout seconds"))
            add(providerTimeoutField)
        }
    }

    private fun createHistoryTab(): JComponent {
        historyTableModel = object : DefaultTableModel(arrayOf("ID", "Timestamp", "Tool name", "Provider", "Status", "Duration", "Input size", "Output size"), 0) {
            override fun isCellEditable(row: Int, column: Int): Boolean = false
        }
        historyTable = JTable(historyTableModel).apply {
            setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
            selectionModel.addListSelectionListener {
                val row = selectedRow
                if (row >= 0) {
                    val modelRow = convertRowIndexToModel(row)
                    val id = historyTableModel.getValueAt(modelRow, 0) as Long
                    showHistoryDetail(id)
                }
            }
        }
        applyColumnVisibility()

        val tableScroll = JScrollPane(historyTable).apply {
            verticalScrollBar.addAdjustmentListener {
                val bar = verticalScrollBar
                if (!it.valueIsAdjusting && bar.value + bar.visibleAmount >= bar.maximum - 20) {
                    loadMoreHistory()
                }
            }
        }

        historyDetail = JTextArea().apply {
            isEditable = false
            font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        }

        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(Design.createOutlinedButton("Tool filter").apply { addActionListener { showToolFilterMenu(this) } })
            add(Design.createOutlinedButton("Columns").apply { addActionListener { showColumnMenu(this) } })
            add(createHorizontalStrut(Design.Spacing.LG))
            add(Design.createFilledButton("Flush history").apply { addActionListener { flushHistory() } })
        }

        val left = JPanel(BorderLayout()).apply {
            add(toolbar, BorderLayout.NORTH)
            add(tableScroll, BorderLayout.CENTER)
        }
        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, JScrollPane(historyDetail)).apply {
            resizeWeight = 0.55
        }
        return split
    }

    private fun createDocsTab(): JComponent {
        val box = createVerticalBox().apply {
            border = BorderFactory.createEmptyBorder(Design.Spacing.LG, Design.Spacing.LG, Design.Spacing.LG, Design.Spacing.LG)
            add(header("MCP setup", "Static offline setup notes for this fork."))
            add(createVerticalStrut(Design.Spacing.MD))
            add(JTextArea(
                """
                1. Build and install this forked Burp extension.
                2. Enable the MCP server on the Dashboard tab.
                3. Configure your MCP client to connect to the Dashboard host and port.
                4. Use Dashboard to enable or disable tools and approve local providers.
                5. Use History to review full MCP tool inputs and agent-visible JSON outputs.
                """.trimIndent()
            ).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                background = Design.Colors.surface
            })
            add(createVerticalStrut(Design.Spacing.MD))
            add(Anchor("Fork repository", "https://github.com/Giardi77/mcp-server"))
        }
        return JScrollPane(box).apply { border = null }
    }

    private fun refreshDashboard() {
        refreshTools()
        refreshProviders()
        refreshAnalytics()
        bridgeWarning.text = registry.bridgeError?.let { "Provider registration unavailable: $it" } ?: ""
        bridgeWarning.isVisible = registry.bridgeError != null
    }

    private fun refreshTools() {
        toolListPanel.removeAll()
        val analytics = analyticsStore.summary().perTool
        registry.listAllTools().groupBy { it.providerDisplayName }.forEach { (providerName, tools) ->
            toolListPanel.add(JLabel(providerName).apply { font = Design.Typography.titleMedium })
            tools.forEach { tool ->
                val row = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
                    val checkBox = JCheckBox(tool.name, tool.enabled).apply {
                        addActionListener { registry.setToolEnabled(tool.toolId, isSelected) }
                    }
                    add(checkBox)
                    val status = buildToolStatus(tool)
                    add(JLabel(status))
                    analytics[tool.toolId]?.let { stats -> add(JLabel("calls=${stats.calls}, failures=${stats.technicalFailures}")) }
                    tool.rejectionReason?.let { add(JLabel(it)) }
                    toolTipText = tool.description
                }
                toolListPanel.add(row)
            }
            toolListPanel.add(createVerticalStrut(Design.Spacing.SM))
        }
        toolListPanel.revalidate()
        toolListPanel.repaint()
    }

    private fun refreshProviders() {
        providerListPanel.removeAll()
        val summaries = registry.providerSummaries()
        if (summaries.isEmpty()) {
            providerListPanel.add(JLabel("No providers registered."))
        }
        summaries.forEach { provider ->
            val row = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
                add(JLabel("${provider.displayName} (${provider.providerId}) ${provider.version}: ${provider.state}"))
                if (provider.state == ProviderRuntimeState.PENDING || provider.state == ProviderRuntimeState.REVOKED) {
                    add(Design.createOutlinedButton("Approve").apply { addActionListener { registry.approveProvider(provider.providerId) } })
                }
                if (provider.state == ProviderRuntimeState.APPROVED_LIVE || provider.state == ProviderRuntimeState.APPROVED_UNAVAILABLE) {
                    add(Design.createOutlinedButton("Revoke").apply { addActionListener { registry.revokeProvider(provider.providerId) } })
                }
                add(Design.createOutlinedButton("Advanced cleanup").apply {
                    addActionListener {
                        val result = Dialogs.showConfirmDialog(panel, "Remove provider ${provider.providerId} and release reserved tool names?", OK_CANCEL_OPTION)
                        if (result == JOptionPane.OK_OPTION) registry.cleanupProvider(provider.providerId)
                    }
                })
            }
            providerListPanel.add(row)
            provider.tools.forEach { tool ->
                providerListPanel.add(JLabel("  ${tool.name}: ${buildToolStatus(tool)}${tool.rejectionReason?.let { " - $it" } ?: ""}"))
            }
        }
        providerListPanel.revalidate()
        providerListPanel.repaint()
    }

    private fun refreshAnalytics() {
        analyticsPanel.removeAll()
        val summary = analyticsStore.summary()
        analyticsPanel.add(JLabel("Total calls: ${summary.totalCalls}"))
        analyticsPanel.add(JLabel("Technical failures: ${summary.technicalFailures}"))
        analyticsPanel.add(JLabel("Top tools: ${summary.topTools.joinToString { "${it.toolName} (${it.calls})" }.ifBlank { "none" }}"))
        analyticsPanel.add(JLabel("History row count: ${historyStore.rowCount()}"))
        analyticsPanel.add(JLabel("Approximate stored history size: ${formatDecimalSize(historyStore.approximateStoredSizeBytes())}"))
        analyticsPanel.revalidate()
        analyticsPanel.repaint()
    }

    private fun refreshHistoryFilterDefaults() {
        if (selectedHistoryToolIds.isEmpty()) {
            selectedHistoryToolIds.addAll(registry.listAllTools().map { it.toolId })
        }
    }

    private fun reloadHistory() {
        if (!::historyTableModel.isInitialized) return
        refreshHistoryFilterDefaults()
        loadedHistoryRows = 0
        historyTableModel.rowCount = 0
        loadMoreHistory()
    }

    private fun loadMoreHistory() {
        val filter = selectedHistoryToolIds.takeIf { it.isNotEmpty() }?.toSet()
        val rows = historyStore.listMetadata(loadedHistoryRows, historyPageSize, filter)
        rows.forEach { row ->
            historyTableModel.addRow(arrayOf<Any?>(row.id, row.timestamp, row.toolName, row.providerName, row.status, row.durationMs, row.inputSizeBytes, row.outputSizeBytes))
        }
        loadedHistoryRows += rows.size
    }

    private fun showHistoryDetail(id: Long) {
        val event: HistoryEvent = historyStore.readEvent(id) ?: return
        historyDetail.text = prettyJson.encodeToString(event)
        historyDetail.caretPosition = 0
    }

    private fun showToolFilterMenu(invoker: JComponent) {
        val menu = JPopupMenu()
        registry.listAllTools().groupBy { it.providerDisplayName }.forEach { (providerName, tools) ->
            menu.add(JLabel(providerName))
            tools.forEach { tool ->
                menu.add(JCheckBoxMenuItem(tool.name, selectedHistoryToolIds.isEmpty() || tool.toolId in selectedHistoryToolIds).apply {
                    addActionListener {
                        if (isSelected) selectedHistoryToolIds.add(tool.toolId) else selectedHistoryToolIds.remove(tool.toolId)
                        reloadHistory()
                    }
                })
            }
        }
        menu.show(invoker, 0, invoker.height)
    }

    private fun showColumnMenu(invoker: JComponent) {
        val menu = JPopupMenu()
        val columns = listOf("timestamp" to 1, "tool" to 2, "provider" to 3, "status" to 4, "duration" to 5, "inputSize" to 6, "outputSize" to 7)
        val state = globalToolStateStore.getState().ui.historyColumns
        columns.forEach { (name, _) ->
            menu.add(JCheckBoxMenuItem(name, state[name] != false).apply {
                addActionListener {
                    globalToolStateStore.setHistoryColumnVisible(name, isSelected)
                    applyColumnVisibility()
                }
            })
        }
        menu.show(invoker, 0, invoker.height)
    }

    private fun applyColumnVisibility() {
        if (!::historyTable.isInitialized) return
        val columns = mapOf("timestamp" to 1, "tool" to 2, "provider" to 3, "status" to 4, "duration" to 5, "inputSize" to 6, "outputSize" to 7)
        val state = globalToolStateStore.getState().ui.historyColumns
        columns.forEach { (name, index) ->
            val column = historyTable.columnModel.getColumn(index)
            val visible = state[name] != false
            column.minWidth = if (visible) 15 else 0
            column.maxWidth = if (visible) Int.MAX_VALUE else 0
            column.preferredWidth = if (visible) 100 else 0
        }
        historyTable.columnModel.getColumn(0).minWidth = 0
        historyTable.columnModel.getColumn(0).maxWidth = 0
    }

    private fun flushHistory() {
        val result = Dialogs.showConfirmDialog(
            panel,
            "Flush MCP History? Full history rows are removed immediately. Lifetime analytics are not reset.",
            OK_CANCEL_OPTION
        )
        if (result == JOptionPane.OK_OPTION) {
            historyStore.flush()
            reloadHistory()
            refreshAnalytics()
        }
    }

    private fun buildToolStatus(tool: ToolDescriptor): String = when {
        tool.rejectionReason != null -> "rejected"
        !tool.enabled -> "disabled"
        else -> tool.toolState.toString().lowercase()
    }

    private fun header(title: String, subtitle: String): JComponent = createVerticalBox().apply {
        add(JLabel(title).apply { font = Design.Typography.headlineMedium })
        add(JLabel(subtitle).apply { foreground = Design.Colors.onSurfaceVariant })
    }

    private fun section(title: String, content: JComponent): JPanel = JPanel(BorderLayout()).apply {
        background = Design.Colors.surface
        border = BorderFactory.createTitledBorder(title)
        add(content, BorderLayout.CENTER)
    }

    private fun formatDecimalSize(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format("%.2f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> String.format("%.2f MB", bytes / 1_000_000.0)
        else -> "$bytes bytes"
    }
}
