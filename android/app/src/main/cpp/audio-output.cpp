// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include "audio-output.h"

#include "spsc-ring-buffer.h"
#include "thread-tuning.h"

#include <chiaki/log.h>
#include <chiaki/runtime_tuning.h>
#include <chiaki/time.h>

#include <oboe/Oboe.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <stdio.h>
#include <string.h>
#include <thread>

struct AudioOutput;

class AudioOutputCallback: public oboe::AudioStreamCallback
{
private:
	AudioOutput *audio_output;

public:
	explicit AudioOutputCallback(AudioOutput *audio_output) : audio_output(audio_output) {}
	oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *audioData, int32_t numFrames) override;
	void onErrorBeforeClose(oboe::AudioStream *stream, oboe::Result error) override;
	void onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error) override;
};

struct AudioOutput
{
	ChiakiLog *log = nullptr;
	std::mutex stream_mutex;
	oboe::ManagedStream stream;
	AudioOutputCallback stream_callback;
	SpscByteRingBuffer<65536> ring;

	std::atomic<bool> closing{false};
	std::atomic<bool> reopen_requested{false};
	std::atomic<bool> playback_primed{false};
	std::atomic<bool> callback_thread_tuned{false};
	std::atomic<uint64_t> xrun_count{0};
	std::atomic<uint64_t> reopen_count{0};

	int16_t last_l = 0;
	int16_t last_r = 0;

	std::atomic<uint32_t> channels{2};
	std::atomic<uint32_t> sample_rate{48000};
	std::atomic<int32_t> frames_per_burst{192};
	std::atomic<int32_t> buffer_size_frames{384};
	std::atomic<int32_t> bytes_per_frame{4};
	std::atomic<oboe::AudioApi> audio_api{oboe::AudioApi::Unspecified};
	std::atomic<oboe::SharingMode> sharing_mode{oboe::SharingMode::Shared};

	std::mutex reopen_mutex;
	std::condition_variable reopen_cv;
	std::thread reopen_thread;

	AudioOutput() : stream_callback(this) {}
};

static bool open_and_start_oboe_stream_locked(AudioOutput *ao, uint32_t channels, uint32_t rate)
{
	bool want_exclusive = (chiaki_runtime_tuning_get_oboe_sharing_mode() == CHIAKI_OBOE_SHARING_EXCLUSIVE);
	oboe::SharingMode modes[2] = {
		want_exclusive ? oboe::SharingMode::Exclusive : oboe::SharingMode::Shared,
		oboe::SharingMode::Shared
	};
	int attempts = want_exclusive ? 2 : 1;

	for(int i = 0; i < attempts; i++)
	{
		oboe::AudioStreamBuilder builder;
		builder.setDirection(oboe::Direction::Output)
			->setUsage(oboe::Usage::Game)
			->setContentType(oboe::ContentType::Sonification)
			->setPerformanceMode(oboe::PerformanceMode::LowLatency)
			->setSharingMode(modes[i])
			->setFormat(oboe::AudioFormat::I16)
			->setChannelCount(static_cast<int32_t>(channels))
			->setSampleRate(static_cast<int32_t>(rate))
			->setCallback(&ao->stream_callback);

		oboe::ManagedStream new_stream;
		oboe::Result result = builder.openManagedStream(new_stream);
		if(result != oboe::Result::OK)
		{
			CHIAKI_LOGW(ao->log, "Oboe openManagedStream(sharing=%d) failed: %s",
					static_cast<int>(modes[i]), oboe::convertToText(result));
			continue;
		}

		int32_t burst = std::max(new_stream->getFramesPerBurst(), 48);
		int32_t capacity = std::max(new_stream->getBufferCapacityInFrames(), burst);
		int32_t target_frames = std::min(burst * 2, capacity);
		auto buf_res = new_stream->setBufferSizeInFrames(target_frames);
		int32_t actual_buf_frames = buf_res ? buf_res.value() : new_stream->getBufferSizeInFrames();

		result = new_stream->start();
		if(result != oboe::Result::OK)
		{
			CHIAKI_LOGW(ao->log, "Oboe start(sharing=%d) failed: %s",
					static_cast<int>(modes[i]), oboe::convertToText(result));
			continue;
		}

		ao->stream = std::move(new_stream);
		ao->channels.store(channels, std::memory_order_relaxed);
		ao->sample_rate.store(rate, std::memory_order_relaxed);
		ao->frames_per_burst.store(burst, std::memory_order_relaxed);
		ao->buffer_size_frames.store(actual_buf_frames, std::memory_order_relaxed);
		ao->bytes_per_frame.store(ao->stream->getBytesPerFrame(), std::memory_order_relaxed);
		ao->audio_api.store(ao->stream->getAudioApi(), std::memory_order_relaxed);
		ao->sharing_mode.store(ao->stream->getSharingMode(), std::memory_order_relaxed);
		ao->callback_thread_tuned.store(false, std::memory_order_release);

		CHIAKI_LOGI(ao->log, "Oboe stream started (api=%s, sharing=%s, burst=%d, bufFrames=%d, rate=%u, ch=%u)",
				oboe::convertToText(ao->audio_api.load(std::memory_order_relaxed)),
				oboe::convertToText(ao->sharing_mode.load(std::memory_order_relaxed)),
				burst,
				actual_buf_frames,
				rate,
				channels);
		return true;
	}

	CHIAKI_LOGE(ao->log, "Audio Output failed to open/start any Oboe stream");
	return false;
}

