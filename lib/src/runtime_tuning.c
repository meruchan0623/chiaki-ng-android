// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <chiaki/runtime_tuning.h>

#include <stdatomic.h>

static atomic_int_least32_t g_reorder_timeout_us = 2000;
static atomic_bool g_fec_early_flush = true;
static atomic_int_least32_t g_audio_prefill_frames = 2;
static atomic_int_least32_t g_low_latency_mode = CHIAKI_LOW_LATENCY_MODE_VENDOR;
static atomic_int_least32_t g_audio_backend = CHIAKI_AUDIO_BACKEND_LIBOPUS;
static atomic_int_least32_t g_oboe_sharing_mode = CHIAKI_OBOE_SHARING_SHARED;
static atomic_bool g_recvmmsg_enabled = true;

CHIAKI_EXPORT void chiaki_runtime_tuning_set_reorder_timeout_us(int32_t timeout_us)
{
	if(timeout_us < 0)
		timeout_us = 0;
	if(timeout_us > 16000)
		timeout_us = 16000;
	atomic_store(&g_reorder_timeout_us, timeout_us);
}

CHIAKI_EXPORT int32_t chiaki_runtime_tuning_get_reorder_timeout_us(void)
{
	return atomic_load(&g_reorder_timeout_us);
}

CHIAKI_EXPORT void chiaki_runtime_tuning_set_fec_early_flush(bool enabled)
{
	atomic_store(&g_fec_early_flush, enabled);
}

CHIAKI_EXPORT bool chiaki_runtime_tuning_get_fec_early_flush(void)
{
	return atomic_load(&g_fec_early_flush);
}

CHIAKI_EXPORT void chiaki_runtime_tuning_set_audio_prefill_frames(int32_t frames)
{
	if(frames < 1)
		frames = 1;
	if(frames > 4)
		frames = 4;
	atomic_store(&g_audio_prefill_frames, frames);
}

CHIAKI_EXPORT int32_t chiaki_runtime_tuning_get_audio_prefill_frames(void)
{
	return atomic_load(&g_audio_prefill_frames);
}

CHIAKI_EXPORT void chiaki_runtime_tuning_set_low_latency_mode(int32_t mode)
{
	if(mode < CHIAKI_LOW_LATENCY_MODE_OFF)
		mode = CHIAKI_LOW_LATENCY_MODE_OFF;
	if(mode > CHIAKI_LOW_LATENCY_MODE_VENDOR)
		mode = CHIAKI_LOW_LATENCY_MODE_VENDOR;
	atomic_store(&g_low_latency_mode, mode);
}

CHIAKI_EXPORT int32_t chiaki_runtime_tuning_get_low_latency_mode(void)
{
	return atomic_load(&g_low_latency_mode);
}

CHIAKI_EXPORT void chiaki_runtime_tuning_set_audio_backend(int32_t backend)
{
	if(backend != CHIAKI_AUDIO_BACKEND_MEDIACODEC)
		backend = CHIAKI_AUDIO_BACKEND_LIBOPUS;
	atomic_store(&g_audio_backend, backend);
}

CHIAKI_EXPORT int32_t chiaki_runtime_tuning_get_audio_backend(void)
{
	return atomic_load(&g_audio_backend);
}

CHIAKI_EXPORT void chiaki_runtime_tuning_set_oboe_sharing_mode(int32_t mode)
{
	if(mode != CHIAKI_OBOE_SHARING_SHARED)
		mode = CHIAKI_OBOE_SHARING_EXCLUSIVE;
	atomic_store(&g_oboe_sharing_mode, mode);
}

CHIAKI_EXPORT int32_t chiaki_runtime_tuning_get_oboe_sharing_mode(void)
{
	return atomic_load(&g_oboe_sharing_mode);
}

CHIAKI_EXPORT void chiaki_runtime_tuning_set_recvmmsg_enabled(bool enabled)
{
	atomic_store(&g_recvmmsg_enabled, enabled);
}

CHIAKI_EXPORT bool chiaki_runtime_tuning_get_recvmmsg_enabled(void)
{
	return atomic_load(&g_recvmmsg_enabled);
}

CHIAKI_EXPORT bool chiaki_runtime_tuning_is_neon_fec_enabled(void)
{
#ifdef CHIAKI_NEON_FEC_ENABLED
	return true;
#else
	return false;
#endif
}
