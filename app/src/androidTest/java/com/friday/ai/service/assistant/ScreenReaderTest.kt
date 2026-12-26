package com.friday.ai.service.assistant

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.ai.core.screen.ScreenText
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Reads a real app's screen through the assistant. Needs Friday to be the
 * phone's assistant:
 * `adb shell cmd role add-role-holder android.app.role.ASSISTANT com.friday.ai`,
 * and the running app kept: `adb shell am instrument --no-restart -w -e class … `
 */
@RunWith(AndroidJUnit4::class)
class ScreenReaderTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reader = ScreenReader(context)

    @Before
    fun assistant() = runBlocking {
        assumeTrue("Friday is not this phone's assistant", ScreenReader.available(context))
        // Starting the test restarted the app; Android binds the assistant again on its own.
        repeat(ATTEMPTS) { if (!reader.available()) delay(STEP_MS) }
        assertTrue("Android did not bind the assistant", reader.available())
    }

    @Test
    fun theAppInFrontIsReadAsTextAndPicture() = runBlocking {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
            "am start -W -a ${Settings.ACTION_DISPLAY_SETTINGS} -f ${Intent.FLAG_ACTIVITY_NEW_TASK}"
        ).close()
        delay(SETTLE_MS)

        val seen = reader.look()

        assertNotNull("nothing came back", seen)
        assertEquals("com.android.settings", seen!!.packageName)
        assertFalse("text was: ${seen.text}", ScreenText.thin(seen.text))
        assertTrue("text was: ${seen.text}", seen.text.contains("Brightness", ignoreCase = true))
        assertNotNull("no picture", seen.picture)
        assertNotNull("the picture can't be sent", seen.jpegBase64())
    }

    private companion object {
        const val ATTEMPTS = 40
        const val STEP_MS = 250L
        const val SETTLE_MS = 3_000L
    }
}
