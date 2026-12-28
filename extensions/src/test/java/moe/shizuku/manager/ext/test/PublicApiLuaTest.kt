package moe.shizuku.manager.ext.test

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The Lua half of the public API and of the test library, seen from an extension's own tests. */
class PublicApiLuaTest {
    @get:Rule val folder = TemporaryFolder()

    private fun runCase(body: String): LuaTestRunner.TestCaseResult {
        val dir = folder.newFolder()
        File(dir, "manifest.lua")
            .writeText(
                """
                return { id = "demo", name = "Demo", version = "1.0.0", api = 6, min_sdk = 24, entry = "init.lua",
                  capabilities = { "files.read" } }
                """
            )
        File(dir, "init.lua").writeText("return {}")
        File(dir, "test.lua").writeText("return { case = function(t)\n$body\nend }")
        return LuaTestRunner.runDirectory(extensionDir = dir).cases.single()
    }

    private fun checkPasses(body: String) {
        val case = runCase(body)
        assertTrue(case.error.orEmpty(), case.ok)
    }

    private fun checkFails(body: String, reason: String) {
        val error = runCase(body).error.orEmpty()
        assertTrue("expected '$reason' in: $error", reason in error)
    }

    @Test
    fun `a value or the fallback comes out of a result`() =
        checkPasses(
            """
            t.with_host(function(_, name) return name == "status" and { access = "shell" } or t.fail("not_found") end, function()
              t.eq(kiri.value(kiri.files.status()).access, "shell")
              t.eq(kiri.value(kiri.files.stat({ path = "/a" }), "none"), "none")
              t.eq(kiri.files.stat({ path = "/a" }).error.code, "not_found")
            end)
            """
        )

    @Test
    fun `collect asks page after page until it has them all`() =
        checkPasses(
            """
            local offsets = {}
            local function pages(_, _, args)
              offsets[#offsets + 1] = args.offset
              local left = math.min(2, 5 - args.offset)
              local items = {}
              for i = 1, left do items[i] = args.offset + i end
              return { items = items, offset = args.offset, total = 5 }
            end
            t.with_host(pages, function()
              t.deep_eq(kiri.collect(kiri.files.names, { path = "/a" }), { ok = true, value = { 1, 2, 3, 4, 5 } })
              t.deep_eq(offsets, { 0, 2, 4 })
            end)
            """
        )

    @Test
    fun `collect ends with the error of a page, and when a list shrinks meanwhile`() =
        checkPasses(
            """
            t.with_host(function() return t.fail("unavailable") end, function()
              t.eq(kiri.collect(kiri.files.names, { path = "/a" }).error.code, "unavailable")
            end)
            t.with_host(function() return { items = {}, offset = 0, total = 9 } end, function()
              t.deep_eq(kiri.collect(kiri.files.names, { path = "/a" }).value, {})
            end)
            """
        )

    @Test
    fun `a value outside its enum is an error where it was written`() =
        checkFails(
            """kiri.files.list({ path = "/a", sort = "colour" })""",
            "'sort' must be one of name, modified",
        )

    @Test
    fun `an undeclared capability fails in a test as it would on the phone`() =
        checkFails(
            """t.with_host(nil, function() kiri.files.mkdir({ path = "/a" }) end)""",
            "kiri.files.mkdir needs 'files.write'",
        )

    private val texts =
        """
        local s = kiri.strings("en", {
          en = { hello = "Hello {1}, {2}", bye = "Bye", files = { one = "{1} file", other = "{1} files" } },
          ar = { hello = "{2} {1}", files = { few = "{1} few", other = "{1} other" } },
        })
        """

    @Test
    fun `a text comes in the user's first language that has it, and in the fallback otherwise`() =
        checkPasses(
            """
            $texts
            t.with_host(function(_, name) return name == "languages" and { "fr", "ar", "en" } or nil end, function()
              t.eq(s("hello", "a", 2), "2 a")
              t.eq(s("bye"), "Bye")
            end)
            t.with_host(function(_, name) return name == "languages" and { "fr" } or nil end, function()
              t.eq(s("hello", "{2}", "100%"), "Hello {2}, 100%")
            end)
            """
        )

    @Test
    fun `a count picks the plural form of the language the text is in`() =
        checkPasses(
            """
            $texts
            local asked = {}
            local function host(_, name, args)
              if name == "languages" then return { "ar" } end
              if name == "plural_form" then
                asked[#asked + 1] = args.language
                return args.count == 3 and "few" or "many"
              end
            end
            t.with_host(host, function()
              t.eq(s("files", 3), "3 few")
              t.eq(s("files", 11), "11 other")
              t.deep_eq(asked, { "ar", "ar" })
            end)
            t.with_host(nil, function()
              t.eq(s("files", 1), "1 file")
              t.eq(s("files", 0), "0 files")
            end)
            """
        )

    @Test
    fun `a text that is not there, or a plural without its count, is an error`() {
        checkFails("""$texts s("helo")""", "there is no text 'helo'")
        checkFails("""$texts s("files")""", "takes a count first")
        checkFails("""kiri.strings("en", { ar = {} })""", "its fallback language, 'en'")
    }

    @Test
    fun `nothing reaches the host around the public functions`() =
        checkPasses("t.eq(kiri.call, nil) t.eq(kiri.await, nil)")

    @Test
    fun `the sample extension passes its own tests`() {
        val result = LuaTestRunner.runDirectory(extensionDir = File("../samples/folder_notes"))
        assertTrue(result.formatFailureSummary(), result.allPassed)
        assertEquals(4, result.passed)
    }
}
