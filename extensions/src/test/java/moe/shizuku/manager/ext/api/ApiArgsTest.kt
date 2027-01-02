package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ApiArgsTest {
    private fun args(vararg fields: Pair<String, LuaValue>): ApiArgs =
        requireNotNull(ApiArgs.parse(LuaValue.map(*fields)))

    private fun checkInvalid(read: () -> Any?) {
        val refusal =
            assertThrows(ApiException::class.java) {
                val _ = read()
            }
        assertEquals(ApiErrorCode.INVALID, refusal.code)
    }

    private fun checkPath(raw: String, expected: String?) =
        assertEquals(expected, AbsolutePath.parse(raw)?.value)

    @Test
    fun `a path is absolute and has one spelling`() {
        checkPath("/sdcard//Download/", "/sdcard/Download")
        checkPath("/", "/")
        checkPath("/sdcard/..hidden", "/sdcard/..hidden")
    }

    @Test
    fun `a path that leads somewhere else than it says is none`() {
        checkPath("sdcard/Download", null)
        checkPath("", null)
        checkPath("/sdcard/../data", null)
        checkPath("/sdcard/./a", null)
        checkPath("/sdcard/a\u0000b", null)
    }

    @Test
    fun `a path the system could not take is none`() {
        checkPath(
            "/" + "n".repeat(AbsolutePath.NAME_BYTES_MAX),
            "/" + "n".repeat(AbsolutePath.NAME_BYTES_MAX),
        )
        checkPath("/" + "n".repeat(AbsolutePath.NAME_BYTES_MAX + 1), null)
        checkPath("/abc".repeat(AbsolutePath.PATH_BYTES_MAX / 4 + 1), null)
    }

    @Test
    fun `a package name carries nothing for a shell`() {
        assertEquals("com.example.app_2", PackageName.parse("com.example.app_2")?.value)
        for (raw in listOf("", "a;reboot", "a b", "a$(id)", "a\nb", "a..b", ".a", "a'")) assertNull(
            raw,
            PackageName.parse(raw),
        )
    }

    @Test
    fun `settings come with the text each is to have`() {
        fun values(vararg fields: Pair<String, LuaValue>) =
            args("values" to LuaValue.map(*fields)).settingValues("values", 2).mapKeys {
                it.key.toString()
            }
        val text = LuaValue.of("1")
        assertEquals(mapOf("system/a" to "1"), values("system/a" to text))
        assertEquals("false takes it away", mapOf("system/a" to null), values("system/a" to false.lua()))
        checkInvalid { values("system/a" to true.lua()) }
        checkInvalid { values() }
        checkInvalid { values("system/a" to LuaValue.of(1)) }
        checkInvalid { values("a" to text) }
        checkInvalid { values("system/a" to LuaValue.of("a\u0000b")) }
        checkInvalid { values("system/a" to text, "system/b" to text, "system/c" to text) }
    }

    @Test
    fun `an error names who holds the thing`() {
        val answer = ApiResult.of { throw InUseException("Night", "taken") }
        assertEquals(
            record(
                "ok" to false.lua(),
                "error" to
                    record(
                        "code" to "in_use".lua(),
                        "message" to "taken".lua(),
                        "holder" to "Night".lua(),
                    ),
            ),
            answer,
        )
    }

    @Test
    fun `an argument that is missing, of another type or out of bounds is refused`() {
        val given = args("text" to "long".lua(), "count" to 5.lua(), "flag" to "yes".lua())
        checkInvalid { given.text("absent") }
        checkInvalid { given.text("count") }
        checkInvalid { given.text("text", lengthMax = 3) }
        checkInvalid { given.int("count", 0..4) }
        checkInvalid { given.flag("flag") }
        checkInvalid { given.choice("text", listOf("short", "wide")) { it } }
        assertEquals(5, given.int("count", 0..5))
    }

    @Test
    fun `an optional argument may be absent but not wrong`() {
        val given = args("count" to "five".lua())
        assertNull(given.intOrNull("absent", 0..5))
        checkInvalid { given.intOrNull("count", 0..5) }
    }

    @Test
    fun `a list of choices has at least one, only known ones, and each once`() {
        fun choices(vararg raw: String) =
            args("events" to raw.asList().lua { it.lua() }).choices("events", listOf("a", "b")) {
                it
            }
        checkInvalid { choices() }
        checkInvalid { choices("c") }
        checkInvalid { choices("a", "b", "a") }
        assertEquals(setOf("a", "b"), choices("b", "a"))
        assertEquals(setOf("a"), choices("a", "a"))
    }

    @Test
    fun `a list of paths has at least one, a bounded number, and only valid ones`() {
        fun paths(vararg raw: String) = args("paths" to raw.asList().lua { it.lua() })
        checkInvalid { paths().paths("paths") }
        checkInvalid { paths("/a", "/b", "/c").paths("paths", countMax = 2) }
        checkInvalid { paths("/a", "b").paths("paths") }
        assertEquals(listOf("/a", "/b"), paths("/a", "/b").paths("paths").map { it.value })
    }

    private fun checkPage(offset: Int, limit: Int, expected: List<Int>) {
        val page = (0 until 10).toList().pageOf(PageRequest(offset, limit)) { it.lua() }
        assertEquals(
            record(
                "items" to expected.lua { it.lua() },
                "offset" to offset.coerceAtMost(10).lua(),
                "total" to 10.lua(),
            ),
            page,
        )
    }

    @Test
    fun `pages follow each other and end`() {
        checkPage(offset = 0, limit = 4, expected = listOf(0, 1, 2, 3))
        checkPage(offset = 8, limit = 4, expected = listOf(8, 9))
        checkPage(offset = 10, limit = 4, expected = emptyList())
        checkPage(offset = Int.MAX_VALUE, limit = Int.MAX_VALUE, expected = emptyList())
    }

    @Test
    fun `no more rows than the most of a page can be asked for`() {
        assertEquals(PageRequest(0, 100), args().page(rowsMax = 100))
        checkInvalid { args("limit" to 101.lua()).page(rowsMax = 100) }
        checkInvalid { args("limit" to 0.lua()).page(rowsMax = 100) }
        checkInvalid { args("offset" to (-1).lua()).page(rowsMax = 100) }
    }
}
