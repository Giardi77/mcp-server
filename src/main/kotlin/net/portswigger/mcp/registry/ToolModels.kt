package net.portswigger.mcp.registry

import io.modelcontextprotocol.kotlin.sdk.Tool
import kotlinx.serialization.json.JsonObject

const val CORE_PROVIDER_ID = "core"
const val CORE_PROVIDER_NAME = "Core"

fun coreToolId(name: String): String = "core.$name"
fun providerToolId(providerId: String, name: String): String = "ext.$providerId.$name"

enum class ToolSource {
    CORE,
    PROVIDER
}

enum class ProviderRuntimeState {
    PENDING,
    APPROVED_LIVE,
    APPROVED_UNAVAILABLE,
    REVOKED
}

enum class ToolRuntimeState {
    LIVE,
    UNAVAILABLE,
    REJECTED
}

data class ToolDescriptor(
    val toolId: String,
    val providerId: String,
    val providerDisplayName: String,
    val name: String,
    val description: String,
    val inputSchema: Tool.Input,
    val inputSchemaJson: JsonObject,
    val source: ToolSource,
    val providerState: ProviderRuntimeState = ProviderRuntimeState.APPROVED_LIVE,
    val toolState: ToolRuntimeState = ToolRuntimeState.LIVE,
    val enabled: Boolean = true,
    val rejectionReason: String? = null
) {
    fun toMcpTool(): Tool = Tool(
        name = name,
        title = null,
        description = description,
        inputSchema = inputSchema,
        outputSchema = null,
        annotations = null
    )

    fun advertised(): Boolean = enabled && rejectionReason == null && toolState == ToolRuntimeState.LIVE &&
        (source == ToolSource.CORE || providerState == ProviderRuntimeState.APPROVED_LIVE)
}

data class ProviderSummary(
    val providerId: String,
    val displayName: String,
    val version: String,
    val state: ProviderRuntimeState,
    val tools: List<ToolDescriptor>
)
