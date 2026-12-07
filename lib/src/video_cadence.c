// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <chiaki/video_cadence.h>

#include <math.h>
#include <stdlib.h>
#include <string.h>

static int cmp_double_asc(const void *a, const void *b)
{
	double da = *(const double *)a;
	double db = *(const double *)b;
	if(da < db) return -1;
	if(da > db) return 1;
	return 0;
}

static double sorted_quantile(const double *sorted, size_t n, double p)
{
	if(n == 0)
		return 0.0;
	if(p <= 0.0)
		return sorted[0];
	if(p >= 1.0)
		return sorted[n - 1];
	size_t idx = (size_t)(p * (double)(n - 1));
	if(idx >= n)
		idx = n - 1;
	return sorted[idx];
}

static bool separates_ratio(double low, double high, double ratio)
{
	return high > low && (low <= 0.0 || (high / low) >= ratio);
}

static void cadence_fit(ChiakiVideoCadence *cadence)
{
	double non_skip_sizes[CHIAKI_VIDEO_CADENCE_CAPACITY];
	size_t n = 0;

	for(size_t i = 0; i < cadence->count; i++)
	{
		size_t idx = (cadence->head + i) % CHIAKI_VIDEO_CADENCE_CAPACITY;
		const ChiakiVideoCadenceSample *s = &cadence->ring[idx];
		if(!s->is_idr && s->size > CHIAKI_VIDEO_CADENCE_SKIP_MAX_BYTES)
			non_skip_sizes[n++] = (double)s->size;
	}

	if(n < 24)
		return;

	qsort(non_skip_sizes, n, sizeof(double), cmp_double_asc);

	size_t minimum = n / 8;
	if(minimum < 6)
		minimum = 6;
	if(minimum * 2 > n)
		return;

	double best_score = 0.0;
	double best_boundary = 0.0;
	double best_ratio = 0.0;
	double best_med_high = 0.0;

	for(size_t cut = minimum; cut + minimum <= n; cut++)
	{
		if(!separates_ratio(non_skip_sizes[cut - 1], non_skip_sizes[cut], 2.0))
			continue;

		size_t low_n = cut;
		size_t high_n = n - cut;
		const double *low_arr = non_skip_sizes;
		const double *high_arr = non_skip_sizes + cut;

		double upper_low = sorted_quantile(low_arr, low_n, 0.95);
		double lower_high = sorted_quantile(high_arr, high_n, 0.05);
		double med_low = sorted_quantile(low_arr, low_n, 0.50);
		double med_high = sorted_quantile(high_arr, high_n, 0.50);

		// Guard against halving true 60fps strong/weak alternating motion:
		// compression-noise duplicate slices must stay well separated from real motion slices.
		if(med_high <= 0.0 || upper_low > med_high * 0.30)
			continue;
		if(!separates_ratio(upper_low, lower_high, 3.2) || !separates_ratio(med_low, med_high, 4.0))
			continue;

		double mean_cut = (upper_low > 0.0) ? sqrt(upper_low * lower_high) : (lower_high * 0.5);

		size_t transitions = 0;
		size_t lows = 0;
		size_t highs = 0;
		bool prev_high = false;
		bool first = true;
		int64_t last_high_ts = -1;
		double intervals[CHIAKI_VIDEO_CADENCE_CAPACITY];
		size_t interval_n = 0;

		for(size_t i = 0; i < cadence->count; i++)
		{
			size_t idx = (cadence->head + i) % CHIAKI_VIDEO_CADENCE_CAPACITY;
			const ChiakiVideoCadenceSample *s = &cadence->ring[idx];
			if(s->is_idr || s->size <= CHIAKI_VIDEO_CADENCE_SKIP_MAX_BYTES)
				continue;
			bool is_high = ((double)s->size > mean_cut);
			if(is_high)
				highs++;
			else
				lows++;
			if(!first && prev_high != is_high)
				transitions++;
			prev_high = is_high;
			first = false;
			if(is_high)
			{
				if(last_high_ts >= 0 && s->ts_us > last_high_ts)
					intervals[interval_n++] = (double)(s->ts_us - last_high_ts);
				last_high_ts = s->ts_us;
			}
		}

		if(lows == 0 || highs == 0 || interval_n < 4)
			continue;

		size_t min_side = lows < highs ? lows : highs;
		double alternation = (double)transitions / (2.0 * (double)min_side);
		if(alternation < 0.72)
			continue;

		double sum = 0.0;
		double sum_sq = 0.0;
		for(size_t i = 0; i < interval_n; i++)
		{
			sum += intervals[i];
			sum_sq += intervals[i] * intervals[i];
		}
		double mean_interval = sum / (double)interval_n;
		if(mean_interval <= 0.0)
			continue;
		double variance = (sum_sq / (double)interval_n) - (mean_interval * mean_interval);
		if(variance < 0.0)
			variance = 0.0;
		if(sqrt(variance) > mean_interval * 0.45)
			continue;

		double score = (lower_high / (upper_low > 1.0 ? upper_low : 1.0)) * alternation;
		if(score > best_score)
		{
			best_score = score;
			best_boundary = mean_cut;
			best_med_high = med_high;
			best_ratio = (upper_low * 1.25) / med_high;
			if(best_ratio > 0.30)
				best_ratio = 0.30;
		}
	}

	if(best_score > 0.0)
	{
		if(cadence->calibrated)
		{
			// Preserve the wider observed noise boundary within the same session
			if(best_boundary < cadence->skip_boundary_bytes)
				best_boundary = cadence->skip_boundary_bytes;
			if(best_ratio < cadence->noise_ratio_bound)
				best_ratio = cadence->noise_ratio_bound;
		}
		cadence->calibrated = true;
		cadence->ambiguous = false;
		cadence->skip_boundary_bytes = best_boundary;
		cadence->noise_ratio_bound = best_ratio;
		if(best_med_high > 0.0)
			cadence->ema_active_bytes = best_med_high;

		// Retroactively re-evaluate current window samples with updated boundary
		for(size_t i = 0; i < cadence->count; i++)
		{
			size_t idx = (cadence->head + i) % CHIAKI_VIDEO_CADENCE_CAPACITY;
			ChiakiVideoCadenceSample *s = &cadence->ring[idx];
			if(s->is_idr)
				s->is_effective = true;
			else if(s->size <= CHIAKI_VIDEO_CADENCE_SKIP_MAX_BYTES)
				s->is_effective = false;
			else
				s->is_effective = ((double)s->size > cadence->skip_boundary_bytes);
		}
	}
	else if(cadence->calibrated)
	{
		// Transitioned (e.g. 30->60fps or bitrate shift): check if unimodal above boundary
		size_t low = 0;
		size_t high = 0;
		for(size_t i = 0; i < n; i++)
		{
			if(non_skip_sizes[i] <= cadence->skip_boundary_bytes)
				low++;
			else
				high++;
		}
		cadence->ambiguous = (low < high ? low : high) >= minimum;
	}
}

