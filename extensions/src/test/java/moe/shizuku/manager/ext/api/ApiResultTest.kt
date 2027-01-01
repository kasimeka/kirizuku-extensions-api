package moe.shizuku.manager.ext.api

import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.AccessDeniedException
import org.junit.Assert.assertEquals
import org.junit.Test

class ApiResultTest {
    private fun checkCode(expected: ApiErrorCode, failure: Exception) =
        assertEquals(ApiResult.error(expected, "why"), ApiResult.of { throw failure })

    @Test
    fun `an extension can tell a file it may not touch from one that is missing or broken`() {
        checkCode(ApiErrorCode.DENIED, AccessDeniedException(null, null, "why"))
        checkCode(ApiErrorCode.NOT_FOUND, FileNotFoundException("why"))
        checkCode(ApiErrorCode.FAILED, IOException("why"))
    }
}
