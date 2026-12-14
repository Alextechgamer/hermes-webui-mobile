package com.hermes.webui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.sse.EventSource

class AppVm(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    var api: ApiClient? = null
        private set

    val configured = mutableStateOf(prefs.isConfigured)
    val needsLogin = mutableStateOf(false)
    val ready = mutableStateOf(false)
    val error = mutableStateOf<String?>(null)
    val panel = mutableStateOf(Panel.Chat)
    val sessions = mutableStateListOf<SessionRow>()
    val sessionQuery = mutableStateOf("")
    val sessionSource = mutableStateOf("")           // "" = webui, "cli" = CLI sessions
    val webuiSessionCount = mutableStateOf(0)
    val cliSessionCount = mutableStateOf(0)
    val includeArchived = mutableStateOf(false)
    val projects = mutableStateListOf<ProjectRow>()
    val activeProjectId = mutableStateOf("")
    val shareNotice = mutableStateOf<String?>(null)
    val kanbanSelected = mutableStateListOf<String>()
    val kanbanBulkStatus = mutableStateOf("done")
    val settingsQuery = mutableStateOf("")
    val commands = mutableStateListOf<SlashCommand>()
    val yoloEnabled = mutableStateOf(false)
    val commandOutput = mutableStateOf<String?>(null)
    val updates = mutableStateOf(UpdatesStatus())
    val updatesBusy = mutableStateOf(false)
    val bubbles = mutableStateListOf<ChatMsg>()
    val live = mutableStateOf("")
    val busy = mutableStateOf(false)
    /** True while a Stop request is in flight or waiting for the server to end the run. */
    val stopping = mutableStateOf(false)
    val title = mutableStateOf("Hermes")
    val truncated = mutableStateOf(false)
    val models = mutableStateListOf<ModelOption>()
    val selectedModel = mutableStateOf("")
    val reasoning = mutableStateOf(ReasoningStatus())
    val jobs = mutableStateListOf<CronJob>()
    val columns = mutableStateListOf<KanbanColumn>()
    val kanbanBoards = mutableStateListOf<KanbanBoardMeta>()
    val kanbanBoard = mutableStateOf("")
    val kanbanSearch = mutableStateOf("")
    val kanbanAssignee = mutableStateOf("")
    val kanbanTenant = mutableStateOf("")
    val kanbanArchived = mutableStateOf(false)
    val kanbanMine = mutableStateOf(false)
    val kanbanAssignees = mutableStateListOf<String>()
    val kanbanStats = mutableStateOf(KanbanStats())
    val kanbanDraft = mutableStateOf("")
    val kanbanOpen = mutableStateOf<KanbanTask?>(null)
    val skills = mutableStateListOf<SkillRow>()
    val skillBody = mutableStateOf("")
    val memory = mutableStateOf(MemoryDoc())
    val spaces = mutableStateListOf<SpaceRow>()
    val profiles = mutableStateListOf<ProfileRow>()
    val activeProfile = mutableStateOf("")
    val todos = mutableStateListOf<TodoItem>()
    val insights = mutableStateOf(Insights())
    val insightsDays = mutableStateOf(30)
    val logLines = mutableStateListOf<String>()
    val logFile = mutableStateOf("agent")
    val logTail = mutableStateOf(200)
    val dash = mutableStateListOf<DashCard>()
    val console = mutableStateOf<ConsoleUsage?>(null)
    val consoleError = mutableStateOf<String?>(null)
    val costConfig = mutableStateOf<CostConfig?>(null)
    val settingsItems = mutableStateListOf<SettingItem>()
    val settingEdits = mutableStateOf<Map<String, String>>(emptyMap())
    val approval = mutableStateOf<Approval?>(null)
    val clarify = mutableStateOf<Clarify?>(null)
    val jobOutput = mutableStateOf("")
    val fsPath = mutableStateOf(".")
    val fsRoot = mutableStateOf("")
    val fsEntries = mutableStateListOf<FsEntry>()
    val fileDoc = mutableStateOf<FileDoc?>(null)
    val fileDraft = mutableStateOf("")
    val termText = mutableStateOf("")
    val termRunning = mutableStateOf(false)
    val speakReplies = mutableStateOf(false)
    val listening = mutableStateOf(false)
    val transcribing = mutableStateOf(false)
    val voiceAvailable = mutableStateOf(false)
    val prompts = mutableStateListOf<SavedPrompt>()
    val showModelPicker = mutableStateOf(false)
    val pendingAttach = mutableStateListOf<PendingAttach>()
    val settingsSection = mutableStateOf(SettingsSection.Conversation)
    val providers = mutableStateListOf<ProviderRow>()
    val plugins = mutableStateListOf<PluginRow>()
    val extensions = mutableStateListOf<ExtensionRow>()
    val mcpServers = mutableStateListOf<McpServer>()
    val searchHits = mutableStateListOf<SessionRow>()
    val cronRuns = mutableStateListOf<CronRun>()
    val termRows = mutableStateOf(24)
    val termCols = mutableStateOf(80)
    val pendingShare = mutableStateOf<android.net.Uri?>(null)
    val personalities = mutableStateListOf<PersonalityRow>()
    val activePersonality = mutableStateOf("")
    val auxModels = mutableStateListOf<AuxModelRow>()
    val registry = mutableStateListOf<RegistryEntry>()
    val health = mutableStateOf(HealthInfo())
    val runningCrons = mutableStateOf<Set<String>>(emptySet())
    val wsSuggestions = mutableStateListOf<String>()
    val compressing = mutableStateOf(false)
    var sid = ""
        private set
    private var streamId = ""
    private var afterSeq = 0L
    private var afterEventId = ""
    private var userStopped = false
    private var es: EventSource? = null
    private var sessionEs: EventSource? = null
    private var listEs: EventSource? = null
    private var termEs: EventSource? = null
    private var poll: Job? = null
    private var reconnect: Job? = null
    private var searchJob: Job? = null
    private var player: android.media.MediaPlayer? = null
    private var recorder: android.media.MediaRecorder? = null
    private var recFile: java.io.File? = null
    /** Turns queued while busy, each bound to the chat (server + session) it was queued in. */
    private val outbound = TurnQueue()
    /** Pending uploads of chats that are not open right now. */
    private val attachStash = SessionBuckets<PendingAttach>()

    private fun chatKey(forSid: String = sid) = ChatKey(api?.hostRoot.orEmpty(), forSid)

    /** Drops loads, errors and stream callbacks that belong to a chat that is no longer open. */
    private val gate = ChatGate()

    /**
     * Change the open chat. Pending uploads stay with the chat they were uploaded to
     * (they live in that session's workspace). When a session is created for a chat
     * that had no id yet ([created]), work queued for the id-less chat moves to it.
     */
    private fun switchSid(newSid: String, created: Boolean = false) {
        if (newSid == sid) return
        val oldKey = chatKey(sid)
        if (sid.isNotBlank()) {
            attachStash.put(oldKey, pendingAttach.toList())
            pendingAttach.clear()
        } else if (created && newSid.isNotBlank()) {
            val newKey = chatKey(newSid)
            outbound.rebind(oldKey, newKey)
            for (i in bubbles.indices) {
                if (bubbles[i].owner == oldKey.tag) bubbles[i] = bubbles[i].copy(owner = newKey.tag)
            }
        }
        sid = newSid
        gate.open(chatKey(newSid))
        if (newSid.isNotBlank()) pendingAttach.addAll(attachStash.take(chatKey(newSid)))
    }

    /**
     * Create a session for the id-less open chat and open it. Returns false (and leaves the
     * open chat alone) if creation failed or another chat was opened in the meantime.
     */
    private suspend fun createSessionForBlankChat(c: ApiClient): Boolean {
        val token = gate.token
        return try {
            val created = withContext(Dispatchers.IO) { c.newSession() }
            if (!gate.isCurrent(token)) return false
            switchSid(created, created = true)
            sid.isNotBlank()
        } catch (e: Exception) {
            if (gate.isCurrent(token)) error.value = e.message
            false
        }
    }

    /** Start the next queued turn for the open chat, if it is idle. Other chats' items stay queued. */
    private fun drainQueue() {
        if (busy.value || sid.isBlank() || api == null) return
        val next = outbound.takeNext(chatKey()) ?: return
        busy.value = true // claim the turn so a second settle/apply cannot start another
        startTurn(next.text, next.files, queued = next)
    }

    fun reconnect() {
        val u = prefs.baseUrl
        configured.value = u.isNotBlank()
        if (u.isBlank()) return
        if (api != null) {
            // Switching servers: the old server's stream and pending uploads must not
            // leak into the new connection (they come back if the same server returns).
            detachChatStream()
            if (sid.isNotBlank()) attachStash.put(chatKey(), pendingAttach.toList())
            pendingAttach.clear()
        }
        api = ApiClient(if (u.contains("://")) u else "http://$u", prefs)
        gate.open(chatKey())
        if (sid.isNotBlank()) pendingAttach.addAll(attachStash.take(chatKey()))
        viewModelScope.launch { bootstrap() }
    }

    init { reconnect() }

    private suspend fun bootstrap() {
        val c = api ?: return
        error.value = null
        try {
            val st = withContext(Dispatchers.IO) { c.authStatus() }
            if (st.authEnabled && !st.loggedIn) {
                val saved = prefs.password
                if (saved.isNotBlank()) {
                    runCatching { withContext(Dispatchers.IO) { c.login(saved) } }
                        .onFailure {
                            needsLogin.value = true
                            ready.value = false
                            return
                        }
                    needsLogin.value = false
                    ready.value = true
                } else {
                    needsLogin.value = true
                    ready.value = false
                    return
                }
            } else {
                needsLogin.value = false
                ready.value = true
            }
            withContext(Dispatchers.IO) { runCatching { c.refreshCsrf() } }
            refreshSessions()
            loadModels()
            startPoll()
            loadCommands()
            attachListStream()
            if (prefs.lastSid.isNotBlank()) open(prefs.lastSid, keepPanel = true)
            voiceAvailable.value = withContext(Dispatchers.IO) { runCatching { c.transcribeAvailable() }.getOrDefault(false) }
        } catch (e: Exception) {
            error.value = e.message
        }
    }

    fun login(password: String) {
        val c = api ?: return
        viewModelScope.launch {
            error.value = null
            try {
                withContext(Dispatchers.IO) { c.login(password) }
                prefs.password = password
                commitAutofill()
                needsLogin.value = false
                ready.value = true
                refreshSessions()
                loadModels()
                startPoll()
                loadCommands()
            } catch (_: Exception) {
                error.value = "Login failed"
            }
        }
    }

    private fun commitAutofill() {
        runCatching {
            getApplication<Application>()
                .getSystemService(android.view.autofill.AutofillManager::class.java)
                ?.commit()
        }
    }

    fun go(p: Panel) {
        panel.value = p
        title.value = if (p == Panel.Chat) (sessions.firstOrNull { it.sid == sid }?.displayTitle ?: "Hermes") else p.label
        loadPanel(p)
    }

    /** True when system back should stay in-app instead of finishing the Activity. */
    fun canPopBack(): Boolean {
        if (fileDoc.value != null) return true
        if (listening.value) return true
        if (panel.value == Panel.Files) {
            val p = fsPath.value
            if (p.isNotBlank() && p != ".") return true
        }
        return panel.value != Panel.Chat
    }

    fun handleBack(): Boolean {
        if (fileDoc.value != null) {
            closeFile()
            return true
        }
        if (listening.value) {
            cancelListen()
            return true
        }
        if (panel.value == Panel.Files) {
            val p = fsPath.value
            if (p.isNotBlank() && p != ".") {
                fsUp()
                return true
            }
        }
        if (panel.value != Panel.Chat) {
            go(Panel.Chat)
            return true
        }
        return false
    }

    fun cancelListen() {
        listening.value = false
        try { recorder?.stop() } catch (_: Exception) {}
        recorder?.release()
        recorder = null
    }

    fun loadPanel(p: Panel) {
        val c = api ?: return
        viewModelScope.launch {
            error.value = null
            try {
                when (p) {
                    Panel.Chat -> refreshSessions()
                    Panel.Tasks -> {
                        val list = withContext(Dispatchers.IO) { c.crons() }
                        jobs.clear(); jobs.addAll(list)
                        runningCrons.value = withContext(Dispatchers.IO) { runCatching { c.cronsRunning() }.getOrDefault(emptySet()) }
                    }
                    Panel.Kanban -> loadKanban()
                    Panel.Skills -> {
                        val list = withContext(Dispatchers.IO) { c.skills() }
                        skills.clear(); skills.addAll(list)
                    }
                    Panel.Memory -> memory.value = withContext(Dispatchers.IO) { c.memory() }
                    Panel.Spaces -> {
                        val list = withContext(Dispatchers.IO) { c.spaces() }
                        spaces.clear(); spaces.addAll(list)
                    }
                    Panel.Profiles -> {
                        val (active, list) = withContext(Dispatchers.IO) { c.profiles() }
                        activeProfile.value = active
                        profiles.clear(); profiles.addAll(list)
                    }
                    Panel.Todos -> if (sid.isNotBlank()) open(sid, keepPanel = true)
                    Panel.Files -> loadFiles(fsPath.value)
                    Panel.Terminal -> { }
                    Panel.Insights -> {
                        val days = insightsDays.value
                        val data = withContext(Dispatchers.IO) { c.insights(days) }
                        insights.value = data
                    }
                    Panel.Console -> loadConsole(includeConfig = true)
                    Panel.Logs -> {
                        val lines = withContext(Dispatchers.IO) { c.logs(logFile.value, logTail.value) }
                        logLines.clear(); logLines.addAll(lines)
                    }
                    Panel.Settings -> {
                        val items = withContext(Dispatchers.IO) { c.settings() }
                        settingsItems.clear(); settingsItems.addAll(items)
                        settingEdits.value = emptyMap()
                        loadModels()
                        val prov = withContext(Dispatchers.IO) { runCatching { c.providers() }.getOrDefault(emptyList()) }
                        providers.clear(); providers.addAll(prov)
                        val plug = withContext(Dispatchers.IO) { runCatching { c.plugins() }.getOrDefault(emptyList()) }
                        plugins.clear(); plugins.addAll(plug)
                        val ext = withContext(Dispatchers.IO) { runCatching { c.extensions() }.getOrDefault(emptyList()) }
                        extensions.clear(); extensions.addAll(ext)
                        val mcp = withContext(Dispatchers.IO) { runCatching { c.mcpServers() }.getOrDefault(emptyList()) }
                        mcpServers.clear(); mcpServers.addAll(mcp)
                        val aux = withContext(Dispatchers.IO) { runCatching { c.auxModels() }.getOrDefault(emptyList()) }
                        auxModels.clear(); auxModels.addAll(aux)
                        val reg = withContext(Dispatchers.IO) { runCatching { c.extensionsRegistry() }.getOrDefault(emptyList()) }
                        registry.clear(); registry.addAll(reg)
                        health.value = withContext(Dispatchers.IO) { runCatching { c.health() }.getOrDefault(HealthInfo()) }
                    }
                }
            } catch (e: AuthException) {
                val saved = prefs.password
                if (saved.isNotBlank()) {
                    val ok = withContext(Dispatchers.IO) { runCatching { c.login(saved); true }.getOrDefault(false) }
                    if (ok) {
                        loadPanel(p)
                        return@launch
                    }
                }
                needsLogin.value = true
                ready.value = false
            } catch (e: Exception) {
                error.value = e.message
            }
        }
    }

    fun refreshSessions() {
        val c = api ?: return
        viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.IO) { c.sessions(sessionSource.value, includeArchived.value) }
                sessions.clear(); sessions.addAll(res.rows)
                webuiSessionCount.value = res.webuiCount
                cliSessionCount.value = res.cliCount
                val proj = withContext(Dispatchers.IO) { runCatching { c.projects() }.getOrDefault(emptyList()) }
                projects.clear(); projects.addAll(proj)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun setSessionSource(source: String) {
        if (sessionSource.value == source) return
        sessionSource.value = source
        refreshSessions()
    }

    private fun loadModels() {
        val c = api ?: return
        viewModelScope.launch {
            val (default, list) = withContext(Dispatchers.IO) {
                runCatching { c.models() }.getOrDefault("" to emptyList<ModelOption>())
            }
            models.clear(); models.addAll(list)
            if (selectedModel.value.isBlank() && default.isNotBlank()) selectedModel.value = default
            loadReasoning()
        }
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { runCatching { c.prompts() }.getOrDefault(emptyList()) }
            prompts.clear(); prompts.addAll(list)
        }
    }

    fun pickModel(id: String) {
        selectedModel.value = id
        loadReasoning()
    }

    fun setReasoning(effort: String) {
        val c = api ?: return
        viewModelScope.launch {
            val model = selectedModel.value
            val provider = models.firstOrNull { it.id == model }?.provider.orEmpty()
            reasoning.value = withContext(Dispatchers.IO) {
                runCatching { c.setReasoning(effort, model, provider) }.getOrDefault(ReasoningStatus(effort = effort))
            }
        }
    }

    fun loadReasoning() {
        val c = api ?: return
        val model = selectedModel.value
        val provider = models.firstOrNull { it.id == model }?.provider.orEmpty()
        viewModelScope.launch {
            reasoning.value = withContext(Dispatchers.IO) {
                runCatching { c.reasoning(model, provider) }.getOrDefault(ReasoningStatus())
            }
        }
    }

    fun open(row: SessionRow) = open(row.sid)

    private fun detachChatStream() {
        // Leaving a session that may still be streaming: stop painting its events
        // into the next view. The turn keeps running server-side; applyLoad()
        // re-attaches via active_stream_id when we come back.
        reconnect?.cancel()
        es?.cancel()
        es = null
        gate.endStream()
        streamId = ""
        afterSeq = 0
        afterEventId = ""
        busy.value = false
        stopping.value = false
        keepAlive(false)
    }

    fun open(id: String, keepPanel: Boolean = false) {
        val c = api ?: return
        if (id != sid) detachChatStream()
        switchSid(id)
        prefs.lastSid = id
        live.value = ""
        if (!keepPanel) panel.value = Panel.Chat
        attachSessionStream()
        // Tag this open: if another chat is opened before the load returns, the late
        // result (or error) is dropped instead of overwriting the newer chat.
        val ticket = gate.beginLoad()
        viewModelScope.launch {
            try {
                val load = withContext(Dispatchers.IO) { c.loadSession(id) }
                if (applyLoad(load, ticket)) refreshYolo()
            } catch (e: Exception) {
                if (gate.isCurrent(ticket.token)) error.value = e.message
            }
        }
    }

    /** Applies [load] if [ticket] still matches the open chat and no newer load won; returns whether it did. */
    private fun applyLoad(load: SessionLoad, ticket: LoadTicket): Boolean {
        if (!gate.accept(ticket)) return false
        val forSid = ticket.token.key.sid
        if (load.title.isNotBlank()) title.value = load.title
        if (load.model.isNotBlank() && selectedModel.value.isBlank()) selectedModel.value = load.model
        if (load.model.isNotBlank()) loadReasoning()
        truncated.value = load.truncated
        // Local STEER bubbles stay in the chat they were typed in; queued items of this
        // chat are shown again when coming back to it.
        val key = chatKey(forSid)
        val steers = bubbles.filter { it.role == "steer" && it.owner == key.tag }
        val queued = outbound.pending(key)
            .filter { q -> steers.none { it.id == q.bubbleId } }
            .map { ChatMsg(it.bubbleId, "steer", it.shown, owner = key.tag) }
        bubbles.clear()
        load.messages.forEach { m ->
            if (m.role in setOf("user", "assistant", "tool", "thinking", "system")) bubbles.add(m)
        }
        bubbles.addAll(steers)
        bubbles.addAll(queued)
        todos.clear(); todos.addAll(load.todos)
        val liveId = load.activeStreamId
        if (liveId.isNotBlank()) {
            if (streamId != liveId || es == null) attachStream(liveId, replay = streamId == liveId && afterSeq > 0, token = ticket.token)
        } else if (!userStopped && busy.value) {
            settleTurn()
        } else {
            drainQueue()
        }
        return true
    }

    fun loadFullHistory() {
        val c = api ?: return
        if (sid.isBlank()) return
        val target = sid
        val ticket = gate.beginLoad()
        viewModelScope.launch {
            try {
                val load = withContext(Dispatchers.IO) { c.loadSession(target, full = true) }
                applyLoad(load, ticket)
            } catch (e: Exception) {
                if (gate.isCurrent(ticket.token)) error.value = e.message
            }
        }
    }

    fun newChat() {
        val c = api ?: return
        viewModelScope.launch {
            val token = gate.token
            try {
                detachChatStream()
                val created = withContext(Dispatchers.IO) { c.newSession() }
                // Another chat was opened while the session was being created: stay there.
                if (!gate.isCurrent(token)) { refreshSessions(); return@launch }
                switchSid(created, created = true)
                prefs.lastSid = sid
                bubbles.clear(); live.value = ""; todos.clear()
                title.value = "New conversation"
                truncated.value = false
                panel.value = Panel.Chat
                attachSessionStream()
                refreshSessions()
            } catch (e: Exception) {
                if (gate.isCurrent(token)) error.value = e.message
            }
        }
    }

    fun deleteSession(id: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.deleteSession(id) } }
            if (sid == id) {
                detachChatStream()
                switchSid(""); bubbles.clear(); live.value = ""; title.value = "Hermes"
                prefs.lastSid = ""
            }
            refreshSessions()
            // Desktop parity (sessions.js): after deleting the CURRENT session,
            // load the most recent remaining one so file/terminal ops keep a
            // valid session_id. Blank only when none are left.
            if (sid.isBlank()) {
                val next = withContext(Dispatchers.IO) {
                    runCatching { c.sessions(sessionSource.value, includeArchived.value).rows.firstOrNull { it.sid != id } }.getOrNull()
                }
                if (next != null) open(next.sid, keepPanel = true)
            }
        }
    }

    fun pinSession(row: SessionRow) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.pinSession(row.sid, !row.pinned) } }
            refreshSessions()
        }
    }

    fun archiveSession(row: SessionRow) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.archiveSession(row.sid, !row.archived) } }
            refreshSessions()
        }
    }

    fun renameSession(sid: String, titleText: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.renameSession(sid, titleText) } }
            if (this@AppVm.sid == sid) title.value = titleText
            refreshSessions()
        }
    }

    fun duplicateSession(sid: String) {
        val c = api ?: return
        viewModelScope.launch {
            val newId = withContext(Dispatchers.IO) { runCatching { c.duplicateSession(sid) }.getOrDefault("") }
            refreshSessions()
            if (newId.isNotBlank()) {
                sessions.firstOrNull { it.sid == newId }?.let { open(it) }
            }
        }
    }

    fun moveSession(sid: String, projectId: String?) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.moveSession(sid, projectId) } }
            refreshSessions()
        }
    }

    fun clearSession(sid: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.clearSession(sid) } }
            if (this@AppVm.sid == sid) { bubbles.clear(); live.value = "" }
        }
    }

    fun shareSession(sid: String) {
        val c = api ?: return
        viewModelScope.launch {
            val url = withContext(Dispatchers.IO) { runCatching { c.shareCreate(sid) }.getOrNull() }
            shareNotice.value = if (url.isNullOrBlank()) "Share failed" else url
        }
    }

    fun createProject(name: String) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.createProject(name) }
                refreshSessions()
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun deleteProject(id: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.deleteProject(id) } }
            if (activeProjectId.value == id) activeProjectId.value = ""
            refreshSessions()
        }
    }

    fun branchSession(sid: String) {
        val c = api ?: return
        viewModelScope.launch {
            val newId = withContext(Dispatchers.IO) { runCatching { c.branchSession(sid) }.getOrDefault("") }
            refreshSessions()
            if (newId.isNotBlank()) open(newId)
        }
    }

    fun importSessionJson(text: String) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                val id = withContext(Dispatchers.IO) { c.importSession(text) }
                refreshSessions()
                if (id.isNotBlank()) open(id)
            } catch (e: Exception) { error.value = e.message ?: "Import failed" }
        }
    }

    fun onSessionQuery(q: String) {
        sessionQuery.value = q
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(280)
            val needle = q.trim()
            if (needle.length < 2) {
                searchHits.clear()
                return@launch
            }
            val c = api ?: return@launch
            val hits = withContext(Dispatchers.IO) { runCatching { c.searchSessions(needle) }.getOrDefault(emptyList()) }
            searchHits.clear(); searchHits.addAll(hits)
        }
    }

    fun exportSession(format: String, sid: String = this.sid) {
        val c = api ?: return
        if (sid.isBlank()) return
        viewModelScope.launch {
            try {
                val ext = when (format) {
                    "html" -> "html"
                    "md" -> "md"
                    else -> "json"
                }
                val dest = java.io.File(getApplication<Application>().cacheDir, "hermes-$sid.$ext")
                withContext(Dispatchers.IO) {
                    dest.parentFile?.mkdirs()
                    if (format == "md") {
                        val md = buildString {
                            append("# ${title.value}\n\n")
                            bubbles.forEach { m ->
                                append("**${m.role}**\n\n")
                                append(m.content)
                                append("\n\n")
                            }
                        }
                        dest.writeText(md)
                    } else {
                        c.downloadExport(sid, format, dest)
                    }
                }
                pendingShare.value = androidx.core.content.FileProvider.getUriForFile(
                    getApplication(),
                    "com.hermes.webui.fileprovider",
                    dest,
                )
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun loadCommands() {
        val c = api ?: return
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { runCatching { c.commands() }.getOrDefault(emptyList()) }
            commands.clear(); commands.addAll(list.filter { !it.cliOnly })
        }
    }

    private fun slashName(text: String): String =
        text.trim().removePrefix("/").substringBefore(" ").lowercase()

    fun isKnownSlash(text: String): Boolean {
        val name = slashName(text)
        return name.isNotBlank() && commands.any { it.name.equals(name, true) }
    }

    fun matchingCommands(draft: String): List<SlashCommand> {
        if (!draft.startsWith("/")) return emptyList()
        val q = draft.removePrefix("/").substringBefore(" ").lowercase()
        return commands.filter { it.name.startsWith(q) }.take(12)
    }

    fun runSlash(text: String) {
        val name = slashName(text)
        val rest = text.trim().removePrefix("/").substringAfter(" ", "").trim()
        when (name) {
            "new", "reset" -> newChat()
            "retry" -> retryLast()
            "undo" -> undoLast()
            "yolo" -> toggleYolo()
            "compress" -> compressSession()
            "personality" -> if (rest.isBlank()) loadPersonalities() else setPersonality(if (rest.lowercase() in listOf("none", "default", "clear")) "" else rest)
            "title" -> if (rest.isBlank()) regenerateTitle() else execSlash(text)
            else -> execSlash(text)
        }
    }

    fun execSlash(text: String) {
        val c = api ?: return
        viewModelScope.launch {
            val out = withContext(Dispatchers.IO) { runCatching { c.execCommand(text.trim()) }.getOrElse { it.message.orEmpty() } }
            commandOutput.value = out.ifBlank { "(no output)" }
            if (sid.isNotBlank()) open(sid, keepPanel = true)
            refreshSessions()
        }
    }

    fun retryLast() {
        val c = api ?: return
        if (sid.isBlank()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.retrySession(sid) } }
            open(sid, keepPanel = true)
        }
    }

    fun undoLast() {
        val c = api ?: return
        if (sid.isBlank()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.undoSession(sid) } }
            open(sid, keepPanel = true)
        }
    }

    fun regenerateTitle() {
        val c = api ?: return
        if (sid.isBlank()) return
        viewModelScope.launch {
            val t = withContext(Dispatchers.IO) { runCatching { c.regenerateTitle(sid) }.getOrDefault("") }
            if (t.isNotBlank()) title.value = t
            refreshSessions()
        }
    }

    fun refreshYolo() {
        val c = api ?: return
        if (sid.isBlank()) return
        viewModelScope.launch {
            yoloEnabled.value = withContext(Dispatchers.IO) { runCatching { c.yoloStatus(sid) }.getOrDefault(false) }
        }
    }

    fun toggleYolo() {
        val c = api ?: return
        if (sid.isBlank()) return
        viewModelScope.launch {
            val next = !yoloEnabled.value
            yoloEnabled.value = withContext(Dispatchers.IO) { runCatching { c.setYolo(sid, next) }.getOrDefault(next) }
        }
    }

    fun signOut() {
        val c = api
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c?.logout() } }
            needsLogin.value = true
            ready.value = false
            bubbles.clear()
            live.value = ""
            sessions.clear()
        }
    }

    fun checkUpdates() {
        val c = api ?: return
        updatesBusy.value = true
        viewModelScope.launch {
            try {
                updates.value = withContext(Dispatchers.IO) { c.updatesCheck() }
            } catch (e: Exception) { error.value = e.message }
            updatesBusy.value = false
        }
    }

    fun applyUpdate(target: String) {
        val c = api ?: return
        updatesBusy.value = true
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) { runCatching { c.updatesApply(target) }.getOrElse { it.message.orEmpty() } }
            commandOutput.value = if (msg == "ok") "Update $target started" else msg
            runCatching { updates.value = withContext(Dispatchers.IO) { c.updatesCheck() } }
            updatesBusy.value = false
        }
    }

    fun loadPersonalities() {
        val c = api ?: return
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { runCatching { c.personalities() }.getOrDefault(emptyList()) }
            personalities.clear(); personalities.addAll(list)
        }
    }

    fun setPersonality(name: String) {
        val c = api ?: return
        if (sid.isBlank()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.setPersonality(sid, name) } }
            activePersonality.value = name
            commandOutput.value = if (name.isBlank()) "Personality cleared" else "Personality set: $name"
        }
    }

    fun setDefaultModel(opt: ModelOption) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.setDefaultModel(opt.provider, ModelIds.forSend(opt.id, opt.provider)) } }
            commandOutput.value = "Default model saved: ${opt.label}"
        }
    }

    fun refreshProviderModels(provider: String) {
        val c = api ?: return
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) { runCatching { c.refreshModels(provider) }.getOrElse { it.message.orEmpty() } }
            commandOutput.value = if (msg == "ok") "Models refreshed for $provider" else msg
            loadModels()
        }
    }

    fun removeProviderKey(provider: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.deleteProviderKey(provider) } }
            loadPanel(Panel.Settings)
        }
    }

    fun toggleExtension(id: String, enabled: Boolean) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.extensionToggle(id, enabled) } }
            commandOutput.value = "Extension ${if (enabled) "enabled" else "disabled"}. Reload WebUI to apply."
            loadPanel(Panel.Settings)
        }
    }

    fun installExtension(entry: RegistryEntry) {
        val c = api ?: return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { c.extensionInstall(entry); true }.getOrDefault(false) }
            commandOutput.value = if (ok) "Installed ${entry.name}" else "Install failed: ${entry.name}"
            loadPanel(Panel.Settings)
        }
    }

    fun uninstallExtension(id: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.extensionUninstall(id) } }
            loadPanel(Panel.Settings)
        }
    }

    fun compressSession() {
        val c = api ?: return
        if (sid.isBlank() || compressing.value) return
        compressing.value = true
        val target = sid
        viewModelScope.launch {
            try {
                val first = withContext(Dispatchers.IO) { c.compressStart(target) }
                var status = first
                var err = ""
                while (status != "done" && status != "error") {
                    delay(900)
                    val (s, e) = withContext(Dispatchers.IO) { c.compressStatus(target) }
                    status = s; err = e
                }
                commandOutput.value = if (status == "done") "Session compressed" else "Compression failed: ${err.ifBlank { "error" }}"
                if (sid == target) open(target, keepPanel = true)
            } catch (e: Exception) {
                commandOutput.value = "Compression failed: ${e.message}"
            }
            compressing.value = false
        }
    }

    fun suggestWorkspaces(prefix: String) {
        val c = api ?: return
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { runCatching { c.workspacesSuggest(prefix) }.getOrDefault(emptyList()) }
            wsSuggestions.clear(); wsSuggestions.addAll(list)
        }
    }

    fun moveWorkspace(path: String, up: Boolean) {
        val c = api ?: return
        val paths = spaces.mapNotNull { it.path.takeIf { p -> p.isNotBlank() } }.toMutableList()
        val i = paths.indexOf(path)
        if (i < 0) return
        val j = if (up) i - 1 else i + 1
        if (j < 0 || j >= paths.size) return
        paths[i] = paths[j].also { paths[j] = paths[i] }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.workspacesReorder(paths) } }
            loadModels()
            loadPanel(Panel.Spaces)
        }
    }

    fun send(text: String) {
        val t = text.trim()
        val files = pendingAttach.map { it.path }
        if (t.isEmpty() && files.isEmpty()) return
        if (t.startsWith("/") && files.isEmpty() && isKnownSlash(t)) {
            runSlash(t)
            return
        }
        pendingAttach.clear()
        val shown = t.ifBlank { files.joinToString { it.substringAfterLast('/') } }
        if (busy.value) {
            // Bind the steer/queued turn to the chat it was typed in, so it can never
            // be sent into another chat that happens to be open when this one settles.
            val key = chatKey()
            val bubbleId = "s-${System.currentTimeMillis()}"
            bubbles.add(ChatMsg(bubbleId, "steer", shown, owner = key.tag))
            fun queue(text: String, f: List<String>) = outbound.add(QueuedTurn(key, text, f, bubbleId, shown))
            viewModelScope.launch {
                val c = api ?: return@launch
                if (key.sid.isBlank()) {
                    queue(t.ifBlank { "(attachments)" }, files)
                    return@launch
                }
                val steerText = t.ifBlank { "See attached files." }
                if (t.isNotEmpty()) {
                    val ok = withContext(Dispatchers.IO) { runCatching { c.steer(key.sid, steerText) }.getOrDefault(false) }
                    when {
                        !ok -> queue(steerText, files)
                        files.isNotEmpty() -> queue("See attached files.", files)
                    }
                } else if (files.isNotEmpty()) {
                    queue(steerText, files)
                }
                // The turn may have settled while the steer was in flight.
                drainQueue()
            }
            return
        }
        bubbles.add(ChatMsg("u-${System.currentTimeMillis()}", "user", shown))
        startTurn(t.ifBlank { "See attached files." }, files)
    }

    private fun startTurn(text: String, attachments: List<String>, queued: QueuedTurn? = null) {
        val c = api ?: return
        if (queued != null && queued.key != chatKey()) {
            // The chat changed before this queued turn could start: keep it for its own chat.
            outbound.pushFront(queued)
            return
        }
        viewModelScope.launch {
            if (sid.isBlank() && !createSessionForBlankChat(c)) {
                if (error.value == null) error.value = "Message not sent: another chat was opened. Send it again there."
                return@launch
            }
            val token = gate.token
            val target = sid
            busy.value = true
            live.value = ""
            userStopped = false
            afterSeq = 0
            afterEventId = ""
            panel.value = Panel.Chat
            keepAlive(true)
            try {
                val newStream = withContext(Dispatchers.IO) {
                    c.startChat(
                        target,
                        text,
                        selectedModel.value.ifBlank { null },
                        attachments,
                        models.firstOrNull { it.id == selectedModel.value }?.provider,
                    )
                }
                // The turn runs in its own chat; if another chat is open now, it is
                // re-attached from active_stream_id when that chat is reopened.
                if (!gate.isCurrent(token)) return@launch
                if (newStream.isNotEmpty()) attachStream(newStream, replay = false, token = token) else recoverLive()
            } catch (e: Exception) {
                error.value = e.message
                if (gate.isCurrent(token)) {
                    busy.value = false
                    keepAlive(false)
                }
            }
        }
    }

    fun dropAttach(item: PendingAttach) {
        pendingAttach.removeAll { it.path == item.path }
    }

    fun attachUris(ctx: Context, uris: List<Uri>) {
        val c = api ?: return
        viewModelScope.launch {
            if (sid.isBlank() && !createSessionForBlankChat(c)) return@launch
            // Uploads land in this chat's workspace: keep them with this chat even if
            // another chat is opened while they are uploading.
            val key = chatKey()
            for (uri in uris) {
                try {
                    val uploaded = withContext(Dispatchers.IO) {
                        val name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "file" } ?: "file"
                        val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
                        val dest = java.io.File(ctx.cacheDir, "up-${System.currentTimeMillis()}-$name")
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { input.copyTo(it) }
                        } ?: throw RuntimeException("Could not read $name")
                        c.upload(key.sid, dest, mime)
                    }
                    if (key == chatKey()) pendingAttach.add(uploaded) else attachStash.add(key, uploaded)
                } catch (e: Exception) {
                    error.value = e.message
                }
            }
        }
    }

    /**
     * Attach the chat SSE stream [id] for the chat identified by [token]. Every event and
     * the close callback carry that token plus a per-attach stream number, so callbacks
     * from a replaced or detached stream (or from a chat that is no longer open) are ignored.
     */
    private fun attachStream(id: String, replay: Boolean, token: ChatToken = gate.token) {
        val c = api ?: return
        if (id.isBlank() || !gate.isCurrent(token)) return
        streamId = id
        prefs.lastStreamId = id
        busy.value = true
        keepAlive(true)
        es?.cancel()
        val s = gate.beginStream()
        es = c.stream(
            streamId = id,
            replay = replay,
            afterSeq = afterSeq,
            afterEventId = afterEventId,
            onEvent = { ev, data, eid -> onSse(ev, data, eid, token, s) },
            onClosed = { onChatStreamClosed(id, token, s) },
        )
    }

    private fun onChatStreamClosed(closedId: String, token: ChatToken, s: Long) {
        viewModelScope.launch(Dispatchers.Main) {
            if (!gate.isStreamCurrent(token, s)) return@launch
            if (userStopped) {
                // Settle once: the terminal `cancel`/`done` event may already have settled
                // this stream (settleTurn clears streamId), and a second settle would
                // start a queued turn twice.
                if (streamId == closedId) settleTurn()
                return@launch
            }
            reconnect?.cancel()
            reconnect = viewModelScope.launch {
                delay(800)
                if (!gate.isStreamCurrent(token, s)) return@launch
                val c = api ?: return@launch
                if (sid.isBlank()) {
                    recoverLive()
                    return@launch
                }
                val still = withContext(Dispatchers.IO) { runCatching { c.streamStatus(closedId) }.getOrDefault(false) }
                if (!gate.isStreamCurrent(token, s)) return@launch
                if (still) {
                    attachStream(closedId, replay = true, token = token)
                } else {
                    recoverLive()
                }
            }
        }
    }

    /**
     * Stop the live run via `GET /api/chat/cancel?stream_id=`. The busy state is only
     * cleared once the server confirms the run is over (accepted cancel followed by the
     * terminal `cancel` event or an inactive stream, or `cancelled:false`). On failure
     * the turn stays busy, the error is shown, and Stop can be tapped again.
     */
    fun stop() {
        val c = api ?: return
        if (stopping.value) return
        stopping.value = true
        error.value = null
        val sidAtTap = sid
        val tokenAtTap = gate.token
        viewModelScope.launch {
            var id = streamId
            if (id.isBlank() && sidAtTap.isNotBlank()) {
                id = try {
                    withContext(Dispatchers.IO) { c.activeStreamId(sidAtTap) }
                } catch (e: Exception) {
                    stopping.value = false
                    error.value = "Stop failed: ${e.message ?: "could not reach the server"}. Tap Stop to retry."
                    return@launch
                }
            }
            // Chat switched meanwhile: nothing to stop here any more.
            if (!gate.isCurrent(tokenAtTap)) { stopping.value = false; return@launch }
            if (id.isBlank()) {
                // Nothing is running server-side for this chat; just end the local turn.
                finishStopped()
                return@launch
            }
            val outcome = try {
                withContext(Dispatchers.IO) { c.cancelChat(id) }
            } catch (_: AuthException) {
                CancelOutcome.Failed("Stop failed: sign in again, then tap Stop to retry.")
            }
            if (!gate.isCurrent(tokenAtTap)) {
                stopping.value = false
                if (outcome is CancelOutcome.Failed) error.value = outcome.message
                return@launch
            }
            when (outcome) {
                is CancelOutcome.Accepted -> {
                    // Keep the stream open so the server's terminal `cancel` event settles
                    // the turn; confirmStopped() covers a stream that is not attached.
                    userStopped = true
                    confirmStopped(id, tokenAtTap)
                }
                is CancelOutcome.NotActive -> finishStopped()
                is CancelOutcome.Failed -> {
                    stopping.value = false
                    error.value = outcome.message
                }
            }
        }
    }

    private fun finishStopped() {
        userStopped = true
        reconnect?.cancel()
        es?.cancel()
        es = null
        gate.endStream()
        settleTurn()
    }

    private fun confirmStopped(id: String, token: ChatToken) {
        val c = api ?: return
        viewModelScope.launch {
            // `stopping` is cleared by settleTurn() (terminal event) and by switching chats,
            // so it alone says whether this stop is still waiting. The stream may not be
            // attached (id came from active_stream_id), so don't require streamId == id.
            repeat(15) {
                delay(1000)
                if (!gate.isCurrent(token) || !stopping.value) return@launch
                val active = withContext(Dispatchers.IO) { runCatching { c.streamStatus(id) }.getOrDefault(false) }
                if (!gate.isCurrent(token) || !stopping.value) return@launch
                if (!active) {
                    finishStopped()
                    return@launch
                }
            }
            if (gate.isCurrent(token) && stopping.value) {
                stopping.value = false
                userStopped = false
                error.value = "Stop was accepted but the run is still active. Tap Stop to retry."
            }
        }
    }

    private fun settleTurn() {
        flushLive()
        for (i in bubbles.indices) {
            if (bubbles[i].running) bubbles[i] = bubbles[i].copy(running = false)
        }
        busy.value = false
        stopping.value = false
        streamId = ""
        prefs.lastStreamId = ""
        keepAlive(false)
        refreshSessions()
        drainQueue()
    }

    fun cronAction(id: String, action: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.cronAction(id, action) } }
            loadPanel(Panel.Tasks)
        }
    }

    fun createCron(name: String, schedule: String, prompt: String) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.createCron(name, schedule, prompt) }
                loadPanel(Panel.Tasks)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun deleteCron(id: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.deleteCron(id) } }
            loadPanel(Panel.Tasks)
        }
    }

    fun loadJobOutput(id: String) {
        val c = api ?: return
        viewModelScope.launch {
            jobOutput.value = withContext(Dispatchers.IO) { c.cronOutput(id) }
            val runs = withContext(Dispatchers.IO) { runCatching { c.cronHistory(id) }.getOrDefault(emptyList()) }
            cronRuns.clear(); cronRuns.addAll(runs)
        }
    }

    fun updateCron(id: String, name: String, schedule: String, prompt: String, deliver: String) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.updateCron(id, name, schedule, prompt, deliver) }
                loadPanel(Panel.Tasks)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun loadKanban() {
        val c = api ?: return
        viewModelScope.launch {
            try {
                val (cur, boards) = withContext(Dispatchers.IO) { runCatching { c.kanbanBoards() }.getOrDefault("" to emptyList()) }
                kanbanBoards.clear(); kanbanBoards.addAll(boards)
                if (kanbanBoard.value.isBlank() || boards.none { it.slug == kanbanBoard.value }) {
                    kanbanBoard.value = cur.ifBlank { boards.firstOrNull()?.slug.orEmpty() }
                }
                val board = kanbanBoard.value
                val list = withContext(Dispatchers.IO) {
                    c.kanban(board, kanbanAssignee.value, kanbanTenant.value, kanbanArchived.value, kanbanMine.value)
                }
                columns.clear(); columns.addAll(list)
                kanbanStats.value = withContext(Dispatchers.IO) { runCatching { c.kanbanStats(board) }.getOrDefault(KanbanStats()) }
                val people = withContext(Dispatchers.IO) { runCatching { c.kanbanAssignees(board) }.getOrDefault(emptyList()) }
                kanbanAssignees.clear(); kanbanAssignees.addAll(people)
            } catch (e: Exception) {
                error.value = e.message
            }
        }
    }

    fun switchKanbanBoard(slug: String) {
        val c = api ?: return
        kanbanBoard.value = slug
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.switchKanbanBoard(slug) } }
            loadKanban()
        }
    }

    fun createKanbanTask() {
        val title = kanbanDraft.value.trim()
        if (title.isEmpty()) return
        val c = api ?: return
        kanbanDraft.value = ""
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.createKanbanTask(title, kanbanBoard.value) } }
            loadKanban()
        }
    }

    fun dispatchKanban(dry: Boolean) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.dispatchKanban(kanbanBoard.value, dry) } }
            loadKanban()
        }
    }

    fun createKanbanBoard(name: String) {
        val slug = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        if (slug.isEmpty()) return
        val c = api ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.createKanbanBoard(name.trim(), slug) }
                kanbanBoard.value = slug
                loadKanban()
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun toggleKanbanSelect(id: String) {
        if (kanbanSelected.contains(id)) kanbanSelected.remove(id) else kanbanSelected.add(id)
    }

    fun bulkKanban() {
        val ids = kanbanSelected.toList()
        if (ids.isEmpty()) return
        val status = kanbanBulkStatus.value
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.bulkKanban(ids, status, kanbanBoard.value) } }
            kanbanSelected.clear()
            loadKanban()
        }
    }

    fun moveTask(id: String, status: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.moveKanban(id, status, kanbanBoard.value) } }
            loadKanban()
        }
    }

    fun toggleSkill(row: SkillRow) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.toggleSkill(row.name, row.disabled) } }
            loadPanel(Panel.Skills)
        }
    }

    fun openSkill(name: String) {
        val c = api ?: return
        viewModelScope.launch {
            skillBody.value = withContext(Dispatchers.IO) { runCatching { c.skillContent(name) }.getOrDefault("") }
        }
    }

    fun saveMemory(section: String, content: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.writeMemory(section, content) } }
            loadPanel(Panel.Memory)
        }
    }

    fun switchProfile(name: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.switchProfile(name) } }
            loadPanel(Panel.Profiles)
            refreshSessions()
            loadModels()
        }
    }

    fun createProfile(name: String) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.createProfile(name) }
                loadPanel(Panel.Profiles)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun deleteProfile(name: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.deleteProfile(name) } }
            loadPanel(Panel.Profiles)
        }
    }

    fun addWorkspace(path: String) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.addWorkspace(path) }
                loadPanel(Panel.Spaces)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun removeWorkspace(path: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.removeWorkspace(path) } }
            loadPanel(Panel.Spaces)
        }
    }

    fun saveSkill(name: String, category: String, content: String) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.saveSkill(name, category, content) }
                loadPanel(Panel.Skills)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun deleteSkill(name: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.deleteSkill(name) } }
            loadPanel(Panel.Skills)
        }
    }

    fun setLogFile(file: String) {
        logFile.value = file
        loadPanel(Panel.Logs)
    }

    fun setLogTail(n: Int) {
        logTail.value = n
        loadPanel(Panel.Logs)
    }

    fun editSetting(key: String, value: String) {
        settingEdits.value = settingEdits.value + (key to value)
    }

    fun saveSettings() {
        val c = api ?: return
        val edits = settingEdits.value
        if (edits.isEmpty()) return
        viewModelScope.launch {
            val typed = linkedMapOf<String, Any>()
            for ((k, v) in edits) {
                val item = settingsItems.find { it.key == k }
                typed[k] = when {
                    item?.type == "bool" || v == "true" || v == "false" -> v == "true"
                    item?.type == "number" || v.toIntOrNull() != null -> v.toInt()
                    else -> v
                }
            }
            withContext(Dispatchers.IO) { runCatching { c.saveSettings(typed) } }
            loadPanel(Panel.Settings)
        }
    }

    fun setProviderKey(id: String, key: String) {
        val c = api ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.setProviderKey(id, key) } }
            loadPanel(Panel.Settings)
        }
    }

    fun approve(choice: String) {
        val c = api ?: return
        val a = approval.value ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.respondApproval(sid, a.approvalId, choice) } }
            approval.value = null
        }
    }

    fun answerClarify(text: String) {
        val c = api ?: return
        val q = clarify.value ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.respondClarify(sid, q.clarifyId, text) } }
            clarify.value = null
        }
    }

    fun saveUrl(url: String, dashboard: String = prefs.dashboardUrl, password: String? = null) {
        prefs.baseUrl = url
        prefs.dashboardUrl = dashboard
        if (!password.isNullOrBlank()) prefs.password = password
        reconnect()
    }

    fun loadConsole(includeConfig: Boolean = false) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                val base = ConsoleFmt.consoleBase(prefs.baseUrl, prefs.dashboardUrl)
                console.value = withContext(Dispatchers.IO) { c.consoleUsage(base) }
                if (includeConfig || costConfig.value == null) {
                    costConfig.value = withContext(Dispatchers.IO) { runCatching { c.costConfig(base) }.getOrNull() }
                }
                consoleError.value = null
            } catch (e: Exception) {
                consoleError.value = e.message ?: "Could not reach Hermes Console (:8790). Set the Console URL in Connection."
            }
        }
    }

    fun saveCostPlans(plans: List<CostPlan>) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                val base = ConsoleFmt.consoleBase(prefs.baseUrl, prefs.dashboardUrl)
                val body = kotlinx.serialization.json.Json.encodeToString(
                    kotlinx.serialization.builtins.ListSerializer(CostPlan.serializer()),
                    plans,
                )
                withContext(Dispatchers.IO) { c.saveCostConfig(base, """{"subscriptions":$body}""") }
                loadConsole(includeConfig = true)
            } catch (e: Exception) {
                consoleError.value = e.message
            }
        }
    }

    fun saveCostRates(rates: List<CostModelRate>) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                val base = ConsoleFmt.consoleBase(prefs.baseUrl, prefs.dashboardUrl)
                val body = kotlinx.serialization.json.Json.encodeToString(
                    kotlinx.serialization.builtins.ListSerializer(CostModelRate.serializer()),
                    rates,
                )
                withContext(Dispatchers.IO) { c.saveCostConfig(base, """{"models":$body}""") }
                loadConsole(includeConfig = true)
            } catch (e: Exception) {
                consoleError.value = e.message
            }
        }
    }

    private fun startPoll() {
        poll?.cancel()
        poll = viewModelScope.launch {
            while (isActive) {
                delay(4000)
                val c = api ?: continue
                if (panel.value == Panel.Insights) loadConsole()
                if (!ready.value || sid.isBlank()) continue
                // Everything below is for this chat; drop it if another chat opens meanwhile.
                val target = sid
                val ticket = gate.beginLoad()
                runCatching {
                    val a = withContext(Dispatchers.IO) { c.approval(target) }
                    val q = withContext(Dispatchers.IO) { c.clarify(target) }
                    if (!gate.isCurrent(ticket.token)) return@runCatching
                    approval.value = a
                    clarify.value = q
                    val (liveId, count) = withContext(Dispatchers.IO) {
                        runCatching { c.sessionStatus(target) }.getOrDefault("" to 0)
                    }
                    if (!gate.isCurrent(ticket.token)) return@runCatching
                    if (liveId.isNotBlank() && (streamId != liveId || es == null) && !userStopped) {
                        attachStream(liveId, replay = streamId == liveId, token = ticket.token)
                    }
                    if (count > 0 && count > bubbles.size && !busy.value) {
                        val load = withContext(Dispatchers.IO) { c.loadSession(target) }
                        applyLoad(load, ticket)
                    }
                }
            }
        }
    }

    fun onForeground() {
        if (!ready.value) return
        recoverLive()
        attachSessionStream()
        attachListStream()
    }

    fun recoverLive() {
        val c = api ?: return
        val id = sid.ifBlank { prefs.lastSid }
        if (id.isBlank()) return
        val ticket = gate.beginLoad()
        viewModelScope.launch {
            try {
                val load = withContext(Dispatchers.IO) { c.loadSession(id) }
                if (!gate.isCurrent(ticket.token)) return@launch
                if (sid.isBlank()) {
                    switchSid(id)
                    attachSessionStream()
                    applyLoad(load, gate.beginLoad())
                } else {
                    applyLoad(load, ticket)
                }
            } catch (e: Exception) {
                if (gate.isCurrent(ticket.token)) error.value = e.message
            }
        }
    }

    private var sessionStreamBackoff = 1_500L
    private var listStreamBackoff = 2_000L

    private fun attachSessionStream() {
        val c = api ?: return
        if (sid.isBlank()) return
        // Callbacks only count while this exact source is the live one for the open chat;
        // a replaced/cancelled source must neither paint nor re-attach.
        val token = gate.token
        sessionEs?.cancel()
        var thisEs: EventSource? = null
        thisEs = c.streamSession(sid, bubbles.size, { ev, data ->
            viewModelScope.launch(Dispatchers.Main) {
                if (sessionEs !== thisEs || !gate.isCurrent(token)) return@launch
                sessionStreamBackoff = 1_500L
                val e = ev.lowercase()
                val obj = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull()
                when {
                    e == "server_turn_started" -> {
                        val id = obj?.prim("stream_id", "streamId") ?: ""
                        if (id.isNotBlank() && !userStopped) attachStream(id, replay = streamId == id, token = token)
                    }
                    e == "session_updated" || e.contains("complete") -> recoverLive()
                }
            }
        }, {
            viewModelScope.launch(Dispatchers.Main) {
                if (sessionEs !== thisEs || !gate.isCurrent(token)) return@launch
                delay(sessionStreamBackoff)
                sessionStreamBackoff = (sessionStreamBackoff * 2).coerceAtMost(30_000L)
                if (ready.value && sid.isNotBlank() && sessionEs === thisEs && gate.isCurrent(token)) attachSessionStream()
            }
        })
        sessionEs = thisEs
    }

    private fun attachListStream() {
        val c = api ?: return
        listEs?.cancel()
        listEs = c.streamSessionList({ ev, _ ->
            listStreamBackoff = 2_000L
            if (ev.contains("session") || ev.isEmpty() || ev == "sessions_changed") {
                refreshSessions()
            }
        }, {
            viewModelScope.launch {
                delay(listStreamBackoff)
                listStreamBackoff = (listStreamBackoff * 2).coerceAtMost(30_000L)
                if (ready.value) attachListStream()
            }
        })
    }

    private fun keepAlive(on: Boolean) {
        val ctx = getApplication<Application>()
        runCatching {
            if (on) HermesLiveService.start(ctx) else HermesLiveService.stop(ctx)
        }
    }

    private fun flushLive() {
        if (live.value.isNotEmpty()) {
            val text = live.value
            bubbles.add(ChatMsg("a-${System.currentTimeMillis()}", "assistant", text))
            live.value = ""
            if (speakReplies.value) speak(text)
        }
    }

    suspend fun ensureSid(): Boolean {
        if (sid.isNotBlank()) return true
        val c = api ?: return false
        return createSessionForBlankChat(c)
    }

    fun loadFiles(path: String) {
        val c = api ?: return
        viewModelScope.launch {
            if (!ensureSid()) {
                error.value = "Open or create a chat first — Files uses that session workspace."
                return@launch
            }
            try {
                val (root, list) = withContext(Dispatchers.IO) { c.listDir(sid, path) }
                fsRoot.value = root
                fsPath.value = path
                fsEntries.clear(); fsEntries.addAll(list)
                fileDoc.value = null
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun openFs(entry: FsEntry) {
        if (entry.isDir) loadFiles(entry.path) else openFile(entry.path)
    }

    fun fsUp() {
        val p = fsPath.value
        if (p.isBlank() || p == ".") return
        val parent = p.trimEnd('/').substringBeforeLast('/', ".")
        loadFiles(parent.ifBlank { "." })
    }

    fun openFile(path: String) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                val doc = withContext(Dispatchers.IO) { c.readFile(sid, path) }
                fileDoc.value = doc
                fileDraft.value = doc.content
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun saveFile() {
        val c = api ?: return
        val path = fileDoc.value?.path ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.saveFile(sid, path, fileDraft.value) }
                error.value = null
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun closeFile() { fileDoc.value = null }

    private fun joinFs(name: String): String {
        val dir = fsPath.value.trim().trimEnd('/')
        return if (dir.isBlank() || dir == ".") name.trim() else "$dir/${name.trim()}"
    }

    fun createFile(name: String) {
        val c = api ?: return
        val path = joinFs(name)
        if (path.isBlank()) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.createFile(sid, path) }
                loadFiles(fsPath.value)
                openFile(path)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun createDir(name: String) {
        val c = api ?: return
        val path = joinFs(name)
        if (path.isBlank()) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.createDir(sid, path) }
                loadFiles(fsPath.value)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun deleteFs(entry: FsEntry) {
        val c = api ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.deleteFile(sid, entry.path, recursive = true) }
                if (fileDoc.value?.path == entry.path) fileDoc.value = null
                loadFiles(fsPath.value)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun renameFs(entry: FsEntry, newName: String) {
        val c = api ?: return
        if (newName.isBlank()) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.renameFile(sid, entry.path, newName.trim()) }
                loadFiles(fsPath.value)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun moveFs(entry: FsEntry, destDir: String) {
        val c = api ?: return
        if (destDir.isBlank()) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { c.moveFile(sid, entry.path, destDir.trim()) }
                loadFiles(fsPath.value)
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun startTerm() {
        val c = api ?: return
        viewModelScope.launch {
            if (!ensureSid()) {
                error.value = "Open or create a chat first — Terminal is bound to that session."
                return@launch
            }
            try {
                withContext(Dispatchers.IO) { c.startTerminal(sid, termRows.value, termCols.value) }
                termRunning.value = true
                termEs?.cancel()
                termEs = c.streamTerminal(sid, { ev, data -> onTerm(ev, data) }, {
                    viewModelScope.launch(Dispatchers.Main) { termRunning.value = false }
                })
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun termType(line: String) {
        val c = api ?: return
        val payload = if (line.endsWith("\n")) line else "$line\n"
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.terminalInput(sid, payload) } }
        }
    }

    fun stopTerm() {
        val c = api ?: return
        termEs?.cancel()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { c.closeTerminal(sid) }
            termRunning.value = false
        }
    }

    fun resizeTerm() {
        val c = api ?: return
        if (sid.isBlank()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { c.resizeTerminal(sid, termRows.value, termCols.value) } }
        }
    }

    private fun onTerm(ev: String, data: String) {
        viewModelScope.launch(Dispatchers.Main) {
            val obj = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull()
            val piece = obj?.prim("text") ?: ""
            when (ev.lowercase()) {
                "output" -> {
                    if (piece.isNotEmpty()) {
                        val next = stripAnsi(termText.value + piece)
                        termText.value = if (next.length > 24000) next.takeLast(20000) else next
                    }
                }
                "terminal_closed", "terminal_error" -> {
                    if (ev.lowercase() == "terminal_error") error.value = obj?.prim("error") ?: "terminal error"
                    termRunning.value = false
                }
            }
        }
    }

    fun speak(text: String) {
        val c = api ?: return
        val clean = text.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { c.tts(clean) }
                if (bytes.isEmpty()) return@launch
                val f = java.io.File(getApplication<Application>().cacheDir, "hermes-tts.mp3")
                withContext(Dispatchers.IO) { f.writeBytes(bytes) }
                player?.release()
                player = android.media.MediaPlayer().apply {
                    setDataSource(f.absolutePath)
                    prepare()
                    start()
                }
            } catch (e: Exception) { error.value = e.message }
        }
    }

    fun stopSpeak() {
        runCatching { player?.stop() }
        player?.release()
        player = null
    }

    fun startListen() {
        if (listening.value) return
        val ctx = getApplication<Application>()
        val f = java.io.File(ctx.cacheDir, "hermes-dictation.m4a")
        recFile = f
        try {
            recorder = android.media.MediaRecorder().apply {
                setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
                setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16000)
                setOutputFile(f.absolutePath)
                prepare()
                start()
            }
            listening.value = true
        } catch (e: Exception) {
            error.value = e.message ?: "Could not start microphone"
            recorder?.release()
            recorder = null
        }
    }

    fun stopListen(onText: (String) -> Unit) {
        val c = api ?: return
        val f = recFile
        listening.value = false
        try { recorder?.stop() } catch (_: Exception) {}
        recorder?.release()
        recorder = null
        if (f == null || !f.exists() || f.length() < 64) return
        viewModelScope.launch {
            transcribing.value = true
            try {
                val text = withContext(Dispatchers.IO) { c.transcribe(f) }
                if (text.isNotBlank()) onText(text)
            } catch (e: Exception) { error.value = e.message }
            transcribing.value = false
        }
    }

    override fun onCleared() {
        super.onCleared()
        es?.cancel()
        sessionEs?.cancel()
        listEs?.cancel()
        termEs?.cancel()
        reconnect?.cancel()
        stopSpeak()
        runCatching { recorder?.release() }
        // Do not cancel the agent run — leaving the Activity must not fail the turn.
    }

    private fun onSse(ev: String, data: String, eventId: String, token: ChatToken, s: Long) {
        val e = ev.lowercase()
        viewModelScope.launch(Dispatchers.Main) {
            // Late events from a detached/replaced stream or a chat that is no longer
            // open must not paint into (or move the replay cursor of) the current chat.
            if (!gate.isStreamCurrent(token, s)) return@launch
            if (eventId.isNotBlank()) {
                afterEventId = eventId
                eventId.toLongOrNull()?.let { afterSeq = maxOf(afterSeq, it) }
            } else {
                afterSeq += 1
            }
            val obj = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull()
            when {
                e == "token" || e == "delta" -> {
                    val piece = obj?.prim("text") ?: obj?.prim("delta") ?: ""
                    live.value += piece
                    busy.value = true
                }
                e == "todo_state" -> {
                    val arr = obj?.get("todos")
                    if (arr is kotlinx.serialization.json.JsonArray) {
                        todos.clear()
                        arr.forEachIndexed { i, el ->
                            val o = el as? JsonObject
                            if (o != null) {
                                todos.add(
                                    TodoItem(
                                        o.prim("id").ifBlank { "$i" },
                                        o.prim("content", "text", "title"),
                                        o.prim("status").ifBlank { "pending" },
                                    ),
                                )
                            }
                        }
                    }
                }
                e.contains("think") || e == "reasoning" -> {
                    val piece = obj?.prim("text", "delta", "content", "thinking") ?: ""
                    val idx = bubbles.indexOfLast { it.role == "thinking" && it.running }
                    if (idx >= 0) {
                        val cur = bubbles[idx]
                        bubbles[idx] = cur.copy(content = cur.content + piece)
                    } else if (piece.isNotBlank()) {
                        bubbles.add(ChatMsg("th-${System.currentTimeMillis()}", "thinking", piece, running = true))
                    }
                }
                e.contains("tool") -> {
                    val name = obj?.prim("name", "tool", "function") ?: "tool"
                    val preview = obj?.prim("preview", "snippet", "result", "output", "text") ?: ""
                    val done = e.contains("done") || e.contains("result") || e.contains("end") || obj?.prim("done") == "true"
                    val idx = bubbles.indexOfLast { it.role == "tool" && it.tool == name && it.running }
                    if (idx >= 0) {
                        val cur = bubbles[idx]
                        bubbles[idx] = cur.copy(
                            preview = preview.ifBlank { cur.preview },
                            content = if (preview.isNotBlank()) preview else cur.content,
                            running = !done,
                        )
                    } else {
                        bubbles.add(ChatMsg("t-${System.currentTimeMillis()}", "tool", preview, name, preview, running = !done))
                    }
                }
                e == "done" || e.contains("complete") || e == "cancel" -> {
                    // `cancel` is the server's terminal event after /api/chat/cancel.
                    settleTurn()
                }
                e == "error" -> {
                    error.value = obj?.prim("error", "message") ?: "stream error"
                    settleTurn()
                }
            }
        }
    }

}

private val ANSI = Regex("\\u001B\\[[0-9;?]*[A-Za-z]|\\u001B\\].*?(\\u0007|\\u001B\\\\)")

private fun stripAnsi(s: String): String = ANSI.replace(s, "")

private fun JsonObject.prim(vararg keys: String): String {
    for (k in keys) {
        val v = this[k] as? JsonPrimitive ?: continue
        val s = v.contentOrNull
        if (!s.isNullOrBlank()) return s
    }
    return ""
}
