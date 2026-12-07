// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.remote

import com.metallic.chiaki.common.InMemoryProfileStore
import com.metallic.chiaki.common.MacAddress
import com.metallic.chiaki.common.ProfileManager
import com.metallic.chiaki.common.ProfileSettings
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.lib.Target
import com.metallic.chiaki.runtime.RuntimeControlServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.nio.file.Files
import java.security.Principal
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.util.Date

class PsnRemoteAndControlTest
{
	private fun fakeCertificate(derBytes: ByteArray): X509Certificate =
		object : X509Certificate()
		{
			override fun getEncoded(): ByteArray = derBytes
			override fun verify(key: PublicKey?) {}
			override fun verify(key: PublicKey?, sigProvider: String?) {}
			override fun toString(): String = "FakeX509Certificate"
			override fun getPublicKey(): PublicKey = throw UnsupportedOperationException()
			override fun hasUnsupportedCriticalExtension(): Boolean = false
			override fun getCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
			override fun getNonCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
			override fun getExtensionValue(oid: String?): ByteArray? = null
			override fun checkValidity() {}
			override fun checkValidity(date: Date?) {}
			override fun getVersion(): Int = 3
			override fun getSerialNumber(): BigInteger = BigInteger.ONE
			override fun getIssuerDN(): Principal = Principal { "CN=FakeIssuer" }
			override fun getSubjectDN(): Principal = Principal { "CN=FakeSubject" }
			override fun getNotBefore(): Date = Date(0)
			override fun getNotAfter(): Date = Date(Long.MAX_VALUE)
			override fun getTBSCertificate(): ByteArray = derBytes
			override fun getSignature(): ByteArray = ByteArray(0)
			override fun getSigAlgName(): String = "SHA256withRSA"
			override fun getSigAlgOID(): String = "1.2.840.113549.1.1.11"
			override fun getSigAlgParams(): ByteArray? = null
			override fun getIssuerUniqueID(): BooleanArray? = null
			override fun getSubjectUniqueID(): BooleanArray? = null
			override fun getKeyUsage(): BooleanArray? = null
			override fun getBasicConstraints(): Int = -1
		}

	@Test
	fun caBundleExporterWritesPemAndSetsSslCertFileEnv()
	{
		val tempDir = Files.createTempDirectory("chiaki_ca_test").toFile()
		try
		{
			val env = mutableMapOf<String, String>()
			val result = CaBundleExporter.exportToPemFile(
				outputDir = tempDir,
				certificatesProvider = { listOf(fakeCertificate("cert-one-der".toByteArray()), fakeCertificate("cert-two-der".toByteArray())) },
				envSetter = { k, v -> env[k] = v }
			)

			assertEquals(2, result.certificateCount)
			assertTrue(result.pemFile.exists())
			assertEquals(result.pemFile.absolutePath, env[CaBundleExporter.ENV_SSL_CERT_FILE])
			val pemText = result.pemFile.readText(Charsets.UTF_8)
			assertEquals(2, pemText.split("-----BEGIN CERTIFICATE-----").size - 1)
			assertEquals(2, pemText.split("-----END CERTIFICATE-----").size - 1)
		}
		finally
		{
			tempDir.deleteRecursively()
		}
	}

	@Test(expected = IOException::class)
	fun caBundleExporterThrowsWhenNoCertificatesFound()
	{
		val tempDir = Files.createTempDirectory("chiaki_ca_empty").toFile()
		try
		{
			CaBundleExporter.exportToPemFile(
				outputDir = tempDir,
				certificatesProvider = { emptyList() },
				envSetter = { _, _ -> }
			)
		}
		finally
		{
			tempDir.deleteRecursively()
		}
	}

	@Test
	fun psnOAuthExtractsCodeAndEncodesAccountIdLittleEndian()
	{
		val redirect = "https://remoteplay.dl.playstation.net/remoteplay/redirect?code=v3.AbCdEf123&cid=test"
		assertEquals("v3.AbCdEf123", PsnOAuthClient.extractAuthorizationCode(redirect))
		assertNull(PsnOAuthClient.extractAuthorizationCode("https://remoteplay.dl.playstation.net/remoteplay/redirect?cid=test"))

		// 0x0102030405060708 = 72623859790382856 -> little-endian bytes [08,07,06,05,04,03,02,01] -> Base64 "CAcGBQQDAgE="
		assertEquals("CAcGBQQDAgE=", PsnOAuthClient.encodeUserIdToAccountIdBase64("72623859790382856"))
		assertTrue(PsnOAuthClient.buildBasicAuthHeader().startsWith("Basic "))
	}

