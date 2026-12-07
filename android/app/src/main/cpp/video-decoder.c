// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include "video-decoder.h"
#include "thread-tuning.h"

#include <chiaki/runtime_tuning.h>
#include <chiaki/time.h>

#include <jni.h>
#include <dlfcn.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>
#include <android/native_window_jni.h>

#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/system_properties.h>
#include <time.h>

#define INPUT_BUFFER_TIMEOUT_US 20000
#define OUTPUT_BUFFER_TIMEOUT_US 50000

typedef media_status_t (*PFN_AMediaCodec_getName)(AMediaCodec *, char **);
typedef void (*PFN_AMediaCodec_releaseName)(AMediaCodec *, char *);
typedef media_status_t (*PFN_AMediaCodec_releaseOutputBufferAtTime)(AMediaCodec *, size_t, int64_t);

static void *android_chiaki_video_decoder_input_thread_func(void *user);
static void *android_chiaki_video_decoder_output_thread_func(void *user);
static bool is_idr_or_intra_sample(const uint8_t *buf, size_t size, ChiakiCodec codec);

static pthread_once_t g_release_at_time_once = PTHREAD_ONCE_INIT;
static PFN_AMediaCodec_releaseOutputBufferAtTime g_fn_release_at_time = NULL;

static void resolve_release_at_time(void)
{
	void *lib = dlopen("libmediandk.so", RTLD_NOW | RTLD_LOCAL);
	if(lib)
		g_fn_release_at_time = (PFN_AMediaCodec_releaseOutputBufferAtTime)dlsym(lib, "AMediaCodec_releaseOutputBufferAtTime");
}

static media_status_t release_output_buffer_immediate(AMediaCodec *codec, size_t idx)
{
	pthread_once(&g_release_at_time_once, resolve_release_at_time);
	if(g_fn_release_at_time)
	{
		struct timespec ts;
		int64_t now_ns = 0;
		if(clock_gettime(CLOCK_MONOTONIC, &ts) == 0)
			now_ns = (int64_t)ts.tv_sec * 1000000000LL + (int64_t)ts.tv_nsec;
		else
			now_ns = (int64_t)chiaki_time_now_monotonic_us() * 1000LL;
		return g_fn_release_at_time(codec, idx, now_ns);
	}
	return AMediaCodec_releaseOutputBuffer(codec, idx, true);
}

static pthread_once_t g_codec_name_once = PTHREAD_ONCE_INIT;
static PFN_AMediaCodec_getName g_fn_get_name = NULL;
static PFN_AMediaCodec_releaseName g_fn_rel_name = NULL;

static void resolve_codec_name_fns(void)
{
	void *lib = dlopen("libmediandk.so", RTLD_NOW | RTLD_LOCAL);
	if(lib)
	{
		g_fn_get_name = (PFN_AMediaCodec_getName)dlsym(lib, "AMediaCodec_getName");
		g_fn_rel_name = (PFN_AMediaCodec_releaseName)dlsym(lib, "AMediaCodec_releaseName");
	}
}

static void query_codec_name(AMediaCodec *codec, char *out, size_t out_sz, const char *fallback)
{
	if(!out || out_sz == 0)
		return;
	snprintf(out, out_sz, "%s", fallback ? fallback : "unknown");
	if(!codec)
		return;
	pthread_once(&g_codec_name_once, resolve_codec_name_fns);
	if(g_fn_get_name)
	{
		char *name = NULL;
		if(g_fn_get_name(codec, &name) == AMEDIA_OK && name)
		{
			snprintf(out, out_sz, "%s", name);
			if(g_fn_rel_name)
				g_fn_rel_name(codec, name);
		}
	}
}

static void apply_low_latency_keys(AMediaFormat *format, bool include_vendor, bool include_operating_rate)
{
	AMediaFormat_setInt32(format, "low-latency", 1);
	AMediaFormat_setInt32(format, "priority", 0);
	if(include_operating_rate)
	{
		// Use a safe high operating-rate (240fps) instead of INT16_MAX (32767), which some Qualcomm/Exynos
		// HALs reject during configure and would otherwise force a fallback that drops low-latency=1.
		AMediaFormat_setInt32(format, "operating-rate", 240);
		AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_FRAME_RATE, 60);
	}

	if(include_vendor)
	{
		AMediaFormat_setInt32(format, "vendor.qti-ext-dec-low-latency.enable", 1);
		AMediaFormat_setInt32(format, "vendor.qti-ext-dec-picture-order.enable", 1);
		AMediaFormat_setInt32(format, "vendor.low-latency.enable", 1);
		AMediaFormat_setInt32(format, "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1);
		AMediaFormat_setInt32(format, "vendor.rtc-ext-dec-low-latency.enable", 1);
	}
}

static pthread_once_t g_mtk_hw_once = PTHREAD_ONCE_INIT;
static bool g_is_mediatek_hw = false;

