package world.yemyat.slicepilot.cloud

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/**
 * Serializes all Agora native engine create/destroy calls (`RtcEngine` and `RtmClient`)
 * onto a single background worker thread.
 *
 * Both Agora RTC (`libagora-rtc-sdk.so`) and Agora RTM (`libagora-rtm-sdk.so`) share
 * `libaosl.so` (`aosl_mpq_loop`). Running `RtcEngine.create()`/`destroy()` concurrently
 * with `RtmClient.create()`/`release()`, or calling blocking `RtcEngine.destroy()` on the
 * Main thread / from an Agora callback thread, races on shared AOSL MPQ state and triggers
 * native `SIGSEGV` crashes inside `libaosl.so` / `libagora-rtc-sdk.so`.
 *
 * A single FIFO daemon executor guarantees:
 *  - teardown always completes before a subsequent init starts;
 *  - RTC and RTM native lifecycle transitions never overlap;
 *  - blocking native teardown never stalls the Android Main thread.
 */
object AgoraLifecycle {
    private val executor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "agora-lifecycle").apply { isDaemon = true }
        }

    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    fun post(block: () -> Unit) {
        executor.execute {
            try {
                block()
            } catch (_: Throwable) {
            }
        }
    }
}
