// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_JNI_SPSC_RING_BUFFER_H
#define CHIAKI_JNI_SPSC_RING_BUFFER_H

#include <algorithm>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>

/**
 * Byte-granular lock-free SPSC ring buffer (power-of-two capacity).
 * Avoids fixed-chunk publishing delays so every 1920-byte (10ms) PS5 Opus PCM
 * packet is immediately consumable byte-for-byte on 256-frame (1024-byte) Oboe callbacks.
 */
template<size_t CapacityBytes>
class SpscByteRingBuffer
{
	static_assert((CapacityBytes & (CapacityBytes - 1)) == 0, "CapacityBytes must be a power of 2");
	static constexpr uint32_t MASK = static_cast<uint32_t>(CapacityBytes - 1);

	uint8_t data_[CapacityBytes]{};
	std::atomic<uint32_t> write_pos_{0};
	std::atomic<uint32_t> read_pos_{0};

public:
	size_t available() const
	{
		uint32_t w = write_pos_.load(std::memory_order_acquire);
		uint32_t r = read_pos_.load(std::memory_order_relaxed);
		return static_cast<size_t>(w - r);
	}

	size_t free_space() const
	{
		uint32_t w = write_pos_.load(std::memory_order_relaxed);
		uint32_t r = read_pos_.load(std::memory_order_acquire);
		return CapacityBytes - static_cast<size_t>(w - r);
	}

	void clear()
	{
		write_pos_.store(0, std::memory_order_relaxed);
		read_pos_.store(0, std::memory_order_relaxed);
	}

	size_t push(const uint8_t *src, size_t len)
	{
		if(!src || len == 0)
			return 0;
		uint32_t w = write_pos_.load(std::memory_order_relaxed);
		uint32_t r = read_pos_.load(std::memory_order_acquire);
		size_t avail_space = CapacityBytes - static_cast<size_t>(w - r);
		size_t to_write = std::min(len, avail_space);
		if(to_write == 0)
			return 0;

		size_t idx = static_cast<size_t>(w & MASK);
		size_t first = std::min(to_write, CapacityBytes - idx);
		memcpy(data_ + idx, src, first);
		if(to_write > first)
			memcpy(data_, src + first, to_write - first);

		write_pos_.store(w + static_cast<uint32_t>(to_write), std::memory_order_release);
		return to_write;
	}

	size_t pop(uint8_t *dst, size_t len)
	{
		if(!dst || len == 0)
			return 0;
		uint32_t r = read_pos_.load(std::memory_order_relaxed);
		uint32_t w = write_pos_.load(std::memory_order_acquire);
		size_t avail = static_cast<size_t>(w - r);
		size_t to_read = std::min(len, avail);
		if(to_read == 0)
			return 0;

		size_t idx = static_cast<size_t>(r & MASK);
		size_t first = std::min(to_read, CapacityBytes - idx);
		memcpy(dst, data_ + idx, first);
		if(to_read > first)
			memcpy(dst + first, data_, to_read - first);

		read_pos_.store(r + static_cast<uint32_t>(to_read), std::memory_order_release);
		return to_read;
	}

	size_t skip(size_t len)
	{
		uint32_t r = read_pos_.load(std::memory_order_relaxed);
		uint32_t w = write_pos_.load(std::memory_order_acquire);
		size_t avail = static_cast<size_t>(w - r);
		size_t to_skip = std::min(len, avail);
		read_pos_.store(r + static_cast<uint32_t>(to_skip), std::memory_order_release);
		return to_skip;
	}
};

inline void chiaki_compute_audio_watermarks(
	int32_t burst_frames,
	int32_t prefill_frames,
	int32_t bytes_per_frame,
	size_t *out_target_bytes,
	size_t *out_high_water_bytes)
{
	int32_t burst = std::max<int32_t>(burst_frames, 48);
	int32_t prefill = std::min<int32_t>(4, std::max<int32_t>(1, prefill_frames));
	int32_t bpf = std::max<int32_t>(bytes_per_frame, 2);
	size_t target_frames = static_cast<size_t>(std::max<int32_t>(burst * 2, prefill * 480));
	size_t high_water_frames = static_cast<size_t>(std::max<int32_t>(burst * 6, static_cast<int32_t>(target_frames) + 1440));
	if(out_target_bytes)
		*out_target_bytes = target_frames * static_cast<size_t>(bpf);
	if(out_high_water_bytes)
		*out_high_water_bytes = high_water_frames * static_cast<size_t>(bpf);
}

#endif // CHIAKI_JNI_SPSC_RING_BUFFER_H
