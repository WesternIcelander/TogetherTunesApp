package io.siggi.togethertunes.shared.colour

import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.viewmodel.AppearanceLabels
import io.siggi.togethertunes.shared.viewmodel.HeartChoice
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Parsing the server's shapes (colour.test.mjs), what each scheme gets, and the kept copy. */
class AppearanceTest {
    private fun json(s: String) = Json.parseToJsonElement(s)
    private fun obj(s: String) = json(s).jsonObject

    @Test
    fun parsesTheServersShapes() {
        assertEquals(ColourPref.Simple(4, 5), AppearancePrefs.parseColour(json("""{"s":5,"h":4,"mode":"simple"}""")))
        assertEquals("""{"mode":"simple","h":4,"s":5}""", AppearancePrefs.colourJson(ColourPref.Simple(4, 5)).toString())
        val adv = """{"mode":"advanced","light":{"h":1,"s":2,"b":3},"dark":{"h":4,"s":5,"b":6}}"""
        assertEquals(ColourPref.Advanced(Hsb(1, 2, 3), Hsb(4, 5, 6)), AppearancePrefs.parseColour(json(adv)))
        assertEquals(adv, AppearancePrefs.colourJson(ColourPref.Advanced(Hsb(1, 2, 3), Hsb(4, 5, 6))).toString())
        for (bad in listOf(
            "null", "\"x\"", "[]", """{"mode":"simple","h":360,"s":1}""", """{"mode":"simple","h":1.5,"s":1}""",
            """{"mode":"simple","h":1,"s":101}""", """{"mode":"simple","h":1}""", """{"mode":"simple","h":1,"s":1,"b":1}""",
            """{"mode":"advanced","light":{"h":1,"s":2,"b":3}}""", """{"mode":"advanced","light":{"h":1,"s":2,"b":3},"dark":{"h":1,"s":2}}""",
            """{"mode":"hsl","h":1,"s":1}""", """{"mode":"simple","h":"1","s":1}""", """{"mode":"simple","h":-1,"s":1}""",
        )) {
            assertNull(AppearancePrefs.parseColour(json(bad)), bad)
        }
        assertEquals(ColourPref.Simple(3, 1), AppearancePrefs.parseColour(json("""{"mode":"simple","h":3.0,"s":1}""")))
        assertEquals(HeartPref.Accent, AppearancePrefs.parseHeart(json("\"accent\""), HeartPref.Pink))
        assertEquals(HeartPref.Text, AppearancePrefs.parseHeart(json("\"text\""), HeartPref.Pink))
        assertEquals(HeartPref.Pink, AppearancePrefs.parseHeart(json("\"blue\""), HeartPref.Pink))
        assertEquals(HeartPref.Text, AppearancePrefs.parseHeart(null, HeartPref.Text))
        assertEquals(LogoPref.FLAT, AppearancePrefs.parseLogo(json("\"flat\"")))
        assertEquals(LogoPref.DEFAULT, AppearancePrefs.parseLogo(json("\"x\"")))
        assertEquals(listOf("Text colour", "Pink", "Match accent", "Custom"), HeartChoice.entries.map { it.label })
    }

    @Test
    fun parsesASettingsAnswer() {
        val answer = obj(
            """{"doubleClickAlone":"play","webAudio":"auto","debug":false,"theme":"system","accent":{"mode":"simple","h":60,"s":100},""" +
                """"heartLiked":"accent","heartUnliked":{"mode":"simple","h":240,"s":100},"logo":"flat"}""",
        )
        val p = AppearancePrefs.parse(answer)
        assertEquals(AppearancePrefs(ColourPref.Simple(60, 100), HeartPref.Accent, HeartPref.Custom(ColourPref.Simple(240, 100)), LogoPref.FLAT), p)
        assertEquals(AppearancePrefs.DEFAULT, AppearancePrefs.parse(obj("""{"accent":"default","heartLiked":"pink","heartUnliked":"text","logo":"default"}""")))
        assertEquals(AppearancePrefs.DEFAULT, AppearancePrefs.parse(obj("""{"accent":"pink","heartLiked":7,"logo":true}""")))
        assertEquals(AppearancePrefs.DEFAULT, AppearancePrefs.parse(JsonObject(emptyMap())))
        assertEquals(p, AppearancePrefs.parse(p.toJson()), "the kept copy reads back")
        assertEquals(
            """{"theme":"system","accent":"default","heartLiked":"pink","heartUnliked":"text","logo":"default"}""",
            AppearancePrefs.DEFAULT.toJson().toString(),
        )
        // The Appearance (theme) comes along: anything not understood is Match System.
        assertEquals(ThemePref.DARK, AppearancePrefs.parse(obj("""{"theme":"dark"}""")).theme)
        assertEquals(ThemePref.LIGHT, AppearancePrefs.parse(obj("""{"theme":"light"}""")).theme)
        assertEquals(ThemePref.SYSTEM, AppearancePrefs.parse(obj("""{"theme":"Dark"}""")).theme)
        assertEquals(ThemePref.SYSTEM, AppearancePrefs.parse(obj("""{"theme":1}""")).theme)
        val dark = AppearancePrefs(theme = ThemePref.DARK)
        assertEquals(dark, AppearancePrefs.parse(dark.toJson()))
        assertTrue(ThemePref.DARK.dark(systemDark = false))
        assertFalse(ThemePref.LIGHT.dark(systemDark = true))
        assertTrue(ThemePref.SYSTEM.dark(systemDark = true))
    }

