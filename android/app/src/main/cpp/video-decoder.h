// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_JNI_VIDEO_DECODER_H
#define CHIAKI_JNI_VIDEO_DECODER_H

#include <jni.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>

#include <chiaki/thread.h>
#include <chiaki/log.h>
#include <chiaki/video_cadence.h>

typedef struct AMediaCodec AMediaCodec;
typedef struct ANativeWindow ANativeWindow;

#define VIDEO_DECODER_QUEUE_CAP 8
#define VIDEO_DECODER_PTS_RING_SIZE 64

typedef struct android_chiaki_video_frame_slot_t
{
	uint8_t *buf;
	size_t capacity;
	size_t size;
	int64_t enqueue_us;
	bool is_config;
} AndroidChiakiVideoFrameSlot;

typedef struct android_chiaki_video_decoder_t
{
	ChiakiLog *log;
	ChiakiMutex codec_mutex;
	AMediaCodec *codec;
	AMediaCodec *output_codec;
	ANativeWindow *window;
	uint64_t timestamp_cur;
	ChiakiThread input_thread;
	ChiakiThread output_thread;
	bool input_thread_running;
	bool output_thread_running;
	bool shutdown_input;
	atomic_bool shutdown_output;
	int32_t target_width;
	int32_t target_height;
	ChiakiCodec target_codec;

	ChiakiMutex queue_mutex;
	ChiakiCond queue_cond;
	AndroidChiakiVideoFrameSlot queue[VIDEO_DECODER_QUEUE_CAP];
	size_t queue_head;
	size_t queue_tail;
	size_t queue_count;

	uint8_t *config_buf;
	size_t config_size;

	// Diagnostics
	ChiakiMutex stats_mutex;
	int64_t pts_enqueue_us[VIDEO_DECODER_PTS_RING_SIZE];
	uint64_t pts_tag[VIDEO_DECODER_PTS_RING_SIZE];
	char codec_name[128];
	bool configure_fallback_used;
	uint64_t frames_decoded;
	uint64_t frames_dropped_queue;
	uint64_t frames_dropped_output;
	int64_t first_enqueue_us;
	double first_frame_latency_ms;
	double avg_decode_us;
	uint64_t surface_swaps;

	ChiakiVideoCadence cadence;
} AndroidChiakiVideoDecoder;

ChiakiErrorCode android_chiaki_video_decoder_init(AndroidChiakiVideoDecoder *decoder, ChiakiLog *log, int32_t target_width, int32_t target_height, ChiakiCodec codec);
void android_chiaki_video_decoder_fini(AndroidChiakiVideoDecoder *decoder);
void android_chiaki_video_decoder_set_surface(AndroidChiakiVideoDecoder *decoder, JNIEnv *env, jobject surface);
bool android_chiaki_video_decoder_video_sample(uint8_t *buf, size_t buf_size, int32_t frames_lost, bool frame_recovered, void *user);

void android_chiaki_video_decoder_get_stats(AndroidChiakiVideoDecoder *decoder, char *out_codec_name, size_t codec_name_sz,
		uint64_t *out_frames_decoded, double *out_first_frame_ms, double *out_avg_decode_us,
		bool *out_fallback_used, uint64_t *out_surface_swaps,
		uint64_t *out_dropped_queue, uint64_t *out_dropped_output);

void android_chiaki_video_decoder_get_cadence_stats(AndroidChiakiVideoDecoder *decoder, double *out_effective_fps, uint64_t *out_low_cadence_ms);

bool android_chiaki_video_run_selftest(JNIEnv *env, jobject surface, jboolean hevc, ChiakiLog *log,
		char *out_codec_name, size_t codec_name_sz, double *out_first_frame_ms, bool *out_fallback_used);

#endif
