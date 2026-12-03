package io.siggi.togethertunes.desktop.mpv

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** `LC_NUMERIC` set to `C` before `mpv_create`, so libmpv starts under a desktop locale (PLAN.md, Linux locale fix). */
class MpvLocaleTest {
    @AfterEach
    fun restore() {
        MpvLocale.ensureCNumeric()
    }

    /** A non-C numeric locale the C library knows here (skipped where none is installed, e.g. a bare container). */
    private fun useNonCLocale(): String {
        assumeTrue(MpvLocale.lcNumeric != null, "no libc locale on this platform")
        val name = listOf("de_DE.UTF-8", "de_DE.utf8", "en_US.UTF-8", "en_US.utf8").firstOrNull { MpvLocale.setNumeric(it) }
        assumeTrue(name != null, "no non-C locale installed")
        return name!!
    }

    @Test
    fun setsNumericBackToC() {
        val name = useNonCLocale()
        assertEquals(name, MpvLocale.numeric())
        assertEquals(name, MpvLocale.ensureCNumeric())
        assertEquals("C", MpvLocale.numeric())
        assertNull(MpvLocale.ensureCNumeric(), "already C: nothing to change")
    }

    /** The bug itself: mpv refuses to start under a non-C numeric locale. */
    @Test
    fun mpvRefusesANonCLocale() {
        val loaded = LibMpvLocator.loadOrNull()
        assumeTrue(loaded != null, "libmpv not installed")
        useNonCLocale()
        val ctx = loaded!!.lib.mpv_create()
        if (ctx != null) loaded.lib.mpv_terminate_destroy(ctx)
        assertNull(ctx, "mpv_create under a non-C LC_NUMERIC")
    }

    @Test
    fun mpvStartsUnderADesktopLocale() {
        val loaded = LibMpvLocator.loadOrNull()
        assumeTrue(loaded != null, "libmpv not installed")
        useNonCLocale()
        Mpv(loaded!!.lib).use { mpv ->
            mpv.setOption("vo", "null")
            mpv.setOption("ao", "null")
            mpv.initialize()
            assertNotNull(mpv.getString("mpv-version"))
        }
        assertEquals("C", MpvLocale.numeric())
    }
}
