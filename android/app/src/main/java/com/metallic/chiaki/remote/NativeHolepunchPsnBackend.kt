// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.remote

import com.metallic.chiaki.common.Base64Codec
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.lib.ChiakiLog
import com.metallic.chiaki.lib.HolepunchConsoleType
import com.metallic.chiaki.lib.HolepunchSession
import com.metallic.chiaki.lib.Regist
import com.metallic.chiaki.lib.RegistEventCanceled
import com.metallic.chiaki.lib.RegistEventFailed
import com.metallic.chiaki.lib.RegistEventSuccess
import com.metallic.chiaki.lib.RegistInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class NativeHolepunchPsnBackend(
	private val registTimeoutSeconds: Long = 30L
) : PsnRemoteBackend
{
	companion object
	{
		fun bytesToHex(bytes: ByteArray): String =
			bytes.joinToString(separator = "") { "%02x".format(it.toInt() and 0xFF) }

		fun hexToBytes(hex: String): ByteArray
		{
			val clean = hex.trim()
			if(clean.length % 2 != 0)
				throw IllegalArgumentException("Invalid hex string length: ${clean.length}")
			return ByteArray(clean.length / 2) { i ->
				clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
			}
		}
	}

	override fun discoverCloudHosts(accessToken: String): List<PsnCloudHost>
	{
		val ps5Devices = HolepunchSession.listDevices(accessToken, HolepunchConsoleType.PS5)
		val ps4Devices = HolepunchSession.listDevices(accessToken, HolepunchConsoleType.PS4)
		return (ps5Devices + ps4Devices).map { device ->
			PsnCloudHost(
				duid = bytesToHex(device.deviceUid),
				name = device.deviceName,
				isPs5 = device.type == HolepunchConsoleType.PS5,
				state = if(device.remotePlayEnabled) "READY" else "DISABLED"
			)
		}
	}

	override fun sendCloudWakeup(accessToken: String, duid: String, isPs5: Boolean): Boolean
	{
		val session = HolepunchSession(accessToken)
		if(!session.isValid)
			return false
		return try
		{
			val createResult = session.create()
			if(!createResult.isSuccess)
				return false
			val consoleType = if(isPs5) HolepunchConsoleType.PS5 else HolepunchConsoleType.PS4
			val startResult = session.start(hexToBytes(duid), consoleType)
			startResult.isSuccess
		}
		finally
		{
			session.dispose()
		}
	}

	override fun autoRegister(request: PsnAutoRegistRequest): PsnAutoRegistResult
	{
		val accountIdBytes = try
		{
			Base64Codec.decode(request.psnAccountIdBase64)
		}
		catch(e: IllegalArgumentException)
		{
			return PsnAutoRegistResult.Failure("Invalid Base64 PSN account ID: ${e.message}")
		}
		if(accountIdBytes.size != RegistInfo.ACCOUNT_ID_SIZE)
			return PsnAutoRegistResult.Failure("PSN account ID must decode to ${RegistInfo.ACCOUNT_ID_SIZE} bytes")

		val pinInt = request.pin.toIntOrNull()
			?: return PsnAutoRegistResult.Failure("PIN must be numeric")

		val latch = CountDownLatch(1)
		val resultRef = AtomicReference<PsnAutoRegistResult>(PsnAutoRegistResult.Failure("Registration timed out"))
		val log = ChiakiLog(ChiakiLog.Level.ALL.value) { _, _ -> }

		val regist = Regist(
			RegistInfo(
				target = request.target,
				host = request.hostAddress,
				broadcast = false,
				psnOnlineId = null,
				psnAccountId = accountIdBytes,
				pin = pinInt
			),
			log
		) { event ->
			when(event)
			{
				is RegistEventSuccess ->
				{
					resultRef.set(PsnAutoRegistResult.Success(RegisteredHost(event.host)))
					latch.countDown()
				}
				is RegistEventFailed ->
				{
					resultRef.set(PsnAutoRegistResult.Failure("Console registration failed"))
					latch.countDown()
				}
				is RegistEventCanceled ->
				{
					resultRef.set(PsnAutoRegistResult.Failure("Console registration canceled"))
					latch.countDown()
				}
			}
		}

		return try
		{
			if(!latch.await(registTimeoutSeconds, TimeUnit.SECONDS))
				regist.stop()
			resultRef.get()
		}
		finally
		{
			regist.dispose()
		}
	}
}
