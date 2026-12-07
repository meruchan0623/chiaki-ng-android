// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <chiaki/fec.h>
#include <chiaki/thread.h>

#include <jerasure.h>
#include <cauchy.h>

#include <string.h>
#include <stdlib.h>
#include <stdio.h>
#include <stdbool.h>

#define CHIAKI_FEC_MATRIX_CACHE_SIZE 16
#define CHIAKI_FEC_STACK_UNITS_MAX 512

typedef struct chiaki_fec_matrix_entry_t
{
	unsigned int k;
	unsigned int m;
	int *matrix;
	uint64_t last_used;
	bool valid;
} ChiakiFecMatrixEntry;

static ChiakiMutex g_fec_cache_mutex;
static bool g_fec_cache_mutex_init = false;
static ChiakiFecMatrixEntry g_fec_cache[CHIAKI_FEC_MATRIX_CACHE_SIZE];
static uint64_t g_fec_cache_tick = 0;

static int *get_cached_matrix(unsigned int k, unsigned int m, bool *owned_out)
{
	*owned_out = false;
	if(!g_fec_cache_mutex_init)
	{
		if(chiaki_mutex_init(&g_fec_cache_mutex, false) == CHIAKI_ERR_SUCCESS)
			g_fec_cache_mutex_init = true;
	}
	if(!g_fec_cache_mutex_init)
	{
		*owned_out = true;
		return cauchy_original_coding_matrix(k, m, CHIAKI_FEC_WORDSIZE);
	}

	chiaki_mutex_lock(&g_fec_cache_mutex);
	uint64_t tick = ++g_fec_cache_tick;
	for(size_t i = 0; i < CHIAKI_FEC_MATRIX_CACHE_SIZE; i++)
	{
		if(g_fec_cache[i].valid && g_fec_cache[i].k == k && g_fec_cache[i].m == m)
		{
			g_fec_cache[i].last_used = tick;
			int *cached = g_fec_cache[i].matrix;
			chiaki_mutex_unlock(&g_fec_cache_mutex);
			return cached;
		}
	}
	chiaki_mutex_unlock(&g_fec_cache_mutex);

	int *matrix = cauchy_original_coding_matrix(k, m, CHIAKI_FEC_WORDSIZE);
	if(!matrix)
		return NULL;

	chiaki_mutex_lock(&g_fec_cache_mutex);
	// Check again in case another thread populated it
	for(size_t i = 0; i < CHIAKI_FEC_MATRIX_CACHE_SIZE; i++)
	{
		if(g_fec_cache[i].valid && g_fec_cache[i].k == k && g_fec_cache[i].m == m)
		{
			g_fec_cache[i].last_used = ++g_fec_cache_tick;
			int *cached = g_fec_cache[i].matrix;
			chiaki_mutex_unlock(&g_fec_cache_mutex);
			free(matrix);
			return cached;
		}
	}

	size_t free_idx = CHIAKI_FEC_MATRIX_CACHE_SIZE;
	for(size_t i = 0; i < CHIAKI_FEC_MATRIX_CACHE_SIZE; i++)
	{
		if(!g_fec_cache[i].valid)
		{
			free_idx = i;
			break;
		}
	}
	if(free_idx < CHIAKI_FEC_MATRIX_CACHE_SIZE)
	{
		g_fec_cache[free_idx].k = k;
		g_fec_cache[free_idx].m = m;
		g_fec_cache[free_idx].matrix = matrix;
		g_fec_cache[free_idx].last_used = ++g_fec_cache_tick;
		g_fec_cache[free_idx].valid = true;
		chiaki_mutex_unlock(&g_fec_cache_mutex);
		return matrix;
	}
	// Cache is full: avoid freeing an entry that might still be read concurrently;
	// let caller own and free this transient matrix.
	chiaki_mutex_unlock(&g_fec_cache_mutex);
	*owned_out = true;
	return matrix;
}

