package world.yemyat.slicepilot.cloud

import okhttp3.OkHttpClient

/**
 * Shared base [OkHttpClient] so LAN monitors, uploads, and one-shot SDCP probes reuse a single
 * connection pool and dispatcher thread pool instead of spawning per-call pools.
 * Callers customize timeouts/ping intervals via `SharedHttpClient.base.newBuilder()...build()`.
 */
internal object SharedHttpClient {
    val base: OkHttpClient by lazy { OkHttpClient() }
}
