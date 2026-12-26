package com.friday.ai.service.pilot

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.friday.ai.core.Radio
import com.friday.ai.core.pilot.PilotElement
import com.friday.ai.core.pilot.PilotLoop
import com.friday.ai.core.pilot.PilotMind
import com.friday.ai.core.pilot.PilotStep
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pilot in Android's real Settings, with a scripted mind instead of a model.
 * Needs Pilot on and the running app kept (`am instrument --no-restart`):
 * `adb shell settings put secure enabled_accessibility_services
 * com.friday.ai/com.friday.ai.service.pilot.PilotService`
 */
@RunWith(AndroidJUnit4::class)
class PilotTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun pilotIsOn() = assumeNotNull(PilotService.running)

    private fun open(action: String) = runBlocking {
        context.startActivity(
            Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        delay(SETTLE_MS)
    }

    @Test
    fun aRealScreenIsReadAndWalkedThrough() = runBlocking {
        open(Settings.ACTION_SETTINGS)
        val hands = PilotService.running!!
        val seen = hands.look()
        assertNotNull(seen)
        assertEquals("com.android.settings", seen!!.packageName)
        val network = seen.elements.indexOfFirst { it.kind == PilotElement.Kind.BUTTON && "Network" in it.label }
        assertTrue("no Network row in:\n${seen.describe()}", network >= 0)

        val screens = mutableListOf<String>()
        val mind = PilotMind { _, done, screen ->
            screens += screen
            listOf(if (done.isEmpty()) PilotStep.Tap(network) else PilotStep.Finish("ok"))
        }
        assertEquals(PilotLoop.Outcome.Done("ok"), PilotLoop("open network", hands, mind).run())
        assertTrue("did not get to the network page:\n${screens.last()}", "Hotspot" in screens.last())
    }

    @Test
    fun wifiIsSwitchedOffAndOnByItsOwnSwitch() {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        flips(Radio.WIFI) { wifi.isWifiEnabled }
    }

    @Test
    fun bluetoothIsSwitchedOffAndOnByItsOwnSwitch() {
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        assumeNotNull(adapter)
        flips(Radio.BLUETOOTH) { adapter.isEnabled }
    }

    private fun flips(radio: Radio, isOn: () -> Boolean) = runBlocking {
        val shortcuts = PilotShortcuts(context)
        val before = isOn()
        for (on in listOf(!before, before)) {
            val reply = shortcuts.switch(radio, on, isOn, russian = false)
            assertEquals("${radio.label} is ${if (on) "on" else "off"}.", reply)
            assertEquals(on, isOn())
            // Nobody asks for both in one breath; the shade has to fold away.
            delay(SETTLE_MS)
        }
    }

    private companion object {
        const val SETTLE_MS = 2_000L
    }
}
