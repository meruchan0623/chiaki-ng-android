// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_JNI_AUDIO_OUTPUT_H
#define CHIAKI_JNI_AUDIO_OUTPUT_H

#include <chiaki/log.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct android_chiaki_audio_stats_t
{
	char audio_api[24];
	char sharing_mode[24];
	int32_t frames_per_burst;
	int32_t buffer_size_frames;
	int32_t sample_rate;
	int32_t channels;
	uint64_t xrun_count;
	uint64_t reopen_count;
} AndroidChiakiAudioStats;

void *android_chiaki_audio_output_new(ChiakiLog *log);
void android_chiaki_audio_output_free(void *audio_output);
void android_chiaki_audio_output_settings(uint32_t channels, uint32_t rate, void *audio_output);
void android_chiaki_audio_output_frame(int16_t *buf, size_t samples_count, void *audio_output);
void android_chiaki_audio_output_get_stats(void *audio_output, AndroidChiakiAudioStats *out_stats);
bool android_chiaki_audio_run_selftest(ChiakiLog *log, AndroidChiakiAudioStats *out_stats, double *out_open_ms);

#ifdef __cplusplus
}
#endif

#endif //CHIAKI_JNI_AUDIO_OUTPUT_H
