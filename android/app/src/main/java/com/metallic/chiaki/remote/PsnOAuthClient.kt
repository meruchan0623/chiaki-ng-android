// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.remote

import com.metallic.chiaki.common.Base64Codec
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

@JsonClass(generateAdapter = true)
data class PsnTokenResponse(
	@Json(name = "access_token") val accessToken: String,
	@Json(name = "refresh_token") val refreshToken: String,
	@Json(name = "expires_in") val expiresInSeconds: Long,
	val obtainedAtEpochSec: Long = System.currentTimeMillis() / 1000L
)
{
	val expiresAtEpochSec: Long get() = obtainedAtEpochSec + expiresInSeconds

	fun isExpired(nowEpochSec: Long = System.currentTimeMillis() / 1000L, skewSeconds: Long = 60L): Boolean =
		nowEpochSec + skewSeconds >= expiresAtEpochSec
}

@JsonClass(generateAdapter = true)
internal data class PsnUserIdPayload(
	@Json(name = "user_id") val userId: String
)

data class PsnHttpResponse(
	val statusCode: Int,
	val body: String
)

interface PsnHttpTransport
{
	fun postForm(url: String, authorizationHeader: String, formBody: String): PsnHttpResponse
	fun getJson(url: String, authorizationHeader: String): PsnHttpResponse
}

class HttpURLConnectionPsnTransport(
	private val connectTimeoutMs: Int = 15_000,
	private val readTimeoutMs: Int = 15_000,
	private val beforeConnect: (() -> Unit)? = null
) : PsnHttpTransport
{
	override fun postForm(url: String, authorizationHeader: String, formBody: String): PsnHttpResponse
	{
		beforeConnect?.invoke()
		val conn = (URL(url).openConnection() as HttpURLConnection).apply {
			requestMethod = "POST"
			connectTimeout = connectTimeoutMs
			readTimeout = readTimeoutMs
			doOutput = true
			setRequestProperty("Authorization", authorizationHeader)
			setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
			setRequestProperty("Accept", "application/json")
		}
		return try
		{
			conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
			val code = conn.responseCode
			val stream = if(code in 200..299) conn.inputStream else conn.errorStream
			val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
			PsnHttpResponse(code, body)
		}
		finally
		{
			conn.disconnect()
		}
	}

	override fun getJson(url: String, authorizationHeader: String): PsnHttpResponse
	{
		beforeConnect?.invoke()
		val conn = (URL(url).openConnection() as HttpURLConnection).apply {
			requestMethod = "GET"
			connectTimeout = connectTimeoutMs
			readTimeout = readTimeoutMs
			setRequestProperty("Authorization", authorizationHeader)
			setRequestProperty("Accept", "application/json")
		}
		return try
		{
			val code = conn.responseCode
			val stream = if(code in 200..299) conn.inputStream else conn.errorStream
			val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
			PsnHttpResponse(code, body)
		}
		finally
		{
			conn.disconnect()
		}
	}
}

class PsnOAuthException(
	message: String,
	val statusCode: Int? = null,
	val isUnauthorized: Boolean = statusCode == 401 || statusCode == 403
) : IOException(message)

