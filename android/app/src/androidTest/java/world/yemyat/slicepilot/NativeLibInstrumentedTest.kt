package world.yemyat.slicepilot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies the JNI bridge (`libslice_core.so`, [NativeLib.PreviewCallback], bundled profiles)
 * on a real Android runtime — catching R8/JNI signature mismatches that JVM tests cannot run.
 */
@RunWith(AndroidJUnit4::class)
class NativeLibInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun loadsNativeEngineAndParsesBundledDemoStlWithPreviewCallback() {
        assertTrue("NativeLib.init(context) must load libslice_core.so", NativeLib.init(context))
        assertTrue("NativeLib.isLoaded must be true after init", NativeLib.isLoaded)

        val version = NativeLib.nativeGetVersion()
        assertTrue("nativeGetVersion() should be non-blank", version.isNotBlank())

        val printers = NativeLib.nativeGetPrinters()
        assertTrue("Bundled Elegoo profiles should yield at least one printer", printers.isNotBlank())

        val cubeFile = File(context.cacheDir, "instrumented_test_cube.stl")
        try {
            context.assets.open("demo/test_cube.stl").use { input ->
                cubeFile.outputStream().use { output -> input.copyTo(output) }
            }
            val progressCalls = AtomicInteger(0)
            val mesh =
                NativeLib.parsePreviewMesh(
                    path = cubeFile.absolutePath,
                    targetTris = 5000,
                    onProgress = { progressCalls.incrementAndGet() },
                )
            assertNotNull("parsePreviewMesh should decode demo/test_cube.stl", mesh)
            assertTrue("Decoded mesh must have vertices", mesh!!.positions.isNotEmpty())
            assertTrue("Decoded mesh must have triangle indices", mesh.indices.isNotEmpty())
            assertTrue("Decoded mesh coordinates must be finite", mesh.positions.all { it.isFinite() })
            assertTrue("PreviewCallback.onProgress must fire via JNI", progressCalls.get() > 0)
        } finally {
            cubeFile.delete()
        }
    }
}
