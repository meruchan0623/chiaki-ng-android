// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.runtime

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

typealias ControlRequestHandler = (Map<String, Any?>) -> Map<String, Any?>

class RuntimeControlServer(
	private val enforceAuthorizedUid: Boolean = true,
	private val handler: ControlRequestHandler
) : Closeable
{
	companion object
	{
		const val MAX_REQUEST_BYTES = 16 * 1024
		const val MAX_CLIENTS = 8
		const val TIMEOUT_MS = 3000

		private val moshi = Moshi.Builder().build()
		private val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
		private val mapAdapter = moshi.adapter<Map<String, Any?>>(mapType)

		fun failure(message: String): Map<String, Any?> =
			mapOf("ok" to false, "error" to message)

		fun success(data: Map<String, Any?> = emptyMap()): Map<String, Any?> =
			linkedMapOf<String, Any?>("ok" to true).apply { putAll(data) }

		fun encodeResponse(response: Map<String, Any?>): String =
			mapAdapter.toJson(response) + "\n"
	}

	private val running = AtomicBoolean(false)
	private val activeClients = AtomicInteger(0)
	private var serverSocket: LocalServerSocket? = null
	private var acceptThread: Thread? = null
	private var clientExecutor: ExecutorService? = null

	var lastError: String = ""
		private set

	val isRunning: Boolean get() = running.get()

	fun handleRequestLine(rawLine: String): Map<String, Any?>
	{
		val bytes = rawLine.toByteArray(Charsets.UTF_8)
		if(bytes.size > MAX_REQUEST_BYTES)
			return failure("Request exceeds 16 KiB")

		val trimmed = rawLine.trim()
		if(!trimmed.startsWith("{") || !trimmed.endsWith("}"))
			return failure("Request must be a JSON object")

		val parsed = try
		{
			mapAdapter.fromJson(trimmed)
		}
		catch(_: Exception)
		{
			return failure("Request must be a JSON object")
		}

		if(parsed == null)
			return failure("Request must be a JSON object")

		return try
		{
			handler(parsed)
		}
		catch(_: Exception)
		{
			failure("Request handler failed")
		}
	}

	fun handleStream(input: InputStream, output: OutputStream)
	{
		val buffered = BufferedInputStream(input)
		val lineBytes = ByteArrayOutputStream()
		var exceeded = false
		while(true)
		{
			val b = buffered.read()
			if(b == -1 || b == '\n'.code)
				break
			if(lineBytes.size() < MAX_REQUEST_BYTES + 1)
				lineBytes.write(b)
			if(lineBytes.size() > MAX_REQUEST_BYTES)
			{
				exceeded = true
				break
			}
		}

		val response = if(exceeded)
			failure("Request exceeds 16 KiB")
		else
			handleRequestLine(lineBytes.toString(Charsets.UTF_8.name()))

		output.write(encodeResponse(response).toByteArray(Charsets.UTF_8))
		output.flush()
	}

	fun start(socketName: String): Boolean
	{
		if(running.get() || socketName.isBlank())
		{
			lastError = "Invalid socket name or already started"
			return false
		}

		return try
		{
			val server = LocalServerSocket(socketName)
			serverSocket = server
			clientExecutor = Executors.newFixedThreadPool(MAX_CLIENTS)
			running.set(true)
			lastError = ""
			acceptThread = Thread({ acceptLoop(server) }, "chiaki-runtime-control").apply {
				isDaemon = true
				start()
			}
			true
		}
		catch(e: IOException)
		{
			lastError = e.message ?: "Failed to bind local socket"
			false
		}
	}

	private fun acceptLoop(server: LocalServerSocket)
	{
		while(running.get())
		{
			val client: LocalSocket = try
			{
				server.accept()
			}
			catch(_: IOException)
			{
				break
			}

			if(enforceAuthorizedUid)
			{
				val peerUid = runCatching { client.peerCredentials.uid }.getOrNull()
				val myUid = runCatching { Process.myUid() }.getOrNull()
				if(peerUid == null || (peerUid != 2000 && peerUid != myUid))
				{
					runCatching { client.close() }
					continue
				}
			}

			if(activeClients.incrementAndGet() > MAX_CLIENTS)
			{
				activeClients.decrementAndGet()
				runCatching { client.close() }
				continue
			}

			clientExecutor?.execute {
				try
				{
					client.soTimeout = TIMEOUT_MS
					handleStream(client.inputStream, client.outputStream)
				}
				catch(_: Exception)
				{
					// Client timed out or disconnected
				}
				finally
				{
					runCatching { client.close() }
					activeClients.decrementAndGet()
				}
			}
		}
	}

	override fun close()
	{
		running.set(false)
		runCatching { serverSocket?.close() }
		serverSocket = null
		acceptThread?.interrupt()
		acceptThread = null
		clientExecutor?.shutdownNow()
		clientExecutor = null
	}
}
