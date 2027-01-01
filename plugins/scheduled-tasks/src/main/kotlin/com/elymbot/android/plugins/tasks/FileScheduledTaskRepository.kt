package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ScheduledTaskState
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lazy, versioned storage in the plugin-ID-scoped directory supplied by the host.
 * Constructing this object performs no I/O, so candidate plugin preparation cannot
 * migrate or alter data belonging to the currently active installation.
 */
internal class FileScheduledTaskRepository(
    private val dataDirectory: File,
) : ScheduledTaskRepository {
    private val mutableDataRevision = MutableStateFlow(0L)
    override val dataRevision: StateFlow<Long> = mutableDataRevision.asStateFlow()
    private val dataFile = File(dataDirectory, DATA_FILE_NAME).toPath().toAbsolutePath().normalize()
    private val lockFile = File(dataDirectory, LOCK_FILE_NAME).toPath().toAbsolutePath().normalize()
    private val processLock = processLocks.computeIfAbsent(dataFile.toString()) { ReentrantLock() }

    override fun snapshot(): TaskStoreState = withExclusiveLock {
        readState()
    }

    override fun <T> transact(block: (TaskStoreState) -> Pair<TaskStoreState, T>): T = withExclusiveLock {
        val state = readState()
        val (nextState, result) = block(state)
        if (nextState != state) {
            writeState(nextState)
            mutableDataRevision.value += 1L
        }
        result
    }

    private inline fun <T> withExclusiveLock(block: () -> T): T = processLock.withLock {
        Files.createDirectories(dataFile.parent)
        FileChannel.open(
            lockFile,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        ).use { channel ->
            channel.lock().use { block() }
        }
    }

    private fun readState(): TaskStoreState {
        if (!Files.exists(dataFile)) return TaskStoreState()
        val size = Files.size(dataFile)
        if (size !in HEADER_SIZE.toLong()..MAX_FILE_SIZE_BYTES) {
            throw IOException("Scheduled task store has an invalid size.")
        }

        DataInputStream(BufferedInputStream(FileInputStream(dataFile.toFile()))).use { input ->
            if (input.readInt() != MAGIC) throw IOException("Scheduled task store header is invalid.")
            val version = input.readInt()
            if (version !in LEGACY_SCHEMA_VERSION..SCHEMA_VERSION) {
                throw IOException("Scheduled task store schema is not supported.")
            }
            val readTasks = readItems(input, MAX_TASKS) { readTask(input, version) }.associateBy(TaskRecord::id)
            val runs = readItems(input, MAX_RUNS) { readRun(input, version) }.associateBy(TaskRunRecord::runId)
            val tasks = if (version >= 3) readTasks else readTasks.mapValues { (_, task) ->
                val accepted = runs.values.count { it.taskId == task.id && it.origin == TaskRunOrigin.SCHEDULED &&
                    it.status !in setOf(TaskRunStatus.MISSED, TaskRunStatus.STALE) }
                val migrated = task.copy(acceptedCount = accepted)
                val lastUpdate = runs.values.filter { it.taskId == task.id }.maxOfOrNull { it.updatedAt } ?: task.updatedAt
                TaskLifecycle.reconcile(migrated, runs.values, lastUpdate)
            }
            val receipts = readItems(input, MAX_RECEIPTS) { readMutationReceipt(input) }
                .associateBy(MutationReceipt::requestId)
            val firstTaskCreated = if (version >= 2) {
                input.readBoolean()
            } else {
                tasks.isNotEmpty() || receipts.values.any { it.resultKind == MutationResultKind.CREATED }
            }
            val guideSkipped = if (version >= 2) input.readBoolean() else false
            if (input.read() != -1) throw IOException("Scheduled task store contains trailing data.")
            return TaskStoreState(
                tasks = tasks,
                runs = runs,
                mutationReceipts = receipts,
                firstTaskCreated = firstTaskCreated,
                guideSkipped = guideSkipped,
            )
        }
    }

    private fun writeState(state: TaskStoreState) {
        if (state.tasks.size > MAX_TASKS || state.runs.size > MAX_RUNS ||
            state.mutationReceipts.size > MAX_RECEIPTS
        ) {
            throw IOException("Scheduled task store entry limit was reached.")
        }
        Files.createDirectories(dataFile.parent)
        val tempPath = dataFile.resolveSibling("${dataFile.fileName}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tempPath.toFile()).use { fileOutput ->
                DataOutputStream(BufferedOutputStream(fileOutput)).use { output ->
                    output.writeInt(MAGIC)
                    output.writeInt(SCHEMA_VERSION)
                    writeItems(output, state.tasks.values.sortedBy(TaskRecord::id), ::writeTask)
                    writeItems(output, state.runs.values.sortedBy(TaskRunRecord::runId), ::writeRun)
                    writeItems(
                        output,
                        state.mutationReceipts.values.sortedBy(MutationReceipt::requestId),
                        ::writeMutationReceipt,
                    )
                    output.writeBoolean(state.firstTaskCreated)
                    output.writeBoolean(state.guideSkipped)
                    output.flush()
                    fileOutput.fd.sync()
                }
            }
            if (Files.size(tempPath) > MAX_FILE_SIZE_BYTES) {
                throw IOException("Scheduled task store size limit was reached.")
            }
            try {
                Files.move(
                    tempPath,
                    dataFile,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (failure: AtomicMoveNotSupportedException) {
                throw IOException("Scheduled task store does not support atomic replacement.", failure)
            }
        } finally {
            Files.deleteIfExists(tempPath)
        }
    }

    private fun readTask(input: DataInputStream, version: Int): TaskRecord {
        val task = TaskRecord(
        id = input.readText(),
        revision = input.readLong(),
        title = input.readText(),
        prompt = input.readText(),
        startLocalDateTime = LocalDateTime.parse(input.readText()),
        timeZoneId = input.readText(),
        repeatRule = TaskRepeatRule(
            kind = readEnum(input),
            intervalHours = input.readNullableInt(),
        ),
        endCondition = TaskEndCondition(
            kind = readEnum(input),
            endDate = input.readNullableText()?.let(LocalDate::parse),
            occurrenceCount = input.readNullableInt(),
        ),
        enabled = input.readBoolean(),
        eligibleFrom = input.readInstant(),
        creationSource = readEnum(input),
        createdAt = input.readInstant(),
        updatedAt = input.readInstant(),
        )
        if (version < 3) return task.copy(acceptedCount = 0)
        return task.copy(
            state = readEnum(input),
            completedAt = input.readNullableInstant(),
            completionReason = input.readNullableText(),
            target = TaskContractStorage.readTarget(input),
            monitor = TaskContractStorage.readMonitor(input, version),
            grants = TaskContractStorage.readGrants(input, version),
            monitorInitialized = input.readBoolean(),
            monitorCursor = input.readNullableText(),
            acceptedCount = input.readInt(),
            agentCompletionCondition = input.readNullableText(),
            lastCheckedAt = input.readNullableInstant(),
            dependencyReason = input.readNullableText(),
            readingPlan = if (version >= 6) ReadingPlanStorage.read(input) else null,
            notifiedPostIds = if (version >= 7) ReadingPlanStorage.readIds(input) else {
                // Version 6 stored every read post, which is not evidence of a successful notification.
                if (version >= 6) ReadingPlanStorage.readIds(input)
                emptySet()
            },
        )
    }

    private fun writeTask(output: DataOutputStream, task: TaskRecord) {
        output.writeText(task.id)
        output.writeLong(task.revision)
        output.writeText(task.title)
        output.writeText(task.prompt)
        output.writeText(task.startLocalDateTime.toString())
        output.writeText(task.timeZoneId)
        output.writeEnum(task.repeatRule.kind)
        output.writeNullableInt(task.repeatRule.intervalHours)
        output.writeEnum(task.endCondition.kind)
        output.writeNullableText(task.endCondition.endDate?.toString())
        output.writeNullableInt(task.endCondition.occurrenceCount)
        output.writeBoolean(task.enabled)
        output.writeInstant(task.eligibleFrom)
        output.writeEnum(task.creationSource)
        output.writeInstant(task.createdAt)
        output.writeInstant(task.updatedAt)
        output.writeEnum(task.state)
        output.writeNullableInstant(task.completedAt)
        output.writeNullableText(task.completionReason)
        TaskContractStorage.writeTarget(output, task.target)
        TaskContractStorage.writeMonitor(output, task.monitor)
        TaskContractStorage.writeGrants(output, task.grants)
        output.writeBoolean(task.monitorInitialized)
        output.writeNullableText(task.monitorCursor)
        output.writeInt(task.acceptedCount)
        output.writeNullableText(task.agentCompletionCondition)
        output.writeNullableInstant(task.lastCheckedAt)
        output.writeNullableText(task.dependencyReason)
        ReadingPlanStorage.write(output, task.readingPlan)
        ReadingPlanStorage.writeIds(output, task.notifiedPostIds)
    }

    private fun readRun(input: DataInputStream, version: Int): TaskRunRecord {
        val run = TaskRunRecord(
        taskId = input.readText(),
        runId = input.readText(),
        occurrenceId = input.readNullableText(),
        scheduleRevision = input.readLong(),
        plannedAt = input.readNullableInstant(),
        triggeredAt = input.readInstant(),
        origin = readEnum(input),
        installationIdentity = ToolInstallationIdentity(input.readText(), input.readText()),
        requestId = input.readNullableText(),
        status = readEnum(input),
        updatedAt = input.readInstant(),
        failureKind = input.readNullableText()?.let { value ->
            try {
                TaskRunFailureKind.valueOf(value)
            } catch (failure: IllegalArgumentException) {
                throw IOException("Scheduled task run failure value is invalid.", failure)
            }
        },
        )
        if (version < 3) return run
        return run.copy(
            contentId = input.readNullableText(),
            target = TaskContractStorage.readTarget(input),
            actionReceipts = TaskContractStorage.readActions(input),
            retryActionIds = if (version >= 4 && input.readBoolean()) {
                val count = input.readInt()
                if (count !in 1..100) throw IOException("Invalid retry action count.")
                List(count) { input.readUTF() }.toSet().also { ids ->
                    if (ids.size != count || ids.any(String::isBlank)) throw IOException("Invalid retry actions.")
                }
            } else null,
            readingCounts = if (version >= 6 && input.readBoolean()) {
                val read = input.readInt()
                val matched = input.readInt()
                if (read !in 0..8 || matched !in -1..read) throw IOException("Invalid reading counts.")
                val status = if (version >= 7) {
                    try { com.elymbot.core.contract.ScheduledReadingRunStatus.valueOf(input.readUTF()) }
                    catch (failure: IllegalArgumentException) { throw IOException("Invalid reading status.", failure) }
                } else com.elymbot.core.contract.ScheduledReadingRunStatus.COMPLETE
                val summary = if (version >= 7) input.readNullableText()?.also {
                    if (it.length > 4000) throw IOException("Invalid reading summary.")
                } else null
                com.elymbot.core.contract.ScheduledReadingRunCounts(read, matched.takeIf { it >= 0 }, status, summary)
            } else null,
            readingMatchedIds = if (version >= 7) ReadingPlanStorage.readIds(input).also {
                if (it.size > 8) throw IOException("Invalid matched post count.")
            } else emptySet(),
            claimedNotificationIds = if (version >= 7) ReadingPlanStorage.readIds(input).also {
                if (it.size > 8) throw IOException("Invalid notification count.")
            } else emptySet(),
        )
    }

    private fun writeRun(output: DataOutputStream, run: TaskRunRecord) {
        output.writeText(run.taskId)
        output.writeText(run.runId)
        output.writeNullableText(run.occurrenceId)
        output.writeLong(run.scheduleRevision)
        output.writeNullableInstant(run.plannedAt)
        output.writeInstant(run.triggeredAt)
        output.writeEnum(run.origin)
        output.writeText(run.installationIdentity.pluginId)
        output.writeText(run.installationIdentity.instanceId)
        output.writeNullableText(run.requestId)
        output.writeEnum(run.status)
        output.writeInstant(run.updatedAt)
        output.writeNullableText(run.failureKind?.name)
        output.writeNullableText(run.contentId)
        TaskContractStorage.writeTarget(output, run.target)
        TaskContractStorage.writeActions(output, run.actionReceipts)
        output.writeBoolean(run.retryActionIds != null)
        run.retryActionIds?.let { ids ->
            require(ids.size in 1..100 && ids.none(String::isBlank))
            output.writeInt(ids.size)
            ids.sorted().forEach(output::writeUTF)
        }
        output.writeBoolean(run.readingCounts != null)
        run.readingCounts?.let {
            output.writeInt(it.readCount); output.writeInt(it.matchCount ?: -1)
            output.writeUTF(it.status.name); output.writeNullableText(it.summary)
        }
        ReadingPlanStorage.writeIds(output, run.readingMatchedIds)
        ReadingPlanStorage.writeIds(output, run.claimedNotificationIds)
    }

    private fun readMutationReceipt(input: DataInputStream): MutationReceipt = MutationReceipt(
        requestId = input.readText(),
        fingerprint = input.readText(),
        resultKind = readEnum(input),
        taskId = input.readText(),
        revision = input.readNullableLong(),
        runId = input.readNullableText(),
    )

    private fun writeMutationReceipt(output: DataOutputStream, receipt: MutationReceipt) {
        output.writeText(receipt.requestId)
        output.writeText(receipt.fingerprint)
        output.writeEnum(receipt.resultKind)
        output.writeText(receipt.taskId)
        output.writeNullableLong(receipt.revision)
        output.writeNullableText(receipt.runId)
    }

    private fun <T> readItems(input: DataInputStream, maximum: Int, read: () -> T): List<T> {
        val count = input.readInt()
        if (count !in 0..maximum) throw IOException("Scheduled task store entry count is invalid.")
        return List(count) { read() }
    }

    private fun <T> writeItems(output: DataOutputStream, values: List<T>, write: (DataOutputStream, T) -> Unit) {
        output.writeInt(values.size)
        values.forEach { value -> write(output, value) }
    }

    private fun DataInputStream.readText(): String = readUTF()

    private fun DataOutputStream.writeText(value: String) = writeUTF(value)

    private fun DataInputStream.readNullableText(): String? = if (readBoolean()) readText() else null

    private fun DataOutputStream.writeNullableText(value: String?) {
        writeBoolean(value != null)
        if (value != null) writeText(value)
    }

    private fun DataInputStream.readNullableInt(): Int? = if (readBoolean()) readInt() else null

    private fun DataOutputStream.writeNullableInt(value: Int?) {
        writeBoolean(value != null)
        if (value != null) writeInt(value)
    }

    private fun DataInputStream.readNullableLong(): Long? = if (readBoolean()) readLong() else null

    private fun DataOutputStream.writeNullableLong(value: Long?) {
        writeBoolean(value != null)
        if (value != null) writeLong(value)
    }

    private fun DataInputStream.readInstant(): Instant = Instant.ofEpochSecond(readLong(), readInt().toLong())

    private fun DataOutputStream.writeInstant(value: Instant) {
        writeLong(value.epochSecond)
        writeInt(value.nano)
    }

    private fun DataInputStream.readNullableInstant(): Instant? = if (readBoolean()) readInstant() else null

    private fun DataOutputStream.writeNullableInstant(value: Instant?) {
        writeBoolean(value != null)
        if (value != null) writeInstant(value)
    }

    private inline fun <reified T : Enum<T>> readEnum(input: DataInputStream): T = try {
        enumValueOf(input.readText())
    } catch (failure: IllegalArgumentException) {
        throw IOException("Scheduled task store enum value is invalid.", failure)
    }

    private fun DataOutputStream.writeEnum(value: Enum<*>) = writeText(value.name)

    private companion object {
        const val DATA_FILE_NAME = "scheduled-tasks.bin"
        const val LOCK_FILE_NAME = "scheduled-tasks.lock"
        const val MAGIC = 0x45595354
        const val LEGACY_SCHEMA_VERSION = 1
        const val SCHEMA_VERSION = 7
        const val HEADER_SIZE = 8
        const val MAX_FILE_SIZE_BYTES = 32L * 1024L * 1024L
        const val MAX_TASKS = 10_000
        const val MAX_RUNS = 500_000
        const val MAX_RECEIPTS = 100_000

        val processLocks = ConcurrentHashMap<String, ReentrantLock>()
    }
}
