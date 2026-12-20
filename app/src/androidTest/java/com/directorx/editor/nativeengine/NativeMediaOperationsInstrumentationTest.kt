package com.directorx.editor.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class NativeMediaOperationsInstrumentationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun streamCopyTrimRejectsInvalidRangeBeforeNativeExecution() = runBlocking {
        val output = File(context.cacheDir, "invalid-trim.mp4")
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                NativeMediaOperations(context).streamCopyTrim(
                    NativeMediaSource.FilePath("/missing/input.mp4"),
                    1000L,
                    1000L,
                    output,
                )
            }
        }
    }

    @Test fun failedNativeTrimDoesNotReplaceExistingOutput() = runBlocking {
        val output = File(context.cacheDir, "preserve-existing-trim.mp4")
        output.writeText("existing-valid-artifact")
        val before = output.readBytes()
        try {
            NativeMediaOperations(context).streamCopyTrim(
                NativeMediaSource.FilePath("/missing/directorx-source.mp4"),
                0L,
                1000L,
                output,
            )
        } catch (_: Exception) {
        }
        assertEquals(before.toList(), output.readBytes().toList())
        output.delete()
    }
}
