package moe.shizuku.manager.ext.api

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The types an extension author reads are written by hand, so they are held against the contract
 * here.
 */
class ApiTypesTest {
    private val function = Regex("(?m)^function (\\w+)\\.(\\w+)\\(")
    private val needs =
        Regex("--- Needs (`[\\w.]+`(?:(?:, | or | and maybe )`[\\w.]+`)*)(, and asks the user)?\\.")
    private val named = Regex("`([\\w.]+)`")

    private fun typed(): Map<String, String> {
        val types = File("../types/kiri.lua").readText()
        return types
            .split("\n\n")
            .mapNotNull { block ->
                function.find(block)?.let { "${it.groupValues[1]}.${it.groupValues[2]}" to block }
            }
            .filterNot { (path, _) -> path.substringBefore('.') in setOf("kiri", "ui") }
            .toMap()
    }

    @Test
    fun `the types have every public function and no other`() {
        assertEquals(ApiContract.methods.keys, typed().keys)
    }

    @Test
    fun `the types say what each function needs`() {
        val said =
            typed().mapValues { (_, block) ->
                needs.find(block)?.destructured?.let { (capabilities, asks) ->
                    named.findAll(capabilities).map { it.groupValues[1] }.toList() to
                        asks.isNotEmpty()
                }
            }
        val real =
            ApiContract.methods.mapValues { (_, it) ->
                (listOf(it.capability) + it.alternatives).map { needed -> needed.id } to
                    (it.gate == ApiMethod.Gate.PROMPTED)
            }
        assertEquals(real, said)
    }
}
