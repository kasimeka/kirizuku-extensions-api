package moe.shizuku.manager.ext.runtime

import java.util.concurrent.Executors
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel as cancelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ext.api.ApiContract
import moe.shizuku.manager.ext.api.ApiErrorCode
import moe.shizuku.manager.ext.api.ApiException
import moe.shizuku.manager.ext.api.ApiResult
import moe.shizuku.manager.ext.api.Followed
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.CoreFunctions
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.cap.ExtensionPermissions
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.ui.AppListEvent
import moe.shizuku.manager.ext.ui.BackStep
import moe.shizuku.manager.ext.ui.UiNodeParser
import moe.shizuku.manager.ext.ui.UiScreenNode
import moe.shizuku.manager.ext.ui.WindowCause
import moe.shizuku.manager.ext.ui.WindowRequest
import moe.shizuku.manager.ext.ui.backStep
import moe.shizuku.manager.ext.vm.LuaError
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaTlv
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.VmLimits
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

sealed interface UiScreenState {
    data object Loading : UiScreenState

    data class Ready(val screen: UiScreenNode) : UiScreenState

    data class Failed(val message: String) : UiScreenState
}

sealed interface UiPickerRequest {
    /** Tells one request from the next, since the same can be asked again. */
    val number: Int

    data class OpenDocument(val mimeTypes: List<String>, override val number: Int) : UiPickerRequest

    data class OpenMultipleDocuments(val mimeTypes: List<String>, override val number: Int) :
        UiPickerRequest

    data class CreateDocument(
        val mimeType: String,
        val suggestedName: String,
        override val number: Int,
    ) : UiPickerRequest
}

data class UiPermissionRequest(
    val extensionId: ExtensionId,
    val extensionName: String,
    val capability: Capability,
    val method: String,
    /** What is asked for: to act with the powers of ADB, or as root. */
    val level: PermissionLevel,
    /** Tells one request from the next, since the same can be asked again. */
    val number: Int,
)

/** A question on the screen, and the call that waits for its answer. */
private class Asked<Q, A>(val question: Q) {
    val answer = CompletableDeferred<A>()
}

sealed interface UiNavRequest {
    data class OpenAppDetail(val packageName: String, val userId: Int) : UiNavRequest

    data class OpenExtension(val extensionId: String) : UiNavRequest

    /** Back was pressed on a screen with nothing left to close. */
    data object Leave : UiNavRequest
}

/**
 * Owns one open extension screen's Lua VM on a dedicated single-thread dispatcher. Host calls
 * yielded by a spawned coroutine execute on `Dispatchers.IO` and resume cleanly on the VM thread.
 */