static void reopen_worker(AudioOutput *ao)
{
	android_chiaki_tune_current_thread("chiaki-oboe-re", -4, false);
	std::unique_lock<std::mutex> lock(ao->reopen_mutex);
	while(!ao->closing.load())
	{
		ao->reopen_cv.wait(lock, [ao]() {
			return ao->closing.load() || ao->reopen_requested.load();
		});
		if(ao->closing.load())
			break;
		ao->reopen_requested.store(false);
		lock.unlock();

		std::this_thread::sleep_for(std::chrono::milliseconds(40));
		if(!ao->closing.load())
		{
			std::lock_guard<std::mutex> s_lock(ao->stream_mutex);
			if(!ao->closing.load())
			{
				ao->stream = nullptr;
				if(open_and_start_oboe_stream_locked(ao, ao->channels.load(std::memory_order_relaxed), ao->sample_rate.load(std::memory_order_relaxed)))
					ao->reopen_count.fetch_add(1);
			}
		}

		lock.lock();
	}
}

extern "C" void *android_chiaki_audio_output_new(ChiakiLog *log)
{
	auto r = new AudioOutput();
	r->log = log;
	r->reopen_thread = std::thread(reopen_worker, r);
	return r;
}

extern "C" void android_chiaki_audio_output_free(void *audio_output)
{
	if(!audio_output)
		return;
	auto ao = reinterpret_cast<AudioOutput *>(audio_output);
	ao->closing.store(true);
	{
		std::lock_guard<std::mutex> lock(ao->reopen_mutex);
		ao->reopen_cv.notify_all();
	}
	if(ao->reopen_thread.joinable())
		ao->reopen_thread.join();

	{
		std::lock_guard<std::mutex> lock(ao->stream_mutex);
		if(ao->stream)
			ao->stream->requestStop();
		ao->stream = nullptr;
	}
	delete ao;
}

extern "C" void android_chiaki_audio_output_settings(uint32_t channels, uint32_t rate, void *audio_output)
{
	auto ao = reinterpret_cast<AudioOutput *>(audio_output);
	if(!ao || ao->closing.load())
		return;
	std::lock_guard<std::mutex> lock(ao->stream_mutex);
	if(ao->stream)
		ao->stream->requestStop();
	ao->stream = nullptr;
	ao->ring.clear();
	ao->playback_primed.store(false, std::memory_order_relaxed);
	ao->last_l = 0;
	ao->last_r = 0;
	open_and_start_oboe_stream_locked(ao, channels, rate);
}

extern "C" void android_chiaki_audio_output_frame(int16_t *buf, size_t samples_count, void *audio_output)
{
	auto ao = reinterpret_cast<AudioOutput *>(audio_output);
	if(!ao || !buf || samples_count == 0 || ao->closing.load())
		return;

	size_t buf_size = samples_count * sizeof(int16_t);
	size_t pushed = ao->ring.push(reinterpret_cast<const uint8_t *>(buf), buf_size);
	if(!ao->playback_primed.load(std::memory_order_relaxed))
	{
		// Scale Oboe priming threshold alongside runtime audio_prefill_frames without double-buffering
		// on top of audioreceiver's own jitter prefill (10ms per 480-sample Opus frame).
		int32_t prefill = chiaki_runtime_tuning_get_audio_prefill_frames();
		size_t prime_mult = static_cast<size_t>(std::max<int32_t>(1, prefill - 1));
		if(ao->ring.available() >= buf_size * prime_mult)
			ao->playback_primed.store(true, std::memory_order_release);
	}
	if(pushed < buf_size)
		CHIAKI_LOGV(ao->log, "Audio Output Buffer Overflow!");
}

