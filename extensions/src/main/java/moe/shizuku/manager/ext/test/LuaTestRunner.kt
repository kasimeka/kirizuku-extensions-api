package moe.shizuku.manager.ext.test

import java.io.File
import moe.shizuku.manager.ext.api.ApiContract
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.ui.UiNodeParser
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.VmLimits
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

/**
 * Public Lua extension test runner backed by the real sandboxed [LuaVm], `_prelude.lua`,
 * `_test.lua`, and [UiNodeParser].
 */
object LuaTestRunner {
    private val DEFAULT_LIMITS =
        VmLimits(bytesMax = 16L * 1024L * 1024L, instructionsMax = 5_000_000L)

    data class TestCaseResult(val name: String, val ok: Boolean, val error: String?)

    data class SuiteResult(
        val extensionId: String,
        val passed: Int,
        val failed: Int,
        val cases: List<TestCaseResult>,
    ) {
        val allPassed: Boolean
            get() = failed == 0 && passed > 0

        fun formatFailureSummary(): String =
            cases.filter { !it.ok }.joinToString("\n") { "  FAIL ${it.name}: ${it.error}" }
    }

    fun loadBundledAsset(name: String): String {
        val path = "extensions/$name"
        val stream = LuaTestRunner::class.java.classLoader?.getResourceAsStream(path)
        if (stream != null) {
            return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        val candidates =
            listOf(
                File("src/main/assets/$path"),
                File("extensions/src/main/assets/$path"),
            )
        return candidates.firstOrNull { it.isFile }?.readText(Charsets.UTF_8)
            ?: error("Could not locate bundled asset $path")
    }

    fun discoverExtensions(rootDir: File): List<File> =
        rootDir
            .listFiles { f -> f.isDirectory && File(f, "manifest.lua").isFile }
            ?.sortedBy { it.name }
            .orEmpty()

    fun runDirectory(
        extensionDir: File,
        libDir: File? = null,
        preludeSource: String = loadBundledAsset("_prelude.lua"),
        testLibSource: String = loadBundledAsset("_test.lua"),
        limits: VmLimits = DEFAULT_LIMITS,
    ): SuiteResult {
        val extensionId = extensionDir.name
        val testFile = File(extensionDir, "test.lua")
        if (!testFile.isFile) {
            return SuiteResult(
                extensionId,
                0,
                1,
                listOf(TestCaseResult("load", false, "missing ${testFile.path}")),
            )
        }

        val manifest =
            when (
                val loaded =
                    ManifestLoader.load(File(extensionDir, "manifest.lua").readText(Charsets.UTF_8))
            ) {
                is ManifestResult.Ok -> loaded.manifest
                is ManifestResult.Err ->
                    return SuiteResult(
                        extensionId,
                        0,
                        1,
                        listOf(TestCaseResult("manifest", false, loaded.reason)),
                    )
            }

        return LuaVm(limits).use { vm ->
            when (val res = vm.loadChunk("_prelude", preludeSource)) {
                is LuaResult.Ok -> Unit
                is LuaResult.Err ->
                    return@use SuiteResult(
                        extensionId,
                        0,
                        1,
                        listOf(TestCaseResult("prelude", false, res.error.message)),
                    )
            }

            val setup = buildSetupScript(manifest)
            when (val res = vm.loadChunk("_test_setup", setup)) {
                is LuaResult.Ok -> Unit
                is LuaResult.Err ->
                    return@use SuiteResult(
                        extensionId,
                        0,
                        1,
                        listOf(TestCaseResult("setup", false, res.error.message)),
                    )
            }

            val modules = linkedMapOf<String, String>()
            modules["kiri_test"] = testLibSource
            if (libDir != null && libDir.isDirectory) {
                libDir
                    .walkTopDown()
                    .filter { it.isFile && it.extension == "lua" }
                    .forEach { file ->
                        val mod =
                            "lib." +
                                file
                                    .relativeTo(libDir)
                                    .path
                                    .removeSuffix(".lua")
                                    .replace(File.separatorChar, '.')
                        modules[mod] = file.readText(Charsets.UTF_8)
                    }
            }
            extensionDir
                .walkTopDown()
                .filter {
                    it.isFile &&
                        it.extension == "lua" &&
                        it.name != "test.lua" &&
                        !it.name.endsWith("_test.lua")
                }
                .forEach { file ->
                    val mod =
                        file
                            .relativeTo(extensionDir)
                            .path
                            .removeSuffix(".lua")
                            .replace(File.separatorChar, '.')
                    modules[mod] = file.readText(Charsets.UTF_8)
                }

            for ((modName, source) in modules) {
                val wrapped =
                    "local _M = function()\n$source\nend\n__kiri_register(${luaQuote(modName)}, _M)\n"
                when (val res = vm.loadChunk(modName, wrapped)) {
                    is LuaResult.Ok -> Unit
                    is LuaResult.Err ->
                        return@use SuiteResult(
                            extensionId,
                            0,
                            1,
                            listOf(TestCaseResult("load:$modName", false, res.error.message)),
                        )
                }
            }

            val runnerSrc =
                """
                function __kiri_run_suite()
                  local kiri_test = require("kiri_test")
                  local suite = (function()
                ${testFile.readText(Charsets.UTF_8)}
                  end)()
                  return kiri_test.run(suite)
                end
                """
                    .trimIndent()
            when (val res = vm.loadChunk("$extensionId/test.lua", runnerSrc)) {
                is LuaResult.Ok -> Unit
                is LuaResult.Err ->
                    return@use SuiteResult(
                        extensionId,
                        0,
                        1,
                        listOf(TestCaseResult("compile:test.lua", false, res.error.message)),
                    )
            }

            val exec =
                vm.call("__kiri_run_suite") { slice, method, args ->
                    if (slice == "core") {
                        when (method) {
                            "languages" -> LuaValue.Array(listOf(LuaValue.of("en")))
                            "shizuku_status" ->
                                LuaValue.map(
                                    "running" to LuaValue.Bool(true),
                                    "uid" to LuaValue.of(2000),
                                )
                            "time_text" -> LuaValue.of("12:00")
                            else -> LuaValue.Nil
                        }
                    } else {
                        LuaValue.Nil
                    }
                }
            val result =
                when (exec) {
                    is LuaResult.Ok -> exec.value
                    is LuaResult.Err ->
                        return@use SuiteResult(
                            extensionId,
                            0,
                            1,
                            listOf(TestCaseResult("run:test.lua", false, exec.error.message)),
                        )
                }

            val map = result.asMapOrNull().orEmpty()
            val passed = map["passed"].asIntOrNull() ?: 0
            val failed = map["failed"].asIntOrNull() ?: 0
            val cases =
                map["results"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                    val em = entry.asMapOrNull() ?: return@mapNotNull null
                    TestCaseResult(
                        name = em["name"].asStrOrNull().orEmpty(),
                        ok = em["ok"].asBoolOrNull() == true,
                        error = em["error"].asStrOrNull(),
                    )
                }
            SuiteResult(extensionId, passed, failed, cases)
        }
    }

    /** Validates a Lua UI screen value using the real [UiNodeParser.parseScreen] parser. */
    fun validateScreen(screenValue: LuaValue): Result<Unit> =
        runCatching { UiNodeParser.parseScreen(screenValue) }.map {}

    private fun buildSetupScript(manifest: ExtensionManifest): String = buildString {
        appendLine(ApiContract.luaInstall())
        appendLine("__kiri_undeclared = {")
        ApiContract.methods.values
            .filterNot { it.isOpenTo(manifest.capabilities) }
            .forEach { appendLine("  [${luaQuote(it.path)}] = ${luaQuote(it.capability.id)},") }
        appendLine("}")
        appendLine("__kiri_instant = {")
        ApiContract.methods.values
            .filter { it.isInstant }
            .forEach { appendLine("  [${luaQuote(it.path)}] = true,") }
        appendLine("}")
        appendLine("__kiri_modules = {}")
        appendLine("__kiri_loaded = {}")
        appendLine("function __kiri_register(name, fn) __kiri_modules[name] = fn end")
        appendLine("function require(name)")
        appendLine("  if __kiri_loaded[name] ~= nil then return __kiri_loaded[name] end")
        appendLine("  local fn = __kiri_modules[name]")
        appendLine("  if not fn then error('module not found: ' .. tostring(name), 2) end")
        appendLine("  local v = fn()")
        appendLine("  if v == nil then v = true end")
        appendLine("  __kiri_loaded[name] = v")
        appendLine("  return v")
        appendLine("end")
    }

    private fun luaQuote(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
