// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <chiaki/ecdh.h>
#include <chiaki/fec.h>
#include <chiaki/gkcrypt.h>
#include <chiaki/log.h>
#include <chiaki/video_cadence.h>
#include "../lib/src/utils.h"

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static uint64_t bench_now_ns(void)
{
	struct timespec ts;
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static void bench_xor_bytes(void)
{
	enum { SZ = 1472, ITERS = 500000 };
	uint8_t dst[SZ];
	uint8_t src[SZ];
	for(size_t i = 0; i < SZ; i++)
	{
		dst[i] = (uint8_t)i;
		src[i] = (uint8_t)(i ^ 0x5a);
	}
	uint64_t t0 = bench_now_ns();
	for(int i = 0; i < ITERS; i++)
		xor_bytes(dst, src, SZ);
	uint64_t dt = bench_now_ns() - t0;
	double secs = (double)dt / 1e9;
	double gb = ((double)SZ * (double)ITERS) / 1e9;
	printf("BENCH xor_bytes_1472: %.2f GB/s (%.2f ns/op, checksum=%u)\n", gb / secs, (double)dt / ITERS, dst[0]);
}

static void bench_gkcrypt_decrypt(void)
{
	enum { SZ = 1400, ITERS = 20000 };
	static const uint8_t hk[CHIAKI_GKCRYPT_BLOCK_SIZE] = { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16 };
	static const uint8_t sec[CHIAKI_ECDH_SECRET_SIZE] = {
		16, 15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1,
		0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0xff, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88, 0x99, 0x00
	};
	ChiakiLog log;
	chiaki_log_init(&log, 0, NULL, NULL);
	ChiakiGKCrypt gc;
	if(chiaki_gkcrypt_init(&gc, &log, 16, 2, hk, sec) != CHIAKI_ERR_SUCCESS)
	{
		printf("BENCH gkcrypt_decrypt: init failed\n");
		return;
	}
	for(int w = 0; w < 50; w++)
	{
		chiaki_mutex_lock(&gc.key_buf_mutex);
		uint64_t pop = gc.key_buf_populated;
		chiaki_mutex_unlock(&gc.key_buf_mutex);
		if(pop >= 32768)
			break;
		struct timespec ts = { 0, 1000000L };
		nanosleep(&ts, NULL);
	}

	uint8_t pkt[SZ];
	memset(pkt, 0x42, sizeof(pkt));
	uint64_t t0 = bench_now_ns();
	uint64_t pos = 0;
	for(int i = 0; i < ITERS; i++)
	{
		chiaki_gkcrypt_decrypt(&gc, pos, pkt, sizeof(pkt));
		pos = (pos + SZ) & 0x7ffULL; // keep within active resident ring window
	}
	uint64_t dt = bench_now_ns() - t0;
	double mb = ((double)SZ * (double)ITERS) / (1024.0 * 1024.0);
	printf("BENCH gkcrypt_ring_decrypt_1400: %.2f MB/s (%.2f ns/pkt, checksum=%u)\n", mb / ((double)dt / 1e9), (double)dt / ITERS, pkt[0]);
	chiaki_gkcrypt_fini(&gc);
}

static void bench_fec_decode(void)
{
	enum { K = 8, M = 2, UNIT = 1408, ITERS = 5000 };
	uint8_t *buf = chiaki_aligned_alloc(16, (K + M) * UNIT);
	if(!buf)
	{
		printf("BENCH fec_rs_8_2_decode_1408: alloc failed\n");
		return;
	}
	memset(buf, 0x33, (K + M) * UNIT);
	chiaki_fec_encode(buf, UNIT, UNIT, K, M);

	unsigned int erasures[2] = { 1, 5 };
	uint64_t t0 = bench_now_ns();
	for(int i = 0; i < ITERS; i++)
	{
		buf[1 * UNIT] ^= 0xff;
		buf[5 * UNIT] ^= 0xaa;
		chiaki_fec_decode(buf, UNIT, UNIT, K, M, erasures, 2);
	}
	uint64_t dt = bench_now_ns() - t0;
	double mb = ((double)K * (double)UNIT * (double)ITERS) / (1024.0 * 1024.0);
	printf("BENCH fec_rs_8_2_decode_1408: %.2f MB/s (%.2f ns/frame)\n", mb / ((double)dt / 1e9), (double)dt / ITERS);
	chiaki_aligned_free(buf);
}

static void bench_video_cadence(void)
{
	enum { ITERS = 100000 };
	ChiakiVideoCadence c;
	chiaki_video_cadence_init(&c);
	ChiakiVideoCadenceSnapshot snap;
	int64_t t = 0;
	uint64_t t0 = bench_now_ns();
	for(int i = 0; i < ITERS; i++, t += 16667)
	{
		size_t sz = (i % 2 == 0) ? 65000 : 4000;
		chiaki_video_cadence_record(&c, sz, (i % 120) == 0, t);
		if((i & 15) == 0)
			chiaki_video_cadence_snapshot(&c, t, &snap);
	}
	uint64_t dt = bench_now_ns() - t0;
	printf("BENCH video_cadence_record: %.2f ns/frame (last_fps=%.1f)\n", (double)dt / ITERS, snap.effective_fps);
}

int main(void)
{
	bench_xor_bytes();
	bench_gkcrypt_decrypt();
	bench_fec_decode();
	bench_video_cadence();
	return 0;
}
