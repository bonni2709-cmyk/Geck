/* Geck Remote - embedded ViGEmBus installer extraction + elevation helper. */
#ifndef GECK_INSTALLER_H
#define GECK_INSTALLER_H

#include <windows.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Extract embedded resource RCDATA 301 (the ViGEmBus installer) to
 * %LOCALAPPDATA%\GeckRemote\ViGEmBus_Setup.exe. Returns 0 ok, -1 error.
 * On success writes UTF-8 path into out_path. */
int geck_extract_driver_installer(char *out_path, int cap);

/* Run a file with UAC elevation using ShellExecuteExW "runas". Returns 0 ok. */
int geck_shell_runas(const char *utf8_path, const char *utf8_params, DWORD *exit_code);

/* Return 1 if driver is installed (checks device interface). */
int geck_driver_installed(void);

/* Return 1 if process is elevated. */
int geck_is_elevated(void);

#ifdef __cplusplus
}
#endif

#endif
