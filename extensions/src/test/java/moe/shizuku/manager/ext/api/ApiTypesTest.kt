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
    private val needs = Regex("--- Needs `([\\w.]+)`(?: or `([\\w.]+)`)?(, and asks the user)?\\.")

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
                needs.find(block)?.destructured?.let { (capability, alternative, asks) ->
                    Triple(capability, alternative, asks.isNotEmpty())
                }
            }
        val real =
            ApiContract.methods.mapValues { (_, it) ->
                Triple(
                    it.capability.id,
                    it.alternative?.id.orEmpty(),
                    it.gate == ApiMethod.Gate.PROMPTED,
                )
            }
        assertEquals(real, said)
    }
}
