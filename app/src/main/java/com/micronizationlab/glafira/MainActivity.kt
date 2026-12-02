package com.micronizationlab.glafira

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.Executors
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Process-wide ordered queue for draft reads/saves/conditional clears, message admission,
 * pin reads/writes, and chat clears. Submission happens synchronously at the UI action,
 * so work from a disposed screen cannot overtake a later mutation or a read from a reopened screen.
 */
internal object ChatStorageQueue {
    private val lock = Any()
    private val pendingDrafts = mutableMapOf<String, DraftTask>()
    private val executor = ThreadPoolExecutor(
        1,
        1,
        0L,
        java.util.concurrent.TimeUnit.MILLISECONDS,
        LinkedBlockingQueue<Runnable>()
    ) { runnable -> Thread(runnable, "glafira-chat-storage").apply { isDaemon = true } }

    fun <T> submit(block: suspend () -> T): Future<T> = synchronized(lock) {
        // A normal operation is a FIFO barrier: later draft edits must queue after it.
        pendingDrafts.clear()
        executor.submit<T> { kotlinx.coroutines.runBlocking { block() } }
    }

    fun <T> submitRead(block: suspend () -> T): Future<T> = synchronized(lock) {
        pendingDrafts.clear()
        val task = object : FutureTask<T>(Callable { kotlinx.coroutines.runBlocking { block() } }) {
            override fun done() {
                if (isCancelled) executor.remove(this)
            }
        }
        executor.execute(task)
        task
    }

    fun submitDraft(historyKey: String, save: suspend () -> Unit) {
        synchronized(lock) {
            val queued = pendingDrafts[historyKey]
            if (queued != null && !queued.started) {
                // Coalesce only while this save is still adjacent in the shared FIFO queue.
                queued.action = save
            } else {
                DraftTask(historyKey, save).also { task ->
                    pendingDrafts[historyKey] = task
                    executor.execute(task)
                }
            }
        }
    }

    private class DraftTask(
        private val historyKey: String,
        initialAction: suspend () -> Unit
    ) : Runnable {
        @Volatile var started = false
        var action: suspend () -> Unit = initialAction

        override fun run() {
            val selectedAction = synchronized(ChatStorageQueue.lock) {
                started = true
                if (ChatStorageQueue.pendingDrafts[historyKey] === this) ChatStorageQueue.pendingDrafts.remove(historyKey)
                action
            }
            runCatching { kotlinx.coroutines.runBlocking { selectedAction() } }
        }
    }
}

/** Serializes project catalog mutations, reads, and their UI publication. */
internal object ProjectCatalogMutationGate {
    private val mutex = Mutex()

    suspend fun <T> withExclusive(block: suspend () -> T): T = mutex.withLock { block() }
}

internal suspend fun <T> awaitChatStorage(future: Future<T>): T = try {
    // Interrupt only this waiter on coroutine cancellation; the queued storage operation continues.
    runInterruptible(Dispatchers.IO) { future.get() }
} catch (error: ExecutionException) {
    throw error.cause ?: error
}

/**
 * Weak keys bound registry memory to chats that are still composed or have queued work.
 * Callers keep the historyKey strongly reachable while an operation can still use its generation.
 */
internal object ChatDraftRevisionRegistry {
    private val revisions = WeakHashMap<String, AtomicLong>()

    @Synchronized
    fun forChat(historyKey: String): AtomicLong =
        revisions.getOrPut(historyKey) { AtomicLong(0L) }

}

private class ChatScreenTransientState {
    var draftInitialized by mutableStateOf(false)
    var draftLoadError by mutableStateOf<String?>(null)
    var draftLoadAttempt by mutableIntStateOf(0)
    var transferInProgress by mutableStateOf(false)
}

// Shared ICQ/XP palette is declared once in GlafiraDesignSystem.kt.

enum class AgentGroup(val title: String) {
    IA("ИНТЕЛЛЕКТУАЛЬНЫЕ АГЕНТЫ"),
    AI("МОДЕЛИ ИИ")
}

data class A(
    val n: String, val d: String, val on: Boolean, val emoji: String,
    val prompt: String, val fullDesc: String,
    val providerId: ProviderId = ProviderId.GIGACHAT,
    val group: AgentGroup = AgentGroup.IA
)
data class Msg(val text: String, val isUser: Boolean, val time: String, val date: String = "", val operationId: String = "")

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { App() }
    }
}

