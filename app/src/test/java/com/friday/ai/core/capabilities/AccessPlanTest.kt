package com.friday.ai.core.capabilities

import com.friday.ai.core.capabilities.Diagnostics.Fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessPlanTest {

    private val everything = FridayCapabilities(
        permissions = FridayCapabilities.Permissions(
            microphone = true, overlay = true, notificationListener = true, postNotifications = true, contacts = true,
            phone = true, calendar = true, location = true, batteryExempt = true, dndAccess = true,
            writeSettings = true, nearbyDevices = true, sms = true, backgroundLocation = true, fullScreen = true,
            keptPermissions = true, pilot = true
        ),
        assistant = FridayCapabilities.Assistant(active = true, seesScreen = true)
    )

    @Test
    fun `nothing is left to ask once everything is allowed`() {
        assertNull(AccessPlan.next(AccessPlan.steps(everything)))
    }

    @Test
    fun `ordinary permissions come first, then location all the time`() {
        val steps = AccessPlan.steps(FridayCapabilities())
        assertEquals(AccessPlan.BASICS, AccessPlan.next(steps)?.id)
        val basicsGiven = everything.copy(
            permissions = everything.permissions.copy(backgroundLocation = false, overlay = false)
        )
        assertEquals(Fix.BACKGROUND_LOCATION, AccessPlan.next(AccessPlan.steps(basicsGiven))?.fix)
    }

    @Test
    fun `one missing calendar brings the basics back`() {
        val c = everything.copy(permissions = everything.permissions.copy(calendar = false))
        assertEquals(AccessPlan.BASICS, AccessPlan.next(AccessPlan.steps(c))?.id)
    }

    @Test
    fun `every step but the basics has a way to be fixed`() {
        assertTrue(AccessPlan.steps(FridayCapabilities()).all { (it.fix == null) == (it.id == AccessPlan.BASICS) })
    }
}