    @Test
    fun theDefaultsKeepThePlatformsLook() {
        for (scheme in Scheme.entries) {
            val c = AppearancePrefs.DEFAULT.colours(scheme)
            assertEquals(ThemeColour.PLATFORM_ACCENT, c.accent)
            assertFalse(c.customAccent)
            assertEquals(ThemeColour.of(Colours.PINK), c.heartLiked)
            assertEquals(ThemeColour.TEXT, c.heartUnliked)
            assertFalse(c.flatLogo)
        }
    }

    @Test
    fun aCustomAccentAndTheHeartsPerScheme() {
        val p = AppearancePrefs(accent = ColourPref.Simple(120, 80), heartLiked = HeartPref.Accent, heartUnliked = HeartPref.Pink, logo = LogoPref.FLAT)
        val l = p.colours(Scheme.LIGHT)
        val d = p.colours(dark = true)
        assertEquals("#0f8a0f", l.accent.rgb?.hex)
        assertEquals("#19e619", d.accent.rgb?.hex)
        assertTrue(l.customAccent)
        assertEquals(l.accent, l.heartLiked, "Match accent is the accent shown")
        assertEquals(d.accent, d.heartLiked)
        assertEquals("#d81b60", l.heartUnliked.rgb?.hex)
        assertEquals("#d81b60", d.heartUnliked.rgb?.hex)
        assertTrue(l.flatLogo && d.flatLogo)

        // Match accent with the default accent: the platform's tint (the web's #0b57d0 / #8ab4f8 is the web's own).
        val q = AppearancePrefs(heartLiked = HeartPref.Accent, heartUnliked = HeartPref.Custom(ColourPref.Simple(60, 100)))
        assertEquals(ThemeColour.PLATFORM_ACCENT, q.colours(Scheme.LIGHT).heartLiked)
        assertEquals("#7a7a00", q.colours(Scheme.LIGHT).heartUnliked.rgb?.hex)
        assertEquals("#ffff00", q.colours(Scheme.DARK).heartUnliked.rgb?.hex)
        val adv = AppearancePrefs(accent = ColourPref.Advanced(Hsb(0, 100, 50), Hsb(0, 50, 100)), heartLiked = HeartPref.Accent)
        assertEquals("#800000", adv.colours(Scheme.LIGHT).heartLiked.rgb?.hex)
        assertEquals("#ff8080", adv.colours(Scheme.DARK).heartLiked.rgb?.hex)
        assertEquals(ThemeColour.TEXT, AppearancePrefs(heartLiked = HeartPref.Text).colours(Scheme.DARK).heartLiked)
    }

    @Test
    fun contrastWarnings() {
        val c = ColourPref.Advanced(Hsb(60, 100, 100), Hsb(240, 100, 40))
        assertTrue(AppearanceLabels.contrastWarning(c, Scheme.LIGHT)!!.startsWith("Light mode: contrast 1.0:1, below 4.5:1"))
        assertTrue(AppearanceLabels.contrastWarning(c, Scheme.DARK)!!.startsWith("Dark mode: contrast "))
        val ok = ColourPref.Advanced(Hsb(0, 0, 0), Hsb(0, 0, 100))
        assertNull(AppearanceLabels.contrastWarning(ok, Scheme.LIGHT))
        assertNull(AppearanceLabels.contrastWarning(ok, Scheme.DARK))
    }

    @Test
    fun theKeptCopyAppliesAtOnceAndTheServersAnswerReplacesIt() = runTest {
        val store = MemoryKeyValueStore()
        var answer: JsonObject? = obj("""{"accent":{"mode":"simple","h":60,"s":100},"heartLiked":"text","heartUnliked":"pink","logo":"flat"}""")
        val source = SettingsSource { answer ?: throw IllegalStateException("offline") }

        val first = AppearanceStore(store, source)
        assertEquals(AppearancePrefs.DEFAULT, first.prefs.value, "nothing kept yet")
        assertTrue(first.refresh())
        val fromServer = AppearancePrefs(ColourPref.Simple(60, 100), HeartPref.Text, HeartPref.Pink, LogoPref.FLAT)
        assertEquals(fromServer, first.prefs.value)

        // The next launch (offline): the kept copy at once, and a failed refresh keeps it.
        answer = null
        val second = AppearanceStore(store, source)
        assertEquals(fromServer, second.prefs.value)
        assertFalse(second.refresh())
        assertEquals(fromServer, second.prefs.value)

        // A change from the settings applies and is kept.
        second.set(AppearancePrefs.DEFAULT)
        assertEquals(AppearancePrefs.DEFAULT, AppearanceStore(store, source).prefs.value)

        // A broken copy reads as the defaults.
        store.set(AppearanceStore.KEY, "{")
        assertEquals(AppearancePrefs.DEFAULT, AppearanceStore(store, source).prefs.value)
    }
}
