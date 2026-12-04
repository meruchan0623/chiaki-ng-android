// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.remote

import android.system.Os
import com.metallic.chiaki.common.Base64Codec
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.cert.X509Certificate

data class CaExportResult(
	val pemFile: File,
	val certificateCount: Int,
	val sslCertFileEnvValue: String
)

object CaBundleExporter
{
	const val ENV_SSL_CERT_FILE = "SSL_CERT_FILE"
	const val DEFAULT_PEM_FILENAME = "chiaki_android_ca_bundle.pem"
	private const val PEM_BEGIN = "-----BEGIN CERTIFICATE-----"
	private const val PEM_END = "-----END CERTIFICATE-----"

	fun loadAndroidCaCertificates(): List<X509Certificate>
	{
		val keyStore = KeyStore.getInstance("AndroidCAStore")
		keyStore.load(null, null)
		return loadCertificatesFromKeyStore(keyStore)
	}

	fun loadCertificatesFromKeyStore(keyStore: KeyStore): List<X509Certificate>
	{
		val result = mutableListOf<X509Certificate>()
		val aliases = keyStore.aliases()
		while(aliases.hasMoreElements())
		{
			val alias = aliases.nextElement()
			val cert = keyStore.getCertificate(alias)
			if(cert is X509Certificate)
				result.add(cert)
		}
		return result
	}

	fun encodeCertificateToPem(derEncoded: ByteArray): String
	{
		val b64 = Base64Codec.encode(derEncoded)
		val sb = StringBuilder(b64.length + 64)
		sb.append(PEM_BEGIN).append('\n')
		var offset = 0
		while(offset < b64.length)
		{
			val end = minOf(offset + 64, b64.length)
			sb.append(b64, offset, end).append('\n')
			offset = end
		}
		sb.append(PEM_END).append('\n')
		return sb.toString()
	}

	fun exportToPemFile(
		outputDir: File,
		fileName: String = DEFAULT_PEM_FILENAME,
		certificatesProvider: () -> List<X509Certificate> = ::loadAndroidCaCertificates,
		envSetter: (String, String) -> Unit = { key, value -> Os.setenv(key, value, true) }
	): CaExportResult
	{
		val certs = certificatesProvider()
		if(certs.isEmpty())
			throw IOException("No CA certificates available in AndroidCAStore")

		if(!outputDir.exists() && !outputDir.mkdirs())
			throw IOException("Failed to create CA bundle directory: ${outputDir.absolutePath}")

		val tempFile = File(outputDir, "$fileName.tmp")
		val targetFile = File(outputDir, fileName)

		val pemBuilder = StringBuilder()
		for(cert in certs)
			pemBuilder.append(encodeCertificateToPem(cert.encoded))

		tempFile.writeText(pemBuilder.toString(), Charsets.UTF_8)
		if(targetFile.exists())
			targetFile.delete()
		if(!tempFile.renameTo(targetFile))
		{
			targetFile.writeText(pemBuilder.toString(), Charsets.UTF_8)
			tempFile.delete()
		}

		val absolutePath = targetFile.absolutePath
		envSetter(ENV_SSL_CERT_FILE, absolutePath)
		return CaExportResult(
			pemFile = targetFile,
			certificateCount = certs.size,
			sslCertFileEnvValue = absolutePath
		)
	}
}
