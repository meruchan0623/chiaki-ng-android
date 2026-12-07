// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <chiaki/packetstats.h>
#include <chiaki/log.h>
#include <assert.h>

CHIAKI_EXPORT ChiakiErrorCode chiaki_packet_stats_init(ChiakiPacketStats *stats)
{
	ChiakiErrorCode err = chiaki_mutex_init(&stats->mutex, false);
	if(err != CHIAKI_ERR_SUCCESS)
		return err;
	err = chiaki_mutex_lock(&stats->mutex);
	assert(err == CHIAKI_ERR_SUCCESS);
	stats->gen_received = 0;
	stats->gen_lost = 0;
	stats->seq_min = 0;
	stats->seq_max = 0;
	stats->seq_received = 0;
	stats->seq_initialized = false;
	stats->total_received = 0;
	stats->total_lost = 0;
	err = chiaki_mutex_unlock(&stats->mutex);
	return err;
}

CHIAKI_EXPORT void chiaki_packet_stats_fini(ChiakiPacketStats *stats)
{
	chiaki_mutex_fini(&stats->mutex);
}

static void reset_stats(ChiakiPacketStats *stats)
{
	stats->gen_received = 0;
	stats->gen_lost = 0;
	stats->seq_min = stats->seq_max;
	stats->seq_received = 0;
}

static void compute_window_stats(const ChiakiPacketStats *stats, uint64_t *received, uint64_t *lost)
{
	// gen
	*received = stats->gen_received;
	*lost = stats->gen_lost;

	// seq
	if(stats->seq_initialized)
	{
		uint64_t seq_diff = (uint16_t)(stats->seq_max - stats->seq_min);
		uint64_t seq_lost = stats->seq_received >= seq_diff ? 0 : seq_diff - stats->seq_received;
		*received += stats->seq_received;
		*lost += seq_lost;
	}
}

CHIAKI_EXPORT void chiaki_packet_stats_reset(ChiakiPacketStats *stats)
{
	chiaki_mutex_lock(&stats->mutex);
	reset_stats(stats);
	stats->seq_initialized = false;
	stats->total_received = 0;
	stats->total_lost = 0;
	chiaki_mutex_unlock(&stats->mutex);
}

CHIAKI_EXPORT void chiaki_packet_stats_push_generation(ChiakiPacketStats *stats, uint64_t received, uint64_t lost)
{
	chiaki_mutex_lock(&stats->mutex);
	stats->gen_received += received;
	stats->gen_lost += lost;
	chiaki_mutex_unlock(&stats->mutex);
}

CHIAKI_EXPORT void chiaki_packet_stats_push_seq_count(ChiakiPacketStats *stats, ChiakiSeqNum16 seq_num, uint64_t count)
{
	if(count == 0)
		return;
	chiaki_mutex_lock(&stats->mutex);
	ChiakiSeqNum16 end_seq = (ChiakiSeqNum16)(seq_num + (uint16_t)(count - 1));
	if(!stats->seq_initialized)
	{
		stats->seq_min = (ChiakiSeqNum16)(seq_num - 1);
		stats->seq_max = end_seq;
		stats->seq_received = count;
		stats->seq_initialized = true;
	}
	else
	{
		stats->seq_received += count;
		if(chiaki_seq_num_16_gt(end_seq, stats->seq_max))
			stats->seq_max = end_seq;
	}
	chiaki_mutex_unlock(&stats->mutex);
}

CHIAKI_EXPORT void chiaki_packet_stats_push_seq(ChiakiPacketStats *stats, ChiakiSeqNum16 seq_num)
{
	chiaki_packet_stats_push_seq_count(stats, seq_num, 1);
}

CHIAKI_EXPORT void chiaki_packet_stats_get(ChiakiPacketStats *stats, bool reset, uint64_t *received, uint64_t *lost)
{
	chiaki_mutex_lock(&stats->mutex);
	compute_window_stats(stats, received, lost);

	if(reset)
	{
		stats->total_received += *received;
		stats->total_lost += *lost;
		reset_stats(stats);
	}
	chiaki_mutex_unlock(&stats->mutex);
}

CHIAKI_EXPORT void chiaki_packet_stats_get_totals(ChiakiPacketStats *stats, uint64_t *received, uint64_t *lost)
{
	chiaki_mutex_lock(&stats->mutex);
	uint64_t win_received = 0;
	uint64_t win_lost = 0;
	compute_window_stats(stats, &win_received, &win_lost);
	*received = stats->total_received + win_received;
	*lost = stats->total_lost + win_lost;
	chiaki_mutex_unlock(&stats->mutex);
}