oboe::DataCallbackResult AudioOutputCallback::onAudioReady(oboe::AudioStream *stream, void *audio_data, int32_t num_frames)
{
	if(!audio_output->callback_thread_tuned.load(std::memory_order_acquire))
	{
		if(!audio_output->callback_thread_tuned.exchange(true, std::memory_order_acq_rel))
			android_chiaki_tune_current_thread("chiaki-oboe-cb", -16, true);
	}
	if(stream->getFormat() != oboe::AudioFormat::I16)
	{
		CHIAKI_LOGE(audio_output->log, "Oboe stream has invalid format in callback");
		return oboe::DataCallbackResult::Stop;
	}

	int32_t bytes_per_frame = std::max(stream->getBytesPerFrame(), 2);
	int32_t ch = std::max(stream->getChannelCount(), 1);
	size_t buf_size_requested = static_cast<size_t>(bytes_per_frame) * static_cast<size_t>(num_frames);
	auto buf = reinterpret_cast<uint8_t *>(audio_data);

	if(!audio_output->playback_primed.load(std::memory_order_acquire))
	{
		memset(buf, 0, buf_size_requested);
		return oboe::DataCallbackResult::Continue;
	}

	// Frame-aligned SPSC backlog catch-up (consumer-side only, strictly O(1) read_pos skip):
	// Respect runtime audio_prefill_frames (1..4 x 10ms) so low-latency tuning controls catch-up watermarks.
	int32_t burst = audio_output->frames_per_burst.load(std::memory_order_relaxed);
	int32_t prefill = chiaki_runtime_tuning_get_audio_prefill_frames();
	size_t target_bytes = 0;
	size_t high_water_bytes = 0;
	chiaki_compute_audio_watermarks(burst, prefill, bytes_per_frame, &target_bytes, &high_water_bytes);
	size_t avail = audio_output->ring.available();
	if(avail > high_water_bytes + buf_size_requested)
	{
		size_t to_discard = avail - target_bytes;
		to_discard -= (to_discard % static_cast<size_t>(bytes_per_frame)); // Preserve frame/channel alignment
		if(to_discard > 0)
			audio_output->ring.skip(to_discard);
	}

	size_t pop_target = buf_size_requested - (buf_size_requested % static_cast<size_t>(bytes_per_frame));
	size_t buf_size_delivered = audio_output->ring.pop(buf, pop_target);
	// Re-align partial reads to whole audio frames if any edge condition occurred
	buf_size_delivered -= (buf_size_delivered % static_cast<size_t>(bytes_per_frame));

	size_t delivered_frames = buf_size_delivered / static_cast<size_t>(bytes_per_frame);
	auto pcm = reinterpret_cast<int16_t *>(buf);
	if(delivered_frames > 0)
	{
		size_t last_idx = (delivered_frames - 1) * static_cast<size_t>(ch);
		audio_output->last_l = pcm[last_idx];
		audio_output->last_r = (ch > 1) ? pcm[last_idx + 1] : pcm[last_idx];
	}

	if(buf_size_delivered < buf_size_requested)
	{
		audio_output->xrun_count.fetch_add(1, std::memory_order_relaxed);
		size_t missing_frames = static_cast<size_t>(num_frames) - delivered_frames;
		// Smooth linear ramp-down over first <=16 missing frames prevents audible clicks/pops on transient underrun
		size_t ramp_frames = std::min(missing_frames, static_cast<size_t>(16));
		for(size_t f = 0; f < ramp_frames; f++)
		{
			float gain = 1.0f - (static_cast<float>(f + 1) / static_cast<float>(ramp_frames + 1));
			size_t out_idx = (delivered_frames + f) * static_cast<size_t>(ch);
			pcm[out_idx] = static_cast<int16_t>(static_cast<float>(audio_output->last_l) * gain);
			if(ch > 1)
				pcm[out_idx + 1] = static_cast<int16_t>(static_cast<float>(audio_output->last_r) * gain);
			for(int32_t c = 2; c < ch; c++)
				pcm[out_idx + static_cast<size_t>(c)] = 0;
		}
		audio_output->last_l = 0;
		audio_output->last_r = 0;
		if(missing_frames > ramp_frames)
		{
			size_t zero_offset_bytes = (delivered_frames + ramp_frames) * static_cast<size_t>(bytes_per_frame);
			if(zero_offset_bytes < buf_size_requested)
				memset(buf + zero_offset_bytes, 0, buf_size_requested - zero_offset_bytes);
		}
	}

	return oboe::DataCallbackResult::Continue;
}

