package world.yemyat.slicepilot.cloud

import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UploadProgressTest {
    @Test
    fun progressBodyWritesWholeFileAndReportsMonotonicProgressEndingAtTotal() {
        val tmp = File.createTempFile("upload", ".gcode")
        try {
            val bytes = ByteArray(1_000_003) { (it % 251).toByte() }
            tmp.writeBytes(bytes)
            val reports = mutableListOf<Long>()
            val body = ProgressFileRequestBody(tmp, "application/octet-stream".toMediaType()) { reports += it }

            val sink = Buffer()
            body.writeTo(sink)

            assertTrue(sink.readByteArray().contentEquals(bytes))
            assertEquals(bytes.size.toLong(), body.contentLength())
            assertTrue("expected intermediate progress, got $reports", reports.size > 2)
            assertEquals(reports.sorted(), reports)
            assertEquals(bytes.size.toLong(), reports.last())
            // At most one report per percent plus the final one.
            assertTrue(reports.size <= 102)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun cc1UploadTriesConfiguredPortThenSdcpPort() {
        assertEquals(listOf(80, 3030), LanPrintManager.cc1UploadPorts(80))
        assertEquals(listOf(80, 3030), LanPrintManager.cc1UploadPorts(0))
        assertEquals(listOf(3030), LanPrintManager.cc1UploadPorts(3030))
        assertEquals(listOf(8080, 3030), LanPrintManager.cc1UploadPorts(8080))
    }
}
