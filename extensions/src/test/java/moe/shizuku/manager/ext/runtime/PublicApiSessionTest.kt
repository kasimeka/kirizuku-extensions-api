package moe.shizuku.manager.ext.runtime

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.ext.FakeSharedPreferences
import moe.shizuku.manager.ext.api.ApiErrorCode
import moe.shizuku.manager.ext.api.ApiNamespace
import moe.shizuku.manager.ext.api.ApiNeeds
import moe.shizuku.manager.ext.api.Changes
import moe.shizuku.manager.ext.api.Followed
import moe.shizuku.manager.ext.api.apiNamespace
import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.refuse
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.cap.ExtensionPermissions
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The public API through the real Lua VM, prelude, session and registry, with a namespace of a few
 * functions.
 */
class PublicApiSessionTest {
    private val asked = CopyOnWriteArrayList<Capability>()
    private val called = CopyOnWriteArrayList<String>()

    private val files: ApiNamespace =
        apiNamespace("files") {
            onNeeding("read_text", { setOf(Capability.FILES_READ) }) {
                called += "read_text"
                pickedUri("path").lua()
            }
            on("status") {
                called += "status"
                LuaValue.Nil
            }
            onChecked("set_system_writable", { refuse(ApiErrorCode.UNAVAILABLE, "no root") }) {
                called += "set_system_writable"
                LuaValue.Nil
            }
            onNeeding("mkdir", { setOf(Capability.FILES_WRITE) }) {
                called += "mkdir"
                LuaValue.Nil
            }
        }

    /** Frozen under the permission that the first letter of the package name stands for. */
    private val apps: ApiNamespace =
        apiNamespace("apps") {
            val needed: ApiNeeds = {
                args
                    .texts("apps", 4)
                    .map {
                        if (it.startsWith("k")) Capability.APPS_MANAGE_KIRIZUKU
                        else Capability.APPS_MANAGE
                    }
                    .toSet()
            }
            onNeeding("set_frozen", needed) {
                called += "set_frozen"
                LuaValue.Nil
            }
            onNeeding("uninstall", needed) {
                called += "uninstall"
                LuaValue.Nil
            }
        }

    private fun manifest(capabilities: Set<Capability>) =
        ExtensionManifest(
            id = requireNotNull(ExtensionId.parse("public_api")),
            name = "Public API",
            version = "1.0.0",
            description = "",
            icon = ExtensionManifest.DEFAULT_ICON,
            minSdk = 24,
            entry = ExtensionManifest.DEFAULT_ENTRY,
            capabilities = capabilities,
            hooks = ExtensionHooks(),
        )