@Composable
fun App() {
    val context = LocalContext.current
    var needsRecovery by remember { mutableStateOf(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context)) }
    var recoveryUnlocked by remember { mutableStateOf(!isBiometricEnabled(context)) }
    if (needsRecovery) {
        val activity = context as? androidx.fragment.app.FragmentActivity
        if (!recoveryUnlocked) {
            LaunchedEffect(needsRecovery) {
                if (activity != null) {
                    showBiometricPrompt(
                        activity = activity,
                        onSuccess = { recoveryUnlocked = true },
                        onError = { }
                    )
                }
            }
            Column(
                Modifier.fillMaxSize().background(Bg).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("GLAFIRA", color = Gr, fontSize = 32.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.height(8.dp))
                Text("ВОССТАНОВЛЕНИЕ ЗАБЛОКИРОВАНО", color = Tx, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                Text("Подтверди личность, чтобы открыть резервное копирование и восстановление.", color = Tx)
                Spacer(Modifier.height(24.dp))
                Button(
                    onClick = {
                        if (activity != null) {
                            showBiometricPrompt(
                                activity = activity,
                                onSuccess = { recoveryUnlocked = true },
                                onError = { }
                            )
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Gr, contentColor = Bg)
                ) {
                    Text("РАЗБЛОКИРОВАТЬ")
                }
            }
        } else {
            Column(Modifier.fillMaxSize().background(Bg).padding(16.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Text("Восстановление было прервано", color = Red, fontSize = 20.sp)
                Text("Введите пароль прерванного восстановления и выполните откат ниже. Рабочие данные и отправка задач заблокированы до завершения отката.", color = Tx)
                // Keep the explicit recovery-state action visible before the detailed form.
                Button(onClick = { needsRecovery = GlafiraCoreBackupCoordinator.hasInterruptedRestore(context) }) {
                    Text("ПРОВЕРИТЬ И ПРОДОЛЖИТЬ")
                }
                BackupSettingsSection()
            }
        }
    } else WorkspaceApp()
}

@Composable
private fun WorkspaceApp() {
    var currentAgent by remember { mutableStateOf<A?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var settingsVisitGeneration by remember { mutableIntStateOf(0) }
    var settingsBackRefreshInProgress by remember { mutableStateOf(false) }
    var showCouncil by remember { mutableStateOf(false) }
    var showTaskQueue by remember { mutableStateOf(false) }
    var statusRefresh by remember { mutableStateOf(0) }
    val context = LocalContext.current
    var projects by remember { mutableStateOf(emptyList<Project>()) }
    var currentProject by remember { mutableStateOf(defaultProjects().first()) }
    var projectsLoaded by remember { mutableStateOf(false) }
    var projectLoadError by remember { mutableStateOf<String?>(null) }
    var projectCatalogRevision by remember { mutableIntStateOf(0) }
    var projectSelectionInitialized by remember { mutableStateOf(false) }
    var projectSelectionGeneration by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    fun openSettings() {
        settingsVisitGeneration++
        settingsBackRefreshInProgress = false
        showSettings = true
    }

    suspend fun loadProjectCatalog() = ProjectCatalogMutationGate.withExclusive {
        projectLoadError = null
        val loaded = withContext(Dispatchers.IO) { loadProjects(context) }
        if (loaded.isEmpty()) throw java.io.IOException("Каталог проектов пуст.")
        val previousId = if (projectSelectionInitialized) currentProject.id else null
        projects = loaded
        currentProject = loaded.firstOrNull { it.id == previousId } ?: loaded.first()
        projectSelectionInitialized = true
        projectsLoaded = true
    }

    LaunchedEffect(context) {
        SoundHelper.init(context)
        try {
            loadProjectCatalog()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            projects = emptyList()
            projectsLoaded = false
            projectLoadError = error.message ?: "Не удалось загрузить проекты."
        }
    }

    var unlocked by remember {
        mutableStateOf(!isBiometricEnabled(context))
    }

    if (!unlocked) {
        val activity = context as? androidx.fragment.app.FragmentActivity
        LaunchedEffect(Unit) {
            if (activity != null) {
                showBiometricPrompt(
                    activity = activity,
                    onSuccess = { unlocked = true },
                    onError = { }
                )
            }
        }
        Column(
            Modifier.fillMaxSize().background(Bg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("GLAFIRA", color = Gr, fontSize = 32.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(8.dp))
            Text("ЗАБЛОКИРОВАНО", color = Tx, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = {
                    if (activity != null) {
                        showBiometricPrompt(
                            activity = activity,
                            onSuccess = { unlocked = true },
                            onError = { }
                        )
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Gr, contentColor = Bg)
            ) {
                Text("РАЗБЛОКИРОВАТЬ", fontWeight = FontWeight.Bold)
            }
        }
        return
    }

    LaunchedEffect(Unit) {
        // Recover interrupted calls once, then retry only outcomes known to be safe.
        while (true) {
            try {
                PendingDeliveryRuntime.replay(context)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                recordStorageDiagnostic(context.filesDir, "pending_queue.json", "replay_${error.javaClass.simpleName}")
            }
            delay(5_000)
        }
    }

    Surface(Modifier.fillMaxSize(), color = Bg) {
        if (!projectsLoaded) {
            Column(
                Modifier.fillMaxSize().background(Bg).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    if (projectLoadError == null) "ЗАГРУЗКА ПРОЕКТОВ…" else "НЕ УДАЛОСЬ ЗАГРУЗИТЬ ПРОЕКТЫ",
                    color = Gr,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                projectLoadError?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, color = Tx, fontSize = 12.sp)
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = {
                        scope.launch {
                            try {
                                loadProjectCatalog()
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                projects = emptyList()
                                projectsLoaded = false
                                projectLoadError = error.message ?: "Не удалось загрузить проекты."
                            }
                        }
                    }) { Text("ПОВТОРИТЬ") }
                }
            }
        } else {
            when {
            showSettings -> SettingsScreen(
                onBack = {
                    val visit = settingsVisitGeneration
                    if (!settingsBackRefreshInProgress) {
                        settingsBackRefreshInProgress = true
                        scope.launch {
                            try {
                                ProjectCatalogMutationGate.withExclusive {
                                    val loaded = withContext(Dispatchers.IO) { loadProjects(context) }
                                    if (loaded.isEmpty()) throw java.io.IOException("Каталог проектов пуст.")
                                    // A completion from an earlier Settings visit cannot close a later visit.
                                    if (settingsVisitGeneration == visit && showSettings) {
                                        projects = loaded
                                        currentProject = loaded.firstOrNull { it.id == currentProject.id } ?: loaded.first()
                                        statusRefresh++
                                        showSettings = false
                                    }
                                }
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                if (settingsVisitGeneration == visit) {
                                    ToastHelper.short(context, error.message ?: "Не удалось обновить проекты. Настройки оставлены открытыми.")
                                }
                            } finally {
                                if (settingsVisitGeneration == visit) settingsBackRefreshInProgress = false
                            }
                        }
                    }
                },
                currentProject = currentProject
            )
            showCouncil -> CouncilScreen(onBack = { showCouncil = false })
            showTaskQueue -> TaskQueueScreen(currentProject = currentProject, onBack = { showTaskQueue = false })
            currentAgent == null -> ContactList(
                projects = projects,
                currentProject = currentProject,
                refreshKey = statusRefresh,
                onProjectSelect = {
                    projectSelectionGeneration++
                    projectSelectionInitialized = true
                    currentProject = it
                },
                onProjectPickerOpen = { onReady ->
                    scope.launch {
                        try {
                            ProjectCatalogMutationGate.withExclusive {
                                val loaded = withContext(Dispatchers.IO) { loadProjects(context) }
                                if (loaded.isEmpty()) throw java.io.IOException("Каталог проектов пуст.")
                                projects = loaded
                                currentProject = loaded.firstOrNull { it.id == currentProject.id } ?: loaded.first()
                                projectSelectionInitialized = true
                                onReady()
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            ToastHelper.short(context, error.message ?: "Не удалось загрузить проекты.")
                        }
                    }
                },
                onProjectAdd = { name ->
                    val selectionGenerationAtSubmission = projectSelectionGeneration
                    scope.launch {
                        try {
                            ProjectCatalogMutationGate.withExclusive {
                                val (selectedProject, loaded) = withContext(Dispatchers.IO) {
                                    createOrSelectProjectWithCatalog(context, name).let { it.selected to it.projects }
                                }
                                projectCatalogRevision++
                                projects = loaded
                                if (projectSelectionGeneration == selectionGenerationAtSubmission) {
                                    currentProject = selectedProject
                                    projectSelectionInitialized = true
                                }
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            ToastHelper.short(context, error.message ?: "Не удалось создать проект.")
                        }
                    }
                },
                onProjectDelete = { project ->
                    scope.launch {
                        try {
                            ProjectCatalogMutationGate.withExclusive {
                                val updated = withContext(Dispatchers.IO) { deleteProject(context, project) }
                                projectCatalogRevision++
                                projects = updated
                                if (currentProject.id == project.id) {
                                    currentProject = projects.firstOrNull() ?: defaultProjects().first()
                                    projectSelectionGeneration++
                                    projectSelectionInitialized = true
                                }
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            ToastHelper.short(context, error.message ?: "Не удалось удалить проект.")
                        }
                    }
                },
                onAgentClick = { currentAgent = it },
                onSettingsClick = { openSettings() },
                onCouncilClick = { showCouncil = true },
                onTaskQueueClick = { showTaskQueue = true }
            )
            else -> ChatScreen(
                agent = currentAgent!!,
                project = currentProject,
                projects = projects,
                onProjectSelect = {
                    projectSelectionGeneration++
                    projectSelectionInitialized = true
                    currentProject = it
                },
                onProjectAdd = { name ->
                    val selectionGenerationAtSubmission = projectSelectionGeneration
                    scope.launch {
                        try {
                            ProjectCatalogMutationGate.withExclusive {
                                val (selected, loaded) = withContext(Dispatchers.IO) {
                                    createOrSelectProjectWithCatalog(context, name).let { it.selected to it.projects }
                                }
                                projectCatalogRevision++
                                projects = loaded
                                if (projectSelectionGeneration == selectionGenerationAtSubmission) {
                                    currentProject = selected
                                    projectSelectionInitialized = true
                                }
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            ToastHelper.short(context, error.message ?: "Не удалось создать проект.")
                        }
                    }
                },
                onProjectDelete = { project ->
                    scope.launch {
                        try {
                            ProjectCatalogMutationGate.withExclusive {
                                val updated = withContext(Dispatchers.IO) { deleteProject(context, project) }
                                projectCatalogRevision++
                                projects = updated
                                if (currentProject.id == project.id) {
                                    currentProject = projects.firstOrNull() ?: defaultProjects().first()
                                    projectSelectionGeneration++
                                    projectSelectionInitialized = true
                                }
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            ToastHelper.short(context, error.message ?: "Не удалось удалить проект.")
                        }
                    }
                },
                onBack = { currentAgent = null },
                onOpenSettings = { openSettings() }
            )
            }
        }
    }
}

@Composable
fun StatusFlower(isOnline: Boolean, size: Dp = 12.dp) {
    Canvas(Modifier.size(size)) {
        val c = if (isOnline) Color(0xFF55B84A) else Color(0xFF9A9A9A)
        val r = size.toPx() / 4f
        repeat(5) { i ->
            val angle = (i * 72f - 90f) * PI / 180
            drawCircle(
                color = c,
                radius = r,
                center = Offset(
                    x = center.x + cos(angle).toFloat() * r,
                    y = center.y + sin(angle).toFloat() * r
                )
            )
        }
        drawCircle(Color(0xFFFFFFAA), radius = size.toPx() / 6f, center = center)
    }
}

@Composable
fun GroupHeader(title: String, count: Int, expanded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(GrD).clickable { onToggle() }.padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(if (expanded) "▼" else "▶", color = Gr, fontSize = 10.sp)
        Spacer(Modifier.width(6.dp))
        Text(title, color = Gr, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.weight(1f))
        Text("$count", color = Tx, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
fun AgentRow(a: A, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }.padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusFlower(a.on, 14.dp)
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.size(24.dp).clip(CircleShape)
                .background(Color.White)
                .border(1.dp, Line, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(a.emoji, fontSize = 14.sp)
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(a.n, color = if (a.on) Color(0xFF202020) else Tx, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(
                if (a.on) "${a.providerId.displayName} · готов" else "Не настроен",
                color = Tx, fontSize = 10.sp
            )
        }
        StatusFlower(a.on, 12.dp)
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
}

@Composable
fun ContactList(
    projects: List<Project>,
    currentProject: Project,
    refreshKey: Int,
    onProjectSelect: (Project) -> Unit,
    onProjectPickerOpen: (onReady: () -> Unit) -> Unit,
    onProjectAdd: (String) -> Unit,
    onProjectDelete: (Project) -> Unit,
    onAgentClick: (A) -> Unit,
    onSettingsClick: () -> Unit,
    onCouncilClick: () -> Unit,
    onTaskQueueClick: () -> Unit
) {
    val context = LocalContext.current
    var showAddDialog by remember { mutableStateOf(false) }
    var showProjectMenu by remember { mutableStateOf(false) }
    var newProjectName by remember { mutableStateOf("") }
    var projectToDelete by remember { mutableStateOf<Project?>(null) }
    var notConfiguredAgent by remember { mutableStateOf<A?>(null) }
    var iaExpanded by remember { mutableStateOf(true) }
    var aiExpanded by remember { mutableStateOf(true) }

    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
    var isOnline by remember { mutableStateOf(cm.activeNetwork != null) }
    var previousOnline by remember { mutableStateOf(isOnline) }
    LaunchedEffect(Unit) {
        while (true) {
            isOnline = cm.activeNetwork != null
            if (isOnline && !previousOnline) SoundHelper.playOnline()
            previousOnline = isOnline
            delay(2000)
        }
    }

    val list = remember(context, refreshKey) {
        listOf(
            A("ГЛАФИРА", "Главный координатор", hasAnyGlafiraProvider(context), "🤖",
                "Ты — Глафира, главный координатор проектов. Ты помогаешь пользователю структурировать задачи, планировать и управлять проектами. Отвечай четко и по делу.",
                "Главный управляющий интеллект. Она не просто отвечает на вопросы, а помогает доводить дела до результата. Умеет разбивать сложные задачи на шаги, распределять их между другими агентами и следить за выполнением.",
                loadGlafiraPrimaryProvider(context), AgentGroup.IA),
            A("АНАЛИТИК", "Исследование и анализ", isProviderConfigured(context, ProviderId.GIGACHAT), "📊",
                "Ты — Аналитик. Твоя задача — глубоко анализировать данные, искать закономерности, строить прогнозы и давать объективные выводы. Будь точен.",
                "Специалист по данным. Занимается исследованием рынков, поиском закономерностей, анализом конкурентов и финансовых показателей. Отвечает за факты и цифры.",
                ProviderId.GIGACHAT, AgentGroup.IA),
            A("ПРОГРАММИСТ", "Код и технические задачи", isProviderConfigured(context, ProviderId.GIGACHAT), "💻",
                "Ты — Программист. Ты пишешь код, находишь баги и предлагаешь архитектурные решения. Твой ответ должен содержать код и краткое объяснение.",
                "Технический специалист. Пишет код на разных языках, проверяет его на ошибки, предлагает архитектуру и помогает с техническими решениями. Отвечает за IT-часть проекта.",
                ProviderId.GIGACHAT, AgentGroup.IA),
            A("GigaChat", "GigaChat · модель", isProviderConfigured(context, ProviderId.GIGACHAT), "🟣",
                "Ты — GigaChat. Отвечай по делу, структурированно, на русском языке.",
                "Прямой доступ к модели GigaChat без роли агента. Универсальный помощник.",
                ProviderId.GIGACHAT, AgentGroup.AI),
            A("OpenAI", "OpenAI API · не настроен", isProviderConfigured(context, ProviderId.OPENAI), "🟢",
                "Ты — ИИ-помощник на базе моделей OpenAI. Отвечай чётко, структурированно, с примерами.",
                "Провайдер OpenAI для анализа, текстов и программирования. Требуется отдельный API-ключ; API-биллинг не входит в подписку ChatGPT.",
                ProviderId.OPENAI, AgentGroup.AI),
            A("DeepSeek", "DeepSeek · не настроен", isProviderConfigured(context, ProviderId.DEEPSEEK), "🔵",
                "Ты — DeepSeek. Специализируешься на логике, коде и аналитике.",
                "Модель DeepSeek. Логические задачи, программирование, аналитика. Для работы нужен API-ключ DeepSeek (платный, но дешёвый).",
                ProviderId.DEEPSEEK, AgentGroup.AI),
            A("Grok", "xAI · не настроен", isProviderConfigured(context, ProviderId.GROK), "⚫",
                "Ты — Grok от xAI. Отвечай с лёгкой иронией, но по делу.",
                "Модель xAI. Универсальный помощник. Для работы нужен API-ключ xAI (платный).",
                ProviderId.GROK, AgentGroup.AI),
            A("Алиса", "Yandex · адаптер в разработке", isProviderConfigured(context, ProviderId.YANDEX), "🟡",
                "Ты — Алиса от Яндекс. Отвечай на русском, дружелюбно и по делу.",
                "YandexGPT через Yandex Cloud. Русскоязычные задачи. Для работы нужен API-ключ Yandex Cloud и folder ID.",
                ProviderId.YANDEX, AgentGroup.AI),
            A("Gemini", "Google · бесплатный тариф", isProviderConfigured(context, ProviderId.GEMINI), "✨",
                "Ты — Gemini от Google. Анализируй, объясняй и помогай решать задачи.",
                "Google Gemini API. Для некоторых моделей есть бесплатный тариф с ограничениями; Google может использовать данные бесплатного уровня для улучшения продуктов.",
                ProviderId.GEMINI, AgentGroup.AI),
            A("OpenRouter Free", "Бесплатные модели · лимиты", isProviderConfigured(context, ProviderId.OPENROUTER), "🆓",
                "Ты — ИИ-помощник через OpenRouter. Отвечай точно и структурированно.",
                "Маршрутизатор бесплатных моделей разных разработчиков. Доступность моделей и лимиты меняются; политики обработки данных зависят от выбранного провайдера.",
                ProviderId.OPENROUTER, AgentGroup.AI)
        )
    }

    Column(Modifier.fillMaxSize().background(Bg)) {
        Row(
            Modifier.fillMaxWidth().background(XpBlue).padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("✿", color = Color.White, fontSize = 17.sp)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("GLAFIRA AI HUB", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text("СЕТЬ АГЕНТОВ · 2003", color = Color.White.copy(alpha = 0.88f), fontSize = 9.sp)
            }
            Text("—  □  ×", color = Color.White, fontSize = 12.sp)
        }
        Row(Modifier.fillMaxWidth().background(GrD).border(1.dp, Line).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Проект: ", color = Tx, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            Box {
                Row(
                    modifier = Modifier
                        .clickable {
                            onProjectPickerOpen { showProjectMenu = true }
                        }
                        .clearAndSetSemantics {
                            contentDescription = "Выбрать проект: ${currentProject.name}"
                            role = Role.Button
                            onClick(label = "Выбрать проект") {
                                onProjectPickerOpen { showProjectMenu = true }
                                true
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(currentProject.name, color = Gr, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Text(" ▼", color = Gr, fontSize = 8.sp)
                }
                DropdownMenu(expanded = showProjectMenu, onDismissRequest = { showProjectMenu = false }) {
                    projects.forEach { proj ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            DropdownMenuItem(
                                text = { Text(proj.name, color = if (proj.id == currentProject.id) Gr else Color(0xFF202020)) },
                                onClick = { onProjectSelect(proj); showProjectMenu = false },
                                modifier = Modifier.weight(1f)
                            )
                            if (projects.size > 1) {
                                Text("✕", color = Red, modifier = Modifier.clickable {
                                    projectToDelete = proj
                                }.padding(8.dp))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(28.dp).border(1.dp, Gr, RoundedCornerShape(2.dp))
                    .clickable { onTaskQueueClick() }
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Открыть очередь задач"
                        onClick(label = "Открыть очередь задач") { onTaskQueueClick(); true }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("☷", color = Gr, fontSize = 16.sp)
            }
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.size(24.dp).border(1.dp, Gr, RoundedCornerShape(2.dp))
                    .clickable { onCouncilClick() }
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Открыть совет директоров"
                        onClick(label = "Открыть совет директоров") { onCouncilClick(); true }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("🏛", fontSize = 12.sp)
            }
            Spacer(Modifier.width(6.dp))
            Box(Modifier.size(24.dp).border(1.dp, Gr, RoundedCornerShape(2.dp)).clickable { showAddDialog = true }, contentAlignment = Alignment.Center) {
                Text("+", color = Gr, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.size(24.dp).border(1.dp, Gr, RoundedCornerShape(2.dp))
                    .clickable { onSettingsClick() }
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Открыть настройки"
                        onClick(label = "Открыть настройки") { onSettingsClick(); true }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("⚙", fontSize = 12.sp)
            }
        }

        projectToDelete?.let { targetProject ->
            AlertDialog(
                onDismissRequest = { projectToDelete = null },
                title = { Text("Удалить проект: " + targetProject.name, color = Color(0xFF202020)) },
                text = { Text("Все чаты в этом проекте будут безвозвратно удалены.") },
                confirmButton = {
                    TextButton(onClick = {
                        onProjectDelete(targetProject)
                        projectToDelete = null
                        showProjectMenu = false
                    }) {
                        Text("Удалить", color = Red)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { projectToDelete = null }) { Text("Отмена", color = Tx) }
                }
            )
        }

        if (showAddDialog) {
            AlertDialog(
                onDismissRequest = { showAddDialog = false },
                title = { Text("Новый проект", color = Color(0xFF202020)) },
                text = { TextField(value = newProjectName, onValueChange = { newProjectName = it }, placeholder = { Text("Название...") }) },
                confirmButton = {
                    TextButton(onClick = {
                        if (newProjectName.isNotBlank()) { onProjectAdd(newProjectName); newProjectName = ""; showAddDialog = false }
                    }) { Text("Создать", color = Gr) }
                }
            )
        }

        if (notConfiguredAgent != null) {
            val agent = notConfiguredAgent!!
            AlertDialog(
                onDismissRequest = { notConfiguredAgent = null },
                title = { Text("${agent.n} не настроен", color = Color(0xFF202020)) },
                text = {
                    Column {
                        Text("Провайдер ${agent.providerId.displayName} пока не подключён.")
                        Spacer(Modifier.height(8.dp))
                        Text("Добавьте API-ключ в Настройках, чтобы активировать этот чат.", color = Tx, fontSize = 12.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { notConfiguredAgent = null; onSettingsClick() }) {
                        Text("В НАСТРОЙКИ", color = Gr)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { notConfiguredAgent = null }) {
                        Text("ЗАКРЫТЬ", color = Tx)
                    }
                }
            )
        }

        Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
            LazyColumn(Modifier.fillMaxWidth().background(Color.White).border(1.dp, Line)) {
                item {
                    GroupHeader(
                        title = AgentGroup.IA.title,
                        count = list.count { it.group == AgentGroup.IA },
                        expanded = iaExpanded,
                        onToggle = { iaExpanded = !iaExpanded }
                    )
                }
                if (iaExpanded) {
                    val iaList = list.filter { it.group == AgentGroup.IA }
                    itemsIndexed(
                        items = iaList,
                        key = { _, a -> a.n }
                    ) { _, a ->
                        AgentRow(a) { if (!a.on) notConfiguredAgent = a else onAgentClick(a) }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
                item {
                    GroupHeader(
                        title = AgentGroup.AI.title,
                        count = list.count { it.group == AgentGroup.AI },
                        expanded = aiExpanded,
                        onToggle = { aiExpanded = !aiExpanded }
                    )
                }
                if (aiExpanded) {
                    val aiList = list.filter { it.group == AgentGroup.AI }
                    itemsIndexed(
                        items = aiList,
                        key = { _, a -> a.n }
                    ) { _, a ->
                        AgentRow(a) { if (!a.on) notConfiguredAgent = a else onAgentClick(a) }
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth().background(GrD).border(1.dp, Line).padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusFlower(isOnline, 8.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                if (isOnline) "ONLINE | ${currentProject.name}" else "OFFLINE | ${currentProject.name}",
                color = Tx, fontSize = 9.sp, fontFamily = FontFamily.Monospace
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    agent: A,
    project: Project,
    projects: List<Project>,
    onProjectSelect: (Project) -> Unit,
    onProjectAdd: (String) -> Unit,
    onProjectDelete: (Project) -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit = {}
) {
    val context = LocalContext.current
    val historyKey = "${project.id}_${agent.n}"
    val draftIoDispatcher = remember { Executors.newSingleThreadExecutor().asCoroutineDispatcher() }
    DisposableEffect(draftIoDispatcher) {
        onDispose { draftIoDispatcher.close() }
    }

    var inputText by remember(historyKey) { mutableStateOf("") }
    val draftRevision = remember(historyKey) { ChatDraftRevisionRegistry.forChat(historyKey) }
    val transientState = remember(historyKey) { ChatScreenTransientState() }
    LaunchedEffect(historyKey, transientState.draftLoadAttempt) {
        transientState.draftInitialized = false
        transientState.draftLoadError = null
        try {
            val savedDraft = withContext(Dispatchers.IO) {
                awaitChatStorage(ChatStorageQueue.submit { loadDraft(context, project.id, agent.n) })
            }
            inputText = savedDraft
            transientState.draftInitialized = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            transientState.draftLoadError = error.message ?: "Не удалось загрузить черновик."
            ToastHelper.short(context, transientState.draftLoadError!!)
        }
    }
    var selectedPhotoUri by remember(historyKey) { mutableStateOf<Uri?>(null) }
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri -> selectedPhotoUri = uri }
    var messages by remember(historyKey) { mutableStateOf(emptyList<Msg>()) }
    var pendingMessages by remember(historyKey) { mutableStateOf(emptyList<PendingMessage>()) }
    var pinned by remember(historyKey) { mutableStateOf(emptySet<Int>()) }
    var historyInitialized by remember(historyKey) { mutableStateOf(false) }
    var historySnapshotGeneration by remember(historyKey) { mutableIntStateOf(0) }
    var lastObservedMessage by remember(historyKey) { mutableStateOf<Msg?>(null) }
    var retryConfirmation by remember { mutableStateOf<PendingMessage?>(null) }
    LaunchedEffect(historyKey) {
        while (true) {
            try {
                val shouldLoadPinned = !historyInitialized
                val requestedSnapshotGeneration = historySnapshotGeneration
                val snapshotFuture = ChatStorageQueue.submitRead {
                        GlafiraCoreMaintenanceGate.withExecution {
                            GlafiraFileMaintenance.withExclusive {
                                Triple(
                                    loadHistory(context, historyKey),
                                    loadPendingQueue(context).filter {
                                        it.projectId == project.id && it.agentName == agent.n &&
                                            it.state != PendingDeliveryState.COMPLETED && it.state != PendingDeliveryState.CANCELLED
                                    },
                                    if (shouldLoadPinned) loadPinned(context, historyKey) else null
                                )
                            }
                        }
                    }
                try {
                    val (history, pending, loadedPinned) = withContext(Dispatchers.IO) {
                        awaitChatStorage(snapshotFuture)
                    }
                    if (requestedSnapshotGeneration == historySnapshotGeneration) {
                        messages = history
                        pendingMessages = pending
                        if (shouldLoadPinned) {
                            pinned = loadedPinned.orEmpty()
                            lastObservedMessage = history.lastOrNull()
                            historyInitialized = true
                        }
                    }
                } finally {
                    // Remove obsolete queued snapshots when this polling effect is cancelled.
                    snapshotFuture.cancel(false)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: java.io.IOException) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        recordStorageDiagnostic(context.filesDir, "chat_$historyKey.json", "poll_${error.javaClass.simpleName}")
                    }
                }
            }
            delay(1_000)
        }
    }
    val isLoading = pendingMessages.any {
        it.state in setOf(PendingDeliveryState.QUEUED, PendingDeliveryState.IN_FLIGHT, PendingDeliveryState.RESULT_READY)
    }
    val latestProjectId by rememberUpdatedState(project.id)
    val latestAgentName by rememberUpdatedState(agent.n)
    val chatSelectionToken = remember(project.id, agent.n) { Any() }
    val latestChatSelectionToken by rememberUpdatedState(chatSelectionToken)
    val latestIsLoading by rememberUpdatedState(isLoading)
    var recoveryCheckInProgress by remember { mutableStateOf(false) }
    var showProfile by remember { mutableStateOf(false) }
    var isSearching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showTransferDialog by remember { mutableStateOf(false) }
    var showPinnedPanel by remember { mutableStateOf(false) }
    var messageActionIndex by remember { mutableStateOf<Int?>(null) }
    var showClearConfirm by remember(historyKey) { mutableStateOf(false) }
    var clearInProgress by remember(historyKey) { mutableStateOf(false) }
    var pinMutationGeneration by remember(historyKey) { mutableIntStateOf(0) }
    var pinLastPublishedGeneration by remember(historyKey) { mutableIntStateOf(0) }
    var pinClearGeneration by remember(historyKey) { mutableIntStateOf(0) }
    var expandedMessages by remember { mutableStateOf(setOf<Int>()) }
    var isListening by remember { mutableStateOf(false) }
    var speakingIndex by remember { mutableStateOf<Int?>(null) }
    var showProjectSelector by remember { mutableStateOf(false) }
    var showAddProjectDialog by remember { mutableStateOf(false) }
    var newProjectName by remember { mutableStateOf("") }
    var projectToDelete by remember { mutableStateOf<Project?>(null) }
    var showDeleteProjectDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    fun showStorageErrorOnMain(message: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            ToastHelper.short(context, message)
        }
    }

    fun enqueueDraftSave(value: String) {
        val queuedHistoryKey = historyKey
        try {
            ChatStorageQueue.submitDraft(queuedHistoryKey) {
                try {
                    saveDraft(context, project.id, agent.n, value)
                } catch (error: Exception) {
                    showStorageErrorOnMain(error.message ?: "Не удалось сохранить черновик.")
                }
            }
        } catch (error: Exception) {
            ToastHelper.short(context, error.message ?: "Не удалось поставить черновик в очередь сохранения.")
        }
    }

    fun updatePendingQueue(action: () -> Unit, onSuccess: () -> Unit = {}) {
        val requestedProjectId = project.id
        val requestedAgentName = agent.n
        val requestedSelectionToken = chatSelectionToken
        val future = try {
            // Enqueue synchronously on click; navigation can cancel only the UI waiter.
            ChatStorageQueue.submit {
                action()
                loadPendingQueue(context).filter {
                    it.projectId == requestedProjectId && it.agentName == requestedAgentName &&
                        it.state != PendingDeliveryState.COMPLETED && it.state != PendingDeliveryState.CANCELLED
                }
            }
        } catch (error: Exception) {
            ToastHelper.short(context, error.message ?: "Не удалось поставить изменение очереди в обработку.")
            return
        }
        scope.launch {
            try {
                val refreshed = withContext(Dispatchers.IO) { awaitChatStorage(future) }
                if (latestChatSelectionToken === requestedSelectionToken) {
                    pendingMessages = refreshed
                    onSuccess()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ToastHelper.short(context, error.message ?: "Не удалось обновить очередь запросов.")
            }
        }
    }

    fun persistPinned(transform: (Set<Int>) -> Set<Int>) {
        val requestGeneration = ++pinMutationGeneration
        val clearGenerationAtSubmission = pinClearGeneration
        val selectionTokenAtSubmission = chatSelectionToken
        val future = try {
            // Queue order protects disk state; the generation protects UI publication order.
            ChatStorageQueue.submit {
                GlafiraCoreMaintenanceGate.withExecution {
                    GlafiraFileMaintenance.withExclusive {
                        val confirmed = loadPinned(context, historyKey)
                        if (!isProjectActive(context, project.id)) {
                            confirmed
                        } else {
                            val currentHistory = loadHistory(context, historyKey)
                            transform(confirmed).filter { it in currentHistory.indices }
                                .toSet().also { savePinned(context, historyKey, it) }
                        }
                    }
                }
            }
        } catch (error: Exception) {
            ToastHelper.short(context, error.message ?: "Не удалось поставить закрепления в очередь сохранения.")
            return
        }
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) { awaitChatStorage(future) }
                if (pinClearGeneration == clearGenerationAtSubmission &&
                    latestChatSelectionToken === selectionTokenAtSubmission &&
                    requestGeneration >= pinLastPublishedGeneration
                ) {
                    pinLastPublishedGeneration = requestGeneration
                    pinned = updated
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ToastHelper.short(context, error.message ?: "Не удалось сохранить закрепления.")
            }
        }
    }

    LaunchedEffect(Unit) {
        TtsHelper.init(context)
    }

    LaunchedEffect(historyInitialized, messages.lastOrNull()) {
        if (!historyInitialized) return@LaunchedEffect
        val latest = messages.lastOrNull() ?: return@LaunchedEffect
        val previousMessage = lastObservedMessage
        if (latest != previousMessage) {
            lastObservedMessage = latest
            val autoSpeak = context.getSharedPreferences("glafira_audio", Context.MODE_PRIVATE)
                .getBoolean("auto_speak_responses", false)
            if (shouldAutoSpeakAgentReply(previousMessage, latest, autoSpeak)) {
                TtsHelper.speak(latest.text) { speakingIndex = null }
                speakingIndex = messages.lastIndex
            }
        }
    }

    val speechLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        isListening = false
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val text = spoken?.firstOrNull().orEmpty()
            if (text.isNotBlank()) {
                if (!transientState.draftInitialized) {
                    ToastHelper.short(context, "Результат распознавания не применён: черновик ещё не загружен.")
                } else {
                    inputText = (inputText + " " + text).trim()
                    draftRevision.incrementAndGet()
                    enqueueDraftSave(inputText)
                }
            }
        }
    }

    fun launchSpeechRecognition() {
        // Device/vendor recognizer discovery can fail before ActivityResult launch.
        // Keep the entire discovery + intent + launch sequence inside one recovery boundary.
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                isListening = false
                ToastHelper.short(context, "Распознавание речи недоступно")
                return
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Говорите...")
            }
            isListening = true
            speechLauncher.launch(intent)
        } catch (e: Exception) {
            isListening = false
            ToastHelper.short(context, "Не удалось запустить распознавание")
        }
    }

    // Microphone access is requested only after the owner explicitly taps the voice control.
    val microphonePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchSpeechRecognition()
        } else {
            isListening = false
            ToastHelper.short(context, "Без разрешения микрофона голосовой ввод недоступен")
        }
    }

    fun startVoiceInput() {
        if (!transientState.draftInitialized) {
            ToastHelper.short(context, "Сначала загрузите черновик.")
            return
        }
        val hasPermission = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        launchSpeechRecognition()
    }

    val displayedMessages = if (searchQuery.isBlank()) messages else messages.filter { it.text.contains(searchQuery, ignoreCase = true) }

    LaunchedEffect(messages.size) {
        if (!isSearching && messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size + pendingMessages.size - 1)
        }
    }

    fun sendMessage(text: String, recoveryCheckPassed: Boolean = false) {
        if (text.isBlank()) return
        // Local owner commands must remain available even while backup recovery blocks dispatch.
        if (agent.n == "ГЛАФИРА" && isGitHubConnectCommand(text)) {
            val requestedDraftRevision = draftRevision.get()
            val requestedHistoryKey = historyKey
            val requestedSelectionToken = chatSelectionToken
            val clearFuture = try {
                ChatStorageQueue.submit {
                    ChatDraftRevisionRegistry.forChat(requestedHistoryKey)
                    if (draftRevision.get() == requestedDraftRevision &&
                        loadDraft(context, project.id, agent.n) == text &&
                        draftRevision.get() == requestedDraftRevision
                    ) {
                        clearDraft(context, project.id, agent.n)
                        true
                    } else false
                }
            } catch (error: Exception) {
                ToastHelper.short(context, error.message ?: "Не удалось поставить очистку черновика в очередь.")
                return
            }
            // Settings opens only after the durable clear is confirmed. On failure the
            // composer remains intact so the owner can retry without losing the command.
            scope.launch {
                try {
                    val cleared = withContext(Dispatchers.IO) { awaitChatStorage(clearFuture) }
                    if (latestChatSelectionToken === requestedSelectionToken) {
                        if (!cleared) {
                            ToastHelper.short(context, "Черновик изменился до очистки. Текст сохранён; повторите команду.")
                        } else {
                            if (inputText == text && draftRevision.get() == requestedDraftRevision) inputText = ""
                            onOpenSettings()
                            ToastHelper.short(context, "Открыл настройки подключения GitHub.")
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    ToastHelper.short(context, error.message ?: "Не удалось очистить черновик. Текст оставлен для повторной попытки.")
                }
            }
            return
        }
        if (isLoading || recoveryCheckInProgress) return
        if (!recoveryCheckPassed) {
            val requestedProjectId = project.id
            val requestedAgentName = agent.n
            // A fresh identity is created for every A -> B -> A selection cycle.
            // Comparing only IDs would let an older suspended send resume in the new A.
            val requestedSelectionToken = chatSelectionToken
            recoveryCheckInProgress = true
            scope.launch {
                val recoveryPending = try {
                    withContext(Dispatchers.IO) { isPendingDispatchBlocked(context) }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            recordStorageDiagnostic(context.filesDir, "pending_queue.json", "preflight_${error.javaClass.simpleName}")
                        }
                    }
                    ToastHelper.short(context, error.message ?: "Не удалось проверить состояние восстановления. Повтори попытку.")
                    return@launch
                } finally {
                    recoveryCheckInProgress = false
                }
                if (recoveryPending) {
                    ToastHelper.short(context, "Сначала заверши восстановление резервной копии в настройках.")
                } else if (
                    latestProjectId != requestedProjectId ||
                    latestAgentName != requestedAgentName ||
                    latestChatSelectionToken !== requestedSelectionToken ||
                    latestIsLoading
                ) {
                    // The owner navigated or another request started while storage was checked.
                    // Do not enqueue the old chat's text into a different/currently busy chat.
                    ToastHelper.short(context, "Чат изменился во время проверки. Повтори отправку в текущем чате.")
                } else {
                    sendMessage(text, recoveryCheckPassed = true)
                }
            }
            return
        }
        val requestedProjectId = project.id
        val requestedAgentName = agent.n
        val requestedSelectionToken = chatSelectionToken
        val clearCurrentDraft = inputText == text
        val requestedDraftRevision = draftRevision.get()
        val requestedHistoryKey = historyKey
        recoveryCheckInProgress = true
        val admissionFuture = try {
            ChatStorageQueue.submit {
                    // Keep the weak revision-registry key alive until admission finishes.
                    ChatDraftRevisionRegistry.forChat(requestedHistoryKey)
                    val now = Date()
                    val projectContext = buildProjectContext(context, requestedProjectId, requestedAgentName)
                    val fullPrompt = if (projectContext.isBlank()) agent.prompt else "${agent.prompt}\n\n$projectContext"
                    val pending = PendingMessage(
                        requestedProjectId, requestedAgentName, text,
                        SimpleDateFormat("HH:mm", Locale.getDefault()).format(now),
                        if (requestedAgentName == "ГЛАФИРА") loadGlafiraPrimaryProvider(context).name else agent.providerId.name,
                        date = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(now),
                        systemPrompt = fullPrompt
                    )
                    var recoveryPendingAtAdmission = false
                    var projectMissingAtAdmission = false
                    var updatedMessages: List<Msg>? = null
                    var storageWarning: String? = null
                    val accepted = GlafiraCoreMaintenanceGate.withExecution {
                        GlafiraFileMaintenance.withExclusive {
                            if (GlafiraBackupRecoveryStatus.hasInterruptedRestoreFast(context)) {
                                recoveryPendingAtAdmission = true
                                false
                            } else if (!isProjectActive(context, requestedProjectId)) {
                                projectMissingAtAdmission = true
                                false
                            } else {
                                val admitted = PendingMessageStore(context.filesDir).addIfNoOutstanding(pending)
                                if (admitted) {
                                    try {
                                        updatedMessages = appendPendingUserMessage(context, pending)
                                    } catch (error: Exception) {
                                        storageWarning = "Запрос сохранён в очереди, но историю чата не удалось обновить."
                                    }
                                    if (clearCurrentDraft && draftRevision.get() == requestedDraftRevision) {
                                        try {
                                            if (loadDraft(context, requestedProjectId, requestedAgentName) == text &&
                                                draftRevision.get() == requestedDraftRevision
                                            ) {
                                                clearDraft(context, requestedProjectId, requestedAgentName)
                                            }
                                        } catch (error: Exception) {
                                            storageWarning = "Запрос сохранён, но черновик не удалось проверить или очистить."
                                        }
                                    }
                                }
                                admitted
                            }
                        }
                    }
                    if (accepted) {
                        // Dispatch is process-scoped, so navigation cannot cancel a durably admitted message.
                        PendingDeliveryRuntime.dispatch(context, pending, fullPrompt)
                    }
                    Pair(
                        Triple(
                            pending to fullPrompt,
                            Triple(accepted, recoveryPendingAtAdmission, projectMissingAtAdmission),
                            updatedMessages
                        ),
                        storageWarning
                    )
                }
        } catch (error: Exception) {
            recoveryCheckInProgress = false
            ToastHelper.short(context, "Не удалось поставить сообщение в очередь сохранения. Черновик оставлен: ${error.message ?: "ошибка хранилища"}")
            return
        }
        scope.launch {
            try {
                val admission = awaitChatStorage(admissionFuture)
                val (admissionData, storageWarning) = admission
                val (pendingAndPrompt, admissionStatus, updatedMessages) = admissionData
                val (pending, fullPrompt) = pendingAndPrompt
                val (accepted, recoveryPendingAtAdmission, projectMissingAtAdmission) = admissionStatus
                if (recoveryPendingAtAdmission) {
                    ToastHelper.short(context, "Сначала заверши восстановление резервной копии в настройках.")
                    return@launch
                }
                if (projectMissingAtAdmission) {
                    ToastHelper.short(context, "Этот проект уже удалён. Выбери существующий проект и повтори отправку.")
                    return@launch
                }
                if (!accepted) {
                    ToastHelper.short(context, "В этом чате уже есть незавершённый запрос.")
                    return@launch
                }
                storageWarning?.let { ToastHelper.short(context, it) }
                val stillSelected = latestProjectId == requestedProjectId &&
                    latestAgentName == requestedAgentName &&
                    latestChatSelectionToken === requestedSelectionToken
                if (stillSelected) {
                    updatedMessages?.let { messages = it }
                    pendingMessages = pendingMessages + pending
                    if (clearCurrentDraft && inputText == text && draftRevision.get() == requestedDraftRevision) inputText = ""
                }
                SoundHelper.playSent()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ToastHelper.short(context, "Не удалось сохранить сообщение. Черновик оставлен: ${error.message ?: "ошибка хранилища"}")
            } finally {
                recoveryCheckInProgress = false
            }
        }
    }

    retryConfirmation?.let { pending ->
        AlertDialog(
            onDismissRequest = { retryConfirmation = null },
            title = { Text("Повторить запрос?") },
            text = { Text("Предыдущий запрос мог уже выполниться у провайдера. Повтор создаст новый вызов и может повторно израсходовать квоту.") },
            confirmButton = { TextButton(onClick = {
                updatePendingQueue(
                    action = { PendingMessageStore(context.filesDir).retry(pending.id) },
                    onSuccess = { retryConfirmation = null }
                )
            }) { Text("Повторить") } },
            dismissButton = { TextButton(onClick = { retryConfirmation = null }) { Text("Назад") } }
        )
    }

    if (showAddProjectDialog) {
        AlertDialog(
            onDismissRequest = { showAddProjectDialog = false },
            title = { Text("Новый проект", color = Color(0xFF202020)) },
            text = {
                TextField(
                    value = newProjectName,
                    onValueChange = { newProjectName = it },
                    singleLine = true,
                    placeholder = { Text("Название проекта…") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newProjectName.isNotBlank()) {
                        onProjectAdd(newProjectName)
                        newProjectName = ""
                        showAddProjectDialog = false
                    }
                }) { Text("Создать", color = Gr) }
            },
            dismissButton = {
                TextButton(onClick = { newProjectName = ""; showAddProjectDialog = false }) {
                    Text("Отмена", color = Tx)
                }
            }
        )
    }
    if (showDeleteProjectDialog && projectToDelete != null) {
        val target = projectToDelete!!
        AlertDialog(
            onDismissRequest = { projectToDelete = null; showDeleteProjectDialog = false },
            title = { Text("Удалить проект?", color = Color(0xFF202020)) },
            text = { Text("Все чаты проекта «${target.name}» и его закрепления будут безвозвратно удалены.", color = Tx) },
            confirmButton = {
                TextButton(onClick = {
                    onProjectDelete(target)
                    projectToDelete = null
                    showDeleteProjectDialog = false
                }) { Text("Удалить", color = Red) }
            },
            dismissButton = {
                TextButton(onClick = { projectToDelete = null; showDeleteProjectDialog = false }) {
                    Text("Отмена", color = Tx)
                }
            }
        )
    }

    if (showProfile) {
        ProfileScreen(agent = agent, onBack = { showProfile = false })
    } else {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().background(Color(0xFFDCE8F4)).border(1.dp, Line).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (isSearching) {
                    TextField(
                        value = searchQuery, onValueChange = { searchQuery = it },
                        placeholder = { Text("Поиск...", color = Tx, fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.White, unfocusedContainerColor = Color.White, focusedTextColor = Color(0xFF202020), unfocusedTextColor = Color(0xFF202020), focusedIndicatorColor = Gr)
                    )
                    Text("✕", color = Gr, fontSize = 16.sp, modifier = Modifier.clickable { isSearching = false; searchQuery = "" }.padding(start = 8.dp))
                } else {
                    Text("←", color = Gr, fontSize = 18.sp,
                        modifier = Modifier.clickable { onBack() }.padding(end = 6.dp))
                    Box(Modifier.weight(1f)) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 5.dp)
                                .clickable { showProjectSelector = true }
                                .clearAndSetSemantics {
                                    contentDescription = "Выбрать проект: ${project.name}"
                                    role = Role.Button
                                    onClick(label = "Выбрать проект") {
                                        showProjectSelector = true
                                        true
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "▣ ${project.name}  ▾",
                                color = Gr, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace, maxLines = 1
                            )
                        }
                        DropdownMenu(expanded = showProjectSelector, onDismissRequest = { showProjectSelector = false }) {
                            projects.forEach { item ->
                                DropdownMenuItem(
                                    text = { Text(item.name, color = if (item.id == project.id) Gr else Color(0xFF202020)) },
                                    trailingIcon = {
                                        if (projects.size > 1) {
                                            Text(
                                                "✕", color = Red,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                    .clickable {
                                                        projectToDelete = item
                                                        showDeleteProjectDialog = true
                                                        showProjectSelector = false
                                                    }
                                                    .semantics { contentDescription = "Удалить проект: ${item.name}" }
                                            )
                                        }
                                    },
                                    onClick = { onProjectSelect(item); showProjectSelector = false }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("+ Новый проект", color = Gr, fontWeight = FontWeight.Bold) },
                                onClick = { showProjectSelector = false; showAddProjectDialog = true }
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Row(Modifier.weight(1f).clickable { showProfile = true }, verticalAlignment = Alignment.CenterVertically) {
                        Text(agent.emoji, fontSize = 16.sp)
                        Spacer(Modifier.width(6.dp))
                        Column {
                            Text(agent.n, color = Gr, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            Text(
                                if (agent.on) "Online · ${agent.providerId.displayName} · ${messages.size} сообщ." else "Offline",
                                color = Tx, fontSize = 8.sp, fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    Text("⬆", fontSize = 14.sp, color = Gr, modifier = Modifier.clickable { scope.launch { listState.animateScrollToItem(0) } }.padding(end = 8.dp))
                    Text("📌", fontSize = 14.sp, modifier = Modifier.clickable(enabled = historyInitialized) { showPinnedPanel = !showPinnedPanel }.padding(end = 8.dp))
                    Text("🔍", fontSize = 14.sp, modifier = Modifier.clickable { isSearching = true }.padding(end = 8.dp))
                    Text("↗", fontSize = 16.sp, color = Gr, modifier = Modifier.clickable(enabled = historyInitialized && messages.isNotEmpty()) { showTransferDialog = true }.padding(end = 8.dp))
                    Text("🔇", fontSize = 14.sp, modifier = Modifier.clickable {
                        TtsHelper.stop()
                        speakingIndex = null
                    }.padding(end = 8.dp))
                    Text("📋", fontSize = 14.sp, modifier = Modifier.clickable(enabled = historyInitialized) {
                        copyToClipboard(context, messages.joinToString("\n") { m -> val who = if (m.isUser) "Вы" else agent.n; "[${m.date} ${m.time}] $who: ${m.text}" })
                    }.padding(end = 8.dp))
                    Text("📤", fontSize = 14.sp, modifier = Modifier.clickable(enabled = historyInitialized) { exportChatToFile(context, project.name, agent.n, messages) }.padding(end = 8.dp))
                    Text("🗑", fontSize = 14.sp, modifier = Modifier.clickable { showClearConfirm = true })
                }
            }

            if (showPinnedPanel && pinned.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = GrD),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Column(Modifier.padding(8.dp)) {
                        Text("📌 ЗАКРЕПЛЁННЫЕ", color = Gr, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Spacer(Modifier.height(4.dp))
                        pinned.sorted().forEach { idx ->
                            if (idx < messages.size) {
                                val m = messages[idx]
                                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        m.text.take(80) + if (m.text.length > 80) "…" else "",
                                        color = Color(0xFF202020), fontSize = 10.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text("✕", color = Red, fontSize = 12.sp, modifier = Modifier.clickable {
                                        persistPinned { confirmed -> confirmed - idx }
                                    }.padding(start = 6.dp))
                                }
                            }
                        }
                    }
                }
            }

            LazyColumn(state = listState, modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(pendingMessages) { _, pending ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp)) {
                        Text(
                            when (pending.state) {
                                PendingDeliveryState.QUEUED -> "⏳ В очереди: ${pending.text.take(60)}. Попытка ${pending.attempts}/${PendingMessageStore.MAX_ATTEMPTS}"
                                PendingDeliveryState.IN_FLIGHT -> "Запрос выполняется: ${pending.text.take(60)}"
                                PendingDeliveryState.RESULT_READY -> "Результат сохранён; восстанавливаем историю."
                                else -> pending.error ?: "Запрос требует проверки."
                            }, color = Tx, fontSize = 11.sp
                        )
                        Row {
                            if (pending.state == PendingDeliveryState.UNCERTAIN || pending.state == PendingDeliveryState.FAILED) {
                                TextButton(onClick = { retryConfirmation = pending }) { Text("Повторить…") }
                            }
                            if (pending.state != PendingDeliveryState.IN_FLIGHT && pending.state != PendingDeliveryState.RESULT_READY) {
                                TextButton(onClick = {
                                    updatePendingQueue(action = { PendingMessageStore(context.filesDir).cancel(pending.id) })
                                }) { Text("Отменить") }
                            }
                        }
                    }
                }

                if (searchQuery.isBlank() && messages.isNotEmpty()) {
                    item {
                        Text("— ${dateLabel(messages.first().date)} —", color = Tx, fontSize = 9.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
                items(displayedMessages.size) { displayIdx ->
                    val msg = displayedMessages[displayIdx]
                    val realIdx = messages.indexOf(msg)
                    val isPinned = realIdx in pinned
                    val isExpanded = realIdx in expandedMessages
                    val isLong = isLongMessage(msg.text)
                    val prevDate = if (realIdx > 0) messages[realIdx - 1].date else ""
                    val showDateDivider = searchQuery.isBlank() && realIdx > 0 && prevDate != msg.date
                    if (showDateDivider) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            Text("— ${dateLabel(msg.date)} —", color = Tx, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (msg.isUser) Arrangement.End else Arrangement.Start) {
                        Column(horizontalAlignment = if (msg.isUser) Alignment.End else Alignment.Start) {
                            val shape = if (msg.isUser) {
                                RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 6.dp, bottomEnd = 0.dp)
                            } else {
                                RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 0.dp, bottomEnd = 6.dp)
                            }
                            Box(
                                Modifier.clip(shape)
                                    .background(if (msg.isUser) Color(0xFFE5F0FA) else Color.White)
                                    .border(1.dp, if (msg.isUser) Color(0xFF8BAFD0) else Color(0xFFB8C9D8), shape)
                                    .combinedClickable(
                                        onClick = {},
                                        onLongClick = { messageActionIndex = realIdx }
                                    )
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Column {
                                    Text(
                                        if (isLong && !isExpanded) collapsedText(msg.text) else msg.text,
                                        color = Color(0xFF202020),
                                        fontSize = 13.sp
                                    )
                                    if (isLong) {
                                        Text(
                                            if (isExpanded) "Свернуть" else "Показать полностью",
                                            color = Tx, fontSize = 9.sp, fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.clickable {
                                                expandedMessages = if (isExpanded) expandedMessages - realIdx else expandedMessages + realIdx
                                            }.padding(top = 4.dp)
                                        )
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (isPinned) Text("📌 ", fontSize = 8.sp)
                                Text(msg.time, color = Tx, fontSize = 8.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 2.dp))
                                if (!msg.isUser) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (speakingIndex == realIdx) "⏹" else "🔊",
                                        fontSize = 10.sp,
                                        modifier = Modifier.clickable {
                                            if (speakingIndex == realIdx) {
                                                TtsHelper.stop()
                                                speakingIndex = null
                                            } else {
                                                TtsHelper.speak(msg.text) { speakingIndex = null }
                                                speakingIndex = realIdx
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                if (isLoading) { item { TypingIndicator(agentName = agent.n) } }
                if (isSearching && displayedMessages.isEmpty()) { item { Text("Ничего не найдено", color = Tx, modifier = Modifier.padding(12.dp), fontSize = 12.sp) } }
                if (!isLoading && displayedMessages.isNotEmpty() && !displayedMessages.last().isUser && searchQuery.isBlank()) {
                    item { QuickActionsRow(onAction = { sendMessage(it) }) }
                }
            }

            if (!isSearching) {
                Column(Modifier.fillMaxWidth().background(GrD)) {
                    selectedPhotoUri?.let {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "ФОТО ВЫБРАНО · обработка изображения ещё не подключена",
                                color = Tx,
                                fontSize = 10.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "✕",
                                color = Red,
                                modifier = Modifier.clickable { selectedPhotoUri = null }.padding(horizontal = 8.dp)
                            )
                        }
                    }
                    if (transientState.draftLoadError != null) {
                        Text(
                            "Черновик не загружен. Повторить",
                            color = Red,
                            fontSize = 11.sp,
                            modifier = Modifier.clickable { transientState.draftLoadAttempt++ }.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(36.dp).border(1.dp, if (isListening) Red else if (transientState.draftInitialized) Gr else Tx, RoundedCornerShape(2.dp)).clickable(enabled = transientState.draftInitialized) { startVoiceInput() },
                        contentAlignment = Alignment.Center
                    ) { Text(if (isListening) "🔴" else "🎤", fontSize = 16.sp) }
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier.size(36.dp).border(1.dp, if (transientState.draftInitialized) Gr else Tx, RoundedCornerShape(2.dp)).clickable(enabled = transientState.draftInitialized) {
                            photoPickerLauncher.launch(
                                androidx.activity.result.PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                        contentAlignment = Alignment.Center
                    ) { Text("🖼️", fontSize = 16.sp) }
                    Spacer(Modifier.width(6.dp))
                    TextField(
                        value = inputText,
                        enabled = transientState.draftInitialized,
                        onValueChange = {
                            draftRevision.incrementAndGet()
                            inputText = it
                            enqueueDraftSave(it)
                        },
                        placeholder = { Text("Введите сообщение...", color = Tx, fontSize = 12.sp) },
                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.White, unfocusedContainerColor = Color.White, focusedTextColor = Color(0xFF202020), unfocusedTextColor = Color(0xFF202020), focusedIndicatorColor = Gr, unfocusedIndicatorColor = Line)
                    )
                    Box(
                        Modifier.size(36.dp).border(1.dp, if (transientState.draftInitialized) Gr else Tx, RoundedCornerShape(2.dp)).clickable(enabled = transientState.draftInitialized) {
                            if (inputText.isNotBlank()) {
                                sendMessage(inputText)
                            }
                        },
                        contentAlignment = Alignment.Center
                    ) { Text("➤", color = Gr, fontSize = 16.sp) }
                    }
                }
            }
        }

        if (showClearConfirm) {
            AlertDialog(
                onDismissRequest = { if (!clearInProgress) showClearConfirm = false },
                title = { Text("Очистить чат?", color = Color(0xFF202020)) },
                text = { Text("Все сообщения и закрепления в этом чате будут удалены безвозвратно.") },
                confirmButton = {
                    TextButton(
                        enabled = !clearInProgress,
                        onClick = {
                            if (clearInProgress) return@TextButton
                            clearInProgress = true
                            val clearingHistoryKey = historyKey
                            val clearFuture = try {
                                // Submit synchronously on confirmation; leaving the screen cannot drop it.
                                ChatStorageQueue.submit {
                                    GlafiraCoreMaintenanceGate.withExecution {
                                        GlafiraFileMaintenance.withExclusive {
                                            clearChat(context, clearingHistoryKey)
                                        }
                                    }
                                }
                            } catch (error: Exception) {
                                clearInProgress = false
                                ToastHelper.short(context, error.message ?: "Не удалось поставить очистку чата в очередь.")
                                return@TextButton
                            }
                            scope.launch {
                                try {
                                    val cleared = awaitChatStorage(clearFuture)
                                    if (cleared) {
                                        // Invalidate any older pin-write continuation before publishing the clear.
                                        historySnapshotGeneration++
                                        pinClearGeneration++
                                        pinLastPublishedGeneration = pinMutationGeneration
                                        messages = emptyList()
                                        pendingMessages = emptyList()
                                        pinned = emptySet()
                                        lastObservedMessage = null
                                        historyInitialized = true
                                        showClearConfirm = false
                                    } else {
                                        ToastHelper.short(context, "Не удалось полностью очистить историю и закрепления.")
                                    }
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    ToastHelper.short(context, error.message ?: "Не удалось очистить чат.")
                                } finally {
                                    clearInProgress = false
                                }
                            }
                        }
                    ) { Text("УДАЛИТЬ", color = Red) }
                },
                dismissButton = {
                    TextButton(enabled = !clearInProgress, onClick = { showClearConfirm = false }) { Text("ОТМЕНА", color = Tx) }
                }
            )
        }

        if (messageActionIndex != null) {
            val idx = messageActionIndex!!
            val msg = if (idx < messages.size) messages[idx] else null
            AlertDialog(
                onDismissRequest = { messageActionIndex = null },
                title = { Text("Действие", color = Color(0xFF202020)) },
                text = {
                    Column {
                        if (msg != null) {
                            Text(msg.text.take(120) + if (msg.text.length > 120) "…" else "", color = Tx, fontSize = 11.sp)
                            Spacer(Modifier.height(8.dp))
                            Text("Копировать", color = Gr, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable {
                                copyToClipboard(context, msg.text)
                                messageActionIndex = null
                            }.padding(vertical = 6.dp))
                            val isPinned = idx in pinned
                            Text(if (isPinned) "Открепить" else "Закрепить", color = Gr, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable {
                                persistPinned { confirmed -> if (idx in confirmed) confirmed - idx else confirmed + idx }
                                messageActionIndex = null
                            }.padding(vertical = 6.dp))
                            if (!msg.isUser) {
                                Text("Озвучить", color = Gr, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable {
                                    TtsHelper.speak(msg.text) { speakingIndex = null }
                                    speakingIndex = idx
                                    messageActionIndex = null
                                }.padding(vertical = 6.dp))
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { messageActionIndex = null }) { Text("ЗАКРЫТЬ", color = Tx) }
                }
            )
        }

        if (showTransferDialog) {
            val allAgents = listOf(
                "ГЛАФИРА" to "Ты — Глафира, главный координатор проектов.",
                "АНАЛИТИК" to "Ты — Аналитик.",
                "ПРОГРАММИСТ" to "Ты — Программист.",
                "GigaChat" to "Ты — GigaChat."
            ).filter { it.first != agent.n }
            AlertDialog(
                onDismissRequest = { showTransferDialog = false },
                title = { Text("Передать агенту", color = Color(0xFF202020)) },
                text = {
                    Column {
                        Text("Последние 5 сообщений будут переданы выбранному агенту в этот же проект.", color = Tx, fontSize = 12.sp)
                        Spacer(Modifier.height(8.dp))
                        allAgents.forEach { (name, _) ->
                            Text(
                                "→ $name",
                                color = Gr,
                                fontSize = 14.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.fillMaxWidth().clickable(enabled = historyInitialized && messages.isNotEmpty() && !transientState.transferInProgress) {
                                    if (!historyInitialized || messages.isEmpty() || transientState.transferInProgress) return@clickable
                                    transientState.transferInProgress = true
                                    val tail = messages.takeLast(5)
                                    val transferText = tail.joinToString("\n") { m ->
                                        val who = if (m.isUser) "Пользователь" else agent.n
                                        "$who: ${m.text}"
                                    }
                                    val targetKey = "${project.id}_$name"
                                    val today = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
                                    val sysMsg = Msg("[Передано от ${agent.n}]:\n$transferText", false, SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()), today)
                                    scope.launch {
                                        try {
                                            withContext(draftIoDispatcher) {
                                                GlafiraCoreMaintenanceGate.withExecution {
                                                    GlafiraFileMaintenance.withExclusive {
                                                        if (!isProjectActive(context, project.id)) {
                                                            throw java.io.IOException("Проект уже удалён.")
                                                        }
                                                        appendHistory(context, targetKey, listOf(sysMsg))
                                                    }
                                                }
                                            }
                                            showTransferDialog = false
                                            copyToClipboard(context, "Передано агенту $name")
                                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                            throw cancelled
                                        } catch (error: Exception) {
                                            ToastHelper.short(context, error.message ?: "Не удалось сохранить передачу агенту.")
                                        } finally {
                                            transientState.transferInProgress = false
                                        }
                                    }
                                }.padding(vertical = 8.dp)
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showTransferDialog = false }) {
                        Text("ОТМЕНА", color = Tx)
                    }
                }
            )
        }
    }
}

@Composable
fun QuickActionsRow(onAction: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val actions = listOf(
            "Продолжить" to "Продолжи.",
            "Подробнее" to "Раскрой подробнее.",
            "Пример" to "Дай пример.",
            "Короче" to "Сократи ответ.",
            "Другой" to "Дай другой вариант."
        )
        actions.forEach { (label, prompt) ->
            Box(
                Modifier.border(1.dp, Gr.copy(alpha = 0.4f), RoundedCornerShape(2.dp))
                    .clickable { onAction(prompt) }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Text(label, color = Gr, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
fun TypingIndicator(agentName: String = "Глафира") {
    val infiniteTransition = rememberInfiniteTransition()
    val alpha1 by infiniteTransition.animateFloat(0.2f, 1f, infiniteRepeatable(tween(600, easing = LinearEasing), RepeatMode.Reverse))
    val alpha2 by infiniteTransition.animateFloat(0.2f, 1f, infiniteRepeatable(tween(600, delayMillis = 200, easing = LinearEasing), RepeatMode.Reverse))
    val alpha3 by infiniteTransition.animateFloat(0.2f, 1f, infiniteRepeatable(tween(600, delayMillis = 400, easing = LinearEasing), RepeatMode.Reverse))

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
        Text("$agentName печатает", color = Tx, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.width(2.dp))
        Text(".", color = Gr.copy(alpha = alpha1), fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(".", color = Gr.copy(alpha = alpha2), fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(".", color = Gr.copy(alpha = alpha3), fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun ProfileScreen(agent: A, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Bg)) {
        Row(Modifier.fillMaxWidth().background(XpBlue).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("←", color = Color.White, fontSize = 20.sp, modifier = Modifier.clickable { onBack() }.padding(end = 10.dp))
            Text("ПРОФИЛЬ АГЕНТА", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.fillMaxSize().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(80.dp).clip(CircleShape).background(Gr.copy(alpha = 0.2f)).border(2.dp, Gr, CircleShape), contentAlignment = Alignment.Center) {
                Text(agent.emoji, fontSize = 40.sp)
            }
            Spacer(Modifier.height(12.dp))
            Text(agent.n, color = Gr, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text(agent.d, color = Tx, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusFlower(agent.on, 10.dp)
                Spacer(Modifier.width(4.dp))
                Text(if (agent.on) "В сети" else "Не в сети", color = if (agent.on) Gr else Red, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            Spacer(Modifier.height(24.dp))
            Card(colors = CardDefaults.cardColors(containerColor = GrD), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("ОПИСАНИЕ", color = Gr, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.height(6.dp))
                    Text(agent.fullDesc, color = Color(0xFF202020), fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Card(colors = CardDefaults.cardColors(containerColor = GrD), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("СПЕЦИФИКА РАБОТЫ", color = Gr, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.height(6.dp))
                    Text(agent.prompt, color = Color(0xFF202020), fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
        }
    }
}

object ToastHelper {
    fun short(context: Context, text: String) {
        android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show()
    }
}

fun buildProjectContext(context: Context, projectId: String, currentAgentName: String, maxMessagesPerChat: Int = 5): String {
    val files = context.filesDir.listFiles { file ->
        file.name.startsWith("chat_${projectId}_") && file.name.endsWith(".json")
    } ?: return ""
    if (files.isEmpty()) return ""
    val sb = StringBuilder()
    files.forEach { file ->
        val key = file.name.removePrefix("chat_").removeSuffix(".json")
        val parts = key.split("_")
        val agentName = if (parts.size > 1) parts[1] else "Агент"
        if (agentName == currentAgentName) return@forEach
        val history = loadHistory(context, key)
        if (history.isEmpty()) return@forEach
        val tail = history.takeLast(maxMessagesPerChat)
        sb.appendLine("--- Чат с $agentName ---")
        tail.forEach { msg ->
            val author = if (msg.isUser) "Пользователь" else agentName
            sb.appendLine("$author: ${msg.text.take(300)}")
        }
        sb.appendLine()
    }
    val result = sb.toString().trim()
    return if (result.isBlank()) "" else "Контекст других чатов в этом проекте:\n$result"
}

suspend fun callGigaChatWithTrustedCert(context: Context, history: List<Msg>, systemPrompt: String): String =
    callAiProvider(context, ProviderId.GIGACHAT, history, systemPrompt)
