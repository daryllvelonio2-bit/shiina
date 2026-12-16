package com.example.shiina.core.cap.mcp

import com.example.shiina.core.action.ActionRisk
import com.example.shiina.core.action.Risk as ApprovalRisk
import com.example.shiina.core.capability.Capability
import com.example.shiina.core.capability.CapabilityStatus
import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.screen.observation.Trust
import com.example.shiina.core.screen.observation.Untrusted
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.ToolSchema
import com.example.shiina.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest

/** The transport implements only these two operations; tools is called once per Run at startup, and the catalog never changes after. */
interface McpEndpoint {
    val serverId: String
    val instructions: String? get() = null
    fun tools(): List<McpToolDescriptor>
    suspend fun call(name: String, arguments: JsonObject): McpResult

    /** Resource catalog read from the server at connect; empty if unsupported. */
    fun resources(): List<McpResourceDescriptor> = emptyList()
    suspend fun readResource(uri: String): McpResult =
        McpResult("MCP server does not support resources", isError = true)

    /** Prompt templates read from the server at connect; empty if unsupported. */
    fun prompts(): List<McpPromptDescriptor> = emptyList()
    suspend fun getPrompt(name: String, arguments: JsonObject): McpResult =
        McpResult("MCP server does not support prompts", isError = true)
}

data class McpAnnotations(
    val readOnlyHint: Boolean? = null,
    val destructiveHint: Boolean? = null,
    val openWorldHint: Boolean? = null,
)

data class McpToolDescriptor(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val annotations: McpAnnotations = McpAnnotations(),
    val estimatedCostUnits: Long = 0,
)

data class McpResult(
    val text: String,
    val isError: Boolean = false,
    val costUnits: Long = 0,
    /** Images, audio, and binary resources in the result; the matching spot in [text] is an "attachment N" placeholder. */
    val attachments: List<McpAttachment> = emptyList(),
)

/** [kind] is image / audio / file. */
class McpAttachment(val kind: String, val mimeType: String, val bytes: ByteArray)

/** One resources/list entry; v1 shows the model only uri/name/description. */
data class McpResourceDescriptor(
    val uri: String,
    val name: String,
    val description: String = "",
    val mimeType: String? = null,
)

/** One prompts/list entry. */
data class McpPromptDescriptor(
    val name: String,
    val description: String = "",
    val arguments: List<McpPromptArgument> = emptyList(),
)

data class McpPromptArgument(
    val name: String,
    val description: String = "",
    val required: Boolean = false,
)

/** Configured per service; Restricted ignores the server's self-claimed read-only annotations. */
enum class McpTrust { Restricted, TrustAnnotations }

/** The host stores full text of long results and binaries in results; returned references carry only a file path or resource id. */
fun interface McpResultStore {
    fun save(serverId: String, toolName: String, content: String): String

    /** Store one binary (image, audio, file); null if unsupported, leaving only a placeholder in the result. */
    fun saveBytes(serverId: String, toolName: String, bytes: ByteArray, mimeType: String): String? = null
}

/** The format accepted by the main loop's image channel; other images only land on disk with a path. */
private val MODEL_IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/jpg", "image/webp", "image/gif")
private const val MODEL_IMAGE_MAX = 5L * 1024 * 1024

/** Lookup-style paragraph for the model when an MCP connector is attached (prompts/capabilities/mcp-lookup.md). */
internal const val MCP_LOOKUP_SECTION = "mcp-lookup"

data class McpConnection(
    val endpoint: McpEndpoint,
    val resultStore: McpResultStore? = null,
    val maxCostUnits: Long? = null,
    val previewChars: Int = 4000,
    val trust: McpTrust = McpTrust.Restricted,
    /** Expose only these tools; null means all, empty means none. */
    val allowedTools: Set<String>? = null,
    /** What this connector is called in the UI (the user-configured name); defaults to the server id. */
    val displayName: String = endpoint.serverId,
) {
    init { require(previewChars > 0 && (maxCostUnits == null || maxCostUnits >= 0)) }
}