	@Test
	fun psnOAuthBuildLoginUrlPercentEncodesParametersWithoutRawSpacesOrTrailingAmpersand()
	{
		val defaultUrl = PsnOAuthClient.LOGIN_URL
		assertEquals(defaultUrl, PsnOAuthClient.buildLoginUrl())
		assertTrue(defaultUrl.startsWith("https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/authorize?"))
		assertFalse(defaultUrl.contains(" "))
		assertFalse(defaultUrl.endsWith("&"))
		assertTrue(defaultUrl.contains("service_entity=urn%3Aservice-entity%3Apsn"))
		assertTrue(defaultUrl.contains("redirect_uri=https%3A%2F%2Fremoteplay.dl.playstation.net%2Fremoteplay%2Fredirect"))
		assertTrue(
			defaultUrl.contains(
				"scope=psn%3Aclientapp%20referenceDataService%3AcountryConfig.read%20pushNotification%3AwebSocket.desktop.connect%20sessionManager%3AremotePlaySession.system.update"
			)
		)
		assertTrue(defaultUrl.contains("request_locale=en_US"))
		assertTrue(defaultUrl.contains("PlatformPrivacyWs1=minimal"))

		val localizedUrl = PsnOAuthClient.buildLoginUrl("zh_CN")
		assertFalse(localizedUrl.contains(" "))
		assertFalse(localizedUrl.endsWith("&"))
		assertTrue(localizedUrl.contains("request_locale=zh_CN"))
	}

	@Test
	fun psnOAuthExtractAuthorizationCodeHandlesWhitespaceEncodedValuesAndFragments()
	{
		val pastedWithWhitespace = "  \nhttps://remoteplay.dl.playstation.net/remoteplay/redirect?code=v3.Trimmed123&cid=abc\r\n  "
		assertEquals("v3.Trimmed123", PsnOAuthClient.extractAuthorizationCode(pastedWithWhitespace))

		val encodedCode = "https://remoteplay.dl.playstation.net/remoteplay/redirect?state=1&code=abc%2B123%2Fxyz%3D"
		assertEquals("abc+123/xyz=", PsnOAuthClient.extractAuthorizationCode(encodedCode))

		val withFragment = "https://remoteplay.dl.playstation.net/remoteplay/redirect?code=fragCode99&cid=1#done"
		assertEquals("fragCode99", PsnOAuthClient.extractAuthorizationCode(withFragment))

		val codeOnlyInFragment = "https://remoteplay.dl.playstation.net/remoteplay/redirect?cid=1#code=ignored"
		assertNull(PsnOAuthClient.extractAuthorizationCode(codeOnlyInFragment))

		assertNull(PsnOAuthClient.extractAuthorizationCode("https://remoteplay.dl.playstation.net/remoteplay/redirect"))
		assertNull(PsnOAuthClient.extractAuthorizationCode("https://remoteplay.dl.playstation.net/remoteplay/redirect?code="))
		assertNull(PsnOAuthClient.extractAuthorizationCode("   "))
	}

	@Test
	fun psnOAuthExchangesCodeRefreshesTokenAndFetchesAccountId()
	{
		val requests = mutableListOf<String>()
		val transport = object : PsnHttpTransport
		{
			override fun postForm(url: String, authorizationHeader: String, formBody: String): PsnHttpResponse
			{
				requests.add("POST $url $formBody")
				return PsnHttpResponse(200, """{"access_token":"acc_1","refresh_token":"ref_1","expires_in":3600}""")
			}

			override fun getJson(url: String, authorizationHeader: String): PsnHttpResponse
			{
				requests.add("GET $url")
				return PsnHttpResponse(200, """{"user_id":"72623859790382856"}""")
			}
		}

		val client = PsnOAuthClient(transport = transport, clockEpochSec = { 1000L })
		val token = client.exchangeAuthorizationCode("mycode")
		assertEquals("acc_1", token.accessToken)
		assertEquals("ref_1", token.refreshToken)
		assertEquals(4600L, token.expiresAtEpochSec)
		assertFalse(token.isExpired(nowEpochSec = 2000L))
		assertTrue(token.isExpired(nowEpochSec = 4550L))

		val refreshed = client.refreshAccessToken("ref_1")
		assertEquals("acc_1", refreshed.accessToken)

		val accountId = client.fetchAccountId("acc_1")
		assertEquals("CAcGBQQDAgE=", accountId)
		assertEquals(3, requests.size)
	}

