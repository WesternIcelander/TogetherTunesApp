package io.siggi.togethertunes.shared.room

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of the server's `devices.test.mjs` (play on several devices: the devices list's rules). */
class DevicesTest {
    private fun dev(
        id: String,
        kind: String = "web",
        name: String? = null,
        active: Boolean = false,
        thisDevice: Boolean = false,
        thisWindow: Boolean = false,
        room: String? = null,
        alone: Boolean = false,
    ) = DeviceItem(id, kind, name, active, thisDevice, thisWindow, room, alone)

    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    @Test
    fun theMessageIsCheckedMalformedItemsAreSkippedMissingFlagsAreFalse() {
        assertNull(Devices.parse(json("""{"type":"devices"}""")))
        val list = Devices.parse(
            json(
                """{"type":"devices","multiOutput":true,"items":[
                  {"deviceId":"aaaaaaaa","kind":"ios","name":"Siggi's iPhone","active":true,"room":"Lounge","extra":1},
                  {"kind":"web"}, null, "x",
                  {"deviceId":"bbbbbbbb","active":"yes","thisDevice":true,"thisWindow":true,"alone":true,"name":""}
                ]}""",
            ),
        )
        assertEquals(
            DeviceList(
                true,
                listOf(
                    dev("aaaaaaaa", kind = "ios", name = "Siggi's iPhone", active = true, room = "Lounge"),
                    dev("bbbbbbbb", thisDevice = true, thisWindow = true, alone = true),
                ),
            ),
            list,
        )
        assertFalse(Devices.parse(json("""{"items":[]}"""))!!.multiOutput)
    }

    @Test
    fun namesTheGivenOneElseWebBrowserForTheWebElseTheAppKinds() {
        assertEquals("Web Browser", Devices.name("web", null))
        assertEquals("Desk", Devices.name("web", "Desk"))
        assertEquals("Android device", Devices.name("android", null))
        assertEquals("iPhone or iPad", Devices.name("ios", null))
        assertEquals("Desktop app", Devices.name("desktop", null))
        assertEquals("Web Browser", Devices.name("something", null))
    }

    @Test
    fun rowsThisDeviceTheOtherDevicesRoomCheckAndDash() {
        val list = DeviceList(
            false,
            listOf(
                dev("here0000", thisDevice = true, active = true, thisWindow = false),
                dev("phone000", kind = "ios", name = "Phone", room = "Lounge"),
                dev("tablet00", kind = "android", alone = true),
            ),
        )
        val rows = Devices.rows(list)
        assertEquals(
            listOf(
                listOf("Web Browser", "This device", DeviceMark.DASH, DeviceChecked.MIXED, false),
                listOf("Phone", "Lounge", DeviceMark.NONE, DeviceChecked.FALSE, false),
                listOf("Android device", "On its own", DeviceMark.NONE, DeviceChecked.FALSE, false),
            ),
            rows.map { listOf(it.name, it.subtitle, it.mark, it.checked, it.inert) },
        )
        assertEquals("Web Browser (This device): plays in another window", rows[0].label)
        assertEquals("Phone (Lounge): doesn't play", rows[1].label)
        // This window plays: a check, and with the option off a tap does nothing.
        val mine = Devices.rows(DeviceList(false, listOf(dev("here0000", thisDevice = true, active = true, thisWindow = true))))
        assertEquals(listOf<Any>(DeviceMark.CHECK, DeviceChecked.TRUE, true), listOf(mine[0].mark, mine[0].checked, mine[0].inert))
        assertEquals("Web Browser (This device): plays", mine[0].label)
        // This device in another room.
        assertEquals(
            "This device · Lounge",
            Devices.rows(DeviceList(false, listOf(dev("x0000000", thisDevice = true, room = "Lounge"))))[0].subtitle,
        )
    }

