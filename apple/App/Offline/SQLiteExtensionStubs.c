// The offline database's SQLite bindings (SQLDelight's native driver, through SQLiter) name SQLite's extension loading,
// which macOS's system SQLite leaves out: without these the app doesn't launch ("symbol not found in flat namespace").
// The app never loads extensions, so the stubs only refuse. iOS's SQLite has the real functions.
#include <TargetConditionals.h>

#if TARGET_OS_OSX
int sqlite3_enable_load_extension(void *db, int onoff) {
    (void)db;
    (void)onoff;
    return 1; // SQLITE_ERROR
}

int sqlite3_load_extension(void *db, const char *file, const char *proc, char **errorMessage) {
    (void)db;
    (void)file;
    (void)proc;
    if (errorMessage) *errorMessage = 0;
    return 1; // SQLITE_ERROR
}
#endif