class PsnOAuthClient(
	private val transport: PsnHttpTransport = HttpURLConnectionPsnTransport(),
	private val clockEpochSec: () -> Long = { System.currentTimeMillis() / 1000L }
)
{
	companion object
	{
		const val CLIENT_ID = "ba495a24-818c-472b-b12d-ff231c1b5745"
		const val CLIENT_SECRET = "mvaiZkRsAsI1IBkY"
		const val REDIRECT_URI = "https://remoteplay.dl.playstation.net/remoteplay/redirect"
		const val TOKEN_URL = "https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/token"
		const val SCOPE = "psn:clientapp referenceDataService:countryConfig.read pushNotification:webSocket.desktop.connect sessionManager:remotePlaySession.system.update"

		private fun encodeQueryComponent(value: String): String =
			URLEncoder.encode(value, "UTF-8").replace("+", "%20")

		fun buildLoginUrl(requestLocale: String = "en_US"): String
		{
			val params = listOf(
				"service_entity" to "urn:service-entity:psn",
				"response_type" to "code",
				"client_id" to CLIENT_ID,
				"redirect_uri" to REDIRECT_URI,
				"scope" to SCOPE,
				"request_locale" to requestLocale,
				"ui" to "pr",
				"service_logo" to "ps",
				"layout_type" to "popup",
				"smcid" to "remoteplay",
				"prompt" to "always",
				"PlatformPrivacyWs1" to "minimal"
			)
			val query = params.joinToString("&") { (key, value) ->
				"${encodeQueryComponent(key)}=${encodeQueryComponent(value)}"
			}
			return "https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/authorize?$query"
		}

		val LOGIN_URL: String = buildLoginUrl()

		fun buildBasicAuthHeader(clientId: String = CLIENT_ID, clientSecret: String = CLIENT_SECRET): String
		{
			val raw = "$clientId:$clientSecret".toByteArray(Charsets.UTF_8)
			return "Basic ${Base64Codec.encode(raw)}"
		}

		fun extractAuthorizationCode(redirectUrl: String): String?
		{
			val trimmed = redirectUrl.trim()
			val queryIndex = trimmed.indexOf('?')
			if(queryIndex < 0) return null
			val fragmentIndex = trimmed.indexOf('#', queryIndex)
			val query = if(fragmentIndex >= 0) trimmed.substring(queryIndex + 1, fragmentIndex) else trimmed.substring(queryIndex + 1)
			for(pair in query.split('&'))
			{
				val eq = pair.indexOf('=')
				if(eq <= 0) continue
				val key = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
				if(key == "code")
				{
					val value = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
					return value.takeIf { it.isNotBlank() }
				}
			}
			return null
		}

		fun encodeUserIdToAccountIdBase64(userIdDecimal: String): String
		{
			val number = userIdDecimal.trim().toLongOrNull()
				?: throw IllegalArgumentException("Invalid PSN user_id: $userIdDecimal")
			val bytes = ByteArray(8)
			var value = number
			for(i in 0 until 8)
			{
				bytes[i] = (value and 0xFFL).toByte()
				value = value ushr 8
			}
			return Base64Codec.encode(bytes)
		}
	}

	private val moshi = Moshi.Builder().build()
	private val tokenAdapter = moshi.adapter(PsnTokenResponse::class.java)
	private val userIdAdapter = moshi.adapter(PsnUserIdPayload::class.java)
	private val basicAuthHeader = buildBasicAuthHeader()

	fun exchangeAuthorizationCode(redirectCode: String): PsnTokenResponse
	{
		val encodedCode = URLEncoder.encode(redirectCode.trim(), "UTF-8")
		val body = "grant_type=authorization_code&code=$encodedCode&scope=$SCOPE&redirect_uri=$REDIRECT_URI&"
		val response = transport.postForm(TOKEN_URL, basicAuthHeader, body)
		return parseTokenResponse(response)
	}

	fun refreshAccessToken(refreshToken: String): PsnTokenResponse
	{
		val encodedRefresh = URLEncoder.encode(refreshToken.trim(), "UTF-8")
		val body = "grant_type=refresh_token&refresh_token=$encodedRefresh&scope=$SCOPE&redirect_uri=$REDIRECT_URI&"
		val response = transport.postForm(TOKEN_URL, basicAuthHeader, body)
		return parseTokenResponse(response)
	}

	fun fetchAccountId(accessToken: String): String
	{
		val url = "$TOKEN_URL/${accessToken.trim()}"
		val response = transport.getJson(url, basicAuthHeader)
		if(response.statusCode !in 200..299)
			throw PsnOAuthException("Failed to fetch PSN user_id (HTTP ${response.statusCode}): ${response.body}", response.statusCode)
		val payload = userIdAdapter.fromJson(response.body)
			?: throw PsnOAuthException("Empty PSN user_id response", response.statusCode)
		return encodeUserIdToAccountIdBase64(payload.userId)
	}

	private fun parseTokenResponse(response: PsnHttpResponse): PsnTokenResponse
	{
		if(response.statusCode !in 200..299)
			throw PsnOAuthException("PSN OAuth token request failed (HTTP ${response.statusCode}): ${response.body}", response.statusCode)
		val parsed = tokenAdapter.fromJson(response.body)
			?: throw PsnOAuthException("Empty PSN OAuth token response", response.statusCode)
		return parsed.copy(obtainedAtEpochSec = clockEpochSec())
	}
}