class ExtensionSession(
    private val manifest: ExtensionManifest,
    private val preludeSource: String,
    private val entrySource: String,
    private val moduleLoader: (String) -> String?,
    private val capabilities: CapabilityRegistry,
    private val limits: VmLimits = VmLimits.SCREEN_UI,
    private val pickerHandler: (suspend (UiPickerRequest) -> List<String>)? = null,
    private val permissions: ExtensionPermissions? = null,
    private val permissionHandler: (suspend (UiPermissionRequest) -> ExtensionGrant)? = null,
    private val logger: ExtensionLogger = ExtensionLogger.NOOP,
    /** How long an extension waits at most for a change, or for its screen to be shown. */
    private val waitMsMax: Long = WAIT_MS_MAX,
) : AutoCloseable {
    private val vmExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "kiri-lua-${manifest.id.value}").apply { isDaemon = true }
    }
    private val vmDispatcher = vmExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + vmDispatcher)
    private val callContext =
        CallContext(extensionId = manifest.id, granted = manifest.capabilities)

    private var vm: LuaVm? = null
    @Volatile private var closed = false

    val isClosed: Boolean
        get() = closed

    private val _state = MutableStateFlow<UiScreenState>(UiScreenState.Loading)
    val state: StateFlow<UiScreenState> = _state.asStateFlow()

    private val _pickerRequest = MutableStateFlow<UiPickerRequest?>(null)
    val pickerRequest: StateFlow<UiPickerRequest?> = _pickerRequest.asStateFlow()
    private var pickerAsked: Asked<UiPickerRequest, List<String>>? = null
    private var pickersAsked = 0
    /** Held until the picker is closed, also when the task that opened it is gone. */
    private val pickerTurn = Mutex()

    private val _permissionRequest = MutableStateFlow<UiPermissionRequest?>(null)
    val permissionRequest: StateFlow<UiPermissionRequest?> = _permissionRequest.asStateFlow()
    private var permissionAsked: Asked<UiPermissionRequest, ExtensionGrant>? = null
    private var permissionsAsked = 0
    /** The screen shows one prompt; calls made at once wait for their turn. */
    private val promptTurn = Mutex()

    private val _navRequest = MutableStateFlow<UiNavRequest?>(null)
    val navRequest: StateFlow<UiNavRequest?> = _navRequest.asStateFlow()

    private val isShown = MutableStateFlow(true)
    private val answeredNs = mutableMapOf<String, Long>()
    private var followsOpen = 0

    private val events = EventQueue()
    private val jobs = mutableMapOf<Int, Job>()
    /**
     * Seconds of the VM's time for what tasks do and have drawn; a touch is always answered at
     * once.
     */
    private val work = Allowance.ofWork()
    private val calls = Allowance(unitsMax = CALLS_MAX, unitsPerSecond = CALLS_PER_SECOND)
    private val hiddenCalls =
        Allowance(unitsMax = HIDDEN_CALLS_MAX, unitsPerSecond = HIDDEN_CALLS_PER_SECOND)
    private val hostDispatcher = Dispatchers.IO.limitedParallelism(HOST_CALLS_AT_ONCE_MAX)
    private var redraw: Job? = null
    private var wasSlowed = false

    /** While it is not, nothing that the extension follows wakes it, and nothing is drawn. */
    fun setShown(shown: Boolean) {
        isShown.value = shown
    }

    fun consumeNavRequest() {
        _navRequest.value = null
    }

    fun completePicker(uris: List<String>) {
        val asked =
            synchronized(this) {
                _pickerRequest.value = null
                pickerAsked.also { pickerAsked = null }
            }
        val _ = asked?.answer?.complete(uris)
    }

    /** Of a [request] that nobody waits for any more, the answer counts for nothing. */
    fun completePermission(request: UiPermissionRequest, grant: ExtensionGrant) {
        val _ = takePermission(request)?.answer?.complete(grant)
    }

    private fun takePermission(
        request: UiPermissionRequest
    ): Asked<UiPermissionRequest, ExtensionGrant>? =
        synchronized(this) {
            permissionAsked
                ?.takeIf { it.question == request }
                ?.also {
                    permissionAsked = null
                    _permissionRequest.value = null
                }
        }

    fun start() {
        scope.launch {
            runCatching {
                    val instance = LuaVm(limits)
                    vm = instance
                    LuaVmBoot.boot(instance, manifest, preludeSource, entrySource, handleHostCall)
                        ?.let { error ->
                            fail(error)
                            return@launch
                        }
                    val mounted = instance.call("kiri._mount", hostCall = handleHostCall)
                    if (mounted is LuaResult.Ok) {
                        logger.log(ExtensionLogEvent.LOADED, manifest.id.value)
                    }
                    handleStepResult(mounted)
                }
                .onFailure { err ->
                    logger.log(
                        ExtensionLogEvent.LOAD_FAILED,
                        manifest.id.value,
                        ExtensionLogContext(detail = err.message ?: err.javaClass.simpleName),
                    )
                    _state.value = UiScreenState.Failed(err.message ?: "failed to start extension")
                }
        }
    }

    fun dispatch(event: LuaValue) = dispatch(UiEvent(event, Cause.TOUCH))

    private fun dispatch(event: UiEvent) {
        if (closed) return
        when (synchronized(events) { events.add(event) }) {
            EventQueue.Added.SENDS -> {
                val _ = scope.launch { deliver() }
            }
            EventQueue.Added.WAITS -> Unit
            EventQueue.Added.REFUSED ->
                logger.log(
                    ExtensionLogEvent.SLOWED,
                    manifest.id.value,
                    ExtensionLogContext(detail = "more than ${EventQueue.SIZE_MAX} touches wait"),
                )
        }
    }

    /**
     * What the user did is answered at once. What the extension can cause by itself is work like
     * that of a task, or a list whose rows ask for others would keep the phone busy.
     */
    private suspend fun deliver() {
        if (!synchronized(events) { events.hasTouch }) rest("events of its own", work::wait)
        val instance = vm ?: return
        val taken = synchronized(events) { events.takeAll() }
        if (taken.isEmpty()) return
        val values = LuaValue.Array(taken.map { it.value })
        val step = { handleStepResult(instance.call("kiri._dispatch", values, handleHostCall)) }
        if (taken.any { it.cause == Cause.TOUCH }) {
            val _ = step()
        } else {
            drawing(step)
        }
    }

    /** One Back press, decided in turn after the events before it, so on the screen they led to. */
    fun dispatchBack() {
        if (closed) {
            _navRequest.value = UiNavRequest.Leave
            return
        }
        scope.launch {
            val step = (_state.value as? UiScreenState.Ready)?.screen?.backStep() ?: BackStep.Leave
            when (step) {
                is BackStep.Send -> {
                    val _ = synchronized(events) { events.add(UiEvent(step.event, Cause.TOUCH)) }
                    deliver()
                }
                BackStep.Stay -> Unit
                BackStep.Leave -> _navRequest.value = UiNavRequest.Leave
            }
        }
    }

    fun dispatchClick(id: String) {
        dispatch(LuaValue.map("type" to LuaValue.of("click"), "id" to LuaValue.of(id)))
    }

    fun dispatchChange(id: String, value: LuaValue) {
        dispatch(
            LuaValue.map("type" to LuaValue.of("change"), "id" to LuaValue.of(id), "value" to value)
        )
    }

    fun dispatchWindow(id: String, request: WindowRequest, cause: WindowCause) {
        val event =
            LuaValue.map(
                "type" to LuaValue.of("window"),
                "id" to LuaValue.of(id),
                "offset" to LuaValue.of(request.offset),
                "limit" to LuaValue.of(request.limit),
            )
        dispatch(
            when (cause) {
                WindowCause.SCROLL -> UiEvent(event, Cause.TOUCH)
                WindowCause.LAYOUT -> UiEvent(event, Cause.LAYOUT)
            }
        )
    }

    fun dispatchAppList(event: AppListEvent) = dispatch(event.lua())

    /** Whether the user picked the file at [uri], or this extension made it. */
    fun isPicked(uri: String): Boolean = uri in callContext.pickedUris

    fun dispatchResume() {
        dispatch(RESUME)
    }

    /**
     * After something changed that the extension did not do on this screen, such as what a hook of
     * its own saved, or the Shizuku service. Coming back to the screen says the same to one that is
     * not shown.
     */
    fun dispatchNews() {
        if (isShown.value) dispatch(UiEvent(RESUME, Cause.NEWS))
    }

    private val handleHostCall =
        LuaVmBoot.hostCall(
            callContext,
            capabilities,
            permissions,
            moduleLoader,
            permissionHint = " — call it inside kiri.spawn",
            isScreen = true,
        )

    /** Returns how many parts the screen that it put up has. */
    private fun handleStepResult(result: LuaResult<LuaValue>): Int {
        val drawn = UiNodeParser.Counter()
        when (result) {
            is LuaResult.Err -> fail(result.error)
            is LuaResult.Ok -> {
                val map = result.value.asMapOrNull().orEmpty()
                val viewValue = map["view"]
                if (viewValue != null && viewValue !is LuaValue.Nil) {
                    _state.value = UiScreenState.Ready(UiNodeParser.parseScreen(viewValue, drawn))
                }
                map["jobs"].asArrayOrNull().orEmpty().forEach(::launchJob)
                // Second, as a task can be cancelled in the very step that it asked something in.
                map["cancelled"].asArrayOrNull().orEmpty().forEach { id ->
                    id.asIntOrNull()?.let(jobs::remove)?.cancel()
                }
                if (map["dirty"].asBoolOrNull() == true) drawSoon()
            }
        }
        return drawn.count
    }

    /**
     * What tasks changed, together, once there is somebody to see it and the extension has rested.
     */
    private fun drawSoon() {
        if (redraw?.isActive == true) return
        redraw = scope.launch {
            isShown.first { it }
            rest("kiri.commit", work::wait)
            val instance = vm ?: return@launch
            redraw = null
            drawing { handleStepResult(instance.call("kiri._draw", hostCall = handleHostCall)) }
        }
    }

    private inline fun drawing(step: () -> Int) {
        var parts = 0
        timed(work) { parts = step() }
        work.take(now(), DRAWING_S + parts * DRAWING_PART_S)
    }

    /** Several can wait here, and the first to go on may leave nothing for the others. */
    private suspend fun rest(busyWith: String, waitAt: (Duration) -> Duration) {
        while (true) {
            val wait = waitAt(now())
            if (wait == Duration.ZERO) return
            if (!wasSlowed) {
                wasSlowed = true
                logger.log(
                    ExtensionLogEvent.SLOWED,
                    manifest.id.value,
                    ExtensionLogContext(detail = busyWith),
                )
            }
            val shown = isShown.value
            withTimeoutOrNull(wait) { isShown.first { it != shown } }
        }
    }

    private suspend fun takeCall(busyWith: String) {
        rest(busyWith) { now ->
            if (isShown.value) calls.wait(now) else maxOf(calls.wait(now), hiddenCalls.wait(now))
        }
        calls.take(now(), 1.0)
        if (!isShown.value) hiddenCalls.take(now(), 1.0)
    }

    private inline fun timed(allowance: Allowance, block: () -> Unit) {
        val startedAt = now()
        block()
        val endedAt = now()
        allowance.take(endedAt, (endedAt - startedAt) / 1.seconds)
    }

    private fun now(): Duration = System.nanoTime().nanoseconds

    private fun launchJob(rawJob: LuaValue) {
        val jobMap = rawJob.asMapOrNull() ?: return
        val jobId = jobMap["id"].asIntOrNull() ?: return
        val slice = jobMap["slice"].asStrOrNull() ?: return
        val method = jobMap["method"].asStrOrNull() ?: return
        val args = jobMap["args"] ?: LuaValue.Nil
        jobs[jobId] = scope.launch {
            takeCall("kiri.$method")
            val outcome =
                if (slice == CoreFunctions.SLICE && isPickerMethod(method)) {
                    runCatching { awaitPicker(method, args) }
                } else if (slice == CoreFunctions.SLICE && isNavMethod(method)) {
                    runCatching { dispatchNav(method, args) }
                } else if (slice == ApiContract.SLICE) {
                    runCatching { callApi(method, args, jobMap["follow"]) }
                } else {
                    runCatching {
                        withContext(hostDispatcher) {
                            capabilities.invokeCore(callContext, method, args)
                        }
                    }
                }
            ensureActive()
            rest("kiri.$method", work::wait)
            if (closed) return@launch
            val instance = vm ?: return@launch
            val _ = jobs.remove(jobId)
            val resumption = resumption(jobId, slice, method, outcome)
            timed(work) {
                val _ =
                    handleStepResult(
                        instance.callEncoded("kiri._resume", resumption, handleHostCall)
                    )
            }
        }
    }

    /** What goes back to the task, encoded here, as an answer can be more than Lua can be sent. */
    private fun resumption(
        jobId: Int,
        slice: String,
        method: String,
        outcome: Result<LuaValue>,
    ): ByteArray {
        fun encoded(isOk: Boolean, value: LuaValue): ByteArray =
            LuaTlv.encode(
                LuaValue.map(
                    "id" to LuaValue.of(jobId),
                    "ok" to LuaValue.Bool(isOk),
                    "value" to value,
                )
            )
        return outcome
            .mapCatching { encoded(isOk = true, it) }
            .getOrElse { error ->
                val detail = (error.message ?: error.javaClass.simpleName).take(ERROR_CHARS_MAX)
                logger.log(
                    ExtensionLogEvent.HOST_CALL_FAILED,
                    manifest.id.value,
                    ExtensionLogContext(detail = detail, slice = slice, method = method),
                )
                if (slice == ApiContract.SLICE && error is LuaTlv.CodecException) {
                    encoded(isOk = true, ApiResult.error(ApiErrorCode.TOO_LARGE, detail))
                } else {
                    encoded(isOk = false, LuaValue.of(detail))
                }
            }
    }

    private suspend fun callApi(path: String, args: LuaValue, follow: LuaValue?): LuaValue {
        val asked =
            try {
                withContext(hostDispatcher) { capabilities.prompts(callContext, path, args) }
            } catch (e: ApiException) {
                return ApiResult.error(e)
            }
        var level = serverLevel()
        for (capability in asked) {
            // The server can change between the answers, and the call is allowed what each of them is.
            level =
                minOf(
                    level,
                    allowedAt(capability, path)
                        ?: return ApiResult.error(
                            ApiErrorCode.DENIED,
                            "permission denied: ${capability.label}",
                        ),
                )
        }
        val allowed = level
        val invoke: suspend () -> LuaValue = {
            withContext(hostDispatcher) {
                // The call waited for its turn, and a server with more power may have come
                // meanwhile.
                if (asked.isNotEmpty() && serverLevel() > allowed) {
                    ApiResult.error(ApiErrorCode.DENIED, LuaVmBoot.ROOT_SINCE)
                } else {
                    capabilities.invokeApi(callContext.copy(level = allowed), path, args)
                }
            }
        }
        val followed = if (follow == null) null else capabilities.followed(callContext, path, args)
        return if (followed == null) invoke()
        else answerAfter(follow.asIntOrNull(), followed, path, invoke)
    }

    private fun serverLevel(): PermissionLevel =
        permissions?.serverLevel?.invoke() ?: PermissionLevel.ADB

    /**
     * What the user allows it for, by an earlier answer or by the one they give now; null when they
     * refuse.
     */
    private suspend fun allowedAt(capability: Capability, path: String): PermissionLevel? {
        val canAsk = permissions != null || permissionHandler != null
        return if (canAsk) grantedAt(capability) ?: requestGrant(capability, path)
        else serverLevel()
    }

    private fun grantedAt(capability: Capability): PermissionLevel? {
        val level = serverLevel()
        return level.takeIf { permissions?.check(manifest.id, capability, it) == true }
    }

    /**
     * The next answer to one that follows, who has seen the changes up to number [seen]: at once
     * for the first, then after a change, or after [WAIT_MS_MAX] without one.
     */
    private suspend fun answerAfter(
        seen: Int?,
        followed: Followed,
        path: String,
        invoke: suspend () -> LuaValue,
    ): LuaValue {
        if (seen != null) {
            if (followsOpen >= FOLLOWS_MAX) {
                return ApiResult.error(
                    ApiErrorCode.BUSY,
                    "$FOLLOWS_MAX things are followed already",
                )
            }
            followsOpen += 1
            try {
                when (followed) {
                    is Followed.Changing ->
                        withTimeoutOrNull(waitMsMax) { awaitNews(seen, followed, path) }
                    is Followed.Reading -> {
                        delay(followed.pace)
                        withTimeoutOrNull(waitMsMax) { isShown.first { it } }
                    }
                }
            } finally {
                followsOpen -= 1
            }
        }
        // Read before the state is, so that a change from here on counts as not seen.
        val (now, isOver) =
            when (followed) {
                is Followed.Changing -> followed.changes.count.value to followed.isOver()
                is Followed.Reading -> 0 to false
            }
        val answer = invoke()
        answeredNs[path] = System.nanoTime()
        val fields = answer.asMapOrNull().orEmpty()
        return if (isOver) answer else LuaValue.MapVal(fields + ("seen" to LuaValue.of(now)))
    }

    /**
     * Changes that come faster than [ANSWER_SPACING] are answered together, since each answer wakes
     * the extension; the end waits neither for that nor for the screen.
     */
    private suspend fun awaitNews(seen: Int, followed: Followed.Changing, path: String) {
        val changes = followed.changes.count
        changes.first { it != seen }
        val since = (System.nanoTime() - (answeredNs[path] ?: 0)).nanoseconds
        withTimeoutOrNull(ANSWER_SPACING - since) { changes.first { followed.isOver() } }
        changes.combine(isShown) { _, shown -> shown || followed.isOver() }.first { it }
    }

    private fun fail(error: LuaError) {
        val event =
            if (error is LuaError.BudgetExceeded) {
                ExtensionLogEvent.BUDGET_EXCEEDED
            } else {
                ExtensionLogEvent.RUNTIME_ERROR
            }
        logger.log(event, manifest.id.value, ExtensionLogContext(detail = error.message))
        _state.value = UiScreenState.Failed(error.message)
    }

    private fun isPickerMethod(method: String): Boolean =
        method == "pick_open_document" ||
            method == "pick_open_multiple" ||
            method == "pick_create_document"

    private fun isNavMethod(method: String): Boolean =
        method == "open_app_detail" || method == "open_extension"

    private fun dispatchNav(method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        when (method) {
            "open_app_detail" -> {
                val pkg = m["package_name"].asStrOrNull() ?: return LuaValue.Bool(false)
                val userId = m["user_id"].asIntOrNull() ?: 0
                _navRequest.value = UiNavRequest.OpenAppDetail(pkg, userId)
            }
            "open_extension" -> {
                val id = m["id"].asStrOrNull() ?: return LuaValue.Bool(false)
                _navRequest.value = UiNavRequest.OpenExtension(id)
            }
            else -> return LuaValue.Bool(false)
        }
        return LuaValue.Bool(true)
    }

    private suspend fun awaitPicker(method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        pickersAsked += 1
        val number = pickersAsked
        val req =
            when (method) {
                "pick_open_document" -> {
                    val mimes =
                        m["mime_types"].asArrayOrNull()?.mapNotNull { it.asStrOrNull() }.orEmpty()
                    UiPickerRequest.OpenDocument(mimes.ifEmpty { listOf("*/*") }, number)
                }
                "pick_open_multiple" -> {
                    val mimes =
                        m["mime_types"].asArrayOrNull()?.mapNotNull { it.asStrOrNull() }.orEmpty()
                    UiPickerRequest.OpenMultipleDocuments(mimes.ifEmpty { listOf("*/*") }, number)
                }
                else -> {
                    val mime =
                        m["mime_type"].asStrOrNull()?.takeIf { it.isNotBlank() }
                            ?: "application/octet-stream"
                    val name = m["suggested_name"].asStrOrNull().orEmpty()
                    UiPickerRequest.CreateDocument(mime, name, number)
                }
            }
        val uris = pickerHandler?.invoke(req) ?: pick(req)
        callContext.pickedUris.add(uris)
        return when (req) {
            is UiPickerRequest.OpenMultipleDocuments -> LuaValue.Array(uris.map(LuaValue::Str))
            is UiPickerRequest.OpenDocument,
            is UiPickerRequest.CreateDocument ->
                uris.firstOrNull()?.let(LuaValue::Str) ?: LuaValue.Nil
        }
    }

    /**
     * One picker at a time. It is another app's screen, which stays open when the task that asked
     * for it is cancelled, and what the user picks there must not go to the next one.
     */
    private suspend fun pick(request: UiPickerRequest): List<String> {
        pickerTurn.lock()
        return scope
            .async {
                try {
                    val asked = Asked<UiPickerRequest, List<String>>(request)
                    synchronized(this@ExtensionSession) {
                        pickerAsked = asked
                        _pickerRequest.value = request
                    }
                    asked.answer.await()
                } finally {
                    pickerTurn.unlock()
                }
            }
            .await()
    }

    /** Asks the user, unless a call before this one got a lasting grant; null when they refuse. */
    private suspend fun requestGrant(required: Capability, method: String): PermissionLevel? =
        promptTurn.withLock { grantedAt(required) ?: prompt(required, method) }

    private suspend fun prompt(required: Capability, method: String): PermissionLevel? {
        permissionsAsked += 1
        val level = serverLevel()
        val req =
            UiPermissionRequest(
                manifest.id,
                manifest.name,
                required,
                method,
                level,
                permissionsAsked,
            )
        logger.log(
            ExtensionLogEvent.PERMISSION_PROMPTED,
            manifest.id.value,
            ExtensionLogContext(slice = required.id, method = method),
        )
        val grant =
            if (permissionHandler != null) {
                permissionHandler.invoke(req)
            } else {
                val asked = Asked<UiPermissionRequest, ExtensionGrant>(req)
                synchronized(this) {
                    permissionAsked = asked
                    _permissionRequest.value = req
                }
                try {
                    asked.answer.await()
                } finally {
                    val _ = takePermission(req)
                }
            }
        permissions?.record(manifest.id, required, grant, level)
        // A yes to ADB must not reach a root server that came while the question was open.
        if (grant == ExtensionGrant.Denied || serverLevel() > level) {
            logger.log(
                ExtensionLogEvent.PERMISSION_DENIED,
                manifest.id.value,
                ExtensionLogContext(slice = required.id, method = method),
            )
            return null
        }
        logger.log(
            ExtensionLogEvent.PERMISSION_GRANTED,
            manifest.id.value,
            ExtensionLogContext(
                slice = required.id,
                method = method,
                detail = grant.javaClass.simpleName,
            ),
        )
        return level
    }

    override fun close() {
        if (closed) return
        closed = true
        synchronized(this) {
            pickerAsked?.answer?.cancel()
            pickerAsked = null
            permissionAsked?.answer?.cancel()
            permissionAsked = null
            _pickerRequest.value = null
            _permissionRequest.value = null
        }
        _navRequest.value = null
        scope.cancelScope()
        callContext.streams.close()
        logger.log(ExtensionLogEvent.UNLOADED, manifest.id.value)
        vmExecutor.execute {
            val _ = runCatching { vm?.close() }
            vm = null
            vmExecutor.shutdown()
        }
    }

    private companion object {
        val RESUME = LuaValue.map("type" to LuaValue.of("resume"))
        const val WAIT_MS_MAX = 5 * 60_000L
        /** An error can quote what the extension passed, which is as long as it likes. */
        const val ERROR_CHARS_MAX = 4_096
        const val FOLLOWS_MAX = 16
        val ANSWER_SPACING = 100.milliseconds
        /**
         * About what the app itself works to put a new screen up, which the extension causes as
         * well.
         */
        const val DRAWING_S = 0.02
        const val DRAWING_PART_S = 0.000_05
        /** So that one extension cannot take the threads that the whole app shares. */
        const val HOST_CALLS_AT_ONCE_MAX = 8
        const val CALLS_MAX = 256.0
        const val CALLS_PER_SECOND = 20.0
        /** Of a page that nobody sees, whose tasks go on in the background. */
        const val HIDDEN_CALLS_MAX = 64.0
        const val HIDDEN_CALLS_PER_SECOND = 2.0
    }
}
