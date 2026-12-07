// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <munit.h>

#include <chiaki/runtime_tuning.h>
#include <chiaki/fec.h>
#include <chiaki/gkcrypt.h>

#include <string.h>

static MunitResult test_runtime_tuning_bounds(const MunitParameter params[], void *user)
{
	(void)params;
	(void)user;
	int32_t orig_timeout = chiaki_runtime_tuning_get_reorder_timeout_us();
	bool orig_early = chiaki_runtime_tuning_get_fec_early_flush();
	int32_t orig_prefill = chiaki_runtime_tuning_get_audio_prefill_frames();
	int32_t orig_ll = chiaki_runtime_tuning_get_low_latency_mode();
	int32_t orig_audio_backend = chiaki_runtime_tuning_get_audio_backend();
	int32_t orig_oboe = chiaki_runtime_tuning_get_oboe_sharing_mode();
	bool orig_recvmmsg = chiaki_runtime_tuning_get_recvmmsg_enabled();

	munit_assert_int32(orig_timeout, ==, 2000);
	munit_assert_true(orig_early);
	munit_assert_int32(orig_prefill, ==, 2);
	munit_assert_int32(orig_ll, ==, CHIAKI_LOW_LATENCY_MODE_VENDOR);
	munit_assert_int32(orig_audio_backend, ==, CHIAKI_AUDIO_BACKEND_LIBOPUS);
	munit_assert_int32(orig_oboe, ==, CHIAKI_OBOE_SHARING_SHARED);
	munit_assert_true(orig_recvmmsg);

	chiaki_runtime_tuning_set_reorder_timeout_us(-500);
	munit_assert_int32(chiaki_runtime_tuning_get_reorder_timeout_us(), ==, 0);
	chiaki_runtime_tuning_set_reorder_timeout_us(50000);
	munit_assert_int32(chiaki_runtime_tuning_get_reorder_timeout_us(), ==, 16000);
	chiaki_runtime_tuning_set_reorder_timeout_us(2000);
	munit_assert_int32(chiaki_runtime_tuning_get_reorder_timeout_us(), ==, 2000);

	chiaki_runtime_tuning_set_audio_prefill_frames(0);
	munit_assert_int32(chiaki_runtime_tuning_get_audio_prefill_frames(), ==, 1);
	chiaki_runtime_tuning_set_audio_prefill_frames(99);
	munit_assert_int32(chiaki_runtime_tuning_get_audio_prefill_frames(), ==, 4);

	chiaki_runtime_tuning_set_fec_early_flush(false);
	munit_assert_false(chiaki_runtime_tuning_get_fec_early_flush());
	chiaki_runtime_tuning_set_fec_early_flush(true);
	munit_assert_true(chiaki_runtime_tuning_get_fec_early_flush());

	chiaki_runtime_tuning_set_low_latency_mode(-1);
	munit_assert_int32(chiaki_runtime_tuning_get_low_latency_mode(), ==, CHIAKI_LOW_LATENCY_MODE_OFF);
	chiaki_runtime_tuning_set_low_latency_mode(99);
	munit_assert_int32(chiaki_runtime_tuning_get_low_latency_mode(), ==, CHIAKI_LOW_LATENCY_MODE_VENDOR);

	chiaki_runtime_tuning_set_audio_backend(CHIAKI_AUDIO_BACKEND_MEDIACODEC);
	munit_assert_int32(chiaki_runtime_tuning_get_audio_backend(), ==, CHIAKI_AUDIO_BACKEND_MEDIACODEC);
	chiaki_runtime_tuning_set_audio_backend(99);
	munit_assert_int32(chiaki_runtime_tuning_get_audio_backend(), ==, CHIAKI_AUDIO_BACKEND_LIBOPUS);

	chiaki_runtime_tuning_set_oboe_sharing_mode(CHIAKI_OBOE_SHARING_EXCLUSIVE);
	munit_assert_int32(chiaki_runtime_tuning_get_oboe_sharing_mode(), ==, CHIAKI_OBOE_SHARING_EXCLUSIVE);
	chiaki_runtime_tuning_set_oboe_sharing_mode(99);
	munit_assert_int32(chiaki_runtime_tuning_get_oboe_sharing_mode(), ==, CHIAKI_OBOE_SHARING_EXCLUSIVE);
	chiaki_runtime_tuning_set_oboe_sharing_mode(CHIAKI_OBOE_SHARING_SHARED);
	munit_assert_int32(chiaki_runtime_tuning_get_oboe_sharing_mode(), ==, CHIAKI_OBOE_SHARING_SHARED);

	chiaki_runtime_tuning_set_recvmmsg_enabled(false);
	munit_assert_false(chiaki_runtime_tuning_get_recvmmsg_enabled());

	// Restore defaults
	chiaki_runtime_tuning_set_reorder_timeout_us(orig_timeout);
	chiaki_runtime_tuning_set_fec_early_flush(orig_early);
	chiaki_runtime_tuning_set_audio_prefill_frames(orig_prefill);
	chiaki_runtime_tuning_set_low_latency_mode(orig_ll);
	chiaki_runtime_tuning_set_audio_backend(orig_audio_backend);
	chiaki_runtime_tuning_set_oboe_sharing_mode(orig_oboe);
	chiaki_runtime_tuning_set_recvmmsg_enabled(orig_recvmmsg);
	return MUNIT_OK;
}