void AudioOutputCallback::onErrorBeforeClose(oboe::AudioStream *stream, oboe::Result error)
{
	(void)stream;
	CHIAKI_LOGE(audio_output->log, "Oboe reported error before close: %s", oboe::convertToText(error));
}

void AudioOutputCallback::onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error)
{
	(void)stream;
	CHIAKI_LOGE(audio_output->log, "Oboe reported error after close: %s (scheduling auto-reopen)", oboe::convertToText(error));
	if(audio_output->closing.load())
		return;
	std::lock_guard<std::mutex> lock(audio_output->reopen_mutex);
	audio_output->reopen_requested.store(true);
	audio_output->reopen_cv.notify_one();
}

extern "C" void android_chiaki_audio_output_get_stats(void *audio_output, AndroidChiakiAudioStats *out_stats)
{
	if(!out_stats)
		return;
	memset(out_stats, 0, sizeof(*out_stats));
	if(!audio_output)
	{
		snprintf(out_stats->audio_api, sizeof(out_stats->audio_api), "%s", "none");
		snprintf(out_stats->sharing_mode, sizeof(out_stats->sharing_mode), "%s", "none");
		return;
	}
	auto ao = reinterpret_cast<AudioOutput *>(audio_output);
	snprintf(out_stats->audio_api, sizeof(out_stats->audio_api), "%s", oboe::convertToText(ao->audio_api.load(std::memory_order_relaxed)));
	snprintf(out_stats->sharing_mode, sizeof(out_stats->sharing_mode), "%s", oboe::convertToText(ao->sharing_mode.load(std::memory_order_relaxed)));
	out_stats->frames_per_burst = ao->frames_per_burst.load(std::memory_order_relaxed);
	out_stats->buffer_size_frames = ao->buffer_size_frames.load(std::memory_order_relaxed);
	out_stats->sample_rate = static_cast<int32_t>(ao->sample_rate.load(std::memory_order_relaxed));
	out_stats->channels = static_cast<int32_t>(ao->channels.load(std::memory_order_relaxed));
	out_stats->xrun_count = ao->xrun_count.load(std::memory_order_relaxed);
	out_stats->reopen_count = ao->reopen_count.load(std::memory_order_relaxed);
}

extern "C" bool android_chiaki_audio_run_selftest(ChiakiLog *log, AndroidChiakiAudioStats *out_stats, double *out_open_ms)
{
	int64_t t0_us = static_cast<int64_t>(chiaki_time_now_monotonic_us());
	void *ao = android_chiaki_audio_output_new(log);
	if(!ao)
		return false;

	android_chiaki_audio_output_settings(2, 48000, ao);
	int64_t t1_us = static_cast<int64_t>(chiaki_time_now_monotonic_us());
	if(out_open_ms)
		*out_open_ms = static_cast<double>(t1_us - t0_us) / 1000.0;

	// Push 3 x 10ms silent stereo frames (960 samples each) to verify live callback consumption
	int16_t silence[960];
	memset(silence, 0, sizeof(silence));
	for(int i = 0; i < 3; i++)
	{
		android_chiaki_audio_output_frame(silence, 960, ao);
		std::this_thread::sleep_for(std::chrono::milliseconds(10));
	}

	if(out_stats)
		android_chiaki_audio_output_get_stats(ao, out_stats);

	auto typed = reinterpret_cast<AudioOutput *>(ao);
	bool ok = (typed->stream != nullptr);
	android_chiaki_audio_output_free(ao);
	return ok;
}
