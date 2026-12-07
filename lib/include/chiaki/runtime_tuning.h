// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_RUNTIME_TUNING_H
#define CHIAKI_RUNTIME_TUNING_H

#include "common.h"

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum chiaki_low_latency_mode_t
{
	CHIAKI_LOW_LATENCY_MODE_OFF = 0,
	CHIAKI_LOW_LATENCY_MODE_STANDARD = 1,
	CHIAKI_LOW_LATENCY_MODE_VENDOR = 2,
} ChiakiLowLatencyMode;

typedef enum chiaki_audio_backend_t
{
	CHIAKI_AUDIO_BACKEND_LIBOPUS = 0,
	CHIAKI_AUDIO_BACKEND_MEDIACODEC = 1,
} ChiakiAudioBackend;

typedef enum chiaki_oboe_sharing_mode_t
{
	CHIAKI_OBOE_SHARING_EXCLUSIVE = 0,
	CHIAKI_OBOE_SHARING_SHARED = 1,
} ChiakiOboeSharingMode;

CHIAKI_EXPORT void chiaki_runtime_tuning_set_reorder_timeout_us(int32_t timeout_us);
CHIAKI_EXPORT int32_t chiaki_runtime_tuning_get_reorder_timeout_us(void);

CHIAKI_EXPORT void chiaki_runtime_tuning_set_fec_early_flush(bool enabled);
CHIAKI_EXPORT bool chiaki_runtime_tuning_get_fec_early_flush(void);

CHIAKI_EXPORT void chiaki_runtime_tuning_set_audio_prefill_frames(int32_t frames);
CHIAKI_EXPORT int32_t chiaki_runtime_tuning_get_audio_prefill_frames(void);

CHIAKI_EXPORT void chiaki_runtime_tuning_set_low_latency_mode(int32_t mode);
CHIAKI_EXPORT int32_t chiaki_runtime_tuning_get_low_latency_mode(void);

CHIAKI_EXPORT void chiaki_runtime_tuning_set_audio_backend(int32_t backend);
CHIAKI_EXPORT int32_t chiaki_runtime_tuning_get_audio_backend(void);

CHIAKI_EXPORT void chiaki_runtime_tuning_set_oboe_sharing_mode(int32_t mode);
CHIAKI_EXPORT int32_t chiaki_runtime_tuning_get_oboe_sharing_mode(void);

CHIAKI_EXPORT void chiaki_runtime_tuning_set_recvmmsg_enabled(bool enabled);
CHIAKI_EXPORT bool chiaki_runtime_tuning_get_recvmmsg_enabled(void);

CHIAKI_EXPORT bool chiaki_runtime_tuning_is_neon_fec_enabled(void);

#ifdef __cplusplus
}
#endif

#endif // CHIAKI_RUNTIME_TUNING_H