static MunitResult test_gkcrypt_gmac_ctx_reuse(const MunitParameter params[], void *user)
{
	static const uint8_t handshake_key[16] = { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16 };
	static const uint8_t ecdh_secret[32] = { 16, 15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1,
		0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0xff, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88, 0x99, 0x00 };
	static const uint8_t payload[64] = { 0x42, 0x43, 0x44, 0x45 };

	ChiakiLog log;
	chiaki_log_init(&log, 0, NULL, NULL);

	ChiakiGKCrypt gkcrypt;
	munit_assert_int(chiaki_gkcrypt_init(&gkcrypt, &log, 0, 0, handshake_key, ecdh_secret), ==, CHIAKI_ERR_SUCCESS);

	uint8_t mac_a[CHIAKI_GKCRYPT_GMAC_SIZE] = { 0 };
	uint8_t mac_b[CHIAKI_GKCRYPT_GMAC_SIZE] = { 0 };
	uint8_t mac_refresh_a[CHIAKI_GKCRYPT_GMAC_SIZE] = { 0 };
	uint8_t mac_refresh_b[CHIAKI_GKCRYPT_GMAC_SIZE] = { 0 };

	// Same key, repeated calls must match
	munit_assert_int(chiaki_gkcrypt_gmac(&gkcrypt, 0x100, payload, sizeof(payload), mac_a), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_int(chiaki_gkcrypt_gmac(&gkcrypt, 0x100, payload, sizeof(payload), mac_b), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_memory_equal(sizeof(mac_a), mac_a, mac_b);

	// Key refresh across threshold, then back to old key index
	uint64_t high_pos = (uint64_t)CHIAKI_GKCRYPT_GMAC_KEY_REFRESH_KEY_POS * 2 + 0x100;
	munit_assert_int(chiaki_gkcrypt_gmac(&gkcrypt, high_pos, payload, sizeof(payload), mac_refresh_a), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_int(chiaki_gkcrypt_gmac(&gkcrypt, 0x100, payload, sizeof(payload), mac_refresh_b), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_memory_equal(sizeof(mac_a), mac_a, mac_refresh_b);

	// Fresh context at high_pos must produce identical GMAC
	ChiakiGKCrypt gkcrypt2;
	munit_assert_int(chiaki_gkcrypt_init(&gkcrypt2, &log, 0, 0, handshake_key, ecdh_secret), ==, CHIAKI_ERR_SUCCESS);
	uint8_t mac_fresh[CHIAKI_GKCRYPT_GMAC_SIZE] = { 0 };
	munit_assert_int(chiaki_gkcrypt_gmac(&gkcrypt2, high_pos, payload, sizeof(payload), mac_fresh), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_memory_equal(sizeof(mac_refresh_a), mac_refresh_a, mac_fresh);

	chiaki_gkcrypt_fini(&gkcrypt2);
	chiaki_gkcrypt_fini(&gkcrypt);
	return MUNIT_OK;
}

static MunitResult test_fec_cached_matrix_repeatability(const MunitParameter params[], void *user)
{
	(void)params;
	(void)user;
	const unsigned int k = 4;
	const unsigned int m = 2;
	const size_t unit_size = 56;
	const size_t stride = 64; // > unit_size, 16-byte aligned for NEON gf_complete
	uint8_t *buf = chiaki_aligned_alloc(16, (k + m) * stride);
	munit_assert_not_null(buf);
	memset(buf, 0, (k + m) * stride);
	for(unsigned int i = 0; i < k; i++)
		memset(buf + i * stride, (int)(0x10 + i), unit_size);

	munit_assert_int(chiaki_fec_encode(buf, unit_size, stride, k, m), ==, CHIAKI_ERR_SUCCESS);

	uint8_t *ref = chiaki_aligned_alloc(16, k * stride);
	munit_assert_not_null(ref);
	memcpy(ref, buf, k * stride);

	// Erase unit 1 and recover three times (exercises cached matrix + stack arrays)
	for(int round = 0; round < 3; round++)
	{
		memset(buf + 1 * stride, 0xAA, unit_size);
		unsigned int erasures[1] = { 1 };
		munit_assert_int(chiaki_fec_decode(buf, unit_size, stride, k, m, erasures, 1), ==, CHIAKI_ERR_SUCCESS);
		for(unsigned int i = 0; i < k; i++)
			munit_assert_memory_equal(unit_size, buf + i * stride, ref + i * stride);
	}
	chiaki_aligned_free(ref);
	chiaki_aligned_free(buf);
	return MUNIT_OK;
}

MunitTest tests_runtime_tuning[] = {
	{ "/bounds", test_runtime_tuning_bounds, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/gkcrypt_gmac_reuse", test_gkcrypt_gmac_ctx_reuse, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/fec_matrix_cache", test_fec_cached_matrix_repeatability, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ NULL, NULL, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL }
};
