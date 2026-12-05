package world.yemyat.slicepilot.cloud

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import okhttp3.OkHttpClient
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedHttpClientTest {
    @Test
    fun lanMonitorsShareConnectionPoolAndDispatcher() {
        val cc1 = LanPrintMonitorCC1()
        val moonraker = LanPrintMonitorMoonraker()

        val cc1Http = readPrivateField<OkHttpClient>(cc1, "http")
        val moonrakerHttp = readPrivateField<OkHttpClient>(moonraker, "http")

        assertSame(SharedHttpClient.base.connectionPool, cc1Http.connectionPool)
        assertSame(SharedHttpClient.base.dispatcher, cc1Http.dispatcher)
        assertSame(SharedHttpClient.base.connectionPool, moonrakerHttp.connectionPool)
        assertSame(SharedHttpClient.base.dispatcher, moonrakerHttp.dispatcher)
    }

    @Test
    fun lanPrintMonitorUsesSupervisorScope() {
        val monitor = LanPrintMonitor()
        val scope = readPrivateField<CoroutineScope>(monitor, "scope")
        val job = scope.coroutineContext[Job]
        assertTrue("LanPrintMonitor scope should be active", scope.isActive)
        assertTrue(
            "LanPrintMonitor scope should use SupervisorJob (found ${job?.javaClass?.name})",
            job?.javaClass?.name?.contains("Supervisor", ignoreCase = true) == true,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> readPrivateField(target: Any, name: String): T {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target) as T
    }
}
