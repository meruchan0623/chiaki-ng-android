// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_VIDEO_CADENCE_H
#define CHIAKI_VIDEO_CADENCE_H

#include "common.h"

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define CHIAKI_VIDEO_CADENCE_CAPACITY 256
#define CHIAKI_VIDEO_CADENCE_TRAINING_US 2000000LL
#define CHIAKI_VIDEO_CADENCE_COUNTING_US 1000000LL
#define CHIAKI_VIDEO_CADENCE_SKIP_MAX_BYTES 600

typedef struct chiaki_video_cadence_sample_t
{
	int64_t ts_us;
	size_t size;
	bool is_idr;
	bool is_effective;
} ChiakiVideoCadenceSample;

typedef struct chiaki_video_cadence_t
{
	ChiakiVideoCadenceSample ring[CHIAKI_VIDEO_CADENCE_CAPACITY];
	size_t head;
	size_t count;

	int64_t started_us;
	int64_t last_us;
	int64_t last_fit_us;

	bool calibrated;
	bool ambiguous;
	double skip_boundary_bytes;
	double noise_ratio_bound;
	double ema_active_bytes;

	int64_t low_cadence_start_us;
	uint64_t low_cadence_ms;
} ChiakiVideoCadence;

typedef struct chiaki_video_cadence_snapshot_t
{
	double effective_fps; // -1.0 before a complete 1s window has elapsed
	uint64_t low_cadence_ms;
	bool calibrated;
	bool ambiguous;
	double skip_boundary_bytes;
	size_t effective_count;
	size_t duplicate_count;
} ChiakiVideoCadenceSnapshot;

CHIAKI_EXPORT void chiaki_video_cadence_init(ChiakiVideoCadence *cadence);
CHIAKI_EXPORT void chiaki_video_cadence_reset(ChiakiVideoCadence *cadence);
CHIAKI_EXPORT bool chiaki_video_cadence_record(ChiakiVideoCadence *cadence, size_t frame_bytes, bool is_idr, int64_t now_us);
CHIAKI_EXPORT void chiaki_video_cadence_snapshot(ChiakiVideoCadence *cadence, int64_t now_us, ChiakiVideoCadenceSnapshot *out_snapshot);

#ifdef __cplusplus
}
#endif

#endif // CHIAKI_VIDEO_CADENCE_H
