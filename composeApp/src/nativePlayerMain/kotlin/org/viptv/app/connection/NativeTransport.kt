package org.viptv.app.connection

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.RequestBody
import okio.BufferedSink

actual fun platformClient() = HttpClient(OkHttp) {
    configureTransport()
    engine {
        addInterceptor { chain ->
            val request = chain.request()
            if (request.method != "POST") return@addInterceptor chain.proceed(request)
            val path = request.url.encodedPath
            val body = request.body
            if (body == null || path != AddLineupGapsPath && path != UndoLineupGapsPath) chain.proceed(request)
            else chain.proceed(request.newBuilder().post(object : RequestBody() {
                override fun isOneShot() = true
                override fun contentLength() = body.contentLength()
                override fun contentType() = body.contentType()
                override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
            }).build())
        }
    }
}

actual fun browserOrigin(): String? = null