CHIAKI_EXPORT void chiaki_video_cadence_init(ChiakiVideoCadence *cadence)
{
	if(!cadence)
		return;
	memset(cadence, 0, sizeof(*cadence));
	cadence->started_us = -1;
	cadence->last_us = -1;
	cadence->last_fit_us = -1;
	cadence->ema_active_bytes = 0.0;
	cadence->skip_boundary_bytes = (double)CHIAKI_VIDEO_CADENCE_SKIP_MAX_BYTES;
	cadence->noise_ratio_bound = 0.0;
}

CHIAKI_EXPORT void chiaki_video_cadence_reset(ChiakiVideoCadence *cadence)
{
	chiaki_video_cadence_init(cadence);
}

CHIAKI_EXPORT bool chiaki_video_cadence_record(ChiakiVideoCadence *cadence, size_t frame_bytes, bool is_idr, int64_t now_us)
{
	if(!cadence || now_us < 0 || (cadence->last_us >= 0 && now_us <= cadence->last_us))
		return false;

	if(cadence->started_us < 0)
		cadence->started_us = now_us;
	cadence->last_us = now_us;

	bool is_effective;
	if(is_idr)
	{
		is_effective = true;
	}
	else if(frame_bytes <= CHIAKI_VIDEO_CADENCE_SKIP_MAX_BYTES)
	{
		is_effective = false;
	}
	else if(cadence->calibrated)
	{
		double dynamic_bound = cadence->skip_boundary_bytes;
		if(cadence->ema_active_bytes > 0.0 && cadence->noise_ratio_bound > 0.0)
		{
			double ratio_bound = cadence->ema_active_bytes * cadence->noise_ratio_bound;
			if(ratio_bound < dynamic_bound)
				dynamic_bound = ratio_bound;
		}
		is_effective = ((double)frame_bytes > dynamic_bound);
	}
	else
	{
		is_effective = true;
	}

	if(!is_idr && is_effective && frame_bytes >= 2048)
	{
		if(cadence->ema_active_bytes <= 0.0)
			cadence->ema_active_bytes = (double)frame_bytes;
		else
			cadence->ema_active_bytes = cadence->ema_active_bytes * 0.90 + (double)frame_bytes * 0.10;
	}

	// Evict samples outside the 2s training window
	int64_t train_start = now_us - CHIAKI_VIDEO_CADENCE_TRAINING_US;
	while(cadence->count > 0 && cadence->ring[cadence->head].ts_us <= train_start)
	{
		cadence->head = (cadence->head + 1) % CHIAKI_VIDEO_CADENCE_CAPACITY;
		cadence->count--;
	}

	size_t tail = (cadence->head + cadence->count) % CHIAKI_VIDEO_CADENCE_CAPACITY;
	if(cadence->count == CHIAKI_VIDEO_CADENCE_CAPACITY)
		cadence->head = (cadence->head + 1) % CHIAKI_VIDEO_CADENCE_CAPACITY;
	else
		cadence->count++;

	cadence->ring[tail].ts_us = now_us;
	cadence->ring[tail].size = frame_bytes;
	cadence->ring[tail].is_idr = is_idr;
	cadence->ring[tail].is_effective = is_effective;

	if(now_us - cadence->started_us >= CHIAKI_VIDEO_CADENCE_TRAINING_US
		&& (cadence->last_fit_us < 0 || now_us - cadence->last_fit_us >= 200000LL))
	{
		cadence_fit(cadence);
		cadence->last_fit_us = now_us;
		// Refresh effective state of the newly pushed sample after fit
		is_effective = cadence->ring[tail].is_effective;
	}

	return is_effective;
}

