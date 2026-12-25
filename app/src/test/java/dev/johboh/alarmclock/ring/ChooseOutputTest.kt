package dev.johboh.alarmclock.ring

import android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
import android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
import android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
import android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
import android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
import android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChooseOutputTest {
    private val phone = listOf(TYPE_BUILTIN_EARPIECE, TYPE_BUILTIN_SPEAKER)

    @Test fun `without headphones Android chooses`() {
        for (alsoSpeaker in listOf(true, false)) {
            assertNull(chooseOutput(alsoSpeaker, phone, listOf(TYPE_BUILTIN_SPEAKER)))
            assertNull(chooseOutput(alsoSpeaker, phone, null))
        }
    }

    @Test fun `Android plays alarms in the speaker and the headphones`() {
        val connected = phone + TYPE_BLUETOOTH_A2DP
        assertNull(chooseOutput(true, connected, listOf(TYPE_BUILTIN_SPEAKER, TYPE_BLUETOOTH_A2DP)))
        assertNull("before Android 13 it doesn't tell", chooseOutput(true, connected, null))
        assertNull(chooseOutput(true, connected, emptyList()))
    }

    @Test fun `the speaker is chosen where Android would leave it out`() {
        // On vibrate, with some Bluetooth headsets.
        assertEquals(TYPE_BUILTIN_SPEAKER, chooseOutput(true, phone + TYPE_BLUETOOTH_A2DP, listOf(TYPE_BLUETOOTH_SCO)))
        assertEquals(TYPE_BUILTIN_SPEAKER, chooseOutput(true, phone + TYPE_BLE_HEADSET, listOf(TYPE_BLE_HEADSET)))
        assertNull("there is no speaker", chooseOutput(true, listOf(TYPE_BLE_HEADSET), listOf(TYPE_BLE_HEADSET)))
    }

    @Test fun `only the headphones, if the user wants that`() {
        assertEquals(TYPE_BLUETOOTH_A2DP, chooseOutput(false, phone + TYPE_BLUETOOTH_A2DP, listOf(TYPE_BUILTIN_SPEAKER, TYPE_BLUETOOTH_A2DP)))
        assertEquals("the cable first", TYPE_WIRED_HEADPHONES, chooseOutput(false, phone + TYPE_BLUETOOTH_A2DP + TYPE_WIRED_HEADPHONES, null))
    }
}