	@Test
	fun psnRemoteControllerExportsCaRefreshesExpiredTokenAndDiscoversHosts()
	{
		val tempDir = Files.createTempDirectory("chiaki_ctrl_test").toFile()
		try
		{
			var caExportCalls = 0
			val profileManager = ProfileManager(InMemoryProfileStore())
			profileManager.saveProfileSettings(
				ProfileManager.DEFAULT_PROFILE,
				ProfileSettings(
					psnAuthToken = "expired_tok",
					psnRefreshToken = "valid_refresh",
					psnAuthTokenExpiryEpochSec = 100L,
					psnAccountId = "CAcGBQQDAgE="
				)
			)

			val transport = object : PsnHttpTransport
			{
				override fun postForm(url: String, authorizationHeader: String, formBody: String): PsnHttpResponse =
					PsnHttpResponse(200, """{"access_token":"fresh_tok","refresh_token":"new_refresh","expires_in":3600}""")

				override fun getJson(url: String, authorizationHeader: String): PsnHttpResponse =
					PsnHttpResponse(200, """{"user_id":"72623859790382856"}""")
			}

			val backend = object : PsnRemoteBackend
			{
				override fun discoverCloudHosts(accessToken: String): List<PsnCloudHost> =
					listOf(PsnCloudHost(duid = "aabbcc", name = "LivingRoom PS5", isPs5 = true, state = "READY"))

				override fun sendCloudWakeup(accessToken: String, duid: String, isPs5: Boolean): Boolean =
					accessToken == "fresh_tok" && duid == "aabbcc"

				override fun autoRegister(request: PsnAutoRegistRequest): PsnAutoRegistResult =
					PsnAutoRegistResult.Success(
						RegisteredHost(
							target = request.target,
							apSsid = null,
							apBssid = null,
							apKey = null,
							apName = null,
							serverMac = MacAddress(byteArrayOf(1, 2, 3, 4, 5, 6)),
							serverNickname = "AutoPS5",
							rpRegistKey = "12345678".toByteArray(),
							rpKeyType = 1,
							rpKey = ByteArray(16)
						)
					)
			}

			var localWakeCalled = false
			val controller = PsnRemoteController(
				oauthClient = PsnOAuthClient(transport = transport, clockEpochSec = { 500L }),
				profileManager = profileManager,
				backend = backend,
				caCacheDir = tempDir,
				localWakeupSender = object : LocalWakeupSender
				{
					override fun sendLocalWakeup(host: String, registKey: ByteArray, isPs5: Boolean)
					{
						localWakeCalled = true
					}
				},
				caExporter = { dir ->
					caExportCalls++
					val f = File(dir, "ca.pem").apply { writeText("PEM") }
					CaExportResult(f, 1, f.absolutePath)
				},
				clockEpochSec = { 500L }
			)

			val hosts = controller.discoverCloudHosts()
			assertEquals(1, caExportCalls)
			assertEquals(1, hosts.size)
			assertEquals("LivingRoom PS5", hosts[0].name)
			assertEquals("fresh_tok", profileManager.getProfileSettings().psnAuthToken)

			assertTrue(controller.wakeConsoleFromStandby(null, null, "aabbcc", true))
			assertFalse(localWakeCalled)
			assertTrue(controller.wakeConsoleFromStandby("192.168.1.9", "12345678".toByteArray(), null, true))
			assertTrue(localWakeCalled)

			assertTrue(controller.autoRegisterConsole("192.168.1.9", "1234", Target.PS5_1) is PsnAutoRegistResult.Failure)
			assertTrue(controller.autoRegisterConsole("192.168.1.9", "12345678", Target.PS5_1) is PsnAutoRegistResult.Success)
		}
		finally
		{
			tempDir.deleteRecursively()
		}
	}