static void detect_mediatek_hw(void)
{
	char val[PROP_VALUE_MAX] = { 0 };
	const char *props[] = { "ro.hardware", "ro.board.platform", "ro.soc.manufacturer" };
	for(size_t i = 0; i < sizeof(props) / sizeof(props[0]); i++)
	{
		if(__system_property_get(props[i], val) > 0)
		{
			if(strncasecmp(val, "mt", 2) == 0 || strcasestr(val, "mediatek") != NULL)
			{
				g_is_mediatek_hw = true;
				return;
			}
		}
	}
}

static const char *mtk_low_latency_codec_name(const char *mime)
{
	if(!mime)
		return NULL;
	pthread_once(&g_mtk_hw_once, detect_mediatek_hw);
	if(!g_is_mediatek_hw)
		return NULL;
	if(strcmp(mime, "video/hevc") == 0)
		return "c2.mtk.hevc.decoder.lowlatency";
	if(strcmp(mime, "video/avc") == 0)
		return "c2.mtk.avc.decoder.lowlatency";
	return NULL;
}

static bool configure_and_start_codec(AMediaCodec **codec_io, ANativeWindow *window, const char *mime,
		int32_t width, int32_t height, ChiakiLog *log, char *out_name, size_t out_name_sz, bool *out_fallback_used)
{
	*out_fallback_used = false;
	int32_t ll_mode = chiaki_runtime_tuning_get_low_latency_mode();
	const char *mtk_ll_name = (ll_mode >= CHIAKI_LOW_LATENCY_MODE_STANDARD) ? mtk_low_latency_codec_name(mime) : NULL;

	// Tiered fallback so rejecting operating-rate or a vendor key never strips standard low-latency=1:
	// Attempt 0: Explicit MediaTek lowlatency Codec2 instance (when available & ll_mode >= standard)
	// Attempt 1: Default decoder + vendor low-latency keys + safe operating-rate (when ll_mode >= vendor)
	// Attempt 2: Default decoder + standard low-latency=1 & priority=0 only (when ll_mode >= standard)
	// Attempt 3: Plain standard format fallback (no low-latency keys)
	for(int attempt = 0; attempt < 4; attempt++)
	{
		if(attempt == 0 && !mtk_ll_name)
			continue;
		if(attempt == 1 && ll_mode < CHIAKI_LOW_LATENCY_MODE_VENDOR)
			continue;
		if(attempt == 2 && ll_mode < CHIAKI_LOW_LATENCY_MODE_STANDARD)
			continue;

		AMediaCodec *codec = (attempt == 0 && mtk_ll_name)
			? AMediaCodec_createCodecByName(mtk_ll_name)
			: AMediaCodec_createDecoderByType(mime);
		if(!codec)
		{
			if(attempt == 0)
				continue;
			CHIAKI_LOGE(log, "Failed to create AMediaCodec for mime type %s", mime);
			return false;
		}

		AMediaFormat *format = AMediaFormat_new();
		AMediaFormat_setString(format, AMEDIAFORMAT_KEY_MIME, mime);
		AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_WIDTH, width);
		AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_HEIGHT, height);
		if(attempt == 0)
			apply_low_latency_keys(format, ll_mode >= CHIAKI_LOW_LATENCY_MODE_VENDOR, true);
		else if(attempt == 1)
			apply_low_latency_keys(format, true, true);
		else if(attempt == 2)
			apply_low_latency_keys(format, false, false);
		else if(ll_mode > CHIAKI_LOW_LATENCY_MODE_OFF)
			*out_fallback_used = true;

		media_status_t r = AMediaCodec_configure(codec, format, window, NULL, 0);
		if(r == AMEDIA_OK)
			r = AMediaCodec_start(codec);
		AMediaFormat_delete(format);

		if(r == AMEDIA_OK)
		{
			query_codec_name(codec, out_name, out_name_sz, (attempt == 0 && mtk_ll_name) ? mtk_ll_name : mime);
			CHIAKI_LOGI(log, "AMediaCodec started (%s, mode=%d, attempt=%d, fallback=%d)",
					out_name, ll_mode, attempt, *out_fallback_used ? 1 : 0);
			*codec_io = codec;
			return true;
		}

		CHIAKI_LOGW(log, "AMediaCodec configure/start attempt %d failed (%d), %s",
				attempt, (int)r, attempt < 3 ? "retrying next candidate" : "giving up");
		AMediaCodec_delete(codec);
	}
	return false;
}

static void clear_queue_locked(AndroidChiakiVideoDecoder *decoder)
{
	decoder->queue_head = 0;
	decoder->queue_tail = 0;
	decoder->queue_count = 0;
}