    @Test
    fun aTapWithTheOptionOffAnotherDevicePlaysInsteadAPlayingOneStays() {
        val list = DeviceList(false, listOf(dev("here0000", thisDevice = true, thisWindow = true, active = true), dev("phone000")))
        assertEquals(DeviceAction.Activate("phone000"), Devices.click(list, "phone000"))
        assertEquals(json("""{"type":"sound.activate","deviceId":"phone000"}"""), Devices.message(Devices.click(list, "phone000")))
        assertEquals(DeviceAction.None, Devices.click(list, "here0000"))
        assertNull(Devices.message(DeviceAction.None))
        assertEquals(DeviceAction.None, Devices.click(list, "nope0000"))
    }

    @Test
    fun thisDevicesRowMovesTheSoundHereWheneverThisWindowDoesntPlay() {
        val dash = DeviceList(false, listOf(dev("here0000", thisDevice = true, active = true), dev("phone000")))
        assertEquals(DeviceAction.MoveHere, Devices.click(dash, "here0000"))
        assertNull(Devices.message(DeviceAction.MoveHere))
        val elsewhere = DeviceList(false, listOf(dev("here0000", thisDevice = true), dev("phone000", active = true)))
        assertEquals(DeviceAction.MoveHere, Devices.click(elsewhere, "here0000"))
        // Option on, the dash, another device playing too: still moves here (never turns this device off).
        val multi = DeviceList(true, listOf(dev("here0000", thisDevice = true, active = true), dev("phone000", active = true)))
        assertEquals(DeviceAction.MoveHere, Devices.click(multi, "here0000"))
    }

    @Test
    fun aTapWithTheOptionOnTogglesTheLastOnePlayingCantBeTurnedOff() {
        val two = DeviceList(
            true,
            listOf(
                dev("here0000", thisDevice = true, thisWindow = true, active = true),
                dev("phone000", active = true),
                dev("tv000000"),
            ),
        )
        assertEquals(DeviceAction.Deactivate("phone000"), Devices.click(two, "phone000"))
        assertEquals(json("""{"type":"sound.deactivate","deviceId":"phone000"}"""), Devices.message(Devices.click(two, "phone000")))
        assertEquals(DeviceAction.Deactivate("here0000"), Devices.click(two, "here0000"))
        assertEquals(DeviceAction.Activate("tv000000"), Devices.click(two, "tv000000"))
        val one = DeviceList(true, listOf(dev("here0000", thisDevice = true), dev("phone000", active = true)))
        assertEquals(DeviceAction.None, Devices.click(one, "phone000"))
        assertTrue(Devices.rows(one)[1].inert)
    }

    @Test
    fun theSwitchThisWindowPlayingTheNameField() {
        assertEquals(json("""{"type":"sound.multi","enabled":true}"""), Devices.multiMessage(true))
        assertEquals(json("""{"type":"sound.multi","enabled":false}"""), Devices.multiMessage(false))
        assertFalse(Devices.thisWindowPlays(null))
        assertFalse(Devices.thisWindowPlays(DeviceList(false, listOf(dev("a0000000", thisDevice = true, active = true)))))
        assertTrue(Devices.thisWindowPlays(DeviceList(false, listOf(dev("a0000000", thisDevice = true, thisWindow = true, active = true)))))
        assertEquals("", Devices.thisDeviceName(null))
        assertEquals("Desk", Devices.thisDeviceName(DeviceList(false, listOf(dev("a0000000"), dev("b0000000", thisDevice = true, name = "Desk")))))
        assertEquals("", Devices.thisDeviceName(DeviceList(false, listOf(dev("b0000000", thisDevice = true)))))
        assertEquals("Living room", Devices.nameBody("  Living   room "))
        assertNull(Devices.nameBody("   "))
        assertEquals("Play on a speaker or TV…", Devices.PLAYBACK_TARGET_TEXT)
        assertEquals("Play on several devices at once", Devices.MULTI_OUTPUT_TEXT)
    }

    @Test
    fun deviceIdsTakeTheWindowIdsSyntax() {
        assertTrue(Devices.validId("0193a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b"))
        assertTrue(Devices.validId("abc_DEF-12"))
        assertFalse(Devices.validId("short"))
        assertFalse(Devices.validId("has space here"))
        assertFalse(Devices.validId("x".repeat(65)))
    }
}
