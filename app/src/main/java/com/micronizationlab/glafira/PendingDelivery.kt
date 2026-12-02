package com.micronizationlab.glafira

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Calls outlive a chat destination. Process death is recovered through the durable outbox. */
internal object PendingDeliveryRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dispatchLock = Mutex()

    fun dispatch(context: Context, pending: PendingMessage, prompt: String) {
        val app = context.applicationContext
        scope.launch { dispatchLock.withLock { executePendingMessage(app, pending, prompt) } }
    }

    suspend fun replay(context: Context) {
        val app = context.applicationContext
        scope.async { dispatchLock.withLock { replayPendingMessages(app) } }.await()
    }

    suspend fun <T> withPaused(block: () -> T): T = dispatchLock.withLock { block() }
}

internal fun appendPendingUserMessage(context: Context, message: PendingMessage): List<Msg> =
    historyStore(context.filesDir, "${message.projectId}_${message.agentName}").update({ emptyList() }) { current ->
        if (current.any { it.operationId == message.id && it.isUser }) current
        else {
            // The old queue already wrote its user message before enqueueing. Adopt that row.
            val legacyIndex = current.indexOfLast { it.isUser && it.operationId.isEmpty() && it.text == message.text && it.time == message.time }
            if (legacyIndex >= 0 && message.date.isEmpty()) current.mapIndexed { index, row -> if (index == legacyIndex) row.copy(operationId = message.id) else row }
            else current + Msg(message.text, true, message.time, message.date, message.id)
        }
    }

private fun deliverSavedResult(context: Context, message: PendingMessage) {
    val result = message.result ?: return
    appendPendingUserMessage(context, message)
    val now = Date()
    appendHistory(context, "${message.projectId}_${message.agentName}", listOf(Msg(
        result, false, SimpleDateFormat("HH:mm", Locale.getDefault()).format(now),
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(now), message.id
    )))
    PendingMessageStore(context.filesDir).delivered(message.id)
}

/** Cancellation after a remote request starts is ambiguous; keep it quarantined until owner review. */
@Deprecated("Use the claim-aware overload from a delivery attempt.")
internal fun markPendingCancellationUncertain(store: PendingMessageStore, operationId: String) {
    // Retained for the existing focused store-level regression test. Production delivery
    // always supplies the claim returned by its own claimPending invocation.
    val claimed = store.all().firstOrNull {
        it.id == operationId && it.state == PendingDeliveryState.IN_FLIGHT
    }
    markPendingCancellationUncertain(store, claimed)
}

internal fun markPendingCancellationUncertain(store: PendingMessageStore, claimed: PendingMessage?) {
    // A pre-claim cancellation must never quarantine another invocation's active delivery.
    val ownedClaim = claimed ?: return
    val current = store.all().firstOrNull { it.id == ownedClaim.id } ?: return
    if (current.state == PendingDeliveryState.IN_FLIGHT &&
        current.attempts == ownedClaim.attempts &&
        current.session == ownedClaim.session
    ) {
        store.failed(
            ownedClaim.id,
            "Запрос прерван. Результат у провайдера неизвестен.",
            retryable = false,
            unknown = true
        )
    }
}

