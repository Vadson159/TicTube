package com.tictube

import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

/**
 * High-efficiency [Downloader] implementation for NewPipeExtractor backed by [HttpURLConnection].
 *
 * Optimizations for Wear OS:
 * - Requests & transparently decompresses GZIP / Deflate payloads (~5-7x smaller HTML/JSON transfers)
 * - Injects YouTube consent cookies (`SOCS=CAI`) to prevent EU consent-wall redirects
 * - Bounded Wear OS timeouts so stalled Bluetooth/Wi-Fi sockets fail fast instead of hanging UI
 * - Guaranteed socket cleanup in `finally`
 */
class DownloaderImpl private constructor() : Downloader() {

    companion object {
        private val INSTANCE = DownloaderImpl()
        fun getInstance(): DownloaderImpl = INSTANCE

        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
        private const val CONSENT_COOKIES = "SOCS=CAI; CONSENT=YES+cb.20210328-17-p0.en+FX+999"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 20_000
    }

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val connection = (URL(request.url()).openConnection() as HttpURLConnection).apply {
            requestMethod = request.httpMethod()
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept-Encoding", "gzip, deflate")
        }

        try {
            var hasCookieHeader = false
            var hasUserAgent = false
            for ((headerName, headerValues) in request.headers()) {
                when {
                    headerName.equals("Cookie", ignoreCase = true) -> {
                        hasCookieHeader = true
                        val combined = (headerValues + CONSENT_COOKIES).joinToString("; ")
                        connection.setRequestProperty("Cookie", combined)
                    }
                    headerName.equals("User-Agent", ignoreCase = true) -> {
                        val ua = headerValues.firstOrNull()?.takeIf { it.isNotBlank() }
                        if (ua != null) {
                            hasUserAgent = true
                            connection.setRequestProperty("User-Agent", ua)
                        }
                    }
                    headerName.equals("Accept-Encoding", ignoreCase = true) -> {
                        // Keep our gzip/deflate Accept-Encoding header to avoid unsupported encodings (e.g. br)
                    }
                    else -> {
                        headerValues.forEachIndexed { idx, headerValue ->
                            if (idx == 0) {
                                connection.setRequestProperty(headerName, headerValue)
                            } else {
                                connection.addRequestProperty(headerName, headerValue)
                            }
                        }
                    }
                }
            }
            if (!hasUserAgent) {
                connection.setRequestProperty("User-Agent", USER_AGENT)
            }
            if (!hasCookieHeader) {
                connection.setRequestProperty("Cookie", CONSENT_COOKIES)
            }

            val body = request.dataToSend()
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }

            val responseCode = connection.responseCode
            if (responseCode == 429) {
                throw ReCaptchaException("reCaptcha Challenge requested", request.url())
            }
            val responseMessage = connection.responseMessage.orEmpty()
            val encoding = connection.contentEncoding.orEmpty()

            val responseBody: String = when {
                request.httpMethod().equals("HEAD", ignoreCase = true) ||
                    responseCode == HttpURLConnection.HTTP_NO_CONTENT ||
                    responseCode == HttpURLConnection.HTTP_NOT_MODIFIED -> ""
                responseCode >= 400 -> runCatching {
                    readDecodedStream(connection.errorStream, encoding)
                }.getOrDefault("")
                else -> readDecodedStream(connection.inputStream, encoding)
            }

            val responseHeaders = HashMap<String, List<String>>(connection.headerFields.size)
            for ((key, values) in connection.headerFields) {
                if (key != null && values != null) {
                    responseHeaders[key] = values
                }
            }

            return Response(
                responseCode,
                responseMessage,
                responseHeaders,
                responseBody,
                connection.url.toString()
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun readDecodedStream(stream: InputStream?, encoding: String): String {
        if (stream == null) return ""
        return stream.use { raw ->
            val wrapped = when {
                encoding.contains("gzip", ignoreCase = true) -> GZIPInputStream(raw)
                encoding.contains("deflate", ignoreCase = true) -> InflaterInputStream(raw)
                else -> raw
            }
            wrapped.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }
}