CHIAKI_EXPORT void chiaki_video_cadence_snapshot(ChiakiVideoCadence *cadence, int64_t now_us, ChiakiVideoCadenceSnapshot *out_snapshot)
{
	if(!out_snapshot)
		return;
	memset(out_snapshot, 0, sizeof(*out_snapshot));
	out_snapshot->effective_fps = -1.0;

	if(!cadence)
		return;

	out_snapshot->calibrated = cadence->calibrated;
	out_snapshot->ambiguous = cadence->ambiguous;
	out_snapshot->skip_boundary_bytes = cadence->skip_boundary_bytes;

	if(cadence->started_us < 0 || now_us < cadence->last_us
		|| (now_us - cadence->started_us) < CHIAKI_VIDEO_CADENCE_COUNTING_US)
	{
		out_snapshot->low_cadence_ms = cadence->low_cadence_ms;
		return;
	}

	int64_t count_start = now_us - CHIAKI_VIDEO_CADENCE_COUNTING_US;
	size_t eff = 0;
	size_t dup = 0;
	for(size_t i = 0; i < cadence->count; i++)
	{
		size_t idx = (cadence->head + i) % CHIAKI_VIDEO_CADENCE_CAPACITY;
		const ChiakiVideoCadenceSample *s = &cadence->ring[idx];
		if(s->ts_us <= count_start || s->ts_us > now_us)
			continue;
		if(s->is_effective)
			eff++;
		else
			dup++;
	}

	double fps = (double)eff;
	if(fps > 120.0)
		fps = 120.0;

	if(fps <= 35.0)
	{
		if(cadence->low_cadence_start_us == 0)
			cadence->low_cadence_start_us = now_us;
		cadence->low_cadence_ms = (uint64_t)((now_us - cadence->low_cadence_start_us) / 1000LL);
	}
	else
	{
		cadence->low_cadence_start_us = 0;
		cadence->low_cadence_ms = 0;
	}

	out_snapshot->effective_fps = fps;
	out_snapshot->effective_count = eff;
	out_snapshot->duplicate_count = dup;
	out_snapshot->low_cadence_ms = cadence->low_cadence_ms;
}
