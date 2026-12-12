package my.fumui.sairitsu.data

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The app's one HTTP client configuration. HTTP/2 PINGs every [pingIntervalMs] drop a pooled connection whose path went
 * silent (a CDN connection left idle during a play): without them the next request on it waits out the whole read
 * timeout, 90 s for a level's resources.
 */
fun httpClientBuilder(pingIntervalMs: Long = 10_000): OkHttpClient.Builder =
    OkHttpClient.Builder().pingInterval(pingIntervalMs, TimeUnit.MILLISECONDS)
