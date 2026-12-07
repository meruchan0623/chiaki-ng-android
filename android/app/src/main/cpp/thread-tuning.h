// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_ANDROID_THREAD_TUNING_H
#define CHIAKI_ANDROID_THREAD_TUNING_H

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

void android_chiaki_tune_current_thread(const char *name, int nice_priority, bool register_adpf);
void android_chiaki_adpf_report_actual_ns(int64_t actual_duration_ns);
bool android_chiaki_adpf_is_active(void);
void android_chiaki_adpf_fini(void);

#ifdef __cplusplus
}
#endif

#endif // CHIAKI_ANDROID_THREAD_TUNING_H
