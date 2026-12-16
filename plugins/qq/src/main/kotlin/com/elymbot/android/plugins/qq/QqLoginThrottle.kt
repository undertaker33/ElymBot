package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.PlatformLoginException
import com.elymbot.core.contract.PlatformLoginException.Reason
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Local scheduling and side-effect budgets for one user login intent. */
internal class QqLoginThrottle(
    directory: File? = null,
    private val wallMillis: () -> Long = System::currentTimeMillis,
) {
    private val cooldownFile = directory?.let { File(it, "qq-login-cooldown") }
    private var pendingManual = false
    private var persistedUntil = 0L
    private var readFailed = false
    private var nextCheck = 0L
    private var lastCheck: Long? = null
    private var checkStep = 0
    private var urgentUsed = false
    private var lastUrgent: Long? = null
    private var quickUsed = false
    private var qrUsed = false
    private var blocked = false
    private var blockedUntil: Long? = null
    private var lastAction: Long? = null
    private var eligibleForManual = false
    private var connectedAt: Long? = null
    private var stableCredit = false
    private var recoveryUsed = false

    init {
        cooldownFile?.let { file ->
            if (file.exists()) {
                val fields = runCatching {
                    require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() <= 64)
                    file.readText(Charsets.UTF_8).trim().split('|').also { require(it.size == 2) }
                }.onFailure { readFailed = true }.getOrNull()
                persistedUntil = fields?.get(0)?.toLongOrNull()?.takeIf { it >= 0 } ?: (wallMillis() + 300_000)
                pendingManual = fields?.get(1) != "0"
            }
        }
    }

    @Synchronized fun canStartIntent(now: Long, explicit: Boolean = false): Boolean =
        (blockedUntil?.let { now - it >= 0 } ?: true) &&
            wallMillis() >= persistedUntil && (!pendingManual || explicit)

    @Synchronized fun newIntent(now: Long, explicit: Boolean = false): Boolean {
        if (!canStartIntent(now, explicit)) {
            if (!explicit) return false
            if (readFailed) throw PlatformLoginException(Reason.STORAGE)
            throw PlatformLoginException(Reason.COOLDOWN, remainingSeconds(now))
        }
        if ((pendingManual || persistedUntil != 0L) && !persist(0, false)) {
            if (explicit) throw PlatformLoginException(Reason.STORAGE)
            return false
        }
        readFailed = false
        pendingManual = false
        persistedUntil = 0
        quickUsed = false
        qrUsed = false
        blocked = blockedUntil?.let { now - it < 0 } == true
        eligibleForManual = false
        connectedAt = null
        stableCredit = false
        recoveryUsed = false
        resetChecks(now)
        return true
    }

    @Synchronized fun reserveCheck(now: Long, urgent: Boolean = false, deadline: Boolean = false): Boolean {
        if (blocked) return false
        if (lastCheck != null && now < nextCheck) {
            if ((!deadline && (!urgent || !canUrgent(now))) || now - checkNotNull(lastCheck) < TWO_SECONDS) return false
            if (!deadline) {
                urgentUsed = true
                lastUrgent = now
            }
        }
        lastCheck = now
        val seconds = CHECK_SECONDS[checkStep.coerceAtMost(CHECK_SECONDS.lastIndex)]
        nextCheck = now + seconds * SECOND
        checkStep = (checkStep + 1).coerceAtMost(CHECK_SECONDS.size)
        return true
    }

    @Synchronized fun delayMillis(now: Long): Long =
        (maxOf(nextCheck - now, blockedUntil?.let { if (blocked) it - now else 0 } ?: 0)
            .coerceAtLeast(0) / 1_000_000L).coerceAtLeast(1)

    @Synchronized fun requestUrgent(now: Long) {
        if (canUrgent(now)) lastCheck?.let {
            val candidate = maxOf(now, it + TWO_SECONDS)
            if (candidate < nextCheck) {
                nextCheck = candidate
                urgentUsed = true
                lastUrgent = now
            }
        }
    }

    @Synchronized fun observeLogin(loggedIn: Boolean, offline: Boolean) {
        eligibleForManual = !loggedIn && !offline
    }

    @Synchronized fun canLookUpQuick(): Boolean = !blocked && !quickUsed
    @Synchronized fun isBlocked(): Boolean = blocked

    @Synchronized fun reserveQuick(now: Long): Boolean {
        if (blocked || quickUsed || lastAction?.let { now - it < ACTION_COOLDOWN } == true) return false
        if (!persistPending(60_000)) return false
        quickUsed = true
        lastAction = now
        return true
    }

    @Synchronized fun reserveAutomaticQr(now: Long): Boolean {
        if (blocked || qrUsed) return false
        if (lastAction?.let { now - it < ACTION_COOLDOWN } == true) return false
        if (!persistPending(60_000)) return false
        qrUsed = true
        quickUsed = true
        lastAction = now
        return true
    }

    @Synchronized fun reserveManualQr(now: Long) {
        if (blocked) {
            val seconds = remainingSeconds(now)
            if (seconds > 0) throw PlatformLoginException(Reason.COOLDOWN, seconds)
        }
        if (blocked || !eligibleForManual) throw PlatformLoginException(Reason.NOT_READY)
        val remaining = lastAction?.let { ACTION_COOLDOWN - (now - it) } ?: 0
        if (remaining > 0) throw PlatformLoginException(Reason.COOLDOWN, (remaining - 1) / SECOND + 1)
        if (!persistPending(60_000)) throw PlatformLoginException(Reason.STORAGE)
        qrUsed = true
        quickUsed = true
        lastAction = now
    }

    private fun remainingSeconds(now: Long): Long = maxOf(
        (persistedUntil - wallMillis()).takeIf { it > 0 }?.let { (it - 1) / 1_000 + 1 } ?: 0,
        blockedUntil?.minus(now)?.takeIf { it > 0 }?.let { (it - 1) / SECOND + 1 } ?: 0,
    )

    @Synchronized fun block(now: Long, restricted: Boolean = false, retryAfterSeconds: Long? = null): Long {
        blocked = true
        val duration = if (restricted) {
            maxOf(RESTRICTED_TIME, (retryAfterSeconds ?: 0).coerceIn(0, 31_536_000) * SECOND)
        } else BLOCK_TIME
        val previous = blockedUntil
        if (previous == null || previous - now < duration) blockedUntil = now + duration
        persistPending(duration / 1_000_000L)
        return remainingSeconds(now)
    }

    @Synchronized fun connected(now: Long) {
        if (connectedAt == null) {
            connectedAt = now
            urgentUsed = false
        }
        eligibleForManual = false
        if (pendingManual) {
            pendingManual = false
            persist(persistedUntil, false)
        }
    }

    @Synchronized fun disconnected(now: Long) {
        if (connectedAt?.let { now - it >= STABLE_TIME } == true) stableCredit = true
        connectedAt = null
        eligibleForManual = false
    }

    @Synchronized fun allowGuestRecovery(now: Long): Boolean {
        val stable = connectedAt?.let { now - it >= STABLE_TIME } == true
        if (stable || stableCredit) {
            quickUsed = false
            qrUsed = false
            recoveryUsed = false
        }
        connectedAt = null
        stableCredit = false
        if (blocked || recoveryUsed) return false
        recoveryUsed = true
        resetChecks(now)
        return true
    }

    private fun resetChecks(now: Long) {
        nextCheck = lastCheck?.let { maxOf(now, it + TWO_SECONDS) } ?: now
        checkStep = 0
        urgentUsed = false
    }

    private fun canUrgent(now: Long): Boolean =
        !urgentUsed && (lastUrgent?.let { now - it >= ACTION_COOLDOWN } ?: true)

    private fun persistPending(durationMillis: Long): Boolean {
        if (cooldownFile == null) {
            pendingManual = true
            return true
        }
        val until = maxOf(persistedUntil, wallMillis() + durationMillis)
        if (!persist(until, true)) return false
        persistedUntil = until
        pendingManual = true
        return true
    }

    private fun persist(until: Long, manual: Boolean): Boolean {
        val file = cooldownFile ?: return true
        return runCatching {
            val temporary = File(file.parentFile, "qq-login-cooldown.tmp")
            temporary.writeText(until.toString() + "|" + if (manual) "1" else "0", Charsets.UTF_8)
            try {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }.isSuccess
    }

    private companion object {
        const val SECOND = 1_000_000_000L
        const val TWO_SECONDS = 2 * SECOND
        const val ACTION_COOLDOWN = 15 * SECOND
        const val BLOCK_TIME = 60 * SECOND
        const val RESTRICTED_TIME = 300 * SECOND
        const val STABLE_TIME = 60 * SECOND
        val CHECK_SECONDS = longArrayOf(2, 5, 10, 15, 15, 30)
    }
}