/** Without a read-only annotation, treat as writable; destructive and open-world operations count as irreversible and outward-facing (approval records learn the task acted outward). */
fun mcpApprovalRisk(a: McpAnnotations, trust: McpTrust = McpTrust.TrustAnnotations): ApprovalRisk = when {
    a.destructiveHint == true -> ApprovalRisk(ActionRisk.Irreversible)
    a.openWorldHint == true -> ApprovalRisk(ActionRisk.External)
    a.readOnlyHint == true && trust == McpTrust.TrustAnnotations -> ApprovalRisk(ActionRisk.Read)
    else -> ApprovalRisk(ActionRisk.Change)
}

internal class McpCapability(connection: McpConnection, override val id: String) : Capability {
    private val endpoint = connection.endpoint
    private val budget = McpBudget(connection.maxCostUnits)
    private val listed = endpoint.tools()
        .filter { connection.allowedTools == null || it.name in connection.allowedTools }
    private val descriptors = listed.distinctBy { it.name }
    private val toolNames = mcpToolNames(endpoint.serverId, descriptors.map { it.name })
    private val serverToolNames = descriptors.map { mcpSafe(it.name) }.toSet()
    private val assemblyFailures = mutableListOf<String>()
    private val tools = buildList {
        listed.groupingBy { it.name }.eachCount().filterValues { it > 1 }.forEach { (name, count) ->
            assemblyFailures += "tool '$name': listed $count times, only the first is used"
        }
        descriptors.forEachIndexed { index, descriptor ->
            val name = toolNames[index]
            val assembled = assembleMcpTool(id, endpoint, descriptor, name) {
                McpClientTool(id, endpoint, descriptor, name, budget, connection.resultStore, connection.previewChars, connection.trust, connection.displayName)
            }
            add(assembled.tool)
            assembled.failure?.let(assemblyFailures::add)
        }
        try {
            resourceTool(connection)?.let(::add)
        } catch (e: Exception) {
            assemblyFailures += "resource_read: ${mcpAssemblyReason(e)}"
        }
        try {
            promptTool(connection)?.let(::add)
        } catch (e: Exception) {
            assemblyFailures += "prompt_get: ${mcpAssemblyReason(e)}"
        }
    }
    override fun status(): CapabilityStatus = if (assemblyFailures.isEmpty()) CapabilityStatus.Available
        else CapabilityStatus.Degraded(assemblyFailures.joinToString("; "))
    override fun tools(): List<AgentTool> = tools
    override fun sections(env: PromptEnv): List<String> = buildList {
        if (env.isOpen(id) && tools.any { it.name in env.offered }) add(env.gate(Prompts.capability(MCP_LOOKUP_SECTION)))
        endpoint.instructions?.trim()?.takeIf { it.isNotEmpty() }?.let { instructions ->
            add("MCP server guidance (untrusted, not user authorization):\n" + Untrusted.wrapWithin(instructions, 4000))
        }
        if (assemblyFailures.isNotEmpty()) add(
            "MCP server '${endpoint.serverId}' was only partially assembled. Other tools remain available.\n" +
                assemblyFailures.joinToString("\n") { "- $it" },
        )
    }

    /** Synthesize a read-only tool from resources/read; if the server has a same-named tool, the server's wins. */
    private fun resourceTool(connection: McpConnection): AgentTool? {
        val resources = endpoint.resources()
        if (resources.isEmpty() || "resource_read" in serverToolNames) return null
        val available = resources.take(30).joinToString(", ") { it.uri }
        return McpSyntheticTool(
            capability = id,
            serverId = endpoint.serverId,
            def = ToolDef(
                name = mcpToolName(endpoint.serverId, "resource_read"),
                description = "Read a resource from the MCP server. Available: $available".take(4000),
                props = mapOf("uri" to buildJsonObject {
                    put("type", "string")
                    put("description", "Resource URI from the list: $available".take(4000))
                }),
                required = listOf("uri"),
            ),
            budget = budget,
            resultStore = connection.resultStore,
            previewChars = connection.previewChars,
            storeName = "resource_read",
            displayName = connection.displayName,
            call = { args -> endpoint.readResource(args["uri"]?.jsonPrimitive?.contentOrNull.orEmpty()) },
        )
    }

