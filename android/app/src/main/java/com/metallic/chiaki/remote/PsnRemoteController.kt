// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.remote

import com.metallic.chiaki.common.ProfileManager
import com.metallic.chiaki.common.ProfileSettings
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.discovery.DiscoveryManager
import com.metallic.chiaki.lib.Target
import java.io.File
import java.io.IOException

data class PsnCloudHost(
	val duid: String,
	val name: String,
	val isPs5: Boolean,
	val state: String = "UNKNOWN",
	val hostAddress: String? = null
)

data class PsnAutoRegistRequest(
	val hostAddress: String,
	val psnAccountIdBase64: String,
	val pin: String,
	val target: Target
)

sealed class PsnAutoRegistResult
{
	data class Success(val host: RegisteredHost) : PsnAutoRegistResult()
	data class Failure(val reason: String) : PsnAutoRegistResult()
}

interface PsnRemoteBackend
{
	fun discoverCloudHosts(accessToken: String): List<PsnCloudHost>
	fun sendCloudWakeup(accessToken: String, duid: String, isPs5: Boolean): Boolean
	fun autoRegister(request: PsnAutoRegistRequest): PsnAutoRegistResult
}

interface LocalWakeupSender
{
	fun sendLocalWakeup(host: String, registKey: ByteArray, isPs5: Boolean)
}

class DiscoveryManagerWakeupSender(private val discoveryManager: DiscoveryManager) : LocalWakeupSender
{
	override fun sendLocalWakeup(host: String, registKey: ByteArray, isPs5: Boolean)
	{
		discoveryManager.sendWakeup(host, registKey, isPs5)
	}
}

class PsnRemoteController(
	private val oauthClient: PsnOAuthClient,
	private val profileManager: ProfileManager,
	private val backend: PsnRemoteBackend,
	private val caCacheDir: File,
	private val localWakeupSender: LocalWakeupSender? = null,
	private val caExporter: (File) -> CaExportResult = { dir -> CaBundleExporter.exportToPemFile(dir) },
	private val clockEpochSec: () -> Long = { System.currentTimeMillis() / 1000L }
)
{
	@Volatile
	private var caExportedResult: CaExportResult? = null

	fun ensureCaBundleExported(): CaExportResult
	{
		val existing = caExportedResult
		if(existing != null && existing.pemFile.exists())
			return existing
		val exported = caExporter(caCacheDir)
		caExportedResult = exported
		return exported
	}

	fun loginWithRedirectUrl(redirectUrl: String): PsnTokenResponse
	{
		val code = PsnOAuthClient.extractAuthorizationCode(redirectUrl)
			?: throw PsnOAuthException("Authorization code not found in redirect URL")
		return loginWithAuthorizationCode(code)
	}

	fun loginWithAuthorizationCode(code: String): PsnTokenResponse
	{
		ensureCaBundleExported()
		val token = oauthClient.exchangeAuthorizationCode(code)
		val accountId = oauthClient.fetchAccountId(token.accessToken)
		saveTokensToActiveProfile(token, accountId)
		return token
	}

	fun ensureValidAccessToken(): String
	{
		ensureCaBundleExported()
		val profileName = profileManager.getCurrentProfile()
		val settings = profileManager.getProfileSettings(profileName)
		val currentToken = settings.psnAuthToken
		val expiry = settings.psnAuthTokenExpiryEpochSec
		val now = clockEpochSec()

		if(!currentToken.isNullOrBlank() && expiry != null && now + 60L < expiry)
			return currentToken

		val refreshToken = settings.psnRefreshToken
		if(refreshToken.isNullOrBlank())
			throw PsnOAuthException("PSN refresh token is missing; please sign in again", isUnauthorized = true)

		val refreshed = oauthClient.refreshAccessToken(refreshToken)
		saveTokensToActiveProfile(refreshed, settings.psnAccountId)
		return refreshed.accessToken
	}

	fun discoverCloudHosts(): List<PsnCloudHost>
	{
		val accessToken = ensureValidAccessToken()
		return backend.discoverCloudHosts(accessToken)
	}

	fun autoRegisterConsole(hostAddress: String, pin: String, target: Target): PsnAutoRegistResult
	{
		val trimmedPin = pin.trim()
		if(trimmedPin.length != 8 || !trimmedPin.all { it.isDigit() })
			return PsnAutoRegistResult.Failure("PIN must be an 8-digit number")

		val settings = profileManager.getProfileSettings()
		val accountId = settings.psnAccountId
			?: return PsnAutoRegistResult.Failure("PSN account ID is missing; sign in to PSN first")

		return backend.autoRegister(
			PsnAutoRegistRequest(
				hostAddress = hostAddress.trim(),
				psnAccountIdBase64 = accountId,
				pin = trimmedPin,
				target = target
			)
		)
	}

	fun wakeConsoleFromStandby(
		hostAddress: String?,
		registKey: ByteArray?,
		cloudDuid: String?,
		isPs5: Boolean
	): Boolean
	{
		if(!cloudDuid.isNullOrBlank())
		{
			val accessToken = ensureValidAccessToken()
			if(backend.sendCloudWakeup(accessToken, cloudDuid, isPs5))
				return true
		}

		if(!hostAddress.isNullOrBlank() && registKey != null && localWakeupSender != null)
		{
			localWakeupSender.sendLocalWakeup(hostAddress, registKey, isPs5)
			return true
		}

		if(cloudDuid.isNullOrBlank() && hostAddress.isNullOrBlank())
			throw IOException("Either cloudDuid or hostAddress must be provided to wake console")

		return false
	}

	private fun saveTokensToActiveProfile(token: PsnTokenResponse, accountId: String?)
	{
		val profileName = profileManager.getCurrentProfile()
		val current: ProfileSettings = profileManager.getProfileSettings(profileName)
		profileManager.saveProfileSettings(
			profileName,
			current.copy(
				psnAuthToken = token.accessToken,
				psnRefreshToken = token.refreshToken,
				psnAuthTokenExpiryEpochSec = token.expiresAtEpochSec,
				psnAccountId = accountId ?: current.psnAccountId
			)
		)
	}
}
