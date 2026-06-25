package net.portswigger.mcp.storage

import burp.api.montoya.core.ByteArray as MontoyaByteArray
import burp.api.montoya.persistence.PersistedObject
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

private const val HISTORY_INDEX_KEY = "mcp.history.index.v1"
private const val HISTORY_NEXT_ROW_ID_KEY = "mcp.history.nextRowId.v1"
private const val HISTORY_WARNED_GIB_KEY = "mcp.history.warnedGiB.v1"
private const val HISTORY_CHUNK_PREFIX = "mcp.history.chunk."
private const val HISTORY_CHUNK_SIZE = 100L
private const val GIB = 1_073_741_824L

private val historyJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
}

@Serializable
data class HistoryIndex(
    val schemaVersion: Int = 1,
    val rows: List<HistoryMetadata> = emptyList()
)

@Serializable
data class HistoryMetadata(
    val id: Long,
    val timestamp: String,
    val toolId: String,
    val toolName: String,
    val providerId: String,
    val providerName: String,
    val status: HistoryStatus,
    val durationMs: Long,
    val inputSizeBytes: Int,
    val outputSizeBytes: Int,
    val chunkNumber: Long
)

@Serializable
enum class HistoryStatus {
    success,
    technical_failure
}

@Serializable
data class HistoryEvent(
    val id: Long,
    val timestamp: String,
    val toolId: String,
    val toolName: String,
    val providerId: String,
    val providerName: String,
    val status: HistoryStatus,
    val durationMs: Long,
    val inputSizeBytes: Int,
    val outputSizeBytes: Int,
    val input: JsonElement,
    val output: JsonObject
)

@Serializable
private data class HistoryChunk(
    val rows: List<HistoryEvent> = emptyList()
)

class ProjectHistoryStore(private val storage: PersistedObject? = null) {
    private val lock = Any()
    private var memoryIndex = HistoryIndex()
    private var memoryNextRowId = 1L
    private var memoryWarnedGiB = 0L
    private val memoryChunks = mutableMapOf<Long, ByteArray>()

    fun append(
        toolId: String,
        toolName: String,
        providerId: String,
        providerName: String,
        status: HistoryStatus,
        durationMs: Long,
        input: JsonElement,
        output: JsonObject
    ): List<Long> = synchronized(lock) {
        val id = nextRowId()
        setNextRowId(id + 1)
        val timestamp = Instant.now().toString()
        val inputSize = historyJson.encodeToString(JsonElement.serializer(), input).toByteArray(Charsets.UTF_8).size
        val outputSize = historyJson.encodeToString(JsonObject.serializer(), output).toByteArray(Charsets.UTF_8).size
        val chunkNumber = chunkNumberFor(id)
        val event = HistoryEvent(
            id = id,
            timestamp = timestamp,
            toolId = toolId,
            toolName = toolName,
            providerId = providerId,
            providerName = providerName,
            status = status,
            durationMs = durationMs,
            inputSizeBytes = inputSize,
            outputSizeBytes = outputSize,
            input = input,
            output = output
        )
        val existingChunk = readChunk(chunkNumber).toMutableList()
        existingChunk.removeAll { it.id == id }
        existingChunk.add(event)
        writeChunk(chunkNumber, existingChunk.sortedBy { it.id })

        val metadata = HistoryMetadata(
            id = id,
            timestamp = timestamp,
            toolId = toolId,
            toolName = toolName,
            providerId = providerId,
            providerName = providerName,
            status = status,
            durationMs = durationMs,
            inputSizeBytes = inputSize,
            outputSizeBytes = outputSize,
            chunkNumber = chunkNumber
        )
        val index = readIndex()
        writeIndex(index.copy(rows = index.rows + metadata))
        crossedThresholds()
    }

    fun listMetadata(offset: Int, count: Int, toolIds: Set<String>? = null): List<HistoryMetadata> = synchronized(lock) {
        readIndex().rows.asReversed()
            .asSequence()
            .filter { toolIds == null || it.toolId in toolIds }
            .drop(offset.coerceAtLeast(0))
            .take(count.coerceAtLeast(0))
            .toList()
    }

    fun rowCount(): Int = synchronized(lock) { readIndex().rows.size }

    fun readEvent(id: Long): HistoryEvent? = synchronized(lock) {
        val metadata = readIndex().rows.firstOrNull { it.id == id } ?: return@synchronized null
        readChunk(metadata.chunkNumber).firstOrNull { it.id == id }
    }

