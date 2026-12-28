package moe.shizuku.manager.ext.vm

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaBoundaryTest {
    private fun loadPrelude(vm: LuaVm) {
        val prelude = File("src/main/assets/extensions/_prelude.lua").readText()
        assertTrue(vm.loadChunk("=_prelude.lua", prelude) is LuaResult.Ok)
    }

    private fun runScript(script: String): LuaResult<LuaValue> {
        LuaVm(VmLimits(bytesMax = 4L * 1024 * 1024, instructionsMax = 500_000L)).use { vm ->
            loadPrelude(vm)
            val loaded = vm.loadChunk("=test.lua", script)
            if (loaded is LuaResult.Err) return loaded
            return vm.call("__kiri_test_entry")
        }
    }

    @Test
    fun `enum is closed and immutable`() {
        val ok =
            runScript(
                """
                local Mode = kiri.enum("Mode", { "read", "write" })
                function __kiri_test_entry()
                  assert(Mode.read == "read")
                  assert(Mode.is("write"))
                  assert(not Mode.is("delete"))
                  return kiri.match_enum(Mode, Mode.read, {
                    read = function() return "r" end,
                    write = function() return "w" end,
                  })
                end
                """
            )
        assertEquals(LuaResult.Ok(LuaValue.Str("r")), ok)

        val badMember =
            runScript(
                """
                local Mode = kiri.enum("Mode", { "read", "write" })
                function __kiri_test_entry() return Mode.delete end
                """
            )
        assertTrue(badMember is LuaResult.Err)

        val missingArm =
            runScript(
                """
                local Mode = kiri.enum("Mode", { "read", "write" })
                function __kiri_test_entry()
                  return kiri.match_enum(Mode, Mode.read, { read = function() return "r" end })
                end
                """
            )
        assertTrue(missingArm is LuaResult.Err)
    }

    @Test
    fun `union enforces required fields and exhaustive match`() {
        val ok =
            runScript(
                """
                local State = kiri.union("State", {
                  Loading = {},
                  Ready = { "count" },
                  Failed = { "message" },
                })
                function __kiri_test_entry()
                  local s = State.Ready({ count = 3 })
                  return kiri.match(s, {
                    Loading = function() return 0 end,
                    Ready = function(v) return v.count end,
                    Failed = function() return -1 end,
                  })
                end
                """
            )
        assertEquals(LuaResult.Ok(LuaValue.IntVal(3)), ok)

        val missingField =
            runScript(
                """
                local State = kiri.union("State", { Ready = { "count" } })
                function __kiri_test_entry() return State.Ready({}) end
                """
            )
        assertTrue(missingField is LuaResult.Err)

        val nonExhaustive =
            runScript(
                """
                local State = kiri.union("State", { Loading = {}, Ready = { "count" } })
                function __kiri_test_entry()
                  return kiri.match(State.Loading(), { Loading = function() return 1 end })
                end
                """
            )
        assertTrue(nonExhaustive is LuaResult.Err)

        val unknownArm =
            runScript(
                """
                local State = kiri.union("State", { Loading = {} })
                function __kiri_test_entry()
                  return kiri.match(State.Loading(), {
                    Loading = function() return 1 end,
                    Bogus = function() return 2 end,
                  })
                end
                """
            )
        assertTrue(unknownArm is LuaResult.Err)
    }

    @Test
    fun `machine enforces state membership on transitions`() {
        val ok =
            runScript(
                """
                local S = kiri.union("Counter", { Idle = {}, Running = { "n" } })
                local ext = kiri.machine({
                  states = S,
                  initial = function() return S.Idle() end,
                  transition = function(st, ev)
                    return kiri.match(st, {
                      Idle = function() return ev.type == "click" and S.Running({ n = 1 }) or st end,
                      Running = function(v) return S.Running({ n = v.n + 1 }) end,
                    })
                  end,
                  view = function(st) return kiri.ui.empty({ text = st.tag }) end,
                })
                kiri._register(ext)
                function __kiri_test_entry()
                  kiri._mount()
                  local r = kiri._dispatch({ { type = "click", id = "go" } })
                  return r.view.text
                end
                """
            )
        assertEquals(LuaResult.Ok(LuaValue.Str("Running")), ok)

        val invalidTransition =
            runScript(
                """
                local S = kiri.union("Counter", { Idle = {} })
                local ext = kiri.machine({
                  states = S,
                  initial = function() return S.Idle() end,
                  transition = function() return { tag = "Fake" } end,
                  view = function() return kiri.ui.empty({ text = "x" }) end,
                })
                kiri._register(ext)
                function __kiri_test_entry()
                  kiri._mount()
                  return kiri._dispatch({ { type = "click", id = "go" } })
                end
                """
            )
        assertTrue(invalidTransition is LuaResult.Err)
    }

    @Test
    fun `ui constructors enforce ids enums and correlated surface fields`() {
        val missingId =
            runScript(
                """
                function __kiri_test_entry()
                  return kiri.ui.button({ label = "Save" })
                end
                """
            )
        assertTrue(missingId is LuaResult.Err)

        val badTone =
            runScript(
                """
                function __kiri_test_entry()
                  return kiri.ui.progress({ tone = "rainbow" })
                end
                """
            )
        assertTrue(badTone is LuaResult.Err)

        val badStyle =
            runScript(
                """
                function __kiri_test_entry()
                  return kiri.ui.text({ text = "hi", style = "comic_sans" })
                end
                """
            )
        assertTrue(badStyle is LuaResult.Err)

        val badSurface =
            runScript(
                """
                function __kiri_test_entry()
                  return kiri.ui.surface({ value = "a", child = kiri.ui.empty({ text = "" }) })
                end
                """
            )
        assertTrue(badSurface is LuaResult.Err)

        val badSelectedSurface =
            runScript(
                """
                function __kiri_test_entry()
                  return kiri.ui.surface({ id = "s", selected = true, child = kiri.ui.empty({ text = "" }) })
                end
                """
            )
        assertTrue(badSelectedSurface is LuaResult.Err)
    }
}