internal suspend fun executePendingMessage(
    context: Context,
    pending: PendingMessage,
    prompt: String,
    networkAvailableProvider: (Context) -> Boolean = { app -> hasValidatedInternet(app) },
    claimPending: suspend (PendingMessageStore, String) -> PendingMessage? = { store, operationId ->
        withContext(Dispatchers.IO) { store.claim(operationId) }
    },
    providerCall: suspend (Context, PendingMessage, ProviderId, List<Msg>, String) -> AiProviderResult =
        { app, claimed, provider, history, effectivePrompt ->
            if (claimed.agentName == "ГЛАФИРА") {
                GlafiraCoordinator.respondResult(app, provider, history, effectivePrompt, claimed.projectId)
            } else {
                callAiProviderResult(app, provider, history, effectivePrompt)
            }
        },
    networkCheckPassed: Boolean = false,
    recoveryCheckPassed: Boolean = false,
    markCancellationOutcome: suspend (PendingMessageStore, PendingMessage) -> Unit =
        { activeStore, claimed -> markPendingCancellationUncertain(activeStore, claimed) }
) {
    var queueDirectory: File? = null
    var store: PendingMessageStore? = null
    var claimedByThisAttempt: PendingMessage? = null
    try {
        // Preflight never opens the pending queue; recovery probes may resolve filesDir.
        try {
            if (!networkCheckPassed && !networkAvailableProvider(context)) return
            val recoveryBlocked = if (recoveryCheckPassed) {
                GlafiraBackupRecoveryStatus.hasInterruptedRestoreFast(context)
            } else {
                isPendingDispatchBlocked(context)
            }
            if (recoveryBlocked) return
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (preflightError: Exception) {
            android.util.Log.w(
                "PendingDelivery",
                "stage=preflight; failed before queue storage was opened.",
                preflightError
            )
            return
        }

        val directory = context.filesDir
        queueDirectory = directory
        val queueStore = PendingMessageStore(directory)
        store = queueStore
        val claimed = claimPending(queueStore, pending.id) ?: return
        claimedByThisAttempt = claimed
        val history = withContext(Dispatchers.IO) { appendPendingUserMessage(context, claimed) }
        val provider = runCatching { ProviderId.valueOf(claimed.providerId) }.getOrDefault(ProviderId.GIGACHAT)
        val reply = providerCall(context, claimed, provider, history, claimed.systemPrompt ?: prompt)
        // Once the response arrives, navigation/cancellation must not discard it.
        withContext(NonCancellable + Dispatchers.IO) {
            when (reply) {
                is AiProviderResult.Success -> {
                    queueStore.result(claimed.id, reply.text)
                    deliverSavedResult(context, claimed.copy(state = PendingDeliveryState.RESULT_READY, result = reply.text))
                }
                is AiProviderResult.Failure -> {
                    val partial = reply.takeIf { it.error.partialResults.isNotEmpty() }?.userText()
                    queueStore.failed(
                        claimed.id, partial ?: reply.error.message, reply.error.canRetryAutomatically,
                        reply.error.outcome == AiRequestOutcome.UNKNOWN, reply.error.retryAfterMillis, partial
                    )
                    if (partial != null) appendPartialResult(context, claimed.copy(result = partial))
                }
            }
        }
    } catch (cancelled: CancellationException) {
        withContext(NonCancellable + Dispatchers.IO) {
            val activeStore = store
            val ownedClaim = claimedByThisAttempt
            val storageFailure = runCatching {
                if (activeStore != null && ownedClaim != null) {
                    markCancellationOutcome(activeStore, ownedClaim)
                }
            }.exceptionOrNull()
            if (storageFailure != null) {
                if (storageFailure !== cancelled) cancelled.addSuppressed(storageFailure)
                queueDirectory?.let { directory ->
                    runCatching {
                        recordStorageDiagnostic(
                            directory,
                            "pending_queue.json",
                            "cancellation_outcome_${storageFailure.javaClass.simpleName}"
                        )
                    }
                }
            }
        }
        throw cancelled
    } catch (error: Exception) {
        withContext(NonCancellable + Dispatchers.IO) {
            // Only the invocation that acquired this exact claim may quarantine it.
            // A competing pre-claim failure must not alter another worker's active delivery.
            val stateFailure = runCatching {
                val ownedClaim = claimedByThisAttempt
                val activeStore = store
                val current = if (activeStore != null) {
                    ownedClaim?.let { claim -> activeStore.all().firstOrNull { it.id == claim.id } }
                } else {
                    null
                }
                if (activeStore != null && ownedClaim != null &&
                    current?.state == PendingDeliveryState.IN_FLIGHT &&
                    current.attempts == ownedClaim.attempts &&
                    current.session == ownedClaim.session
                ) {
                    activeStore.failed(
                        ownedClaim.id,
                        "Не удалось подтвердить результат. Проверьте запрос перед повтором.",
                        retryable = false,
                        unknown = true
                    )
                }
            }.exceptionOrNull()
            if (stateFailure != null && stateFailure !== error) error.addSuppressed(stateFailure)
            val directory = queueDirectory
            if (stateFailure != null) {
                val category = "queue_quarantine_${stateFailure.javaClass.simpleName}"
                directory?.let {
                    recordStorageDiagnostic(it, "pending_queue.json", category)
                }
                // Keep the fallback category-only: exception messages may contain user data.
                android.util.Log.e("PendingDelivery", "stage=quarantine; category=$category")
            }
            if (directory != null) {
                runCatching {
                    recordStorageDiagnostic(
                        directory,
                        "pending_queue.json",
                        (if (store == null) "queue_open_" else "queue_delivery_") + error.javaClass.simpleName
                    )
                }
            } else {
                android.util.Log.e(
                    "PendingDelivery",
                    "stage=queue_open; failed before queue storage could be opened.",
                    error
                )
            }
        }
    }
}

private fun appendPartialResult(context: Context, message: PendingMessage) {
    val partial = message.result ?: return
    appendHistory(context, "${message.projectId}_${message.agentName}", listOf(Msg(
        partial, false, "", message.date, "${message.id}:partial"
    )))
}

internal suspend fun replayPendingMessages(context: Context) {
    val store = PendingMessageStore(context.filesDir)
    val queue = withContext(Dispatchers.IO) { store.all() }
    if (queue.isEmpty()) return
    val now = System.currentTimeMillis()
    val hasLocalResults = queue.any {
        (it.state == PendingDeliveryState.UNCERTAIN && it.result != null) ||
            it.state == PendingDeliveryState.RESULT_READY
    }
    val hasDueQueued = queue.any {
        it.state == PendingDeliveryState.QUEUED && it.nextAttemptAt <= now
    }
    // An offline poll with only queued work must not scan the recovery tree.
    val networkAvailable = hasDueQueued && hasValidatedInternet(context)
    if (!hasLocalResults && !networkAvailable) return
    // One full probe per online/local-result poll; dispatchLock prevents restore while replay runs.
    if (isPendingDispatchBlocked(context)) return
    queue.forEach { message ->
        if (message.state == PendingDeliveryState.UNCERTAIN && message.result != null) {
            withContext(Dispatchers.IO) { appendPartialResult(context, message) }
        } else if (message.state == PendingDeliveryState.RESULT_READY) {
            withContext(Dispatchers.IO) { deliverSavedResult(context, message) }
        } else if (networkAvailable && message.state == PendingDeliveryState.QUEUED && message.nextAttemptAt <= now) {
            val prompt = when (message.agentName) {
                "ГЛАФИРА" -> "Ты — Глафира, главный координатор проектов. Помогай структурировать задачи и управлять проектами."
                "АНАЛИТИК" -> "Ты — Аналитик. Глубоко анализируй данные, находи закономерности и давай объективные выводы."
                "ПРОГРАММИСТ" -> "Ты — Программист. Пиши код, находи ошибки и предлагай архитектурные решения."
                else -> "Ты — помощник. Отвечай по делу на русском языке."
            }
            executePendingMessage(
                context,
                message,
                prompt,
                recoveryCheckPassed = true
            )
        }
    }
}

private fun hasValidatedInternet(context: Context): Boolean {
    val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
    val capabilities = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
    return capabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
        capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

/** A process may have died between restore commit phases; no remote operation may use that snapshot. */
internal fun isPendingDispatchBlocked(context: Context): Boolean =
    GlafiraBackupRecoveryStatus.hasInterruptedRestore(context)