static bool enqueue_frame_locked(AndroidChiakiVideoDecoder *decoder, const uint8_t *buf, size_t buf_size, bool is_config, bool is_idr)
{
	if(decoder->shutdown_input)
		return false;

	// Cap queued non-config backlog to 2 frames (~33ms max) so high-bitrate bursts never build display lag.
	// Never silently drop a queued P-frame while returning true, or videoreceiver will record it as a valid DPB reference.
	size_t max_active_queue = is_config ? VIDEO_DECODER_QUEUE_CAP : 2;
	if(decoder->queue_count >= max_active_queue)
	{
		if(!is_config && is_idr)
		{
			// Incoming IDR resets the decoder DPB: safely drop all stale non-config frames ahead of it.
			while(decoder->queue_count > 0 && !decoder->queue[decoder->queue_head].is_config)
			{
				decoder->queue_head = (decoder->queue_head + 1) % VIDEO_DECODER_QUEUE_CAP;
				decoder->queue_count--;
				chiaki_mutex_lock(&decoder->stats_mutex);
				decoder->frames_dropped_queue++;
				chiaki_mutex_unlock(&decoder->stats_mutex);
			}
		}
		if(decoder->queue_count >= max_active_queue)
		{
			chiaki_mutex_lock(&decoder->stats_mutex);
			decoder->frames_dropped_queue++;
			chiaki_mutex_unlock(&decoder->stats_mutex);
			// Return false for non-config frames so videoreceiver does not register this dropped frame as a DPB reference.
			return is_config;
		}
	}

	AndroidChiakiVideoFrameSlot *slot = &decoder->queue[decoder->queue_tail];
	if(slot->capacity < buf_size)
	{
		uint8_t *nb = realloc(slot->buf, buf_size);
		if(!nb)
			return false;
		slot->buf = nb;
		slot->capacity = buf_size;
	}
	memcpy(slot->buf, buf, buf_size);
	slot->size = buf_size;
	slot->enqueue_us = (int64_t)chiaki_time_now_monotonic_us();
	slot->is_config = is_config;
	if(decoder->first_enqueue_us == 0 && !is_config)
		decoder->first_enqueue_us = slot->enqueue_us;

	decoder->queue_tail = (decoder->queue_tail + 1) % VIDEO_DECODER_QUEUE_CAP;
	decoder->queue_count++;
	chiaki_cond_signal(&decoder->queue_cond);
	return true;
}

/**
 * Must be called with decoder->codec_mutex held. Temporarily unlocks codec_mutex
 * while joining threads, then re-acquires codec_mutex before returning.
 */
static void kill_decoder_locked(AndroidChiakiVideoDecoder *decoder)
{
	AMediaCodec *codec = decoder->codec;
	if(!codec)
		return;

	atomic_store(&decoder->shutdown_output, true);
	bool need_join_output = decoder->output_thread_running;
	ChiakiThread out_thread = decoder->output_thread;
	decoder->output_thread_running = false;
	decoder->codec = NULL;

	chiaki_mutex_lock(&decoder->stats_mutex);
	memset(decoder->pts_tag, 0, sizeof(decoder->pts_tag));
	memset(decoder->pts_enqueue_us, 0, sizeof(decoder->pts_enqueue_us));
	chiaki_mutex_unlock(&decoder->stats_mutex);

	// Signal input thread to pause feeding while codec stops
	chiaki_mutex_unlock(&decoder->codec_mutex);

	if(need_join_output)
		chiaki_thread_join(&out_thread, NULL);

	decoder->output_codec = NULL;
	AMediaCodec_stop(codec);
	AMediaCodec_delete(codec);

	chiaki_mutex_lock(&decoder->codec_mutex);
	atomic_store(&decoder->shutdown_output, false);
}

ChiakiErrorCode android_chiaki_video_decoder_init(AndroidChiakiVideoDecoder *decoder, ChiakiLog *log, int32_t target_width, int32_t target_height, ChiakiCodec codec)
{
	memset(decoder, 0, sizeof(*decoder));
	decoder->log = log;
	decoder->target_width = target_width;
	decoder->target_height = target_height;
	decoder->target_codec = codec;
	decoder->timestamp_cur = 1;
	chiaki_video_cadence_init(&decoder->cadence);
	snprintf(decoder->codec_name, sizeof(decoder->codec_name), "%s", "uninitialized");

	ChiakiErrorCode err = chiaki_mutex_init(&decoder->codec_mutex, false);
	if(err != CHIAKI_ERR_SUCCESS)
		return err;
	err = chiaki_mutex_init(&decoder->queue_mutex, false);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		chiaki_mutex_fini(&decoder->codec_mutex);
		return err;
	}
	err = chiaki_cond_init(&decoder->queue_cond);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		chiaki_mutex_fini(&decoder->queue_mutex);
		chiaki_mutex_fini(&decoder->codec_mutex);
		return err;
	}
	err = chiaki_mutex_init(&decoder->stats_mutex, false);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		chiaki_cond_fini(&decoder->queue_cond);
		chiaki_mutex_fini(&decoder->queue_mutex);
		chiaki_mutex_fini(&decoder->codec_mutex);
		return err;
	}

	decoder->shutdown_input = false;
	if(chiaki_thread_create(&decoder->input_thread, android_chiaki_video_decoder_input_thread_func, decoder) == CHIAKI_ERR_SUCCESS)
		decoder->input_thread_running = true;

	return CHIAKI_ERR_SUCCESS;
}

