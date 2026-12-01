package io.siggi.togethertunes.desktop.lifecycle

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkWatchTest {
    private val wifi = NetInterface("en0", listOf("192.168.1.20", "fe80::1%en0"))
    private val cable = NetInterface("en5", listOf("10.0.0.7"))

    @Test
    fun theFirstLookIsTheStartingPoint() {
        val w = NetworkWatch()
        assertFalse(w.changed(listOf(wifi)))
        assertFalse(w.changed(listOf(wifi)))
    }

    @Test
    fun anotherInterfaceOrAddressIsAChange() {
        val w = NetworkWatch()
        w.changed(listOf(wifi))
        assertTrue(w.changed(listOf(wifi, cable)), "cable plugged in")
        assertTrue(w.changed(listOf(cable)), "Wi-Fi off")
        assertTrue(w.changed(listOf(cable.copy(addresses = listOf("10.0.0.8")))), "a new address")
        assertTrue(w.changed(emptyList()), "offline")
        assertTrue(w.changed(listOf(wifi)), "back online")
    }

    @Test
    fun theOrderDoesNotMatter() {
        val w = NetworkWatch()
        w.changed(listOf(wifi, cable))
        assertFalse(w.changed(listOf(cable, wifi.copy(addresses = wifi.addresses.reversed()))))
    }

    @Test
    fun theComputersInterfacesCanBeRead() {
        // Whatever this machine has; only that reading them doesn't throw and loopback is left out.
        val list = DesktopLifecycle.currentInterfaces()
        assertTrue(list.none { it.name == "lo" || it.name == "lo0" })
    }
}