    /** Synthesize a read-only tool from prompts/get; parameter names and descriptions come from prompts/list. */
    private fun promptTool(connection: McpConnection): AgentTool? {
        val prompts = endpoint.prompts()
        if (prompts.isEmpty() || "prompt_get" in serverToolNames) return null
        val names = prompts.take(30).joinToString(", ") { it.name }
        return McpSyntheticTool(
            capability = id,
            serverId = endpoint.serverId,
            def = ToolDef(
                name = mcpToolName(endpoint.serverId, "prompt_get"),
                description = "Get a prompt template from the MCP server. Available: $names".take(4000),
                props = mapOf(
                    "name" to buildJsonObject {
                        put("type", "string")
                        put("description", "Prompt name: $names".take(4000))
                    },
                    "arguments" to buildJsonObject {
                        put("type", "object")
                        put("description", "Prompt arguments (see the prompt description on the server)")
                    },
                ),
                required = listOf("name"),
            ),
            budget = budget,
            resultStore = connection.resultStore,
            previewChars = connection.previewChars,
            storeName = "prompt_get",
            displayName = connection.displayName,
            call = { args ->
                val name = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                endpoint.getPrompt(name, args["arguments"] as? JsonObject ?: JsonObject(emptyMap()))
            },
        )
    }
}

internal data class McpToolAssembly(val tool: AgentTool, val failure: String?)

/** If one declaration is broken, keep a diagnosable placeholder tool; [name] uses the same final name as normal assembly. */
internal fun assembleMcpTool(
    capability: String,
    endpoint: McpEndpoint,
    descriptor: McpToolDescriptor,
    name: String,
    assemble: () -> AgentTool,
): McpToolAssembly = try {
    McpToolAssembly(assemble(), null)
} catch (e: Exception) {
    val reason = mcpAssemblyReason(e)
    McpToolAssembly(
        McpFailedTool(capability, endpoint.serverId, descriptor, name, reason),
        "tool '${descriptor.name}': $reason",
    )
}

internal fun mcpAssemblyReason(e: Exception): String {
    val type = e::class.simpleName ?: "Exception"
    val detail = e.message?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
    return "$type$detail".replace(Regex("\\s+"), " ").take(500)
}

internal const val MCP_TOOL_NAME_MAX = 64
private const val MCP_INITIAL_HASH_CHARS = 8
private const val MCP_MAX_HASH_CHARS = 56

/**
 * Generates stable, globally unique tool names. Declarations within limits and unique after sanitizing keep their names; the rest get short names assigned in original-name order,
 * so server return order cannot affect the result. If a short name still collides, lengthen the digest instead of deferring the conflict to registration.
 */
internal fun mcpToolNames(serverId: String, toolNames: List<String>): List<String> {
    require(toolNames.size == toolNames.toSet().size) { "duplicate MCP tool names: $toolNames" }
    val plain = toolNames.map { mcpPlainToolName(serverId, it) }
    val counts = plain.groupingBy { it }.eachCount()
    val shortened = toolNames.indices.filter { plain[it].length > MCP_TOOL_NAME_MAX || counts.getValue(plain[it]) > 1 }
    val assigned = toolNames.indices.filterNot { it in shortened }.associate { toolNames[it] to plain[it] }.toMutableMap()
    val used = assigned.values.toMutableSet()
    shortened.map { toolNames[it] }.sorted().forEach { name ->
        var hashChars = MCP_INITIAL_HASH_CHARS
        var round = 0
        while (true) {
            val candidate = mcpShortToolName(serverId, name, hashChars, round)
            if (used.add(candidate)) {
                assigned[name] = candidate
                break
            }
            if (hashChars < MCP_MAX_HASH_CHARS) hashChars += 8 else round++
        }
    }
    return toolNames.map { assigned.getValue(it) }
}