void android_chiaki_video_decoder_fini(AndroidChiakiVideoDecoder *decoder)
{
	chiaki_mutex_lock(&decoder->queue_mutex);
	decoder->shutdown_input = true;
	chiaki_cond_broadcast(&decoder->queue_cond);
	chiaki_mutex_unlock(&decoder->queue_mutex);

	if(decoder->input_thread_running)
	{
		chiaki_thread_join(&decoder->input_thread, NULL);
		decoder->input_thread_running = false;
	}

	chiaki_mutex_lock(&decoder->codec_mutex);
	if(decoder->codec)
		kill_decoder_locked(decoder);
	if(decoder->window)
	{
		ANativeWindow_release(decoder->window);
		decoder->window = NULL;
	}
	chiaki_mutex_unlock(&decoder->codec_mutex);

	for(size_t i = 0; i < VIDEO_DECODER_QUEUE_CAP; i++)
		free(decoder->queue[i].buf);
	free(decoder->config_buf);
	decoder->config_buf = NULL;

	chiaki_mutex_fini(&decoder->stats_mutex);
	chiaki_cond_fini(&decoder->queue_cond);
	chiaki_mutex_fini(&decoder->queue_mutex);
	chiaki_mutex_fini(&decoder->codec_mutex);
}

void android_chiaki_video_decoder_set_surface(AndroidChiakiVideoDecoder *decoder, JNIEnv *env, jobject surface)
{
	chiaki_mutex_lock(&decoder->codec_mutex);

	if(!surface)
	{
		chiaki_mutex_lock(&decoder->queue_mutex);
		clear_queue_locked(decoder);
		chiaki_mutex_unlock(&decoder->queue_mutex);
		if(decoder->codec)
		{
			kill_decoder_locked(decoder);
			CHIAKI_LOGI(decoder->log, "Decoder shut down after surface was removed");
		}
		if(decoder->window)
		{
			ANativeWindow_release(decoder->window);
			decoder->window = NULL;
		}
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}

	if(decoder->codec)
	{
#if __ANDROID_API__ >= 23
		CHIAKI_LOGI(decoder->log, "Video decoder already initialized, swapping surface");
		ANativeWindow *new_window = ANativeWindow_fromSurface(env, surface);
		if(new_window)
		{
			if(AMediaCodec_setOutputSurface(decoder->codec, new_window) == AMEDIA_OK)
			{
				if(decoder->window)
					ANativeWindow_release(decoder->window);
				decoder->window = new_window;
				decoder->surface_swaps++;
			}
			else
			{
				CHIAKI_LOGW(decoder->log, "AMediaCodec_setOutputSurface failed, recreating codec");
				ANativeWindow_release(new_window);
				kill_decoder_locked(decoder);
			}
		}
#endif
		if(decoder->codec)
		{
			chiaki_mutex_unlock(&decoder->codec_mutex);
			return;
		}
	}

	if(decoder->window)
	{
		ANativeWindow_release(decoder->window);
		decoder->window = NULL;
	}
	decoder->window = ANativeWindow_fromSurface(env, surface);
	if(!decoder->window)
	{
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}

	const char *mime = chiaki_codec_is_h265(decoder->target_codec) ? "video/hevc" : "video/avc";
	CHIAKI_LOGI(decoder->log, "Initializing decoder with mime %s", mime);

	if(!configure_and_start_codec(&decoder->codec, decoder->window, mime,
			decoder->target_width, decoder->target_height, decoder->log,
			decoder->codec_name, sizeof(decoder->codec_name), &decoder->configure_fallback_used))
	{
		ANativeWindow_release(decoder->window);
		decoder->window = NULL;
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}

	decoder->output_codec = decoder->codec;
	atomic_store(&decoder->shutdown_output, false);
	if(chiaki_thread_create(&decoder->output_thread, android_chiaki_video_decoder_output_thread_func, decoder) != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(decoder->log, "Failed to create output thread for AMediaCodec");
		AMediaCodec_stop(decoder->codec);
		AMediaCodec_delete(decoder->codec);
		decoder->codec = NULL;
		ANativeWindow_release(decoder->window);
		decoder->window = NULL;
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}
	decoder->output_thread_running = true;

	// Replay cached SPS/PPS/VPS config header if decoder was recreated after surface swap
	if(decoder->config_buf && decoder->config_size > 0)
	{
		chiaki_mutex_lock(&decoder->queue_mutex);
		clear_queue_locked(decoder);
		enqueue_frame_locked(decoder, decoder->config_buf, decoder->config_size, true, false);
		chiaki_mutex_unlock(&decoder->queue_mutex);
	}

	chiaki_mutex_unlock(&decoder->codec_mutex);
}

