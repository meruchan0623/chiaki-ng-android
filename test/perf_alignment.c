// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <munit.h>

#include <chiaki/ecdh.h>
#include <chiaki/fec.h>
#include <chiaki/gkcrypt.h>
#include <chiaki/takion.h>
#include <chiaki/video_cadence.h>
#include "../lib/src/utils.h"

#include "test_log.h"

#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#ifndef _WIN32
#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>
#endif

static void xor_bytes_scalar_ref(uint8_t *dst, const uint8_t *src, size_t sz)
{
	for(size_t i = 0; i < sz; i++)
		dst[i] ^= src[i];
}

static MunitResult test_xor_bytes_alignments_and_tails(const MunitParameter params[], void *user)
{
	(void)params;
	(void)user;
	static const size_t sizes[] = { 0, 1, 7, 15, 16, 31, 32, 63, 64, 65, 1472 };
	uint8_t src_backing[1536];
	uint8_t dst_backing[1536];
	uint8_t ref_backing[1536];

	for(size_t i = 0; i < sizeof(src_backing); i++)
		src_backing[i] = (uint8_t)((i * 73u + 19u) & 0xffu);

	for(size_t s_idx = 0; s_idx < sizeof(sizes) / sizeof(sizes[0]); s_idx++)
	{
		size_t sz = sizes[s_idx];
		for(size_t src_off = 0; src_off < 8; src_off++)
		{
			for(size_t dst_off = 0; dst_off < 8; dst_off++)
			{
				for(size_t i = 0; i < sizeof(dst_backing); i++)
				{
					uint8_t v = (uint8_t)((i * 29u + 7u) & 0xffu);
					dst_backing[i] = v;
					ref_backing[i] = v;
				}
				xor_bytes(dst_backing + dst_off, src_backing + src_off, sz);
				xor_bytes_scalar_ref(ref_backing + dst_off, src_backing + src_off, sz);
				munit_assert_memory_equal(sizeof(dst_backing), dst_backing, ref_backing);
			}
		}
	}
	return MUNIT_OK;
}

