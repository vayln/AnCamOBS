// AnCamOBS Plugin (based on DroidCam OBS, GPLv2)
#pragma once
#include <obs-module.h>

#define PLUGIN_VERSION_STR "1.0.0"

#define xlog(log_level, format, ...) \
        blog(log_level, "[AnCamOBS] " format, ##__VA_ARGS__)

#ifdef DEBUG
#define dlog(format, ...) xlog(LOG_INFO, format, ##__VA_ARGS__)
#else
#define dlog(format, ...) /* */
#endif
#define ilog(format, ...) xlog(LOG_INFO, format, ##__VA_ARGS__)
#define elog(format, ...) xlog(LOG_WARNING, format, ##__VA_ARGS__)

#define HEADER_SIZE 12
#define NO_PTS UINT64_C(~0)
#define ARRAY_LEN(a) (sizeof(a) / sizeof(a[0]))

#if ANCAM_OVERRIDE
void ancam_signal(obs_source_t* source, const char* signal);
#else
#define ancam_signal(source, signal) /* */
#endif

void get_os_name_version(char *, size_t);