static bool is_codec_config_sample(const uint8_t *buf, size_t size, ChiakiCodec codec)
{
	if(!buf || size < 5 || size > 2048)
		return false;
	if(buf[0] == 0x00 && buf[1] == 0x00 && buf[2] == 0x00 && buf[3] == 0x01)
	{
		if(chiaki_codec_is_h265(codec))
		{
			uint8_t nalu_type = (buf[4] >> 1) & 0x3f;
			return nalu_type == 32 || nalu_type == 33 || nalu_type == 34; // VPS/SPS/PPS
		}
		else
		{
			uint8_t nalu_type = buf[4] & 0x1f;
			return nalu_type == 7 || nalu_type == 8; // SPS/PPS
		}
	}
	return false;
}

static bool is_idr_or_intra_sample(const uint8_t *buf, size_t size, ChiakiCodec codec)
{
	if(!buf || size < 4)
		return false;
	size_t scan_len = size < 256 ? size : 256;
	bool is_hevc = chiaki_codec_is_h265(codec);
	for(size_t i = 0; i + 3 < scan_len; i++)
	{
		size_t sc_len = 0;
		if(buf[i] == 0x00 && buf[i + 1] == 0x00)
		{
			if(buf[i + 2] == 0x01)
				sc_len = 3;
			else if(i + 4 < scan_len && buf[i + 2] == 0x00 && buf[i + 3] == 0x01)
				sc_len = 4;
		}
		if(sc_len == 0)
			continue;
		size_t nalu_idx = i + sc_len;
		if(nalu_idx >= scan_len)
			break;
		if(is_hevc)
		{
			uint8_t nalu_type = (buf[nalu_idx] >> 1) & 0x3f;
			if(nalu_type >= 16 && nalu_type <= 21)
				return true;
		}
		else
		{
			uint8_t nalu_type = buf[nalu_idx] & 0x1f;
			if(nalu_type == 5)
				return true;
		}
		i = nalu_idx;
	}
	return false;
}

bool android_chiaki_video_decoder_video_sample(uint8_t *buf, size_t buf_size, int32_t frames_lost, bool frame_recovered, void *user)
{
	(void)frames_lost;
	(void)frame_recovered;
	AndroidChiakiVideoDecoder *decoder = user;
	if(!decoder || !buf || buf_size == 0)
		return false;

	bool is_config = is_codec_config_sample(buf, buf_size, decoder->target_codec);
	bool is_idr = false;
	if(is_config)
	{
		chiaki_mutex_lock(&decoder->codec_mutex);
		uint8_t *nb = realloc(decoder->config_buf, buf_size);
		if(nb)
		{
			memcpy(nb, buf, buf_size);
			decoder->config_buf = nb;
			decoder->config_size = buf_size;
		}
		chiaki_mutex_unlock(&decoder->codec_mutex);
	}
	else
	{
		is_idr = is_idr_or_intra_sample(buf, buf_size, decoder->target_codec);
		int64_t now_us = (int64_t)chiaki_time_now_monotonic_us();
		chiaki_mutex_lock(&decoder->stats_mutex);
		chiaki_video_cadence_record(&decoder->cadence, buf_size, is_idr, now_us);
		chiaki_mutex_unlock(&decoder->stats_mutex);
	}

	chiaki_mutex_lock(&decoder->queue_mutex);
	bool ok = enqueue_frame_locked(decoder, buf, buf_size, is_config, is_idr);
	chiaki_mutex_unlock(&decoder->queue_mutex);
	return ok;
}

static void feed_sample_to_codec(AndroidChiakiVideoDecoder *decoder, const uint8_t *buf, size_t buf_size, uint32_t flags, int64_t enqueue_us)
{
	chiaki_mutex_lock(&decoder->codec_mutex);
	AMediaCodec *codec = decoder->codec;
	if(!codec)
	{
		chiaki_mutex_unlock(&decoder->codec_mutex);
		return;
	}

	while(buf_size > 0 && decoder->codec == codec && !atomic_load(&decoder->shutdown_output))
	{
		ssize_t codec_buf_index = AMediaCodec_dequeueInputBuffer(codec, INPUT_BUFFER_TIMEOUT_US);
		if(codec_buf_index < 0)
			break;

		size_t codec_buf_size = 0;
		uint8_t *codec_buf = AMediaCodec_getInputBuffer(codec, (size_t)codec_buf_index, &codec_buf_size);
		if(!codec_buf || codec_buf_size == 0)
			break;

		size_t codec_sample_size = buf_size > codec_buf_size ? codec_buf_size : buf_size;
		memcpy(codec_buf, buf, codec_sample_size);
		uint64_t pts = decoder->timestamp_cur++;
		if(pts == 0)
			pts = decoder->timestamp_cur++;
		if(flags == 0 && enqueue_us > 0)
		{
			chiaki_mutex_lock(&decoder->stats_mutex);
			size_t ring_idx = (size_t)(pts & (VIDEO_DECODER_PTS_RING_SIZE - 1));
			decoder->pts_tag[ring_idx] = pts;
			decoder->pts_enqueue_us[ring_idx] = enqueue_us;
			chiaki_mutex_unlock(&decoder->stats_mutex);
		}
		media_status_t r = AMediaCodec_queueInputBuffer(codec, (size_t)codec_buf_index, 0, codec_sample_size, pts, flags);
		if(r != AMEDIA_OK)
			CHIAKI_LOGE(decoder->log, "AMediaCodec_queueInputBuffer() failed: %d", (int)r);

		buf += codec_sample_size;
		buf_size -= codec_sample_size;
	}
	chiaki_mutex_unlock(&decoder->codec_mutex);
}