	@Test
	fun runtimeControlServerHandlesValidInvalidOversizedAndThrowingRequests()
	{
		val server = RuntimeControlServer { req ->
			when(req["cmd"])
			{
				"ping" -> RuntimeControlServer.success(mapOf("pong" to true))
				"boom" -> throw IllegalStateException("exploded")
				else -> RuntimeControlServer.failure("unknown command")
			}
		}

		val okResp = server.handleRequestLine("""{"cmd":"ping"}""")
		assertEquals(true, okResp["ok"])
		assertEquals(true, okResp["pong"])

		val badJson = server.handleRequestLine("[1,2,3]")
		assertEquals(false, badJson["ok"])
		assertEquals("Request must be a JSON object", badJson["error"])

		val oversized = "{" + "\"a\":\"" + "x".repeat(RuntimeControlServer.MAX_REQUEST_BYTES + 32) + "\"}"
		val tooBig = server.handleRequestLine(oversized)
		assertEquals(false, tooBig["ok"])
		assertEquals("Request exceeds 16 KiB", tooBig["error"])

		val boom = server.handleRequestLine("""{"cmd":"boom"}""")
		assertEquals(false, boom["ok"])
		assertEquals("Request handler failed", boom["error"])

		// Stream framing test
		val out = ByteArrayOutputStream()
		server.handleStream(ByteArrayInputStream("""{"cmd":"ping"}""".toByteArray(Charsets.UTF_8)), out)
		val wire = out.toString(Charsets.UTF_8.name())
		assertTrue(wire.endsWith("\n"))
		assertTrue(wire.contains("\"ok\":true"))
	}

	@Test
	fun psnRemoteControllerLoginSavesTokensAndRejectsMissingRefreshToken()
	{
		val tempDir = Files.createTempDirectory("chiaki_login_test").toFile()
		try
		{
			val profileManager = ProfileManager(InMemoryProfileStore())
			val transport = object : PsnHttpTransport
			{
				override fun postForm(url: String, authorizationHeader: String, formBody: String): PsnHttpResponse =
					PsnHttpResponse(200, """{"access_token":"login_tok","refresh_token":"login_ref","expires_in":1800}""")

				override fun getJson(url: String, authorizationHeader: String): PsnHttpResponse =
					PsnHttpResponse(200, """{"user_id":"72623859790382856"}""")
			}
			val noopBackend = object : PsnRemoteBackend
			{
				override fun discoverCloudHosts(accessToken: String): List<PsnCloudHost> = emptyList()
				override fun sendCloudWakeup(accessToken: String, duid: String, isPs5: Boolean): Boolean = false
				override fun autoRegister(request: PsnAutoRegistRequest): PsnAutoRegistResult = PsnAutoRegistResult.Failure("noop")
			}

			val controller = PsnRemoteController(
				oauthClient = PsnOAuthClient(transport = transport, clockEpochSec = { 2000L }),
				profileManager = profileManager,
				backend = noopBackend,
				caCacheDir = tempDir,
				caExporter = { dir ->
					val f = File(dir, "ca.pem").apply { writeText("PEM") }
					CaExportResult(f, 1, f.absolutePath)
				},
				clockEpochSec = { 2000L }
			)

			// Missing refresh token throws unauthorized PsnOAuthException
			var unauthorizedCaught = false
			try
			{
				controller.ensureValidAccessToken()
			}
			catch(e: PsnOAuthException)
			{
				unauthorizedCaught = e.isUnauthorized
			}
			assertTrue(unauthorizedCaught)

			// Login with redirect URL stores token + account ID in active profile
			val token = controller.loginWithRedirectUrl("https://remoteplay.dl.playstation.net/remoteplay/redirect?code=abc999")
			assertEquals("login_tok", token.accessToken)
			val saved = profileManager.getProfileSettings()
			assertEquals("login_tok", saved.psnAuthToken)
			assertEquals("login_ref", saved.psnRefreshToken)
			assertEquals("CAcGBQQDAgE=", saved.psnAccountId)
		}
		finally
		{
			tempDir.deleteRecursively()
		}
	}

	@Test
	fun nativeHolepunchHexHelpersRoundTrip()
	{
		val bytes = byteArrayOf(0x00, 0x0F, 0xA5.toByte(), 0xFF.toByte())
		val hex = NativeHolepunchPsnBackend.bytesToHex(bytes)
		assertEquals("000fa5ff", hex)
		assertTrue(bytes.contentEquals(NativeHolepunchPsnBackend.hexToBytes(hex)))
	}
}
