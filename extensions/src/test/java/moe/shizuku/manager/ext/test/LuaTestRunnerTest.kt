package moe.shizuku.manager.ext.test

import java.io.File
import java.nio.file.Files
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaTestRunnerTest {
    @Test
    fun `runs passing and failing lua tests with key-path deep_eq diff and unknown functions`() {
        val dir = Files.createTempDirectory("kiri-lua-test").toFile()
        try {
            File(dir, "manifest.lua")
                .writeText(
                    "return { id = 'demo', name = 'Demo', version = '1.0.0', api = 3, min_sdk = 24, entry = 'init.lua', capabilities = { 'prefs' } }"
                )
            File(dir, "init.lua")
                .writeText("return { value = function() return { a = 1, b = { c = 2 } } end }")
            File(dir, "test.lua")
                .writeText(
                    """
                    local ext = require("init")
                    return {
                      ["passes eq and a known function"] = function(t)
                        t.with_host(function(slice, method)
                          if slice == "prefs" and method == "get" then return "ok" end
                          return nil
                        end, function()
                          t.eq(kiri.value(kiri.prefs.get({ key = "k" })), "ok")
                        end)
                      end,
                      ["deep_eq reports mismatching key path"] = function(t)
                        t.deep_eq(ext.value(), { a = 1, b = { c = 99 } })
                      end,
                      ["rejects an unknown function"] = function(t)
                        t.with_host(function() return nil end, function()
                          kiri.prefs.put_string({ key = "k", value = "v" })
                        end)
                      end,
                    }
                    """
                        .trimIndent()
                )

            val result = LuaTestRunner.runDirectory(extensionDir = dir)
            assertEquals(1, result.passed)
            assertEquals(2, result.failed)
            assertFalse(result.allPassed)
            val summary = result.formatFailureSummary()
            assertTrue("expected key path diff in:\n$summary", summary.contains("$.b.c"))
            assertTrue("expected the function in:\n$summary", summary.contains("put_string"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `validateScreen checks Lua UI AST via UiNodeParser`() {
        val valid =
            LuaValue.map(
                "top_bar" to LuaValue.map("title" to LuaValue.of("Demo")),
                "body" to
                    LuaValue.map(
                        "type" to LuaValue.of("empty"),
                        "title" to LuaValue.of("Nothing here"),
                    ),
            )
        assertTrue(LuaTestRunner.validateScreen(valid).isSuccess)
    }
}
