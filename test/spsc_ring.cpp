// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include "../android/app/src/main/cpp/spsc-ring-buffer.h"

extern "C" {
#include <munit.h>
}

#include <cstdint>
#include <vector>

static MunitResult test_spsc_wrap_push_pop_skip(const MunitParameter params[], void *user)
{
	(void)params;
	(void)user;

	SpscByteRingBuffer<65536> ring;
	munit_assert_size(ring.available(), ==, 0);
	munit_assert_size(ring.free_space(), ==, 65536);

	uint8_t src[1920]; // 10ms 48kHz stereo I16 PCM
	uint8_t dst[1920];
	for(size_t i = 0; i < sizeof(src); i++)
		src[i] = static_cast<uint8_t>((i * 13u + 5u) & 0xffu);

	// Pump 100 rounds (>192 KB) so read/write cursors wrap past CapacityBytes multiple times
	for(int round = 0; round < 100; round++)
	{
		size_t pushed = ring.push(src, sizeof(src));
		munit_assert_size(pushed, ==, sizeof(src));
		munit_assert_size(ring.available(), ==, sizeof(src));

		size_t popped = ring.pop(dst, sizeof(dst));
		munit_assert_size(popped, ==, sizeof(dst));
		munit_assert_size(ring.available(), ==, 0);
		munit_assert_memory_equal(sizeof(src), dst, src);
	}

	// Verify backlog skip alignment across partial boundary
	for(int i = 0; i < 4; i++)
		munit_assert_size(ring.push(src, sizeof(src)), ==, sizeof(src));
	munit_assert_size(ring.available(), ==, sizeof(src) * 4);
	size_t skipped = ring.skip(sizeof(src) * 2);
	munit_assert_size(skipped, ==, sizeof(src) * 2);
	munit_assert_size(ring.available(), ==, sizeof(src) * 2);
	ring.clear();
	munit_assert_size(ring.available(), ==, 0);
	munit_assert_size(ring.free_space(), ==, 65536);
	return MUNIT_OK;
}

static MunitResult test_audio_watermarks_scaling(const MunitParameter params[], void *user)
{
	(void)params;
	(void)user;

	size_t prev_target = 0;
	size_t prev_high = 0;
	for(int32_t prefill = 1; prefill <= 4; prefill++)
	{
		size_t target = 0;
		size_t high = 0;
		chiaki_compute_audio_watermarks(192, prefill, 4, &target, &high);
		munit_assert_size(target, ==, static_cast<size_t>(prefill * 480) * 4);
		munit_assert_size(high, >, target);
		munit_assert_size(target % 4, ==, 0);
		munit_assert_size(high % 4, ==, 0);
		if(prefill > 1)
		{
			munit_assert_size(target, >, prev_target);
			munit_assert_size(high, >, prev_high);
		}
		prev_target = target;
		prev_high = high;
	}
	return MUNIT_OK;
}

extern "C" {
MunitTest tests_spsc_ring[] = {
	{ (char *)"/wrap_push_pop_skip", test_spsc_wrap_push_pop_skip, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ (char *)"/watermarks_scaling", test_audio_watermarks_scaling, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ NULL, NULL, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL }
};
}
