package moe.shizuku.manager.ext.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaVmTest {

    @Test
    fun `loads chunk and calls function with TLV args`() {
        LuaVm(VmLimits.HEADLESS).use { vm ->
            val loaded = vm.loadChunk("math.lua", "function sum(a) return a.x + a.y end")
            assertTrue("expected Ok, got $loaded", loaded is LuaResult.Ok)
            val result =
                vm.call("sum", LuaValue.map("x" to LuaValue.of(12), "y" to LuaValue.of(30)))
            assertEquals(LuaResult.Ok(LuaValue.of(42)), result)
        }
    }

    @Test
    fun `rejects binary lua bytecode`() {
        LuaVm(VmLimits.MANIFEST).use { vm ->
            val loaded = vm.loadChunk("evil.lua", "\u001bLuaT\u0000")
            assertTrue(
                "expected BytecodeForbidden, got $loaded",
                loaded is LuaResult.Err && loaded.error is LuaError.BytecodeForbidden,
            )
        }
    }

    @Test
    fun `enforces memory limit`() {
        LuaVm(VmLimits(bytesMax = 128L * 1024L, instructionsMax = 500_000L)).use { vm ->
            val loaded =
                vm.loadChunk(
                    "oom.lua",
                    "function blow() local t = {} for i = 1, 100000 do t[i] = string.rep('x', 1024) end end",
                )
            assertTrue(loaded is LuaResult.Ok)
            val result = vm.call("blow")
            assertTrue(
                "expected MemoryLimit, got $result",
                result is LuaResult.Err && result.error is LuaError.MemoryLimit,
            )
        }
    }

    @Test
    fun `enforces instruction budget`() {
        LuaVm(VmLimits(bytesMax = 1024L * 1024L, instructionsMax = 20_000L)).use { vm ->
            val loaded = vm.loadChunk("spin.lua", "function spin() while true do end end")
            assertTrue(loaded is LuaResult.Ok)
            val result = vm.call("spin")
            assertTrue(
                "expected BudgetExceeded, got $result",
                result is LuaResult.Err && result.error is LuaError.BudgetExceeded,
            )
        }
    }

    private fun isStopped(source: String, limits: VmLimits = VmLimits.SCREEN_UI) {
        LuaVm(limits).use { vm ->
            assertEquals(
                LuaResult.Ok(Unit),
                vm.loadChunk("work.lua", "function work()\n$source\nend"),
            )
            val result = vm.call("work")
            assertTrue(
                "expected BudgetExceeded, got $result",
                result is LuaResult.Err && result.error is LuaError.BudgetExceeded,
            )
        }
    }

    @Test(timeout = STOPPED_MS_MAX)
    fun `work that catches the end of its budget is stopped all the same`() {
        isStopped("while true do pcall(function() while true do end end) end")
        isStopped(
            "while true do coroutine.resume(coroutine.create(function() while true do end end)) end"
        )
        isStopped(
            "coroutine.wrap(function() while true do pcall(function() while true do end end) end end)()"
        )
        isStopped(
            """
            coroutine.wrap(function()
              local x <close> = setmetatable({}, { __close = function() while true do end end })
              while true do end
            end)()
            """
        )
    }

    @Test(timeout = STOPPED_MS_MAX)
    fun `a pattern that would match for hours is stopped`() {
        isStopped("return string.find(string.rep('a', 200), string.rep('.-', 20) .. 'b')")
        isStopped("return string.find(string.rep('(', 200000), '%b()')")
        isStopped(
            "local a = string.rep('a', 1000000); return string.find(a, a:sub(1, 500000) .. 'b', 1, true)"
        )
    }

    @Test(timeout = STOPPED_MS_MAX)
    fun `large texts made again and again are stopped`() {
        isStopped("for _ = 1, 100000 do string.rep('x', 4000000) end")
    }

    @Test(timeout = STOPPED_MS_MAX)
    fun `loops inside the library's functions are stopped`() {
        listOf(
                "table.move({}, 1, 1 << 60, 2)",
                "table.concat(setmetatable({}, { __index = function() return '' end }), '', 1, 1 << 60)",
                "while true do string.rep('', 1 << 60) end",
                "local t = table.move({ 1 }, 1, 100000, 1) t[100000] = 1 while true do table.insert(t, 1, 1) table.remove(t, 1) end",
                "local t = {} for i = 1, 100000 do t[i] = i end while true do table.sort(t) end",
                "local t = {} for i = 1, 100000 do t[i] = i end while true do select('#', table.unpack(t)) end",
                "local s = string.rep('a', 1000000) while true do string.find(s, 'ab', 1, true) end",
                "local s = string.rep('a', 1000000) while true do utf8.len(s) end",
                "local s = string.rep('a', 1000000) while true do utf8.offset(s, 1000000) end",
                "local s = string.rep('a', 100000) while true do select('#', s:byte(1, -1)) end",
                "local s = string.rep('a', 100000) while true do select('#', utf8.codepoint(s, 1, -1)) end",
            )
            .forEach { isStopped(it) }
    }

    @Test(timeout = STOPPED_MS_MAX)
    fun `what runs when a value is thrown away is not the extension's to say`() {
        LuaVm(VmLimits.SCREEN_UI).use { vm ->
            val source =
                "function work() return pcall(setmetatable, {}, { __gc = function() while true do end end }) end"
            assertEquals(LuaResult.Ok(Unit), vm.loadChunk("work.lua", source))
            assertEquals(LuaResult.Ok(LuaValue.Bool(false)), vm.call("work"))
        }
    }

    @Test
    fun `calls to the host without end are stopped`() {
        var calls = 0
        LuaVm(VmLimits.SCREEN_UI).use { vm ->
            val _ =
                vm.loadChunk(
                    "work.lua",
                    "function work() while true do kiri._host_call('a', 'b') end end",
                )
            val result =
                vm.call("work") { _, _, _ ->
                    calls += 1
                    LuaValue.Nil
                }
            assertTrue(
                "expected BudgetExceeded, got $result",
                result is LuaResult.Err && result.error is LuaError.BudgetExceeded,
            )
        }
        assertTrue("$calls calls", calls in 1_000..10_000)
    }

    @Test
    fun `ordinary work on long lists is not`() {
        LuaVm(VmLimits.SCREEN_UI).use { vm ->
            val source =
                """
                function work()
                  local t = {}
                  for i = 1, 20000 do t[i] = (i * 7919) % 20011 end
                  table.sort(t)
                  table.move(t, 1, 20000, 2)
                  table.insert(t, 1, 0)
                  return #table.concat(t, ",") > 0 and utf8.len(string.rep("a", 100000)) == 100000
                end
                """
            assertEquals(LuaResult.Ok(Unit), vm.loadChunk("work.lua", source))
            assertEquals(LuaResult.Ok(LuaValue.Bool(true)), vm.call("work"))
        }
    }

    @Test
    fun `a budget is whole again at the next call`() {
        LuaVm(VmLimits.SCREEN_UI).use { vm ->
            val _ =
                vm.loadChunk(
                    "next.lua",
                    "function spin() while true do end end function add() return 1 + 1 end",
                )
            val _ = vm.call("spin")
            assertEquals(LuaResult.Ok(LuaValue.of(2)), vm.call("add"))
        }
    }

    @Test
    fun `strips unsafe globals`() {
        LuaVm(VmLimits.HEADLESS).use { vm ->
            val loaded =
                vm.loadChunk(
                    "sandbox.lua",
                    """
                    function check()
                        return {
                            os = os == nil,
                            io = io == nil,
                            debug = debug == nil,
                            package = package == nil,
                            load = load == nil,
                            dofile = dofile == nil,
                            loadfile = loadfile == nil,
                            collectgarbage = collectgarbage == nil,
                        }
                    end
                    """
                        .trimIndent(),
                )
            assertTrue(loaded is LuaResult.Ok)
            val result = vm.call("check") as LuaResult.Ok
            val map = result.value.asMapOrNull()!!
            map.forEach { (name, value) ->
                assertEquals("$name should be nil", LuaValue.Bool(true), value)
            }
        }
    }

    @Test
    fun `dispatches host callbacks and propagates errors`() {
        LuaVm(VmLimits.HEADLESS).use { vm ->
            val loaded =
                vm.loadChunk(
                    "cb.lua",
                    """
                    function echo(arg)
                        return kiri._host_call("echo", "ping", arg)
                    end
                    function boom()
                        return kiri._host_call("secret", "read", nil)
                    end
                    """
                        .trimIndent(),
                )
            assertTrue(loaded is LuaResult.Ok)

            val ok =
                vm.call("echo", LuaValue.of("hi")) { slice, method, args ->
                    assertEquals("echo", slice)
                    assertEquals("ping", method)
                    LuaValue.Str("got:${args.asStrOrNull()}")
                }
            assertEquals(LuaResult.Ok(LuaValue.Str("got:hi")), ok)

            val err =
                vm.call("boom") { slice, _, _ ->
                    throw SecurityException("capability $slice denied")
                }
            assertTrue(
                "expected RuntimeError, got $err",
                err is LuaResult.Err && err.error.message.contains("denied"),
            )
        }
    }

    /** `fill()` leaves less room than the smallest text takes, and all that it made is kept. */
    private val filling =
        """
        kept = {}
        for i = 1, 4000 do kept[i] = false end
        local used = 0
        local function keep(size)
          kept[used + 1] = string.rep("x", size) .. used
          used = used + 1
        end
        local function keep_least()
          kept[used + 1] = "" .. used
          used = used + 1
        end
        function fill()
          local size = 65536
          while size > 0 do
            if not pcall(keep, size) then size = size // 2 end
          end
          while pcall(keep_least) do end
        end
        """
            .trimIndent()

    @Test
    fun `a function looked for in a full memory is an error, not the end of the process`() {
        LuaVm(VmLimits(bytesMax = 1024L * 1024L, instructionsMax = 100_000_000L)).use { vm ->
            assertEquals(LuaResult.Ok(Unit), vm.loadChunk("full.lua", filling))
            assertEquals(LuaResult.Ok(LuaValue.Nil), vm.call("fill"))
            val result = vm.call("never_defined")
            assertTrue(
                "expected MemoryLimit, got $result",
                result is LuaResult.Err && result.error is LuaError.MemoryLimit,
            )
        }
    }

    @Test
    fun `an error says what was thrown, a number too`() {
        LuaVm(VmLimits.HEADLESS).use { vm ->
            val _ = vm.loadChunk("throw.lua", "function throw(what) error(what, 0) end")
            fun thrown(what: LuaValue): LuaResult<LuaValue> = vm.call("throw", what)
            fun error(text: String) = LuaResult.Err(LuaError.RuntimeError(text))
            assertEquals(error("broken"), thrown(LuaValue.of("broken")))
            assertEquals(error("3.25"), thrown(LuaValue.of(3.25)))
            assertEquals(error("runtime error"), thrown(LuaValue.map("a" to LuaValue.of(1))))
            assertEquals(error("function not found"), vm.call("not.there"))
            assertEquals(error("target is not a function"), vm.call("not_there", LuaValue.of(1)))
        }
    }

    /**
     * More than the heap holds at once, so it is only read to the end when each answer is let go.
     */
    @Test
    fun `the answers of the app are free again before the call to Lua ends`() {
        val answer = LuaValue.Bytes(ByteArray(1024 * 1024))
        val answersMax = Runtime.getRuntime().maxMemory() / answer.value.size
        val limits = VmLimits(bytesMax = 8L * 1024L * 1024L, instructionsMax = Long.MAX_VALUE)
        LuaVm(limits).use { vm ->
            val _ =
                vm.loadChunk(
                    "read.lua",
                    "function read(times) for _ = 1, times do kiri._host_call('prefs', 'get') end return times end",
                )
            val times = LuaValue.of(answersMax + 100)
            assertEquals(LuaResult.Ok(times), vm.call("read", times) { _, _, _ -> answer })
        }
    }

    @Test
    fun `an argument that cannot be sent to Lua fails the call and throws nothing`() {
        LuaVm(VmLimits.SCREEN_UI).use { vm ->
            val _ = vm.loadChunk("size.lua", "function size(arg) return type(arg) end")
            val result = vm.call("size", LuaValue.of("x".repeat(LuaTlv.BYTES_MAX + 1)))
            assertTrue(
                "expected CodecError, got $result",
                result is LuaResult.Err && result.error is LuaError.CodecError,
            )
        }
    }

    @Test
    fun `an argument past the memory cap fails the call and leaves the VM usable`() {
        LuaVm(VmLimits(bytesMax = 256L * 1024L, instructionsMax = 50_000L)).use { vm ->
            assertTrue(
                vm.loadChunk("size.lua", "function size(arg) return type(arg) end") is LuaResult.Ok
            )
            val rows =
                LuaValue.Array(List(20_000) { LuaValue.map("name" to LuaValue.of("file-$it")) })
            val result = vm.call("size", rows)
            assertTrue(
                "expected MemoryLimit, got $result",
                result is LuaResult.Err && result.error is LuaError.MemoryLimit,
            )
            assertEquals(
                LuaResult.Ok(LuaValue.Str("string")),
                vm.call("size", LuaValue.of("small")),
            )
        }
    }

    private companion object {
        const val STOPPED_MS_MAX = 20_000L
    }
}
