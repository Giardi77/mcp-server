package net.portswigger.mcp.config

import burp.api.montoya.logging.Logging
import burp.api.montoya.persistence.PersistedObject
import io.mockk.every
import io.mockk.mockk
import net.portswigger.mcp.registry.ToolRegistry
import net.portswigger.mcp.storage.GlobalToolStateStore
import net.portswigger.mcp.storage.ProjectAnalyticsStore
import net.portswigger.mcp.storage.ProjectHistoryStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import javax.swing.JTabbedPane
import javax.swing.SwingUtilities

class ConfigUiSmokeTest {
    @Test
    fun `config ui builds offline dashboard history and docs tabs`() {
        val logging = mockk<Logging>().apply {
            every { logToError(any<String>()) } returns Unit
            every { logToOutput(any<String>()) } returns Unit
        }
        val config = McpConfig(storage(), logging)
        val global = GlobalToolStateStore()
        val history = ProjectHistoryStore()
        val analytics = ProjectAnalyticsStore()
        val registry = ToolRegistry(global, history, analytics, config, logging)

        var tabs: JTabbedPane? = null
        SwingUtilities.invokeAndWait {
            val ui = ConfigUi(config, emptyList(), registry, history, analytics, global)
            tabs = ui.component.findChild(JTabbedPane::class.java)
        }

        assertNotNull(tabs)
        assertEquals(3, tabs!!.tabCount)
        assertEquals("Dashboard", tabs!!.getTitleAt(0))
        assertEquals("History", tabs!!.getTitleAt(1))
        assertEquals("Docs", tabs!!.getTitleAt(2))
    }

    private fun storage(): PersistedObject = mockk<PersistedObject>().apply {
        every { getBoolean(any()) } returns null
        every { getString(any()) } returns ""
        every { getInteger(any()) } returns null
        every { getInteger("port") } returns 9876
        every { getInteger("maxPageSize") } returns 20
        every { getInteger("providerToolTimeoutSeconds") } returns 60
        every { setBoolean(any(), any()) } returns Unit
        every { setString(any(), any()) } returns Unit
        every { setInteger(any(), any()) } returns Unit
    }

    private fun <T : Component> Component.findChild(type: Class<T>): T? {
        if (type.isInstance(this)) return type.cast(this)
        if (this is Container) {
            components.forEach { child -> child.findChild(type)?.let { return it } }
        }
        return null
    }
}
