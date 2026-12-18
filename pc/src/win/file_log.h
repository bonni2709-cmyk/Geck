/* Geck Remote - minimal file logger (UTF-8, append). */
#ifndef GECK_FILE_LOG_H
#define GECK_FILE_LOG_H

#include <stddef.h>

void flog_open(const wchar_t *dir);
void flog_write(const char *fmt, ...);
void flog_close(void);

#endif