static void *android_chiaki_video_decoder_input_thread_func(void *user)
{
	AndroidChiakiVideoDecoder *decoder = user;
	android_chiaki_tune_current_thread("chiaki-vdec-in", -8, true);

	uint8_t *swap_buf = NULL;
	size_t swap_cap = 0;

	while(true)
	{
		chiaki_mutex_lock(&decoder->queue_mutex);
		while(decoder->queue_count == 0 && !decoder->shutdown_input)
			chiaki_cond_wait(&decoder->queue_cond, &decoder->queue_mutex);

		if(decoder->shutdown_input)
		{
			chiaki_mutex_unlock(&decoder->queue_mutex);
			break;
		}

		AndroidChiakiVideoFrameSlot *slot = &decoder->queue[decoder->queue_head];
		size_t frame_size = slot->size;
		int64_t enqueue_us = slot->enqueue_us;
		bool is_config = slot->is_config;

		// Swap buffer pointers with the slot to avoid a redundant per-frame memcpy
		uint8_t *frame_buf = slot->buf;
		size_t frame_cap = slot->capacity;
		slot->buf = swap_buf;
		slot->capacity = swap_cap;
		slot->size = 0;
		swap_buf = frame_buf;
		swap_cap = frame_cap;

		decoder->queue_head = (decoder->queue_head + 1) % VIDEO_DECODER_QUEUE_CAP;
		decoder->queue_count--;
		chiaki_mutex_unlock(&decoder->queue_mutex);

		if(swap_buf && frame_size > 0)
			feed_sample_to_codec(decoder, swap_buf, frame_size, is_config ? AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG : 0, enqueue_us);
	}

	free(swap_buf);
	return NULL;
}