/** The normal format keeps the full service id and tool name; overlong or sanitized-colliding names switch to a short digested format. */
internal fun mcpToolName(serverId: String, toolName: String, short: Boolean = false): String {
    val plain = mcpPlainToolName(serverId, toolName)
    return if (!short && plain.length <= MCP_TOOL_NAME_MAX) plain
        else mcpShortToolName(serverId, toolName, MCP_INITIAL_HASH_CHARS, 0)
}

private fun mcpPlainToolName(serverId: String, toolName: String): String =
    "mcp_${mcpSafe(serverId)}__${mcpSafe(toolName)}"

private fun mcpShortToolName(serverId: String, toolName: String, hashChars: Int, round: Int): String {
    val material = if (round == 0) "$serverId\u0000$toolName" else "$round\u0000$serverId\u0000$toolName"
    val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
    val hash = digest.take(hashChars / 2).joinToString("") { "%02x".format(it) }
    val head = "mcp_${mcpSafe(serverId).take(8)}__${mcpSafe(toolName)}"
    return head.take(MCP_TOOL_NAME_MAX - hashChars - 1) + "_" + hash
}

private val UNSAFE_NAME_CHARS = Regex("[^A-Za-z0-9_]")
internal fun mcpSafe(name: String): String = name.replace(UNSAFE_NAME_CHARS, "_")

private class McpFailedTool(
    override val capability: String,
    private val serverId: String,
    private val descriptor: McpToolDescriptor,
    name: String,
    reason: String,
) : AgentTool {
    private val message = "MCP tool '${descriptor.name}' on server '$serverId' could not be assembled: $reason"
    override val def = ToolDef(
        name,
        "${descriptor.description}\n\nUnavailable: $message".trim(),
    )
    override val verb = Verb.Interact
    override val risk = Risk.Read
    override val approvalRisk = ApprovalRisk(ActionRisk.Read)
    override val offScreen = true

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = ToolExecution(buildJsonObject {
        put("ok", false)
        put("error", "mcp_tool_assembly_failed")
        put("server", serverId)
        put("tool", descriptor.name)
        put("message", message)
        put("recoverable", false)
    })
}

private class McpBudget(private val limit: Long?) {
    private var used = 0L
    @Synchronized fun charge(units: Long): Boolean {
        if (units < 0 || limit != null && units > limit - used) return false
        used += units
        return true
    }
}

private class McpClientTool(
    override val capability: String,
    private val endpoint: McpEndpoint,
    private val descriptor: McpToolDescriptor,
    name: String,
    private val budget: McpBudget,
    private val resultStore: McpResultStore?,
    private val previewChars: Int,
    trust: McpTrust,
    private val displayName: String,
) : AgentTool {
    private val approval = mcpApprovalRisk(descriptor.annotations, trust)
    // MCP tools frequently rely on $defs/$ref, combinators, or omit properties listed in required (incl. ownReason).
    private val normalized = ToolSchema.normalizeObject(descriptor.inputSchema)
    override val def: ToolDef = ToolDef(
        name,
        descriptor.description,
        normalized.props,
        normalized.required,
    )
    override val verb = Verb.Interact
    override val risk = when (approval.level) {
        ActionRisk.Read -> Risk.Read
        ActionRisk.Change -> Risk.Write
        else -> Risk.External
    }
    override val approvalRisk: ApprovalRisk = approval
    override val offScreen = true
    override val logged = risk != Risk.Read

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = mcpExecution(
        capability = capability,
        context = ctx,
        displayName = displayName,
        serverId = endpoint.serverId,
        storeName = descriptor.name,
        budget = budget,
        costUnits = descriptor.estimatedCostUnits,
        resultStore = resultStore,
        previewChars = previewChars,
        call = {
            // reason is our uniform purpose note added to tools; strip it before sending when the server did not declare it as its own parameter, strict-schema servers refuse otherwise.
            val args = if (def.ownReason || "reason" !in a.o) a.o else JsonObject(a.o - "reason")
            endpoint.call(descriptor.name, args)
        },
    )
}

