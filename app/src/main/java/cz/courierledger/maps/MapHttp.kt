package cz.courierledger.maps

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume

/** Release a slow socket as soon as its tile leaves the viewport or a route changes. */
internal suspend fun <T: Any> Call.readForMap(decode: (Response) -> T?): T? =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resume(null)
            }
            override fun onResponse(call: Call, response: Response) {
                val value = try {
                    response.use { if (continuation.isActive && it.isSuccessful) decode(it) else null }
                } catch (_: IOException) { null }
                  catch (_: IllegalArgumentException) { null }
                continuation.resume(value)
            }
        })
    }