    /** What [body] returned, shown by an extension that ran it in a coroutine of its own. */
    private fun run(
        body: String,
        capabilities: Set<Capability> = setOf(Capability.FILES_READ, Capability.FILES_WRITE),
        grant: ExtensionGrant = ExtensionGrant.Once,
        permissions: ExtensionPermissions? = null,
    ): String {
        val entry =
            """
            local function body()
              $body
            end
            return {
              init = function()
                kiri.spawn(function()
                  local ok, answer = pcall(body)
                  kiri.commit({ answer = tostring(answer) })
                end)
                return { answer = "" }
              end,
              view = function(state)
                return kiri.ui.screen({ top_bar = kiri.ui.top_bar({ title = "t" }), body = kiri.ui.text({ text = state.answer }) })
              end,
            }
            """
                .trimIndent()
        val session =
            ExtensionSession(
                manifest = manifest(capabilities),
                preludeSource = File("src/main/assets/extensions/_prelude.lua").readText(),
                entrySource = entry,
                moduleLoader = { null },
                capabilities = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(files, apps)),
                pickerHandler = { listOf("content://picked") },
                permissionHandler = {
                    asked += it.capability
                    grant
                },
                permissions = permissions,
            )
        return session.use {
            it.start()
            runBlocking {
                    withTimeout(ANSWER_MS_MAX) {
                        it.state.first { state -> answerIn(state).isNotEmpty() }
                    }
                }
                .let(::answerIn)
        }
    }

    private fun answerIn(state: UiScreenState): String =
        when (state) {
            is UiScreenState.Ready -> (state.screen.body as UiNode.TextBlock).text
            is UiScreenState.Failed -> error(state.message)
            UiScreenState.Loading -> ""
        }

    @Test
    fun `a function that needs only the declaration does not ask`() {
        assertEquals("true", run("""return kiri.files.status().ok"""))
        assertEquals(listOf("status"), called)
        assertEquals(emptyList<Capability>(), asked)
    }

    @Test
    fun `nobody is asked for what cannot work now`() {
        val body = """return kiri.files.set_system_writable({ writable = true }).error.code"""
        assertEquals("unavailable", run(body, setOf(Capability.FILES_ROOT)))
        assertEquals(emptyList<Capability>(), asked)
        assertEquals(emptyList<String>(), called)
    }

    @Test
    fun `reading a file asks the user first`() {
        val body = """return kiri.files.read_text({ path = "/a" }).error.code"""
        assertEquals("denied", run(body, grant = ExtensionGrant.Denied))
        assertEquals(listOf(Capability.FILES_READ), asked)
        assertEquals(emptyList<String>(), called)
    }

    @Test
    fun `a document that nobody picked stays closed`() {
        assertEquals(
            "denied",
            run("""return kiri.files.read_text({ path = "content://other" }).error.code"""),
        )
        assertEquals(listOf("read_text"), called)
    }

    @Test
    fun `a document is open to the extension the user picked it for`() {
        assertEquals(
            "content://picked",
            run("""return kiri.files.read_text({ path = kiri.pick_open_document() }).value"""),
        )
    }

    @Test
    fun `a function that prompts runs once the user agrees`() {
        assertEquals("true", run("""return kiri.files.mkdir({ path = "/a" }).ok"""))
        assertEquals(listOf(Capability.FILES_WRITE), asked)
        assertEquals(listOf("mkdir"), called)
    }

    @Test
    fun `what the user refuses is an answer and never reaches the host`() {
        assertEquals(
            "denied",
            run(
                """return kiri.files.mkdir({ path = "/a" }).error.code""",
                grant = ExtensionGrant.Denied,
            ),
        )
        assertEquals(emptyList<String>(), called)
    }

    @Test
    fun `a capability that is not declared is an error without a prompt`() {
        val answer =
            run(
                """return kiri.files.mkdir({ path = "/a" })""",
                capabilities = setOf(Capability.FILES_READ),
            )
        assertTrue(answer, "needs 'files.write'" in answer)
        assertEquals(emptyList<Capability>(), asked)
        assertEquals(emptyList<String>(), called)
    }

    private val bothKinds = setOf(Capability.APPS_MANAGE, Capability.APPS_MANAGE_KIRIZUKU)

    @Test
    fun `a call asks for the permission that its app needs and for no other`() {
        val body = """return kiri.apps.set_frozen({ apps = { "k" } }).ok"""
        assertEquals("true", run(body, capabilities = bothKinds))
        assertEquals(listOf(Capability.APPS_MANAGE_KIRIZUKU), asked)
        assertEquals(listOf("set_frozen"), called)
    }

    @Test
    fun `a call with both kinds of apps asks for both permissions`() {
        val body = """return kiri.apps.set_frozen({ apps = { "a", "k" } }).ok"""
        assertEquals("true", run(body, capabilities = bothKinds))
        assertEquals(bothKinds, asked.toSet())
    }

    @Test
    fun `a call with both kinds of apps does nothing when only one of them is declared`() {
        for (declared in bothKinds) {
            val body =
                """
                local a = kiri.apps.set_frozen({ apps = { "a", "k" } })
                local b = kiri.apps.uninstall({ apps = { "a", "k" } })
                return a.error.code .. " " .. b.error.code .. " " .. b.error.message
                """
            val answer = run(body, capabilities = setOf(declared))
            val missing = (bothKinds - declared).single()
            assertTrue(answer, answer.startsWith("denied denied") && "'${missing.id}'" in answer)
            assertTrue(answer, "'${declared.id}'" !in answer)
        }
        assertEquals(emptyList<Capability>(), asked)
        assertEquals(emptyList<String>(), called)
    }

    @Test
    fun `a yes to ADB does not reach a root server that comes before the call's turn`() {
        val levels = ArrayDeque(listOf(PermissionLevel.ADB, PermissionLevel.ADB))
        val permissions =
            ExtensionPermissions(
                FakeSharedPreferences(),
                { levels.removeFirstOrNull() ?: PermissionLevel.ROOT },
            ) {
                0
            }
        val id = manifest(emptySet()).id
        permissions.record(
            id,
            Capability.APPS_MANAGE,
            ExtensionGrant.Permanent,
            PermissionLevel.ADB,
        )

        val body = """return kiri.apps.set_frozen({ apps = { "a" } }).error.code"""
        val answer = run(body, setOf(Capability.APPS_MANAGE), permissions = permissions)
        assertEquals("denied", answer)
        assertEquals(emptyList<String>(), called)
    }

    @Test
    fun `a yes to ADB does not reach root that was there before the question and is back after it`() {
        val levels = ArrayDeque(listOf(PermissionLevel.ROOT, PermissionLevel.ADB))
        val permissions =
            ExtensionPermissions(
                FakeSharedPreferences(),
                { levels.removeFirstOrNull() ?: PermissionLevel.ROOT },
            ) {
                0
            }
        permissions.record(
            manifest(emptySet()).id,
            Capability.APPS_MANAGE,
            ExtensionGrant.Permanent,
            PermissionLevel.ADB,
        )

        val body = """return kiri.apps.set_frozen({ apps = { "a" } }).error.code"""
        val answer = run(body, setOf(Capability.APPS_MANAGE), permissions = permissions)
        assertEquals("denied", answer)
        assertEquals(emptyList<String>(), called)
    }

    @Test
    fun `a call that shows its own review does not ask before it`() {
        val body = """return kiri.apps.uninstall({ apps = { "a" } }).ok"""
        assertEquals("true", run(body, capabilities = setOf(Capability.APPS_MANAGE)))
        assertEquals(emptyList<Capability>(), asked)
    }

    @Test
    fun `a hook that runs without a screen cannot use what is not declared`() {
        val entry =
            """
            return {
              switch_is_on = function()
                local ok, answer = pcall(kiri.files.mkdir, { path = "/a" })
                return tostring(answer)
              end,
            }
            """
                .trimIndent()
        val answer =
            ExtensionHeadlessRunner(
                    preludeSource = File("src/main/assets/extensions/_prelude.lua").readText(),
                    capabilities = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(files)),
                )
                .callHook(manifest(setOf(Capability.FILES_READ)), entry, "switch_is_on")
        assertTrue(answer.toString(), "needs 'files.write'" in answer.toString())
        assertEquals(emptyList<String>(), called)
    }

    @Test
    fun `each call that a hook makes to the app is counted, and its own modules are not`() {
        val calls = AtomicInteger()
        val entry =
            """
            local words = require("words")
            return {
              switch_is_on = function()
                for _ = 1, words.times do kiri.read_uri("x") end
              end,
            }
            """
                .trimIndent()
        val _ =
            ExtensionHeadlessRunner(
                    preludeSource = File("src/main/assets/extensions/_prelude.lua").readText(),
                    capabilities = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }),
                )
                .callHook(
                    manifest(emptySet()),
                    entry,
                    "switch_is_on",
                    moduleLoader = { "return { times = 3 }" },
                    onHostCall = { calls.incrementAndGet() },
                )
        assertEquals(3, calls.get())
    }

    private companion object {
        const val ANSWER_MS_MAX = 10_000L
    }

    /**
     * A job that a test drives by hand, and an extension that writes down each state it hears of.
     */
    private class FollowedJob {
        private val changes = Changes()
        @Volatile private var state = "0"
        val asked = AtomicInteger()

        fun become(next: String) {
            state = next
            changes.mark()
        }

        val files =
            apiNamespace("files") {
                onFollowed("job", { Followed.Changing(changes) { state == "over" } }) {
                    asked.incrementAndGet()
                    state.lua()
                }
            }
    }

    private fun follow(
        job: FollowedJob,
        waitMsMax: Long = ANSWER_MS_MAX,
        work: suspend (ExtensionSession) -> Unit,
    ) {
        val entry =
            """
            return {
              init = function()
                kiri.spawn(function()
                  local heard = ""
                  for result in kiri.follow(kiri.files.job, { job = 1 }) do
                    heard = heard .. " " .. result.value
                    kiri.commit({ heard = heard })
                  end
                  kiri.commit({ heard = heard .. " end" })
                end)
                return { heard = "" }
              end,
              view = function(state)
                return kiri.ui.screen({ top_bar = kiri.ui.top_bar({ title = "t" }), body = kiri.ui.text({ text = state.heard }) })
              end,
            }
            """
                .trimIndent()
        ExtensionSession(
                manifest = manifest(setOf(Capability.FILES_WRITE)),
                preludeSource = File("src/main/assets/extensions/_prelude.lua").readText(),
                entrySource = entry,
                moduleLoader = { null },
                capabilities = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(job.files)),
                waitMsMax = waitMsMax,
            )
            .use {
                it.start()
                runBlocking { withTimeout(ANSWER_MS_MAX) { work(it) } }
            }
    }

    private suspend fun ExtensionSession.awaitHeard(text: String) = state.first {
        answerIn(it) == text
    }

    @Test
    fun `one that follows hears of each change, and of the end once`() {
        val job = FollowedJob()
        follow(job) { session ->
            val _ = session.awaitHeard(" 0")
            job.become("1")
            val _ = session.awaitHeard(" 0 1")
            job.become("over")
            val _ = session.awaitHeard(" 0 1 over end")
        }
        assertEquals(3, job.asked.get())
    }

    @Test
    fun `a screen that is not shown hears nothing before the end`() {
        val job = FollowedJob()
        follow(job) { session ->
            val _ = session.awaitHeard(" 0")
            session.setShown(false)
            repeat(50) { job.become("$it") }
            job.become("over")
            while (job.asked.get() < 2) delay(1)
            session.setShown(true)
            val _ = session.awaitHeard(" 0 over end")
        }
        assertEquals(2, job.asked.get())
    }

    @Test
    fun `a screen that is shown again hears where things stand`() {
        val job = FollowedJob()
        follow(job) { session ->
            val _ = session.awaitHeard(" 0")
            session.setShown(false)
            job.become("1")
            job.become("2")
            session.setShown(true)
            val _ = session.awaitHeard(" 0 2")
        }
        assertEquals(2, job.asked.get())
    }

    @Test
    fun `what init starts finds the state that init returns`() {
        val entry =
            """
            return {
              init = function()
                kiri.spawn(function()
                  local state = kiri.state()
                  state.heard = "found " .. state.heard
                  kiri.commit(state)
                end)
                return { heard = "state" }
              end,
              view = function(state)
                return kiri.ui.screen({ top_bar = kiri.ui.top_bar({ title = "t" }), body = kiri.ui.text({ text = state.heard }) })
              end,
            }
            """
                .trimIndent()
        ExtensionSession(
                manifest = manifest(emptySet()),
                preludeSource = File("src/main/assets/extensions/_prelude.lua").readText(),
                entrySource = entry,
                moduleLoader = { null },
                capabilities = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, emptyList()),
            )
            .use {
                it.start()
                runBlocking {
                    withTimeout(ANSWER_MS_MAX) {
                        val _ = it.awaitHeard("found state")
                    }
                }
            }
    }

    @Test
    fun `a wait without a change ends with where things stand`() {
        val job = FollowedJob()
        follow(job, waitMsMax = 20) { session ->
            session.setShown(false)
            while (job.asked.get() < 3) delay(1)
        }
    }

    @Test
    fun `a reading is taken again at the pace of the host, while it is on screen`() {
        val taken = AtomicInteger()
        val thermal =
            apiNamespace("thermal") {
                onFollowed("telemetry", { Followed.Reading(pace = 20.milliseconds) }) {
                    taken.incrementAndGet().lua()
                }
            }
        val entry =
            """
            return {
              init = function()
                kiri.spawn(function()
                  for result in kiri.follow(kiri.thermal.telemetry) do kiri.commit({ value = result.value }) end
                end)
                return {}
              end,
              view = function(state)
                return kiri.ui.screen({ top_bar = kiri.ui.top_bar({ title = "t" }), body = kiri.ui.text({ text = tostring(state.value) }) })
              end,
            }
            """
                .trimIndent()
        ExtensionSession(
                manifest = manifest(setOf(Capability.POWER_THERMAL)),
                preludeSource = File("src/main/assets/extensions/_prelude.lua").readText(),
                entrySource = entry,
                moduleLoader = { null },
                capabilities = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(thermal)),
            )
            .use { session ->
                session.start()
                runBlocking {
                    withTimeout(ANSWER_MS_MAX) {
                        val _ = session.state.first { (answerIn(it).toIntOrNull() ?: 0) >= 3 }
                    }
                }
            }
    }

    @Test
    fun `only what can be followed is, and only where it can wait`() {
        val refused = run("""kiri.files.status(); return kiri.follow(kiri.files.status)""")
        assertTrue(refused, "can be followed" in refused)
    }
}