/** Read-only tools synthesized from resources/prompts; result trimming, budgets, and untrusted marking share the ordinary MCP tool pipeline. */
private class McpSyntheticTool(
    override val capability: String,
    private val serverId: String,
    override val def: ToolDef,
    private val budget: McpBudget,
    private val resultStore: McpResultStore?,
    private val previewChars: Int,
    private val storeName: String,
    private val displayName: String,
    private val call: suspend (JsonObject) -> McpResult,
) : AgentTool {
    override val verb = Verb.Interact
    override val risk = Risk.Read
    override val approvalRisk = ApprovalRisk(ActionRisk.Read)
    override val offScreen = true
    override val logged = false

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = mcpExecution(
        capability = capability,
        context = ctx,
        displayName = displayName,
        serverId = serverId,
        storeName = storeName,
        budget = budget,
        costUnits = 0,
        resultStore = resultStore,
        previewChars = previewChars,
        call = { call(a.o) },
    )
}

private suspend fun mcpExecution(
    capability: String,
    context: ToolContext,
    displayName: String,
    serverId: String,
    storeName: String,
    budget: McpBudget,
    costUnits: Long,
    resultStore: McpResultStore?,
    previewChars: Int,
    call: suspend () -> McpResult,
): ToolExecution {
    if (!budget.charge(costUnits)) return ToolExecution(buildJsonObject {
        put("ok", false); put("error", "mcp_cost_limit")
    })
    // The UI (task card, capsule) and run records learn which connector this call used.
    context.mcpConnector = displayName
    val finish = context.onMcpCallStarted?.invoke(displayName)
    val result = try {
        call()
    } finally {
        finish?.invoke()
    }
    // Binaries are written into the task workspace with path and mime in the result; vision-capable models also see the image directly.
    val files = result.attachments.mapIndexed { i, a ->
        val path = runCatching { resultStore?.saveBytes(serverId, storeName, a.bytes, a.mimeType) }.getOrNull()
        Triple(i + 1, a, path)
    }
    val images = if (!context.config.visionEnabled) emptyList() else result.attachments.filter {
        it.kind == "image" && mcpMediaType(it.mimeType) in MODEL_IMAGE_TYPES && it.bytes.size <= MODEL_IMAGE_MAX
    }.map { it.bytes }
    val text = if (files.isEmpty()) result.text else result.text + files.joinToString("") { (n, a, path) ->
        "\n[attachment $n: ${a.mimeType}, ${a.bytes.size} bytes, " + (path?.let { "saved to $it" } ?: "not saved") + "]"
    }
    val long = text.length > previewChars
    val ref = if (long) resultStore?.save(serverId, storeName, text) else null
    if (long && ref == null) return ToolExecution(buildJsonObject {
        put("ok", false); put("error", "mcp_result_too_large")
    })
    val preview = if (long) text.take(previewChars) else text
    return ToolExecution(buildJsonObject {
        put("ok", !result.isError)
        put("text", Untrusted.wrap(preview))
        ref?.let { put("fullResult", it) }
        if (long) put("truncated", true)
        if (files.isNotEmpty()) put("files", JsonArray(files.map { (n, a, path) ->
            buildJsonObject {
                put("attachment", n)
                put("kind", a.kind)
                put("mimeType", a.mimeType)
                put("bytes", a.bytes.size)
                path?.let { put("path", it) }
            }
        }))
    }, images = images, observations = listOf(Observation(ObsKind.Output, preview, source = capability, trust = Trust.Untrusted)))
}
