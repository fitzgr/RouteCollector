package com.grant.routecollector.ui

import com.grant.routecollector.integration.DriveBuddyShadowClient.TelemetrySnapshot
import org.junit.Assert.*
import org.junit.Test

class DrowsinessDetectorTest {
    private val side = "leftDriverData"
    private fun sample(t: Long, l: Double = 0.95, r: Double = 0.95, face: Double = 0.99) =
        TelemetrySnapshot(t, mapOf("$side.leftBlinkProb" to "$l", "$side.rightBlinkProb" to "$r",
            "$side.faceProb" to "$face", "$side.sunglassesProb" to "0.0"))
    @Test fun formatsOnlyModelDisplay() {
        assertEquals("0.988", formatDriverValue("sleepProb", "0.987654"))
        assertEquals("0.000123", formatDriverValue("sleepProb", "1.23456e-4"))
        assertEquals("123456", formatDriverValue("frameId", "123456"))
        assertEquals("false", formatDriverValue("enabled", "false"))
    }
    @Test fun ordinaryBlinkDoesNotTriggerButSustainedSamplesTriggerOnce() {
        val detector = DrowsinessDetector()
        assertFalse(detector.evaluate(sample(1000), side, true, 1000).triggered)
        assertFalse(detector.evaluate(sample(1250, 0.1, 0.1), side, true, 1250).triggered)
        for (t in 1500L..2500L step 250L) assertFalse(detector.evaluate(sample(t), side, true, t).triggered)
        val result = detector.evaluate(sample(2750), side, true, 2750)
        assertTrue(result.triggered)
        assertEquals(1250L, result.durationMs)
        assertFalse(detector.evaluate(sample(3000), side, true, 3000).triggered)
    }
    @Test fun gapsDuplicatesAndUncertainFaceDoNotAccumulate() {
        val detector = DrowsinessDetector()
        detector.evaluate(sample(1000), side, true, 1000)
        assertFalse(detector.evaluate(sample(1000), side, true, 1100).triggered)
        assertEquals(0L, detector.evaluate(sample(1800), side, true, 1800).durationMs)
        assertFalse(detector.evaluate(sample(2050, face=0.1), side, true, 2050).reliable)
        assertEquals(0L, detector.evaluate(sample(2300), side, true, 2300).durationMs)
        assertFalse(detector.evaluate(sample(2300), side, true, 3500).reliable)
    }
    @Test fun parkedTestFailsClosedWhenMovingEnabledOrStale() {
        val car = TelemetrySnapshot(1000, mapOf("vEgo" to "0.0", "standstill" to "true"))
        val controls = TelemetrySnapshot(1000, mapOf("active" to "false", "enabled" to "false"))
        assertTrue(canRunParkedTest(car, controls, null, 1000))
        assertFalse(canRunParkedTest(car, controls, 3f, 1000))
        assertFalse(canRunParkedTest(car, controls, null, 2500))
        assertFalse(canRunParkedTest(car, controls.copy(fields=mapOf("active" to "true", "enabled" to "true")), null, 1000))
        assertFalse(canRunParkedTest(car.copy(fields=car.fields + ("gearShifter" to "drive")), controls, null, 1000))
    }
}
