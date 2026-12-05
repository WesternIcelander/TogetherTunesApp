package io.siggi.togethertunes.shared.viewmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Port of the server's `icons.test.mjs` (the mapping; the files and CSS checks are the platforms' resource tests). */
class IconsTest {
    @Test
    fun theIconsAndTheirHelpers() {
        assertEquals(
            listOf(
                "play", "pause", "stop", "prev", "next", "heart_empty", "heart_full", "speaker", "speaker_mute", "upvote",
                "delete", "skip", "more", "edit", "autoplayon", "autoplayoff", "library", "nowplaying", "room", "search",
                "device-selector",
            ),
            IconName.entries.map { it.file },
        )
        assertEquals("ic_play", IconName.PLAY.asset)
        assertEquals("ic_heart_full", IconName.HEART_FULL.asset)
        assertEquals("ic_device_selector", IconName.DEVICE_SELECTOR.asset)
        assertEquals(IconName.HEART_FULL, heartIcon(true))
        assertEquals(IconName.HEART_EMPTY, heartIcon(false))
        assertEquals(IconName.PAUSE, playIcon(true))
        assertEquals(IconName.PLAY, playIcon(false))
        assertEquals(IconName.SPEAKER_MUTE, speakerIcon(true))
        assertEquals(IconName.SPEAKER, speakerIcon(false))
        assertEquals(IconName.AUTOPLAY_ON, autoplayIcon(true))
        assertEquals(IconName.AUTOPLAY_OFF, autoplayIcon(false))
    }

    @Test
    fun playPauseAndStopAreDrawn256TimesTheirNeighbours() {
        assertEquals(2.56f, PLAY_ICON_SCALE)
        assertEquals(setOf(IconName.PLAY, IconName.PAUSE, IconName.STOP), IconName.entries.filter { it.circled }.toSet())
    }

    @Test
    fun theTabs() {
        assertEquals(IconName.LIBRARY, tabIcon(MobileTab.LIBRARY))
        assertEquals(IconName.NOW_PLAYING, tabIcon(MobileTab.NOW))
        assertEquals(IconName.ROOM, tabIcon(MobileTab.ROOM))
        assertEquals(IconName.SEARCH, tabIcon(MobileTab.SEARCH))
        assertNull(tabIcon(MobileTab.ACCOUNT))
    }

    @Test
    fun aMissingCoversPictureByMediaType() {
        assertEquals(CoverKind.MUSIC, coverKind("audio"))
        assertEquals(CoverKind.MUSIC_VIDEO, coverKind("music_video"))
        assertEquals(CoverKind.VIDEO, coverKind("show"))
        assertEquals(CoverKind.VIDEO, coverKind("video"))
        assertEquals(CoverKind.VIDEO, coverKind("movie"))
        assertEquals(CoverKind.MUSIC, coverKind("uncategorized"))
        assertEquals(CoverKind.MUSIC, coverKind(null))
        assertEquals(CoverKind.MUSIC, coverKind("nonsense"))
        assertEquals(listOf("music", "musicvideo", "video"), CoverKind.entries.map { it.file })
        assertEquals("cover_musicvideo", CoverKind.MUSIC_VIDEO.asset)
        assertEquals("cover_music_light", CoverKind.MUSIC.asset(dark = false))
        assertEquals("cover_video_dark", CoverKind.VIDEO.asset(dark = true))
    }
}