static MunitResult test_gkcrypt_counter_add_carry_wrap(const MunitParameter params[], void *user)
{
	(void)params;
	(void)user;
	static const uint8_t handshake_key[CHIAKI_GKCRYPT_BLOCK_SIZE] = {
		0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88,
		0x99, 0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0xff, 0x01
	};
	static const uint8_t ecdh_secret[CHIAKI_ECDH_SECRET_SIZE] = {
		0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
		0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x0e, 0x0f, 0x10,
		0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28,
		0x29, 0x2a, 0x2b, 0x2c, 0x2d, 0x2e, 0x2f, 0x30
	};

	ChiakiGKCrypt gc_wrap;
	ChiakiGKCrypt gc_ref;
	munit_assert_int(chiaki_gkcrypt_init(&gc_wrap, get_test_log(), 0, 0, handshake_key, ecdh_secret), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_int(chiaki_gkcrypt_init(&gc_ref, get_test_log(), 0, 0, handshake_key, ecdh_secret), ==, CHIAKI_ERR_SUCCESS);

	// Set IV_wrap = {0xFF*8, 0x01, 0..0} at key_pos=16 (counter += 1) -> must carry bit 64 into upper 64 bits
	memset(gc_wrap.iv, 0xff, 8);
	memset(gc_wrap.iv + 8, 0x00, 8);
	gc_wrap.iv[8] = 0x01;

	memset(gc_ref.iv, 0x00, 16);
	gc_ref.iv[8] = 0x02;

	uint8_t ks_wrap[32] = { 0 };
	uint8_t ks_ref[32] = { 0 };
	munit_assert_int(chiaki_gkcrypt_gen_key_stream(&gc_wrap, 16, ks_wrap, sizeof(ks_wrap)), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_int(chiaki_gkcrypt_gen_key_stream(&gc_ref, 0, ks_ref, sizeof(ks_ref)), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_memory_equal(sizeof(ks_wrap), ks_wrap, ks_ref);

	chiaki_gkcrypt_fini(&gc_wrap);
	chiaki_gkcrypt_fini(&gc_ref);
	return MUNIT_OK;
}

static MunitResult test_gkcrypt_ring_decrypt_paths(const MunitParameter params[], void *user)
{
	(void)params;
	(void)user;
	static const uint8_t handshake_key[CHIAKI_GKCRYPT_BLOCK_SIZE] = {
		0x10, 0x32, 0x54, 0x76, 0x98, 0xba, 0xdc, 0xfe,
		0x0f, 0x1e, 0x2d, 0x3c, 0x4b, 0x5a, 0x69, 0x78
	};
	static const uint8_t ecdh_secret[CHIAKI_ECDH_SECRET_SIZE] = {
		0xa0, 0xa1, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7,
		0xa8, 0xa9, 0xaa, 0xab, 0xac, 0xad, 0xae, 0xaf,
		0xb0, 0xb1, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7,
		0xb8, 0xb9, 0xba, 0xbb, 0xbc, 0xbd, 0xbe, 0xbf
	};

	ChiakiGKCrypt ref_ctx;
	ChiakiGKCrypt ring_ctx;
	munit_assert_int(chiaki_gkcrypt_init(&ref_ctx, get_test_log(), 0, 2, handshake_key, ecdh_secret), ==, CHIAKI_ERR_SUCCESS);
	// 4 chunks = 16384 bytes ring buffer so wrap-around occurs well within 32 KiB
	munit_assert_int(chiaki_gkcrypt_init(&ring_ctx, get_test_log(), 4, 2, handshake_key, ecdh_secret), ==, CHIAKI_ERR_SUCCESS);

	uint8_t plain[1400];
	uint8_t enc[1400];
	uint8_t dec[1400];
	for(size_t i = 0; i < sizeof(plain); i++)
		plain[i] = (uint8_t)((i * 37u + 11u) & 0xffu);

	// Wait until background ring buffer populates initial window (at least 8192 bytes)
	uint64_t pop = 0;
	for(int attempt = 0; attempt < 200; attempt++)
	{
		chiaki_mutex_lock(&ring_ctx.key_buf_mutex);
		pop = ring_ctx.key_buf_populated;
		chiaki_mutex_unlock(&ring_ctx.key_buf_mutex);
		if(pop >= 8192)
			break;
		struct timespec ts = { 0, 2000000L };
		nanosleep(&ts, NULL);
	}
	munit_assert_uint64(pop, >=, 8192);

	// 1. Resident in-ring hit (unaligned key_pos)
	uint64_t pos1 = 131;
	memcpy(enc, plain, sizeof(plain));
	munit_assert_int(chiaki_gkcrypt_encrypt(&ref_ctx, pos1, enc, sizeof(enc)), ==, CHIAKI_ERR_SUCCESS);
	memcpy(dec, enc, sizeof(enc));
	munit_assert_int(chiaki_gkcrypt_decrypt(&ring_ctx, pos1, dec, sizeof(dec)), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_memory_equal(sizeof(plain), dec, plain);

	// 2. Advance key_pos past multiple ring buffer wraps so end > key_buf_size split XOR is exercised
	for(uint64_t step = 4096; step <= 40960; step += 2048)
	{
		memcpy(enc, plain, sizeof(plain));
		munit_assert_int(chiaki_gkcrypt_encrypt(&ref_ctx, step + 3, enc, sizeof(enc)), ==, CHIAKI_ERR_SUCCESS);
		memcpy(dec, enc, sizeof(enc));
		munit_assert_int(chiaki_gkcrypt_decrypt(&ring_ctx, step + 3, dec, sizeof(dec)), ==, CHIAKI_ERR_SUCCESS);
		munit_assert_memory_equal(sizeof(plain), dec, plain);
	}

	// 3. Exact boundary hit (aligned_pos + full_size == min + populated, testing off-by-one fix)
	uint8_t bplain[32];
	uint8_t benc[32];
	uint8_t bdec[32];
	for(size_t i = 0; i < sizeof(bplain); i++)
		bplain[i] = (uint8_t)(0x50 + i);
	chiaki_mutex_lock(&ring_ctx.key_buf_mutex);
	uint64_t exact_pos = ring_ctx.key_buf_key_pos_min + ring_ctx.key_buf_populated - sizeof(bplain);
	chiaki_mutex_unlock(&ring_ctx.key_buf_mutex);
	memcpy(benc, bplain, sizeof(bplain));
	munit_assert_int(chiaki_gkcrypt_encrypt(&ref_ctx, exact_pos, benc, sizeof(benc)), ==, CHIAKI_ERR_SUCCESS);
	memcpy(bdec, benc, sizeof(benc));
	munit_assert_int(chiaki_gkcrypt_decrypt(&ring_ctx, exact_pos, bdec, sizeof(bdec)), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_memory_equal(sizeof(bplain), bdec, bplain);

	// 4. Far non-resident fallback (exercises persistent key_stream_ctx path)
	uint64_t far_pos = 1024ULL * 1024ULL + 7ULL;
	memcpy(enc, plain, sizeof(plain));
	munit_assert_int(chiaki_gkcrypt_encrypt(&ref_ctx, far_pos, enc, sizeof(enc)), ==, CHIAKI_ERR_SUCCESS);
	memcpy(dec, enc, sizeof(enc));
	munit_assert_int(chiaki_gkcrypt_decrypt(&ring_ctx, far_pos, dec, sizeof(dec)), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_memory_equal(sizeof(plain), dec, plain);

	chiaki_gkcrypt_fini(&ring_ctx);
	chiaki_gkcrypt_fini(&ref_ctx);
	return MUNIT_OK;
}

typedef struct
{
	ChiakiTakion takion;
	ChiakiMutex mutex;
	ChiakiCond cond;
	bool connected;
	size_t av_packets;
} TakionSlabTestCtx;

static void takion_slab_test_cb(ChiakiTakionEvent *event, void *user)
{
	TakionSlabTestCtx *ctx = (TakionSlabTestCtx *)user;
	chiaki_mutex_lock(&ctx->mutex);
	if(event->type == CHIAKI_TAKION_EVENT_TYPE_CONNECTED)
	{
		ctx->connected = true;
		chiaki_cond_signal(&ctx->cond);
	}
	else if(event->type == CHIAKI_TAKION_EVENT_TYPE_AV)
	{
		ctx->av_packets++;
		chiaki_cond_signal(&ctx->cond);
	}
	chiaki_mutex_unlock(&ctx->mutex);
}

static bool takion_slab_is_connected(void *user)
{
	return ((TakionSlabTestCtx *)user)->connected;
}

static bool takion_slab_av_done(void *user)
{
	return ((TakionSlabTestCtx *)user)->av_packets >= 300;
}

static void write_u16_be(uint8_t *p, uint16_t v)
{
	p[0] = (uint8_t)((v >> 8) & 0xff);
	p[1] = (uint8_t)(v & 0xff);
}

static void write_u32_be(uint8_t *p, uint32_t v)
{
	p[0] = (uint8_t)((v >> 24) & 0xff);
	p[1] = (uint8_t)((v >> 16) & 0xff);
	p[2] = (uint8_t)((v >> 8) & 0xff);
	p[3] = (uint8_t)(v & 0xff);
}

static MunitResult test_takion_av_slab_pool_overflow_and_drain(const MunitParameter params[], void *user)
{
	(void)params;
	(void)user;
#ifdef _WIN32
	return MUNIT_SKIP;
#else
	int peer = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
	munit_assert_int(peer, >=, 0);
	struct timeval tv = { .tv_sec = 5, .tv_usec = 0 };
	setsockopt(peer, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
	struct sockaddr_in peer_addr = { 0 };
	peer_addr.sin_family = AF_INET;
	peer_addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
	munit_assert_int(bind(peer, (struct sockaddr *)&peer_addr, sizeof(peer_addr)), ==, 0);
	socklen_t peer_addr_len = sizeof(peer_addr);
	munit_assert_int(getsockname(peer, (struct sockaddr *)&peer_addr, &peer_addr_len), ==, 0);

	TakionSlabTestCtx test = { 0 };
	munit_assert_int(chiaki_mutex_init(&test.mutex, false), ==, CHIAKI_ERR_SUCCESS);
	munit_assert_int(chiaki_cond_init(&test.cond), ==, CHIAKI_ERR_SUCCESS);

	ChiakiTakionConnectInfo info = { 0 };
	info.log = get_test_log();
	info.sa = (struct sockaddr *)&peer_addr;
	info.sa_len = sizeof(peer_addr);
	info.cb = takion_slab_test_cb;
	info.cb_user = &test;
	info.enable_crypt = false;
	info.protocol_version = 12;
	info.close_socket = true;
	munit_assert_int(chiaki_takion_connect(&test.takion, &info, NULL), ==, CHIAKI_ERR_SUCCESS);

	// Verify both slab pools initialized to 256 slots
	munit_assert_size(test.takion.av_entry_pool_slots, ==, 256);

	uint8_t buf[256];
	struct sockaddr_in client_addr;
	socklen_t client_addr_len = sizeof(client_addr);
	ssize_t r = recvfrom(peer, buf, sizeof(buf), 0, (struct sockaddr *)&client_addr, &client_addr_len);
	munit_assert_int(r, ==, 1 + 0x10 + 0x10);
	uint32_t tag_local = ((uint32_t)buf[1 + 0x10] << 24) | ((uint32_t)buf[1 + 0x11] << 16)
		| ((uint32_t)buf[1 + 0x12] << 8) | (uint32_t)buf[1 + 0x13];

	uint8_t init_ack[1 + 0x10 + 0x10 + 0x20] = { 0 };
	init_ack[0] = 0; // control packet
	write_u32_be(init_ack + 1, tag_local);
	init_ack[1 + 0x0c] = 2; // INIT_ACK
	write_u16_be(init_ack + 1 + 0x0e, 0x10 + 0x20 + 4);
	uint8_t *pl = init_ack + 1 + 0x10;
	write_u32_be(pl + 0, 0x1337);
	write_u32_be(pl + 4, 0x19000);
	write_u16_be(pl + 8, 0x64);
	write_u16_be(pl + 10, 0x64);
	write_u32_be(pl + 12, 0x1337);
	munit_assert_int(sendto(peer, init_ack, sizeof(init_ack), 0, (struct sockaddr *)&client_addr, client_addr_len), ==, (ssize_t)sizeof(init_ack));

	r = recvfrom(peer, buf, sizeof(buf), 0, NULL, NULL);
	munit_assert_int(r, ==, 1 + 0x10 + 0x20);

	uint8_t cookie_ack[1 + 0x10] = { 0 };
	cookie_ack[0] = 0;
	write_u32_be(cookie_ack + 1, tag_local);
	cookie_ack[1 + 0x0c] = 0xb; // COOKIE_ACK
	write_u16_be(cookie_ack + 1 + 0x0e, 4);
	munit_assert_int(sendto(peer, cookie_ack, sizeof(cookie_ack), 0, (struct sockaddr *)&client_addr, client_addr_len), ==, (ssize_t)sizeof(cookie_ack));

	chiaki_mutex_lock(&test.mutex);
	munit_assert_int(chiaki_cond_timedwait_pred(&test.cond, &test.mutex, 5000, takion_slab_is_connected, &test), ==, CHIAKI_ERR_SUCCESS);
	chiaki_mutex_unlock(&test.mutex);

	// Burst 300 AV video packets (>256 slab slots) to verify slab alloc/overflow/free without leaks
	uint8_t av_pkt[128] = {
		0x2, 0x0, 0x0, 0x0, 0x0, 0x0, 0xc0, 0x1c, 0x1, 0x3, 0x0, 0x0, 0x0, 0x0, 0x0, 0x0,
		0xe4, 0x10, 0x3, 0x67, 0x0
	};
	for(uint16_t seq = 0; seq < 300; seq++)
	{
		write_u16_be(av_pkt + 2, seq);
		write_u16_be(av_pkt + 4, (uint16_t)(seq + 1));
		sendto(peer, av_pkt, sizeof(av_pkt), 0, (struct sockaddr *)&client_addr, client_addr_len);
		if((seq % 32) == 31)
		{
			struct timespec ts = { 0, 500000L };
			nanosleep(&ts, NULL);
		}
	}

	chiaki_mutex_lock(&test.mutex);
	chiaki_cond_timedwait_pred(&test.cond, &test.mutex, 3000, takion_slab_av_done, &test);
	size_t received_av = test.av_packets;
	chiaki_mutex_unlock(&test.mutex);
	munit_assert_size(received_av, >=, 1);

	chiaki_takion_close(&test.takion);
	munit_assert_ptr_null(test.takion.av_entry_pool_mem);
	munit_assert_size(test.takion.av_entry_pool_slots, ==, 0);
	CHIAKI_SOCKET_CLOSE(peer);
	chiaki_cond_fini(&test.cond);
	chiaki_mutex_fini(&test.mutex);
	return MUNIT_OK;
#endif
}

static MunitResult test_video_cadence_classification(const MunitParameter params[], void *user)
{
	(void)params;
	(void)user;
	ChiakiVideoCadence c;
	ChiakiVideoCadenceSnapshot snap;
	const int64_t step_us = 16667; // 60Hz encode carrier

	// 1. Warmup <1s returns -1.0
	chiaki_video_cadence_init(&c);
	for(int i = 0; i < 45; i++)
		chiaki_video_cadence_record(&c, 45000, i == 0, (int64_t)i * step_us);
	chiaki_video_cadence_snapshot(&c, 44 * step_us, &snap);
	munit_assert_double(snap.effective_fps, ==, -1.0);

	// 2. Steady 60fps
	for(int i = 45; i < 90; i++)
		chiaki_video_cadence_record(&c, 45000, (i % 60) == 0, (int64_t)i * step_us);
	chiaki_video_cadence_snapshot(&c, 89 * step_us, &snap);
	munit_assert_double(snap.effective_fps, >=, 55.0);
	munit_assert_double(snap.effective_fps, <=, 65.0);
	munit_assert_false(snap.calibrated);

	// 3. Bimodal 30fps on 60Hz stream (5x+ gap and noise <= 0.30 * active)
	chiaki_video_cadence_reset(&c);
	for(int i = 0; i < 180; i++)
	{
		size_t sz = (i % 2 == 0) ? 65000 : 4000;
		chiaki_video_cadence_record(&c, sz, (i % 60) == 0, (int64_t)i * step_us);
	}
	chiaki_video_cadence_snapshot(&c, 179 * step_us, &snap);
	munit_assert_true(snap.calibrated);
	munit_assert_double(snap.effective_fps, >=, 26.0);
	munit_assert_double(snap.effective_fps, <=, 34.0);

	// 4. 24fps film cadence (active on 2-3-2-3 pattern: indices 0,2,5,7,10... out of 60Hz)
	chiaki_video_cadence_reset(&c);
	int pattern_idx = 0;
	for(int i = 0; i < 240; i++)
	{
		int m = pattern_idx % 5;
		bool active = (m == 0 || m == 2);
		pattern_idx++;
		size_t sz = active ? 64000 : 300; // skip <= 600B
		chiaki_video_cadence_record(&c, sz, i == 0, (int64_t)i * step_us);
	}
	chiaki_video_cadence_snapshot(&c, 239 * step_us, &snap);
	munit_assert_double(snap.effective_fps, >=, 21.0);
	munit_assert_double(snap.effective_fps, <=, 27.0);

	// 5. 45fps VRR stream (~22222us intervals)
	chiaki_video_cadence_reset(&c);
	for(int i = 0; i < 90; i++)
		chiaki_video_cadence_record(&c, 42000, i == 0, (int64_t)i * 22222LL);
	chiaki_video_cadence_snapshot(&c, 89 * 22222LL, &snap);
	munit_assert_double(snap.effective_fps, >=, 41.0);
	munit_assert_double(snap.effective_fps, <=, 49.0);

	// 6. Noise-ceiling guard: alternating strong/weak 60fps real motion (65KB vs 25KB -> >0.30 ratio) must NOT halve
	chiaki_video_cadence_reset(&c);
	for(int i = 0; i < 180; i++)
	{
		size_t sz = (i % 2 == 0) ? 65000 : 25000;
		chiaki_video_cadence_record(&c, sz, i == 0, (int64_t)i * step_us);
	}
	chiaki_video_cadence_snapshot(&c, 179 * step_us, &snap);
	munit_assert_false(snap.calibrated);
	munit_assert_double(snap.effective_fps, >=, 55.0);

	// 7. 60 -> 30 -> 60 transition
	chiaki_video_cadence_reset(&c);
	int64_t t = 0;
	for(int i = 0; i < 90; i++, t += step_us)
		chiaki_video_cadence_record(&c, 55000, i == 0, t);
	for(int i = 0; i < 180; i++, t += step_us)
		chiaki_video_cadence_record(&c, (i % 2 == 0) ? 65000 : 3500, false, t);
	chiaki_video_cadence_snapshot(&c, t - step_us, &snap);
	munit_assert_double(snap.effective_fps, >=, 26.0);
	munit_assert_double(snap.effective_fps, <=, 34.0);
	// Back to 60fps
	for(int i = 0; i < 150; i++, t += step_us)
		chiaki_video_cadence_record(&c, 65000, false, t);
	chiaki_video_cadence_snapshot(&c, t - step_us, &snap);
	munit_assert_double(snap.effective_fps, >=, 55.0);

	// 8. 40fps stream (25000us intervals) -> ~40fps, low_cadence_ms remains 0
	chiaki_video_cadence_reset(&c);
	for(int i = 0; i < 80; i++)
		chiaki_video_cadence_record(&c, 48000, i == 0, (int64_t)i * 25000LL);
	chiaki_video_cadence_snapshot(&c, 79 * 25000LL, &snap);
	munit_assert_double(snap.effective_fps, >=, 37.0);
	munit_assert_double(snap.effective_fps, <=, 43.0);
	munit_assert_uint64(snap.low_cadence_ms, ==, 0);

	// 9. Static screen (no new frames for 1.5s after prior frames) -> 0.0fps and non-zero low_cadence_ms
	chiaki_video_cadence_snapshot(&c, 79 * 25000LL + 1500000LL, &snap);
	munit_assert_double(snap.effective_fps, ==, 0.0);
	munit_assert_uint64(snap.low_cadence_ms, ==, 0);
	chiaki_video_cadence_snapshot(&c, 79 * 25000LL + 2000000LL, &snap);
	munit_assert_double(snap.effective_fps, ==, 0.0);
	munit_assert_uint64(snap.low_cadence_ms, ==, 500);

	return MUNIT_OK;
}

MunitTest tests_perf_alignment[] = {
	{ "/xor_bytes_align_tail", test_xor_bytes_alignments_and_tails, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/gkcrypt_counter_add_carry", test_gkcrypt_counter_add_carry_wrap, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/gkcrypt_ring_decrypt", test_gkcrypt_ring_decrypt_paths, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/takion_av_slab_pool", test_takion_av_slab_pool_overflow_and_drain, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/video_cadence", test_video_cadence_classification, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ NULL, NULL, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL }
};
