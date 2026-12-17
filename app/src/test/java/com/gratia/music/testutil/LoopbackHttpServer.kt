package com.gratia.music.testutil

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

data class LoopbackRequest(
    val method: String,
    val path: String,
    val rawTarget: String,
    val headers: Map<String, String>,
)

data class LoopbackResponse(
    val status: Int = 200,
    val body: ByteArray = ByteArray(0),
    val headers: Map<String, String> = emptyMap(),
    val chunked: Boolean = false,
)

class LoopbackHttpServer : Closeable {
    private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val handlers = ConcurrentHashMap<String, (LoopbackRequest) -> LoopbackResponse>()
    private val running = AtomicBoolean(true)

    val port: Int
        get() = serverSocket.localPort

    fun url(path: String): String {
        val normalized = if (path.startsWith("/")) path else "/$path"
        return "http://127.0.0.1:$port$normalized"
    }

    fun route(path: String, handler: (LoopbackRequest) -> LoopbackResponse) {
        handlers[path] = handler
    }

    fun start(): LoopbackHttpServer {
        thread(isDaemon = true, name = "loopback-http-accept-$port") {
            while (running.get()) {
                val client = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Throwable) {
                    if (!running.get()) break
                    continue
                }
                thread(isDaemon = true, name = "loopback-http-conn-$port") {
                    handleConnection(client)
                }
            }
        }
        return this
    }

    private fun handleConnection(socket: Socket) {
        socket.use { client ->
            val input = client.getInputStream()
            val output = client.getOutputStream()
            val request = readRequest(input) ?: return
            val handler = handlers[request.path]
                ?: { _: LoopbackRequest -> LoopbackResponse(status = 404) }
            val response = try {
                handler(request)
            } catch (_: Throwable) {
                LoopbackResponse(status = 500)
            }
            writeResponse(output, request.method, response)
        }
    }

    private fun readRequest(input: InputStream): LoopbackRequest? {
        val lines = mutableListOf<String>()
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return null
            if (b == '\n'.code) {
                val line = sb.toString().trimEnd('\r')
                sb.clear()
                if (line.isEmpty()) {
                    if (lines.isNotEmpty()) break
                } else {
                    lines.add(line)
                }
            } else {
                sb.append(b.toChar())
            }
        }
        if (lines.isEmpty()) return null
        val parts = lines[0].split(' ')
        if (parts.size < 2) return null
        val method = parts[0]
        val rawTarget = parts[1]
        val path = rawTarget.substringBefore('?')
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                val key = lines[i].substring(0, idx).trim().lowercase()
                val value = lines[i].substring(idx + 1).trim()
                headers[key] = value
            }
        }
        return LoopbackRequest(
            method = method,
            path = path,
            rawTarget = rawTarget,
            headers = headers,
        )
    }

    private fun writeResponse(output: OutputStream, method: String, response: LoopbackResponse) {
        val reason = when (response.status) {
            200 -> "OK"
            206 -> "Partial Content"
            403 -> "Forbidden"
            404 -> "Not Found"
            410 -> "Gone"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Status"
        }
        val headerBuilder = StringBuilder()
        headerBuilder.append("HTTP/1.1 ").append(response.status).append(' ').append(reason).append("\r\n")
        headerBuilder.append("Connection: close\r\n")
        var hasContentLength = false
        var hasTransferEncoding = false
        for ((k, v) in response.headers) {
            if (k.equals("Content-Length", ignoreCase = true)) hasContentLength = true
            if (k.equals("Transfer-Encoding", ignoreCase = true)) hasTransferEncoding = true
            headerBuilder.append(k).append(": ").append(v).append("\r\n")
        }
        if (response.chunked) {
            if (!hasTransferEncoding) {
                headerBuilder.append("Transfer-Encoding: chunked\r\n")
            }
        } else if (!hasContentLength) {
            headerBuilder.append("Content-Length: ").append(response.body.size).append("\r\n")
        }
        headerBuilder.append("\r\n")
        output.write(headerBuilder.toString().toByteArray(StandardCharsets.US_ASCII))
        if (!method.equals("HEAD", ignoreCase = true)) {
            if (response.chunked) {
                if (response.body.isNotEmpty()) {
                    val chunkHeader = "${response.body.size.toString(16)}\r\n"
                        .toByteArray(StandardCharsets.US_ASCII)
                    output.write(chunkHeader)
                    output.write(response.body)
                    output.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
                }
                output.write("0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            } else if (response.body.isNotEmpty()) {
                output.write(response.body)
            }
        }
        output.flush()
    }

    override fun close() {
        stop()
    }

    fun stop() {
        if (running.compareAndSet(true, false)) {
            runCatching { serverSocket.close() }
        }
    }
}