CHIAKI_EXPORT ChiakiErrorCode chiaki_fec_decode(uint8_t *frame_buf, size_t unit_size, size_t stride, unsigned int k, unsigned int m, const unsigned int *erasures, size_t erasures_count)
{
	if(stride < unit_size)
		return CHIAKI_ERR_INVALID_DATA;
	bool matrix_owned = false;
	int *matrix = get_cached_matrix(k, m, &matrix_owned);
	if(!matrix)
		return CHIAKI_ERR_MEMORY;

	ChiakiErrorCode err = CHIAKI_ERR_SUCCESS;

	int stack_jerasures[CHIAKI_FEC_STACK_UNITS_MAX + 1];
	uint8_t *stack_data_ptrs[CHIAKI_FEC_STACK_UNITS_MAX];
	uint8_t *stack_coding_ptrs[CHIAKI_FEC_STACK_UNITS_MAX];

	int *jerasures = (erasures_count <= CHIAKI_FEC_STACK_UNITS_MAX)
		? stack_jerasures
		: calloc(erasures_count + 1, sizeof(int));
	if(!jerasures)
	{
		err = CHIAKI_ERR_MEMORY;
		goto error_matrix;
	}
	if(erasures_count > 0)
		memcpy(jerasures, erasures, erasures_count * sizeof(int));
	jerasures[erasures_count] = -1;

	uint8_t **data_ptrs = (k <= CHIAKI_FEC_STACK_UNITS_MAX)
		? stack_data_ptrs
		: calloc(k, sizeof(uint8_t *));
	if(!data_ptrs)
	{
		err = CHIAKI_ERR_MEMORY;
		goto error_jerasures;
	}

	uint8_t **coding_ptrs = (m <= CHIAKI_FEC_STACK_UNITS_MAX)
		? stack_coding_ptrs
		: calloc(m, sizeof(uint8_t *));
	if(!coding_ptrs)
	{
		err = CHIAKI_ERR_MEMORY;
		goto error_data_ptrs;
	}

	for(size_t i=0; i<k+m; i++)
	{
		uint8_t *buf_ptr = frame_buf + stride * i;
		if(i < k)
			data_ptrs[i] = buf_ptr;
		else
			coding_ptrs[i - k] = buf_ptr;
	}

	int res = jerasure_matrix_decode(k, m, CHIAKI_FEC_WORDSIZE, matrix, 0, jerasures,
									 (char **)data_ptrs, (char **)coding_ptrs, unit_size);

	if(res < 0)
		err = CHIAKI_ERR_FEC_FAILED;
	else
		err = CHIAKI_ERR_SUCCESS;

	if(coding_ptrs != stack_coding_ptrs)
		free(coding_ptrs);
error_data_ptrs:
	if(data_ptrs != stack_data_ptrs)
		free(data_ptrs);
error_jerasures:
	if(jerasures != stack_jerasures)
		free(jerasures);
error_matrix:
	if(matrix_owned)
		free(matrix);
	return err;
}

CHIAKI_EXPORT ChiakiErrorCode chiaki_fec_encode(uint8_t *frame_buf, size_t unit_size, size_t stride, unsigned int k, unsigned int m)
{
	if(stride < unit_size)
		return CHIAKI_ERR_INVALID_DATA;
	bool matrix_owned = false;
	int *matrix = get_cached_matrix(k, m, &matrix_owned);
	if(!matrix)
		return CHIAKI_ERR_MEMORY;

	ChiakiErrorCode err = CHIAKI_ERR_SUCCESS;

	uint8_t **data_ptrs = calloc(k, sizeof(uint8_t *));
	if(!data_ptrs)
	{
		err = CHIAKI_ERR_MEMORY;
		goto error_matrix;
	}

	uint8_t **coding_ptrs = calloc(m, sizeof(uint8_t *));
	if(!coding_ptrs)
	{
		err = CHIAKI_ERR_MEMORY;
		goto error_data_ptrs;
	}

	for(size_t i=0; i<m; i++)
	{
		coding_ptrs[i] = calloc(unit_size, sizeof(uint8_t));
		if(!coding_ptrs[i])
		{
			for(size_t j=0; j<i; j++)
				free(coding_ptrs[j]);
			goto error_coding_ptrs;
		}
	}

	for(size_t i=0; i<k; i++)
	{
		uint8_t *buf_ptr = frame_buf + stride * i;
		data_ptrs[i] = buf_ptr;
	}

	jerasure_matrix_encode(k, m, CHIAKI_FEC_WORDSIZE, matrix,
							(char **)data_ptrs, (char **)coding_ptrs, unit_size);

	for(int i=0; i<m; i++)
		memcpy(frame_buf + ((size_t)k + (size_t)i) * stride, coding_ptrs[i], unit_size);

	for(int i=0; i<m; i++)
		free(coding_ptrs[i]);
error_coding_ptrs:
	free(coding_ptrs);
error_data_ptrs:
	free(data_ptrs);
error_matrix:
	if(matrix_owned)
		free(matrix);
	return err;
}
