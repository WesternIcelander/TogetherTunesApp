// See tt_smtc.h. C++/WinRT over Windows.Media.SystemMediaTransportControls, obtained for the app's window through
// ISystemMediaTransportControlsInterop (a desktop app has no CoreWindow).
#include "tt_smtc.h"

#include <windows.h>
#include <unknwn.h>

#include <systemmediatransportcontrolsinterop.h>

#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Media.h>
#include <winrt/Windows.Storage.Streams.h>

#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>

using namespace winrt;
using namespace winrt::Windows::Foundation;
using namespace winrt::Windows::Media;
using namespace winrt::Windows::Storage::Streams;

struct tt_smtc {
    SystemMediaTransportControls controls{nullptr};
    event_token button_token{};
    // Shared with the event handler, which may still be running on a thread pool thread while tt_smtc_destroy runs.
    std::shared_ptr<std::atomic<tt_smtc_button_callback>> callback;
    std::mutex lock;
};

namespace {

int to_result(hresult_error const &e) {
    int32_t code = e.code();
    return code < 0 ? code : -1;
}

hstring to_hstring_or_empty(const wchar_t *s) {
    return s ? hstring(s) : hstring();
}

// Joins the process's multi-threaded apartment on the creating thread, left joined for the thread's life (S_OK /
// S_FALSE). RPC_E_CHANGED_MODE: the thread is already an STA, which the calls work from too. The other functions run
// in that apartment, or in the implicit MTA that exists from then on.
void ensure_apartment() {
    HRESULT hr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    (void)hr;
}

}  // namespace

extern "C" TT_SMTC_API tt_smtc *tt_smtc_create(void *hwnd, tt_smtc_button_callback callback) {
    if (!hwnd) return nullptr;
    ensure_apartment();
    try {
        auto interop = get_activation_factory<SystemMediaTransportControls, ISystemMediaTransportControlsInterop>();
        SystemMediaTransportControls controls{nullptr};
        check_hresult(interop->GetForWindow(static_cast<HWND>(hwnd), guid_of<SystemMediaTransportControls>(),
                                            put_abi(controls)));
        auto smtc = new tt_smtc();
        smtc->controls = controls;
        smtc->callback = std::make_shared<std::atomic<tt_smtc_button_callback>>(callback);
        auto shared_callback = smtc->callback;
        controls.IsEnabled(false);
        controls.IsPlayEnabled(false);
        controls.IsPauseEnabled(false);
        controls.IsNextEnabled(false);
        controls.IsPreviousEnabled(false);
        controls.IsStopEnabled(false);
        controls.IsFastForwardEnabled(false);
        controls.IsRewindEnabled(false);
        controls.PlaybackStatus(MediaPlaybackStatus::Closed);
        smtc->button_token = controls.ButtonPressed(
            [shared_callback](SystemMediaTransportControls const &,
                              SystemMediaTransportControlsButtonPressedEventArgs const &args) {
                tt_smtc_button_callback cb = shared_callback->load();
                if (!cb) return;
                switch (args.Button()) {
                    case SystemMediaTransportControlsButton::Play: cb(TT_SMTC_BUTTON_PLAY); break;
                    case SystemMediaTransportControlsButton::Pause: cb(TT_SMTC_BUTTON_PAUSE); break;
                    case SystemMediaTransportControlsButton::Next: cb(TT_SMTC_BUTTON_NEXT); break;
                    default: break;
                }
            });
        return smtc;
    } catch (hresult_error const &) {
        return nullptr;
    } catch (...) {
        return nullptr;
    }
}

extern "C" TT_SMTC_API int tt_smtc_set_metadata(tt_smtc *smtc, const wchar_t *title, const wchar_t *artist,
                                                const wchar_t *album, const wchar_t *artwork_url) {
    if (!smtc) return -1;
    std::lock_guard<std::mutex> guard(smtc->lock);
    try {
        auto updater = smtc->controls.DisplayUpdater();
        if (!title) {
            updater.ClearAll();
            updater.Update();
            smtc->controls.IsEnabled(false);
            return 0;
        }
        updater.ClearAll();
        updater.Type(MediaPlaybackType::Music);
        auto music = updater.MusicProperties();
        music.Title(to_hstring_or_empty(title));
        music.Artist(to_hstring_or_empty(artist));
        music.AlbumTitle(to_hstring_or_empty(album));
        if (artwork_url && *artwork_url) {
            updater.Thumbnail(RandomAccessStreamReference::CreateFromUri(Uri(hstring(artwork_url))));
        } else {
            updater.Thumbnail(nullptr);
        }
        updater.Update();
        smtc->controls.IsEnabled(true);
        return 0;
    } catch (hresult_error const &e) {
        return to_result(e);
    }
}

extern "C" TT_SMTC_API int tt_smtc_set_state(tt_smtc *smtc, int state, int buttons) {
    if (!smtc) return -1;
    std::lock_guard<std::mutex> guard(smtc->lock);
    try {
        auto &c = smtc->controls;
        switch (state) {
            case TT_SMTC_STATE_PLAYING: c.PlaybackStatus(MediaPlaybackStatus::Playing); break;
            case TT_SMTC_STATE_PAUSED: c.PlaybackStatus(MediaPlaybackStatus::Paused); break;
            default: c.PlaybackStatus(MediaPlaybackStatus::Closed); break;
        }
        c.IsPlayEnabled((buttons & TT_SMTC_ENABLE_PLAY) != 0);
        c.IsPauseEnabled((buttons & TT_SMTC_ENABLE_PAUSE) != 0);
        c.IsNextEnabled((buttons & TT_SMTC_ENABLE_NEXT) != 0);
        return 0;
    } catch (hresult_error const &e) {
        return to_result(e);
    }
}

extern "C" TT_SMTC_API int tt_smtc_set_timeline(tt_smtc *smtc, int64_t duration_ms, int64_t position_ms) {
    if (!smtc) return -1;
    std::lock_guard<std::mutex> guard(smtc->lock);
    try {
        SystemMediaTransportControlsTimelineProperties timeline;
        using std::chrono::milliseconds;
        if (duration_ms >= 0) {
            if (position_ms < 0) position_ms = 0;
            if (position_ms > duration_ms) position_ms = duration_ms;
            timeline.StartTime(milliseconds(0));
            timeline.EndTime(milliseconds(duration_ms));
            // No seeking: the seekable range is empty.
            timeline.MinSeekTime(milliseconds(0));
            timeline.MaxSeekTime(milliseconds(0));
            timeline.Position(milliseconds(position_ms));
        }
        smtc->controls.UpdateTimelineProperties(timeline);
        return 0;
    } catch (hresult_error const &e) {
        return to_result(e);
    }
}

extern "C" TT_SMTC_API void tt_smtc_destroy(tt_smtc *smtc) {
    if (!smtc) return;
    {
        std::lock_guard<std::mutex> guard(smtc->lock);
        smtc->callback->store(nullptr);
        try {
            smtc->controls.ButtonPressed(smtc->button_token);
            smtc->controls.DisplayUpdater().ClearAll();
            smtc->controls.DisplayUpdater().Update();
            smtc->controls.IsEnabled(false);
        } catch (...) {
        }
        smtc->controls = nullptr;
    }
    delete smtc;
}