static void *android_chiaki_video_decoder_output_thread_func(void *user)
{
	AndroidChiakiVideoDecoder *decoder = user;
	android_chiaki_tune_current_thread("chiaki-vdec-out", -8, true);

	AMediaCodec *codec = decoder->output_codec;
	if(!codec)
		return NULL;

	while(!atomic_load(&decoder->shutdown_output))
	{
		AMediaCodecBufferInfo info;
		ssize_t status = AMediaCodec_dequeueOutputBuffer(codec, &info, OUTPUT_BUFFER_TIMEOUT_US);
		if(status >= 0)
		{
			ssize_t latest_idx = status;
			AMediaCodecBufferInfo latest_info = info;
			bool saw_eos = (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0;
			uint64_t skipped_stale = 0;

			// Drain all immediately available decoded frames (timeout=0) and render only the latest,
			// matching desktop chiaki_ffmpeg_decoder_pull_frame() catch-up behavior.
			while(!saw_eos && !atomic_load(&decoder->shutdown_output))
			{
				AMediaCodecBufferInfo next_info;
				ssize_t next_status = AMediaCodec_dequeueOutputBuffer(codec, &next_info, 0);
				if(next_status >= 0)
				{
					AMediaCodec_releaseOutputBuffer(codec, (size_t)latest_idx, false);
					if(latest_info.size != 0)
						skipped_stale++;
					latest_idx = next_status;
					latest_info = next_info;
					if(next_info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM)
						saw_eos = true;
				}
				else if(next_status == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED
						|| next_status == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED)
				{
					continue;
				}
				else
				{
					break;
				}
			}

			bool render = latest_info.size != 0;
			int64_t now_us = (int64_t)chiaki_time_now_monotonic_us();
			if(render)
				release_output_buffer_immediate(codec, (size_t)latest_idx);
			else
				AMediaCodec_releaseOutputBuffer(codec, (size_t)latest_idx, false);

			if(render)
			{
				int64_t actual_decode_us = 0;
				chiaki_mutex_lock(&decoder->stats_mutex);
				decoder->frames_decoded++;
				decoder->frames_dropped_output += skipped_stale;
				if(decoder->first_frame_latency_ms <= 0.0 && decoder->first_enqueue_us > 0)
					decoder->first_frame_latency_ms = (double)(now_us - decoder->first_enqueue_us) / 1000.0;
				uint64_t out_pts = (uint64_t)latest_info.presentationTimeUs;
				if(out_pts > 0)
				{
					size_t ring_idx = (size_t)(out_pts & (VIDEO_DECODER_PTS_RING_SIZE - 1));
					if(decoder->pts_tag[ring_idx] == out_pts && decoder->pts_enqueue_us[ring_idx] > 0)
					{
						int64_t decode_us = now_us - decoder->pts_enqueue_us[ring_idx];
						if(decode_us >= 0 && decode_us < 2000000)
						{
							actual_decode_us = decode_us;
							decoder->avg_decode_us = (decoder->avg_decode_us <= 0.0)
								? (double)decode_us
								: (decoder->avg_decode_us * 0.85 + (double)decode_us * 0.15);
						}
					}
				}
				if(actual_decode_us <= 0 && decoder->avg_decode_us > 0.0)
					actual_decode_us = (int64_t)decoder->avg_decode_us;
				chiaki_mutex_unlock(&decoder->stats_mutex);

				if(actual_decode_us > 0)
				{
					int64_t clamped_us = actual_decode_us;
					if(clamped_us < 1000)
						clamped_us = 1000;
					else if(clamped_us > 33333)
						clamped_us = 33333;
					android_chiaki_adpf_report_actual_ns(clamped_us * 1000LL);
				}
			}
			else if(skipped_stale > 0)
			{
				chiaki_mutex_lock(&decoder->stats_mutex);
				decoder->frames_dropped_output += skipped_stale;
				chiaki_mutex_unlock(&decoder->stats_mutex);
			}
			if(saw_eos)
			{
				CHIAKI_LOGI(decoder->log, "AMediaCodec reported EOS");
				break;
			}
		}
	}

	CHIAKI_LOGI(decoder->log, "Video Decoder Output Thread exiting");
	return NULL;
}

void android_chiaki_video_decoder_get_stats(AndroidChiakiVideoDecoder *decoder, char *out_codec_name, size_t codec_name_sz,
		uint64_t *out_frames_decoded, double *out_first_frame_ms, double *out_avg_decode_us,
		bool *out_fallback_used, uint64_t *out_surface_swaps,
		uint64_t *out_dropped_queue, uint64_t *out_dropped_output)
{
	if(!decoder)
		return;
	if(out_codec_name && codec_name_sz > 0)
		snprintf(out_codec_name, codec_name_sz, "%s", decoder->codec_name);
	chiaki_mutex_lock(&decoder->stats_mutex);
	if(out_frames_decoded) *out_frames_decoded = decoder->frames_decoded;
	if(out_first_frame_ms) *out_first_frame_ms = decoder->first_frame_latency_ms;
	if(out_avg_decode_us) *out_avg_decode_us = decoder->avg_decode_us;
	if(out_dropped_queue) *out_dropped_queue = decoder->frames_dropped_queue;
	if(out_dropped_output) *out_dropped_output = decoder->frames_dropped_output;
	chiaki_mutex_unlock(&decoder->stats_mutex);
	if(out_fallback_used) *out_fallback_used = decoder->configure_fallback_used;
	if(out_surface_swaps) *out_surface_swaps = decoder->surface_swaps;
}

void android_chiaki_video_decoder_get_cadence_stats(AndroidChiakiVideoDecoder *decoder, double *out_effective_fps, uint64_t *out_low_cadence_ms)
{
	if(!decoder)
	{
		if(out_effective_fps) *out_effective_fps = -1.0;
		if(out_low_cadence_ms) *out_low_cadence_ms = 0;
		return;
	}

	int64_t now_us = (int64_t)chiaki_time_now_monotonic_us();
	ChiakiVideoCadenceSnapshot snap;
	chiaki_mutex_lock(&decoder->stats_mutex);
	chiaki_video_cadence_snapshot(&decoder->cadence, now_us, &snap);
	chiaki_mutex_unlock(&decoder->stats_mutex);

	if(out_effective_fps) *out_effective_fps = snap.effective_fps;
	if(out_low_cadence_ms) *out_low_cadence_ms = snap.low_cadence_ms;
}

// Minimal valid 64x64 H.264 Baseline Annex-B SPS + PPS + IDR
static const uint8_t SELFTEST_H264_CSD[] = {
	0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0xc0, 0x1e, 0xd9, 0x04, 0x11, 0xfe, 0x11, 0x00, 0x00, 0x03,
	0x00, 0x01, 0x00, 0x00, 0x03, 0x00, 0x3c, 0x8f, 0x14, 0x2a, 0x80,
	0x00, 0x00, 0x00, 0x01, 0x68, 0xcb, 0x83, 0xcb, 0x20
};
static const uint8_t SELFTEST_H264_IDR[] = {
	0x00, 0x00, 0x00, 0x01, 0x65, 0x88, 0x84, 0x21, 0xa0, 0x00, 0x7f, 0xfe, 0x00, 0x00, 0x03, 0x00,
	0x01, 0x00, 0x00, 0x03, 0x00, 0x01, 0x00, 0x00, 0x03, 0x00, 0x01
};

// Minimal valid 64x64 HEVC Main Annex-B VPS + SPS + PPS + IDR
static const uint8_t SELFTEST_HEVC_CSD[] = {
	0x00, 0x00, 0x00, 0x01, 0x40, 0x01, 0x0c, 0x01, 0xff, 0xff, 0x01, 0x60, 0x00, 0x00, 0x03, 0x00,
	0x90, 0x00, 0x00, 0x03, 0x00, 0x00, 0x03, 0x00, 0x3c, 0x95, 0x98, 0x09,
	0x00, 0x00, 0x00, 0x01, 0x42, 0x01, 0x01, 0x01, 0x60, 0x00, 0x00, 0x03, 0x00, 0x90, 0x00, 0x00,
	0x03, 0x00, 0x00, 0x03, 0x00, 0x3c, 0xa0, 0x08, 0x08, 0x04, 0x07, 0x96, 0xbb, 0x93, 0x24, 0xaa,
	0x80,
	0x00, 0x00, 0x00, 0x01, 0x44, 0x01, 0xc1, 0x73, 0xd1, 0x89
};
static const uint8_t SELFTEST_HEVC_IDR[] = {
	0x00, 0x00, 0x00, 0x01, 0x26, 0x01, 0xaf, 0x08, 0x40, 0x00, 0x7f, 0xff
};

bool android_chiaki_video_run_selftest(JNIEnv *env, jobject surface, jboolean hevc, ChiakiLog *log,
		char *out_codec_name, size_t codec_name_sz, double *out_first_frame_ms, bool *out_fallback_used)
{
	if(!surface)
		return false;
	ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
	if(!window)
		return false;

	const char *mime = hevc ? "video/hevc" : "video/avc";
	AMediaCodec *codec = NULL;
	bool fallback_used = false;
	if(!configure_and_start_codec(&codec, window, mime, 64, 64, log, out_codec_name, codec_name_sz, &fallback_used))
	{
		ANativeWindow_release(window);
		return false;
	}
	if(out_fallback_used)
		*out_fallback_used = fallback_used;

	const uint8_t *csd = hevc ? SELFTEST_HEVC_CSD : SELFTEST_H264_CSD;
	size_t csd_sz = hevc ? sizeof(SELFTEST_HEVC_CSD) : sizeof(SELFTEST_H264_CSD);
	const uint8_t *idr = hevc ? SELFTEST_HEVC_IDR : SELFTEST_H264_IDR;
	size_t idr_sz = hevc ? sizeof(SELFTEST_HEVC_IDR) : sizeof(SELFTEST_H264_IDR);

	int64_t t0_us = (int64_t)chiaki_time_now_monotonic_us();
	ssize_t idx = AMediaCodec_dequeueInputBuffer(codec, 50000);
	if(idx >= 0)
	{
		size_t cap = 0;
		uint8_t *buf = AMediaCodec_getInputBuffer(codec, (size_t)idx, &cap);
		if(buf && cap >= csd_sz)
		{
			memcpy(buf, csd, csd_sz);
			AMediaCodec_queueInputBuffer(codec, (size_t)idx, 0, csd_sz, 0, AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG);
		}
	}

	idx = AMediaCodec_dequeueInputBuffer(codec, 50000);
	if(idx >= 0)
	{
		size_t cap = 0;
		uint8_t *buf = AMediaCodec_getInputBuffer(codec, (size_t)idx, &cap);
		if(buf && cap >= idr_sz)
		{
			memcpy(buf, idr, idr_sz);
			AMediaCodec_queueInputBuffer(codec, (size_t)idx, 0, idr_sz, 16666, 0);
		}
	}

	// Queue EOS so decoder flushes any buffered frame cleanly
	idx = AMediaCodec_dequeueInputBuffer(codec, 50000);
	if(idx >= 0)
		AMediaCodec_queueInputBuffer(codec, (size_t)idx, 0, 0, 33333, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);

	bool got_frame = false;
	double first_ms = 0.0;
	for(int i = 0; i < 20; i++)
	{
		AMediaCodecBufferInfo info;
		ssize_t out_idx = AMediaCodec_dequeueOutputBuffer(codec, &info, 25000);
		if(out_idx >= 0)
		{
			int64_t t1_us = (int64_t)chiaki_time_now_monotonic_us();
			if(info.size > 0 && !got_frame)
			{
				got_frame = true;
				first_ms = (double)(t1_us - t0_us) / 1000.0;
			}
			AMediaCodec_releaseOutputBuffer(codec, (size_t)out_idx, info.size > 0);
			if(info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM)
				break;
		}
	}
	if(!got_frame)
		first_ms = (double)((int64_t)chiaki_time_now_monotonic_us() - t0_us) / 1000.0;
	if(out_first_frame_ms)
		*out_first_frame_ms = first_ms;

	AMediaCodec_stop(codec);
	AMediaCodec_delete(codec);
	ANativeWindow_release(window);
	return true;
}
