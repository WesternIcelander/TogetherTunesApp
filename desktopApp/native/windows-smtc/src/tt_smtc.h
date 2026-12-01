// The Windows media-controls helper of the TogetherTunes desktop app: a minimal C API over Windows' System Media
// Transport Controls (the media flyout, the media keys and the lock screen), called from Kotlin through JNA
// (desktopApp/src/main/kotlin/io/siggi/togethertunes/desktop/media/SmtcMediaControls.kt, which mirrors this file).
//
// Every function may be called from any thread; the app calls them from its UI thread. Strings are UTF-16
// (wchar_t, JNA's WString). Functions returning int return 0 on success and a negative HRESULT-derived value on error.
#pragma once

#include <stdint.h>

#ifdef TT_SMTC_BUILD
#define TT_SMTC_API __declspec(dllexport)
#else
#define TT_SMTC_API __declspec(dllimport)
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef struct tt_smtc tt_smtc;

// The buttons passed to the callback.
#define TT_SMTC_BUTTON_PLAY 0
#define TT_SMTC_BUTTON_PAUSE 1
#define TT_SMTC_BUTTON_NEXT 2

// The states of tt_smtc_set_state.
#define TT_SMTC_STATE_CLOSED 0
#define TT_SMTC_STATE_PLAYING 1
#define TT_SMTC_STATE_PAUSED 2

// The button mask of tt_smtc_set_state.
#define TT_SMTC_ENABLE_PLAY 1
#define TT_SMTC_ENABLE_PAUSE 2
#define TT_SMTC_ENABLE_NEXT 4

// Called on a Windows thread pool thread when a button is pressed (TT_SMTC_BUTTON_*).
typedef void (*tt_smtc_button_callback)(int button);

// The controls of the top-level window hwnd, hidden until metadata is set. NULL on failure.
TT_SMTC_API tt_smtc *tt_smtc_create(void *hwnd, tt_smtc_button_callback callback);

// Shows a song: title, artist, album (each may be NULL or empty) and the artwork's http(s) URL (NULL: none).
// A NULL title clears the display and hides the controls.
TT_SMTC_API int tt_smtc_set_metadata(tt_smtc *smtc, const wchar_t *title, const wchar_t *artist, const wchar_t *album,
                                     const wchar_t *artwork_url);

// The playback state (TT_SMTC_STATE_*) and the enabled buttons (TT_SMTC_ENABLE_*); previous, stop and seeking are
// always off.
TT_SMTC_API int tt_smtc_set_state(tt_smtc *smtc, int state, int buttons);

// The progress bar: duration and position in ms; a negative duration clears it.
TT_SMTC_API int tt_smtc_set_timeline(tt_smtc *smtc, int64_t duration_ms, int64_t position_ms);

// Hides the controls, stops the callback and frees smtc.
TT_SMTC_API void tt_smtc_destroy(tt_smtc *smtc);

#ifdef __cplusplus
}
#endif
