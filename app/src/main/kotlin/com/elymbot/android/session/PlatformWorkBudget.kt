package com.elymbot.android.session

import android.content.Context
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Independent session and API budgets. Waiting work remains cancellable. */
internal class PlatformWorkBudget(context: Context) {
    private val app = context.applicationContext
    private val preferences = PlatformConcurrencyPreferences(app)
    private val lock = Mutex()
    private val changed = MutableStateFlow(0L)
    private var sessions = 0
    private var requests = 0

    fun update(limits: PlatformConcurrencyLimits?) {
        preferences.write(limits)
        changed.value += 1
    }

    private suspend fun <T> permit(session: Boolean, block: suspend () -> T): T {
        while (true) {
            val revision = changed.value
            val acquired = lock.withLock {
                val limits = preferences.effective(platformDeviceCapacity(app))
                if (session && sessions < limits.sessions) { sessions++; true }
                else if (!session && requests < limits.modelRequests) { requests++; true }
                else false
            }
            if (acquired) break
            changed.first { it != revision }
        }
        try {
            return block()
        } finally {
            withContext(NonCancellable) {
                lock.withLock { if (session) sessions-- else requests--; changed.value += 1 }
            }
        }
    }

    suspend fun <T> session(block: suspend () -> T): T = permit(true, block)
    suspend fun <T> request(block: suspend () -> T): T = permit(false, block)
}

internal class BudgetedModelGateway(private val delegate: ModelGateway, private val budget: PlatformWorkBudget) : ModelGateway {
    override suspend fun listModels(serviceId: String) = budget.request { delegate.listModels(serviceId) }
    override suspend fun probe(model: ModelReference) = budget.request { delegate.probe(model) }
    override suspend fun probeVision(model: ModelReference) = budget.request { delegate.probeVision(model) }
    override suspend fun complete(request: ModelRequest) = budget.request { delegate.complete(request) }
}
