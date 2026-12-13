package com.shilapi.xcertplay.legacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LegacyAutoSetupTest {
    @Test
    fun prefersConnectedRenamedIphoneOverStaleDisconnectedIphone() {
        val chosen = LegacyAutoSetup.selectAutoIphone(
            listOf(
                LegacyAutoSetup.BondedCandidate("AA:00:00:00:00:01", "iPhone", matchesIphone = true, connected = false),
                LegacyAutoSetup.BondedCandidate("AA:00:00:00:00:02", "Redmi iPhone 13Pro", matchesIphone = true, connected = true),
            ),
        )
        assertEquals("AA:00:00:00:00:02", chosen?.address)
        assertEquals("Redmi iPhone 13Pro", chosen?.displayName)
    }

    @Test
    fun doesNotSelectDisconnectedIphoneWhenAnotherBondedPhoneIsConnected() {
        val chosen = LegacyAutoSetup.selectAutoIphone(
            listOf(
                LegacyAutoSetup.BondedCandidate("AA:00:00:00:00:01", "iPhone", matchesIphone = true, connected = false),
                LegacyAutoSetup.BondedCandidate("AA:00:00:00:00:02", "Redmi 13Pro", matchesIphone = false, connected = true),
            ),
        )
        assertNull(chosen)
    }

    @Test
    fun selectsSingleDisconnectedIphoneWhenNoOtherDeviceIsConnected() {
        val chosen = LegacyAutoSetup.selectAutoIphone(
            listOf(
                LegacyAutoSetup.BondedCandidate("AA:00:00:00:00:01", "Redmi iPhone 13Pro", matchesIphone = true, connected = false),
                LegacyAutoSetup.BondedCandidate("AA:00:00:00:00:02", "Car OBD", matchesIphone = false, connected = false),
            ),
        )
        assertEquals("AA:00:00:00:00:01", chosen?.address)
    }

    @Test
    fun returnsNullWhenMultipleIphonesAreAmbiguous() {
        val disconnectedPair = LegacyAutoSetup.selectAutoIphone(
            listOf(
                LegacyAutoSetup.BondedCandidate("AA:00:00:00:00:01", "iPhone", matchesIphone = true, connected = false),
                LegacyAutoSetup.BondedCandidate("AA:00:00:00:00:02", "Redmi iPhone 13Pro", matchesIphone = true, connected = false),
            ),
        )
        assertNull(disconnectedPair)

        val connectedPair = LegacyAutoSetup.selectAutoIphone(
            listOf(
                LegacyAutoSetup.BondedCandidate("AA:00:00:00:00:01", "iPhone", matchesIphone = true, connected = true),
                LegacyAutoSetup.BondedCandidate("AA:00:00:00:00:02", "Redmi iPhone 13Pro", matchesIphone = true, connected = true),
            ),
        )
        assertNull(connectedPair)
    }
}
