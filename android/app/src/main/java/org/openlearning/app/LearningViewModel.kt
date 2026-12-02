package org.openlearning.app

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import java.io.IOException

@OptIn(FlowPreview::class)
class LearningViewModel(application: Application, savedState: SavedStateHandle) : AndroidViewModel(application) {
    private val memory = TutorMemory(savedState)
    private var restorePending = true
    private val container = (application as LearningApplication).container
    val connection = container.credentials.connection
    private var repo: LearningRepository? = null
    private var discoverySession: DiscoverySession? = null
    internal val discoveryActions = DiscoveryActions(viewModelScope, { discoverySession }, ::trackDiscoveryIngest, topicsAllowed = { scope ->
        container.database.dao().forgets(scope).none { it.status != FORGET_CONFIRMED }
    })
    val discovery = discoveryActions.state
    private fun clearDiscovery() { discoveryActions.clear() }
    private var purgeJob: Job? = null
    private var feedFlow: Job? = null
    private var jobsFlow: Job? = null
    private var forgetFlow: Job? = null
    private val publisher: ScreenPublisher = ScreenPublisher(container.forgetQueue::hidden, container.forgetQueue::hiddenIds) { memory.clear(); chatSession.reset(); clearDiscovery() }
    private val chatSession = ChatSession(publisher)
    init { container.forgetQueue.apply { onHidden = { scope, ids -> publisher.purgeNow(scope, ids); clearDiscovery() }; onReleased = publisher::release } }
    /** The queue is app-scoped and outlives this view model: it must not keep calling a publisher nobody reads. */
    override fun onCleared() {
        container.forgetQueue.apply { onHidden = { _, _ -> }; onReleased = { _, _ -> } }
        super.onCleared()
    }
    private var elsewhereNoticeShown = false
    /**
     * What the screen sees: the retained state with every document of the durable forget set scrubbed out, on every emission
     * (defense in depth: the publisher already purges each publication). Internal logic reads [publisher], never this.
     */
    val state: StateFlow<ScreenState> = combine(publisher.flow, publisher.hiddenForView) { screen, (scope, ids) -> screen.viewFor(scope, ids) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ScreenState())
    private var cached: List<CachedInsight> = emptyList()
    private var activeOperations = 0
    private var requestGeneration = 0
    private var detailJob: Job? = null
    private val notesActions = NotesActions(viewModelScope, container.forgetQueue, { repo }, publisher, { memory.clear(); detailJob?.cancel(); chatSession.reset(); clearDiscovery() }, ::resumeForgets)
    // The draft lives in Compose state and is persisted (debounced) to Room, never to saved instance state.
    var draft by mutableStateOf(NoteDraftFields()); private set
    var noteMessage by mutableStateOf<String?>(null); private set
    // A picked file waiting for the person to confirm replacing the text they typed. Held in memory only.
    var pendingFile by mutableStateOf<NoteFileResult.Loaded?>(null); private set
    // Server limits fetched on connect (best-effort); the defaults apply until then and when the fetch fails.
    var limits by mutableStateOf(DEFAULT_LIMITS); private set
    // True only once the Room draft of the active account has loaded: a share must not see an empty draft before that.
    var draftReady by mutableStateOf(false); private set
    // True once the limits fetch for the active account has finished (loaded or failed): a share is judged against the real cap only after.
    var limitsLoaded by mutableStateOf(false); private set
    var pendingFromShare by mutableStateOf(false); private set
    private val draftLock = Mutex()
    init {
        // The hidden set also purges the retained state, so content cannot reappear when a confirmed row is pruned later.
        viewModelScope.launch { publisher.hiddenByScope.collect { publisher.hiddenArrived(it) } }
        viewModelScope.launch { snapshotFlow { draft }.debounce(400).collect { saveDraft(it) } }
        viewModelScope.launch {
            connection.collect { config ->
                val step = connectionStep(restorePending, config != null)
                val restore = step.restore
                restorePending = step.restorePending
                if (step.clearMemory) memory.clear()
                feedFlow?.cancel(); jobsFlow?.cancel(); forgetFlow?.cancel(); detailJob?.cancel(); purgeJob?.cancel()
                requestGeneration++; chatSession.reset(); activeOperations = 0; cached = emptyList()
                discoverySession = null
                discoveryActions.resetScope()
                publisher.reset(config?.scope.orEmpty())
                draftReady = false; draft = NoteDraftFields(); noteMessage = null; pendingFile = null; pendingFromShare = false; limits = DEFAULT_LIMITS; limitsLoaded = false
                repo = config?.let(container::repository)
                discoverySession = repo?.let { DiscoverySession(it.config.scope, it.api) }
                repo?.let { repository ->
                    purgeJob = launch { purgeInactiveScopes(repository) }
                    launch { loadDraft(repository) }
                    launch { resumeForgets(repository.config.scope) }
                    try { ForgetSweepWorker.schedule(getApplication()) } catch (error: Exception) { android.util.Log.w("OpenLearning", "Could not schedule the forget sweep") }
                    launch {
                        val rows = try { container.forgetQueue.otherScopeRows(repository.config.scope) } catch (error: Exception) { if (error is CancellationException) throw error; emptyList() }
                        val text = forgetElsewhereNotice(rows, repository.config.scope)
                        if (text != null && !elsewhereNoticeShown && repo === repository) { elsewhereNoticeShown = true; publisher.publishLocal { it.copy(notice = Notice(text)) } }
                    }
                    forgetFlow = launch {
                        val queue = container.forgetQueue
                        combine(queue.pendingForgetCount(repository.config.scope), queue.failedForgets(repository.config.scope)) { waiting, failed -> waiting to failed }
                            .collect { (waiting, failed) -> if (repo === repository) publisher.publishFlow { it.copy(forgetWaiting = waiting, forgetFailed = failed) } }
                    }
                    launch { val fetched = notesActions.fetchLimits(repository); if (repo === repository) { limits = fetched; limitsLoaded = true } }
                    feedFlow = launch { repository.cached.collect { rows ->
                        cached = rows
                        publisher.publishFlow { it.copy(feed = rows.filter { row -> row.inFeed }.map(repository::decode), library = rows.filter { row -> row.saved }.map(repository::decode)) }
                    } }
                    jobsFlow = launch {
                        var recover = true
                        repository.jobs.collect { jobs ->
                            publisher.publishFlow { it.copy(jobs = jobs, notice = noticeAfterJobUpdate(it.notice, jobs)) }
                            if (recover) {
                                recover = false
                                // "paused" is excluded here but is not in NoteLogic's TERMINAL set: a paused job needs a manual retry
                                // so it is not rescheduled, yet it stays in flight and keeps its "Note queued" banner.
                                jobs.filter { it.status.lowercase() !in setOf("completed", "complete", "succeeded", "success", "done", "failed", "error", "cancelled", "paused") }
                                    .forEach { IngestWorker.schedule(getApplication(), it.scope, it.id, kind = it.kind) }
                            }
                        }
                    }
                    if (restore) restoreTutor(repository)
                    refresh()
                }
            }
        }
    }
    /** A failure here (a scheduling error, a Room error) must never take the app down: the next resume tries again. */
    private suspend fun resumeForgets(scope: String) {
        try { container.forgetQueue.resumePending(scope) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { android.util.Log.w("OpenLearning", "Could not resume queued forgets") }
    }
    /** Another server or token was connected: delete the old cards and completed imports, never unsent note text or drafts. */
    private suspend fun purgeInactiveScopes(repository: LearningRepository) {
        try {
            repository.purgeInactiveScopes { shouldRunPurge(repo?.config?.scope, repository.config.scope) }.forEach { IngestWorker.cancel(getApplication(), it.scope, it.id) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { android.util.Log.w("OpenLearning", "Could not purge data from a previous connection") }
    }
    private fun restoreTutor(repository: LearningRepository) {
        val saved = memory.recall(repository.config.scope) ?: return
        viewModelScope.launch {
            val item = resolveInsight(saved.insightId,
                { id -> container.database.dao().get(saved.scope, id)?.let(repository::decode) }, repository.api::insight)
            val hidden = container.forgetQueue.hidden(repository.config.scope)
            when (val decision = decideRestore(saved, repository.config.scope, repo === repository, publisher.value.selected?.id, memory.recall(saved.scope), item, hidden)) {
                is RestoreDecision.Restore -> showDetail(decision.insight) { if (saved.learning) markLearning(decision.insight) }
                RestoreDecision.Clear -> memory.clear()
                RestoreDecision.Skip -> Unit
            }
        }
    }
    private fun markLearning(item: Insight) {
        publisher.publishLocal { it.copy(learning = true) }
        repo?.let { memory.remember(it.config.scope, item.id, true) }
    }
    fun configure(server: String, token: String, http: Boolean): String? = try {
        container.credentials.save(server, token, http); null
    } catch (error: Exception) { error.message ?: "Could not save the connection." }
    private fun request(block: suspend (LearningRepository) -> Unit) {
        val repository = repo ?: return
        val generation = requestGeneration
        viewModelScope.launch {
            activeOperations++
            publisher.publishLocal { it.copy(busy = true, error = null) }
            try { block(repository) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (generation == requestGeneration) publisher.publishLocal { it.copy(error = error.userMessage()) } }
            finally {
                if (generation == requestGeneration) {
                    activeOperations--
                    publisher.publishLocal { it.copy(busy = activeOperations > 0) }
                }
            }
        }
    }
    fun refresh() = request { repository ->
        supervisorScope {
            val results = listOf(async { repository.refreshFeed() }, async { repository.refreshLibrary() })
            var failure: Throwable? = null
            for (result in results) try { result.await() } catch (error: Exception) { if (error is CancellationException) throw error; failure = error }
            failure?.let { throw it }
        }
    }
    fun importUrl(input: String) {
        val url = sharedUrl(input.trim())
        if (url == null) { publisher.publishLocal { it.copy(error = "Enter an article URL beginning with https:// or http://.") }; return }
        request { repository ->
            val row = PendingIngest(repository.config.scope, java.util.UUID.randomUUID().toString(), url)
            container.database.dao().putJob(row)
            IngestWorker.schedule(getApplication(), row.scope, row.id)
        }
    }
    fun retryImport(job: PendingIngest) {
        request { repository ->
            if (job.scope != repository.config.scope) return@request
            if (job.isNoteJob()) { retryNote(repository, job); return@request }
            val retry = if (job.jobId != null && job.status.lowercase() in listOf("failed", "error")) repository.api.retryJob(job.jobId) else null
            container.database.dao().putJob(job.copy(jobId = retry?.id ?: job.jobId, status = job.discoveryStoredStatus(retry?.status ?: "queued"), error = null))
            IngestWorker.schedule(getApplication(), job.scope, job.id, replace = true)
        }
    }
    private suspend fun retryNote(repository: LearningRepository, job: PendingIngest) {
        val dao = container.database.dao()
        val current = dao.job(job.scope, job.id) ?: return
        val expired = current.copy(status = "failed", error = NOTE_EXPIRED)
        val next = when (val plan = noteRetryPlan(current)) {
            NoteRetry.Expired -> expired
            NoteRetry.Requeue -> current.copy(status = "queued", error = null)
            is NoteRetry.ServerRetry -> try {
                val retry = repository.api.retryJob(plan.jobId)
                current.copy(jobId = retry.id, status = retry.status, error = null, documentId = retry.documentId ?: current.documentId)
            } catch (conflict: HttpException) {
                if (!isJobGone(conflict.code())) throw conflict
                noteConflictPlan(current) ?: expired
            }
        }
        // @Update, not REPLACE (a row the user removed stays removed), and in one transaction with the hidden read.
        if (container.database.updateJobUnlessHidden(next) > 0 && next !== expired) IngestWorker.schedule(getApplication(), job.scope, job.id, replace = true, kind = "note")
    }
    private suspend fun loadDraft(repository: LearningRepository) {
        loadDraftThen({ repo === repository }, { draftReady = true }) {
            val saved = container.database.dao().draft(repository.config.scope)
            if (repo === repository && saved != null && draft.isEmpty) draft = NoteDraftFields(saved.title, saved.label, saved.text)
        }
    }
    private suspend fun saveDraft(fields: NoteDraftFields) {
        val repository = repo ?: return
        val scope = repository.config.scope
        draftLock.withLock {
            // A newer edit or a submit already replaced this value: skip, the next emission covers it.
            if (!draftReady || fields != draft || repo !== repository) return
            val dao = container.database.dao()
            if (fields.isEmpty) dao.deleteDraft(scope) else dao.putDraft(NoteDraft(scope, fields.title, fields.label, fields.text))
        }
    }
    /** Persists the draft now (the editor calls this on stop) instead of waiting for the debounce. */
    fun flushDraft() { viewModelScope.launch { saveDraft(draft) } }
    fun editDraft(next: NoteDraftFields) { draft = next; noteMessage = null }
    fun applyPendingFile() { pendingFile?.let { draft = draft.withFile(it); noteMessage = null; flushDraft() }; pendingFile = null; pendingFromShare = false }
    fun discardPendingFile() { pendingFile = null; pendingFromShare = false }
    fun clearNoteMessage() { noteMessage = null }
    /** Returns true when the note was accepted for queueing, so the editor can close. */
    fun submitNote(): Boolean {
        val repository = repo ?: return false
        val fields = draft
        val note = when (val check = validateNote(fields.title, fields.text, fields.label, limits)) {
            is NoteCheck.Invalid -> { noteMessage = check.message; return false }
            is NoteCheck.Valid -> check.note
        }
        noteMessage = null
        draft = NoteDraftFields()
        viewModelScope.launch {
            try {
                val row = draftLock.withLock { repository.queueNote(note) }
                IngestWorker.schedule(getApplication(), row.scope, row.id, kind = "note")
                val queued = Notice("Note queued. It is sent to your server as soon as it is reachable.", jobId = row.id)
                // The jobs flow may already have reported this note finished; a row not listed yet is not "removed".
                publisher.publishLocal { it.copy(notice = if (it.jobs.any { job -> job.id == row.id }) noticeAfterJobUpdate(queued, it.jobs) else queued) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (repo === repository && draft.isEmpty) draft = fields
                publisher.publishLocal { it.copy(error = "Could not save the note. Your text was kept as a draft.") }
            }
        }
        return true
    }
    /** Reads a picked file into the draft. The Uri is used only inside this call and never stored. */
    fun loadNoteFile(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        val fileLimits = limits
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                var name: String? = null
                var size: Long? = null
                try {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) { name = c.getString(0); if (!c.isNull(1)) size = c.getLong(1) }
                    }
                    readNoteFile(name, size, fileLimits) { resolver.openInputStream(uri) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { NoteFileResult.Rejected("Could not open that file.") }
            }
            when (result) {
                is NoteFileResult.Loaded -> offerText(result)
                is NoteFileResult.Rejected -> noteMessage = result.message
            }
        }
    }
    fun forgetNote(item: Insight) = notesActions.forgetInsight(item)
    /**
     * Cancels the worker and waits (bounded) for it to stop, re-reads the row (it may have just submitted), drops the
     * server job unless another row shares it, then the row. Completed notes are removed by forgetting instead.
     */
    fun removeNoteJob(job: PendingIngest) {
        val repository = repo ?: return
        if (job.scope != repository.config.scope || !job.canRemove()) return
        viewModelScope.launch {
            IngestWorker.cancel(getApplication(), job.scope, job.id)
            IngestWorker.awaitStopped(getApplication(), job.scope, job.id)
            val dao = container.database.dao()
            val current = dao.job(job.scope, job.id) ?: return@launch
            try {
                current.jobId?.let { id ->
                    if (mayDeleteServerJob(id, dao.otherHolders(id, job.scope, job.id))) {
                        val response = repository.api.deleteJob(id)
                        if (!response.isGone()) throw HttpException(response)
                    }
                }
                dao.deleteJob(job.scope, job.id)
                container.database.checkpointBestEffort()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                val message = forgetFailureMessage(error, "the job was not removed")
                dao.updateJob(current.copy(status = "paused", error = message))
                if (repo === repository) publisher.publishLocal { it.copy(error = message) }
            }
        }
    }
    fun save(item: Insight) = request { repository ->
        repository.save(item)
        if (repo === repository && publisher.value.selected?.id == item.id) publisher.publishLocal { it.copy(selected = it.selected?.copy(saved = true)) }
    }
    fun dismiss(item: Insight) = request { it.dismiss(item) }
    fun select(item: Insight) = showDetail(item)
    /** The detail is published with a Room-fresh hidden read (never the collector's snapshot); [afterShown] runs only if it stuck. */
    private fun showDetail(item: Insight, afterShown: () -> Unit = {}) {
        detailJob?.cancel()
        chatSession.reset()
        val generation = chatSession.generation
        val repository = repo ?: return
        val scope = repository.config.scope
        detailJob = viewModelScope.launch {
            try {
                val shown = publisher.publishFresh(scope) { it.copy(selected = item, chat = emptyList(), chatBusy = false, revealed = false, learning = false) }
                if (!shown || publisher.value.selected?.id != item.id) return@launch
                memory.remember(scope, item.id, false)
                afterShown()
                val fresh = repository.api.insight(item.id)
                repository.remember(fresh)
                if (repo === repository && publisher.value.selected?.id == item.id) publisher.publishFresh(scope) { it.copy(selected = fresh) }
                val lines = repository.api.history(item.id).toChatLines()
                if (repo === repository) publisher.publishFreshWith(scope) { state, hidden -> state.withHistory(item.id, lines, hidden, chatSession.isCurrent(generation)) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Cached detail remains readable offline. */ }
        }
    }
    fun closeDetail() { memory.clear(); detailJob?.cancel(); chatSession.reset(); publisher.publishLocal { it.copy(selected = null, chat = emptyList(), chatBusy = false, learning = false) } }
    fun learn(item: Insight) = showDetail(item) { markLearning(item); chat("") }
    fun chat(message: String) {
        val selected = publisher.value.selected ?: return
        val repository = repo ?: return
        val generation = chatSession.begin(message) ?: return
        val scope = repository.config.scope
        viewModelScope.launch {
            try {
                // The retained selection is checked against Room first: a note forgotten a moment ago is never sent.
                if (!chatMayProceed(selected, container.forgetQueue.hidden(scope))) { publisher.publishFresh(scope) { it }; return@launch }
                val answer = repository.api.chat(ChatRequest(selected.id, message))
                // The reply is judged on a Room read and the generation at commit time: a reset that landed meanwhile drops it.
                if (repo === repository) publisher.publishFreshWith(scope) { state, hidden ->
                    if (chatSession.isCurrent(generation)) state.withReply(ChatLine("Tutor", answer.answer, answer.question, answer.citations), hidden) else state
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (repo === repository && chatSession.isCurrent(generation)) publisher.publishLocal { it.copy(error = error.userMessage()) } }
            finally { if (repo === repository) chatSession.end(generation) }
        }
    }
    fun loadReviews() = request { repository ->
        val view = container.forgetQueue.visibleReviews(repository, repository.api.reviews())
        if (repo === repository) publisher.publishFresh(repository.config.scope) { it.copy(reviews = view.reviews, reviewDocs = view.documents, reviewsLoaded = true, revealed = false, reviewSource = null) }
    }
    fun revealReview(review: Review) {
        request { repository ->
            val cached = container.database.dao().get(repository.config.scope, review.insightId)?.let(repository::decode)
            val item = cached ?: repository.api.insight(review.insightId)
            if (repo !== repository || !publisher.value.canReveal(review, container.forgetQueue.hidden(repository.config.scope))) return@request
            // A document forgotten meanwhile is scrubbed by the derived view, with the review that names it.
            publisher.publishFresh(repository.config.scope) { it.copy(revealed = true, reviewSource = item, reviewDocs = it.reviewDocs + (review.insightId to item.documentId)) }
        }
    }
    fun rate(review: Review, rating: String) = request { repository ->
        val next = repository.api.rate(review.id, Rating(rating))
        if (repo === repository) publisher.publishLocal { it.copy(reviews = it.reviews.filterNot { r -> r.id == review.id }, revealed = false, reviewSource = null, notice = Notice("Next review: ${next.dueAt}")) }
    }
    fun search(query: String) = request { repository ->
        val results = repository.api.search(query.trim())
        if (repo === repository) publisher.publishFresh(repository.config.scope) { it.copy(results = results, searched = true) }
    }
    /** Persist only job identifiers: discovery titles, original URLs and topics stay in memory. */
    private suspend fun trackDiscoveryIngest(session: DiscoverySession, item: DiscoveryItem, job: IngestJob) {
        if (discoverySession !== session || repo?.config?.scope != session.scope) return
        val row = PendingIngest(session.scope, java.util.UUID.randomUUID().toString(), "", jobId = job.id, status = job.status, kind = "discovery").let { it.copy(status = it.discoveryStoredStatus(job.status)) }
        container.database.dao().putJob(row)
        IngestWorker.schedule(getApplication(), row.scope, row.id)
    }
    fun loadNotes() = notesActions.load()
    fun closeNotes() = notesActions.close()
    fun forgetListedNote(note: NoteSummary) = notesActions.forget(note)
    fun retryForget(documentId: String) = notesActions.retryForget(documentId)
    fun stopTryingForget(documentId: String) = notesActions.stopTrying(documentId)
    fun noteMessageShown() = notesActions.messageShown()
    /** Shared plain text for the note editor. Never submits; typed text is only replaced after the existing confirm. */
    fun receiveSharedNote(note: ShareRoute.Note) {
        if (acceptShare(note.text, pendingFile?.text, draft.text) == null) return
        offerText(NoteFileResult.Loaded(note.title, note.text), fromShare = true)
    }
    /** An over-size share is refused with a message; nothing reaches the draft. */
    fun reportShareRejected(route: ShareRoute.TooLong) { publisher.publishLocal { it.copy(error = shareTooLongMessage(route)) } }
    private fun offerText(loaded: NoteFileResult.Loaded, fromShare: Boolean = false) {
        noteMessage = null
        when (filePlan(draft)) {
            FilePlan.Apply -> { draft = draft.withFile(loaded); flushDraft() }
            FilePlan.ConfirmReplace -> { pendingFile = loaded; pendingFromShare = fromShare }
        }
    }
    fun clearError() { publisher.publishLocal { it.copy(error = null, notice = null) } }
}
