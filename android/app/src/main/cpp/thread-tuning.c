// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include "thread-tuning.h"

#include <dlfcn.h>
#include <pthread.h>
#include <stdatomic.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <unistd.h>

typedef struct APerformanceHintManager APerformanceHintManager;
typedef struct APerformanceHintSession APerformanceHintSession;

typedef APerformanceHintManager *(*PFN_APerformanceHint_getManager)(void);
typedef APerformanceHintSession *(*PFN_APerformanceHint_createSession)(
	APerformanceHintManager *manager, const int32_t *threadIds, size_t size, int64_t initialTargetWorkDurationNanos);
typedef int (*PFN_APerformanceHint_reportActualWorkDuration)(APerformanceHintSession *session, int64_t actualDurationNanos);
typedef void (*PFN_APerformanceHint_closeSession)(APerformanceHintSession *session);

static pthread_once_t g_adpf_once = PTHREAD_ONCE_INIT;
static pthread_mutex_t g_adpf_mutex = PTHREAD_MUTEX_INITIALIZER;
static PFN_APerformanceHint_getManager g_fn_get_manager = NULL;
static PFN_APerformanceHint_createSession g_fn_create_session = NULL;
static PFN_APerformanceHint_reportActualWorkDuration g_fn_report_actual = NULL;
static PFN_APerformanceHint_closeSession g_fn_close_session = NULL;

static APerformanceHintManager *g_adpf_manager = NULL;
static APerformanceHintSession *g_adpf_session = NULL;
static int32_t g_adpf_tids[16];
static size_t g_adpf_tid_count = 0;
static atomic_bool g_adpf_active = false;

static void init_adpf_symbols(void)
{
	void *lib = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
	if(!lib)
		return;
	g_fn_get_manager = (PFN_APerformanceHint_getManager)dlsym(lib, "APerformanceHint_getManager");
	g_fn_create_session = (PFN_APerformanceHint_createSession)dlsym(lib, "APerformanceHint_createSession");
	g_fn_report_actual = (PFN_APerformanceHint_reportActualWorkDuration)dlsym(lib, "APerformanceHint_reportActualWorkDuration");
	g_fn_close_session = (PFN_APerformanceHint_closeSession)dlsym(lib, "APerformanceHint_closeSession");
}

static void register_tid_adpf(int32_t tid)
{
	pthread_once(&g_adpf_once, init_adpf_symbols);
	if(!g_fn_get_manager || !g_fn_create_session || !g_fn_close_session)
		return;

	pthread_mutex_lock(&g_adpf_mutex);
	if(!g_adpf_manager)
		g_adpf_manager = g_fn_get_manager();
	if(!g_adpf_manager)
	{
		pthread_mutex_unlock(&g_adpf_mutex);
		return;
	}

	for(size_t i = 0; i < g_adpf_tid_count; i++)
	{
		if(g_adpf_tids[i] == tid)
		{
			pthread_mutex_unlock(&g_adpf_mutex);
			return;
		}
	}

	if(g_adpf_tid_count < (sizeof(g_adpf_tids) / sizeof(g_adpf_tids[0])))
		g_adpf_tids[g_adpf_tid_count++] = tid;

	if(g_adpf_session)
	{
		g_fn_close_session(g_adpf_session);
		g_adpf_session = NULL;
	}

	g_adpf_session = g_fn_create_session(g_adpf_manager, g_adpf_tids, g_adpf_tid_count, 16666667LL);
	atomic_store(&g_adpf_active, g_adpf_session != NULL);
	pthread_mutex_unlock(&g_adpf_mutex);
}

void android_chiaki_tune_current_thread(const char *name, int nice_priority, bool register_adpf)
{
	if(name && name[0])
		pthread_setname_np(pthread_self(), name);

	int tid = (int)syscall(SYS_gettid);
	if(tid > 0)
	{
		setpriority(PRIO_PROCESS, (id_t)tid, nice_priority);
		if(register_adpf)
			register_tid_adpf((int32_t)tid);
	}
}

void android_chiaki_adpf_report_actual_ns(int64_t actual_duration_ns)
{
	if(!g_fn_report_actual || actual_duration_ns <= 0)
		return;
	pthread_mutex_lock(&g_adpf_mutex);
	if(g_adpf_session)
		g_fn_report_actual(g_adpf_session, actual_duration_ns);
	pthread_mutex_unlock(&g_adpf_mutex);
}

bool android_chiaki_adpf_is_active(void)
{
	return atomic_load(&g_adpf_active);
}

void android_chiaki_adpf_fini(void)
{
	pthread_mutex_lock(&g_adpf_mutex);
	if(g_adpf_session && g_fn_close_session)
	{
		g_fn_close_session(g_adpf_session);
		g_adpf_session = NULL;
	}
	g_adpf_tid_count = 0;
	atomic_store(&g_adpf_active, false);
	pthread_mutex_unlock(&g_adpf_mutex);
}