    fun flush() = synchronized(lock) {
        storage?.byteArrayKeys()?.filter { it.startsWith(HISTORY_CHUNK_PREFIX) }?.forEach { storage.deleteByteArray(it) }
        memoryChunks.clear()
        storage?.deleteString(HISTORY_INDEX_KEY)
        writeIndex(HistoryIndex())
    }

    fun approximateStoredSizeBytes(): Long = synchronized(lock) {
        val indexBytes = historyJson.encodeToString(readIndex()).toByteArray(Charsets.UTF_8).size.toLong()
        val chunkBytes = storage?.byteArrayKeys()
            ?.filter { it.startsWith(HISTORY_CHUNK_PREFIX) }
            ?.sumOf { storage.getByteArray(it)?.length()?.toLong() ?: 0L }
            ?: memoryChunks.values.sumOf { it.size.toLong() }
        indexBytes + chunkBytes
    }

    fun rebuildIndexFromChunks() = synchronized(lock) {
        val rows = chunkNumbers().flatMap { chunkNumber ->
            readChunk(chunkNumber).map { event ->
                HistoryMetadata(
                    id = event.id,
                    timestamp = event.timestamp,
                    toolId = event.toolId,
                    toolName = event.toolName,
                    providerId = event.providerId,
                    providerName = event.providerName,
                    status = event.status,
                    durationMs = event.durationMs,
                    inputSizeBytes = event.inputSizeBytes,
                    outputSizeBytes = event.outputSizeBytes,
                    chunkNumber = chunkNumber
                )
            }
        }.sortedBy { it.id }
        writeIndex(HistoryIndex(rows = rows))
    }

    private fun crossedThresholds(): List<Long> {
        val size = approximateStoredSizeBytes()
        val currentGiB = size / GIB
        val warnedGiB = warnedGiB()
        if (currentGiB <= warnedGiB) return emptyList()
        setWarnedGiB(currentGiB)
        return ((warnedGiB + 1)..currentGiB).toList()
    }

    private fun chunkNumberFor(rowId: Long): Long = (rowId - 1) / HISTORY_CHUNK_SIZE

    private fun chunkKey(chunkNumber: Long): String = "$HISTORY_CHUNK_PREFIX$chunkNumber"

    private fun chunkNumbers(): List<Long> = storage?.byteArrayKeys()
        ?.filter { it.startsWith(HISTORY_CHUNK_PREFIX) }
        ?.mapNotNull { it.removePrefix(HISTORY_CHUNK_PREFIX).toLongOrNull() }
        ?.sorted()
        ?: memoryChunks.keys.sorted()

    private fun readIndex(): HistoryIndex {
        val raw = storage?.getString(HISTORY_INDEX_KEY)
        if (raw.isNullOrBlank()) return memoryIndex
        return runCatching { historyJson.decodeFromString<HistoryIndex>(raw) }.getOrDefault(HistoryIndex())
    }

    private fun writeIndex(index: HistoryIndex) {
        memoryIndex = index
        storage?.setString(HISTORY_INDEX_KEY, historyJson.encodeToString(index))
    }

    private fun readChunk(chunkNumber: Long): List<HistoryEvent> {
        val bytes = storage?.getByteArray(chunkKey(chunkNumber))?.getBytes() ?: memoryChunks[chunkNumber] ?: return emptyList()
        val json = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().toString(Charsets.UTF_8) }
        return runCatching { historyJson.decodeFromString<HistoryChunk>(json).rows }.getOrDefault(emptyList())
    }

    private fun writeChunk(chunkNumber: Long, rows: List<HistoryEvent>) {
        val json = historyJson.encodeToString(HistoryChunk(rows))
        val compressed = ByteArrayOutputStream().use { output ->
            GZIPOutputStream(output).use { gzip -> gzip.write(json.toByteArray(Charsets.UTF_8)) }
            output.toByteArray()
        }
        memoryChunks[chunkNumber] = compressed
        storage?.setByteArray(chunkKey(chunkNumber), MontoyaByteArray.byteArray(*compressed))
    }

    private fun nextRowId(): Long = storage?.getLong(HISTORY_NEXT_ROW_ID_KEY) ?: memoryNextRowId

    private fun setNextRowId(next: Long) {
        memoryNextRowId = next
        storage?.setLong(HISTORY_NEXT_ROW_ID_KEY, next)
    }

    private fun warnedGiB(): Long = storage?.getLong(HISTORY_WARNED_GIB_KEY) ?: memoryWarnedGiB

    private fun setWarnedGiB(value: Long) {
        memoryWarnedGiB = value
        storage?.setLong(HISTORY_WARNED_GIB_KEY, value)
    }
}
