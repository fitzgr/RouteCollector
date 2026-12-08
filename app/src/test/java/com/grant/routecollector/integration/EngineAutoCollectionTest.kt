package com.grant.routecollector.integration

import com.grant.routecollector.integration.EngineAutoCollection.Action.START
import com.grant.routecollector.integration.EngineAutoCollection.Action.STOP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EngineAutoCollectionTest {
    private val state = EngineAutoCollection()
    private val client = DriveBuddyShadowClient("http://localhost/v1/advisory", "test-token-123456")

    private fun observe(ms: Long, running: Boolean?, driveId: Long? = null, capturedMs: Long = ms) =
        state.observe(DriveBuddyShadowClient.TelemetrySnapshot(capturedMs, emptyMap(), running), ms, ms, driveId)

    @Test
    fun startsOnlyOnAnObservedOnTransitionAndHonorsManualStop() {
        assertNull(observe(1000, true))
        for (ms in 2000L..7000L step 1000L) assertNull(observe(ms, false))
        assertEquals(START, observe(8000, true))
        assertNull(observe(9000, true, driveId = 1))
        assertNull(observe(10000, true))
        for (ms in 11000L..16000L step 1000L) assertNull(observe(ms, false))
        assertEquals(START, observe(17000, true))
    }

    @Test
    fun stopsAnActiveDriveOnlyAfterFiveSecondsOfNewOffReadings() {
        assertNull(observe(1000, true, 1))
        for (ms in 2000L..6000L step 1000L) assertNull(observe(ms, false, 1))
        assertEquals(STOP, observe(7000, false, 1))
        assertNull(observe(8000, false, 1))
        assertNull(observe(9000, false))
    }

    @Test
    fun missingStaleRepeatedAndOutOfOrderSamplesCannotCompleteTheStopWindow() {
        assertNull(observe(1000, true, 1))
        assertNull(observe(2000, false, 1))
        assertNull(observe(3000, false, 1))
        assertNull(state.observe(null, 4000, 4000, 1))
        assertNull(observe(5000, false, 1, capturedMs = 3000))
        assertNull(observe(6000, false, 1, capturedMs = 2999))
        assertNull(observe(7000, false, 1, capturedMs = 4000))
        for (ms in 8000L..12000L step 1000L) assertNull(observe(ms, false, 1))
        assertEquals(STOP, observe(13000, false, 1))
    }

    @Test
    fun briefOffReadingAndSessionChangesResetDebounce() {
        assertNull(observe(1000, true, 1))
        assertNull(observe(2000, false, 1))
        assertNull(observe(3000, true, 1))
        for (ms in 4000L..8000L step 1000L) assertNull(observe(ms, false, 1))
        for (ms in 9000L..13000L step 1000L) assertNull(observe(ms, false, 2))
        assertEquals(STOP, observe(14000, false, 2))
    }

    @Test
    fun currentTelemetryWithZeroSpeedAndUnavailableResponsesLeaveRecordingAlone() {
        assertNull(observe(1000, true, 1))
        val idleState = EngineAutoCollection()
        for (ms in 2000L..10000L step 1000L) {
            val v1 = client.parseTelemetry("""{"available":true,"capturedAtMs":$ms,"signals":{"speedKph":0}}""")
            assertNull(state.observe(v1, ms, ms, 1))
            assertNull(idleState.observe(v1, ms, ms, null))
        }
        val unavailable = client.parseTelemetry(
            """{"available":false,"capturedAtMs":11000,"signals":{"engineRunning":false}}"""
        )
        assertNull(unavailable)
        assertNull(state.observe(unavailable, 11000, 11000, 1))
    }

    @Test
    fun staleAndOutOfOrderOnReadingsCannotStartADrive() {
        assertNull(observe(5000, false))
        assertNull(observe(6000, true, capturedMs = 5000))
        assertNull(observe(7000, true, capturedMs = 4999))
        assertNull(observe(9000, true, capturedMs = 6000))
        assertEquals(START, observe(10000, true))
    }

    @Test
    fun engineSignalRequiresAnExplicitAvailableSnapshotAndJsonBoolean() {
        fun engine(value: String, available: String = "true", captured: String = "1000") =
            client.parseTelemetry(
                """{"available":$available,"capturedAtMs":$captured,"signals":{"engineRunning":$value,"speedKph":0}}"""
            )?.engineRunning

        assertEquals(true, engine("true"))
        assertEquals(false, engine("false"))
        assertNull(engine("\"false\""))
        assertNull(engine("0"))
        assertNull(engine("false", available = "\"true\""))
        assertNull(engine("false", captured = "\"1000\""))
    }
}
