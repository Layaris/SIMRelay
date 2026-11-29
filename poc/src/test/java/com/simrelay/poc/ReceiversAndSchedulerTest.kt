package com.simrelay.poc

import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.simrelay.poc.boot.BootReceiver
import com.simrelay.poc.cycle.AlarmScheduler
import com.simrelay.poc.cycle.CycleService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 31, 34, 35, 36, 37])
class ReceiversAndSchedulerTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val am get() = shadowOf(app.getSystemService(AlarmManager::class.java))

    @Test fun bootCompletedStartsPostBootCheck() {
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        val started = shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(CycleService.ACTION_BOOT_CHECK, started.action)
    }

    @Test fun lockedBootOnlyLogsAndStartsNothing() {
        BootReceiver().onReceive(app, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun packageReplacedTriggersRecoveryCheck() {
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(CycleService.ACTION_RECOVER, shadowOf(app).nextStartedService.action)
    }

    @Test fun exactAlarmWhenPermitted() {
        if (Build.VERSION.SDK_INT >= 31) ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val at = System.currentTimeMillis() + 120_000
        val mode = AlarmScheduler.scheduleCycle(app, at, useAlarmClock = false)
        assertEquals("setExactAndAllowWhileIdle", mode)
        val alarm = am.peekNextScheduledAlarm()!!
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        assertEquals(at, alarm.triggerAtMs)
    }

    @Test fun inexactFallbackWhenPermissionDenied() {
        if (Build.VERSION.SDK_INT < 31) return // permesso inesistente su Android 11
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val mode = AlarmScheduler.scheduleCycle(app, System.currentTimeMillis() + 60_000, useAlarmClock = false)
        assertTrue(mode.startsWith("INESATTO"))
        assertNotNull(am.peekNextScheduledAlarm())
    }

    @Test fun alarmClockMode() {
        if (Build.VERSION.SDK_INT >= 31) ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val at = System.currentTimeMillis() + 300_000
        assertEquals("setAlarmClock", AlarmScheduler.scheduleCycle(app, at, useAlarmClock = true))
        assertNotNull(am.peekNextScheduledAlarm()!!.alarmClockInfo)
    }

    @Test fun cancelRemovesCycleAlarm() {
        AlarmScheduler.scheduleCycle(app, System.currentTimeMillis() + 60_000, useAlarmClock = false)
        AlarmScheduler.cancelCycle(app)
        assertTrue(am.scheduledAlarms.none { shadowOf(it.operation).savedIntent.action == AlarmScheduler.ACTION_CYCLE })
    }
}
