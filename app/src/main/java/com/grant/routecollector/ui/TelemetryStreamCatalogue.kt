package com.grant.routecollector.ui

internal object TelemetryStreamCatalogue {
    const val schemaVersion = "openpilot v0.9.7"

    val mainStreams = listOf(
        "carState", "controlsState", "radarState", "modelV2", "liveLocationKalman", "navInstruction",
    )

    // Service names from the v0.9.7 cereal registry, excluding the six main tabs.
    val moreStreams = listOf(
        "accelerometer", "accelerometer2", "androidLog", "cameraOdometry", "can",
        "carControl", "carOutput", "carParams", "clocks", "customReservedRawData0",
        "customReservedRawData1", "customReservedRawData2", "deviceState",
        "driverCameraState", "driverEncodeData", "driverEncodeIdx", "driverMonitoringState",
        "driverStateV2", "errorLogMessage", "gnssMeasurements", "gpsLocation",
        "gpsLocationExternal", "gpsNMEA", "gyroscope", "gyroscope2", "lightSensor",
        "liveCalibration", "liveParameters", "liveTorqueParameters", "liveTracks",
        "livestreamDriverEncodeData", "livestreamDriverEncodeIdx", "livestreamRoadEncodeData",
        "livestreamRoadEncodeIdx", "livestreamWideRoadEncodeData", "livestreamWideRoadEncodeIdx",
        "logMessage", "longitudinalPlan", "magnetometer", "managerState", "microphone",
        "navRoute", "navThumbnail", "onroadEvents", "pandaStates", "peripheralState", "procLog",
        "qRoadEncodeData", "qRoadEncodeIdx", "qcomGnss", "roadCameraState", "roadEncodeData",
        "roadEncodeIdx", "sendcan", "temperatureSensor", "temperatureSensor2", "testJoystick",
        "thumbnail", "ubloxGnss", "ubloxRaw", "uiDebug", "uiPlan", "uploaderState", "userFlag",
        "wideRoadCameraState", "wideRoadEncodeData", "wideRoadEncodeIdx",
    )

    private val safetyFields = mapOf(
        "carState" to listOf(
            "vEgo", "aEgo", "standstill", "brakePressed", "gasPressed", "steeringPressed",
            "steeringAngleDeg", "steerFaultTemporary", "steerFaultPermanent", "gearShifter",
            "doorOpen", "seatbeltUnlatched", "leftBlinker", "rightBlinker", "leftBlindspot",
            "rightBlindspot", "stockAeb", "stockFcw", "canValid", "cruiseState.enabled",
        ),
        "controlsState" to listOf(
            "state", "enabled", "active", "longControlState", "vCruise", "alertText1",
            "alertText2", "alertStatus", "alertSize", "alertType",
        ),
        "radarState" to listOf(
            "radarErrors", "leadOne.status", "leadOne.dRel", "leadOne.yRel", "leadOne.vRel",
            "leadOne.fcw", "leadTwo.status", "leadTwo.dRel", "leadTwo.yRel", "leadTwo.vRel",
        ),
        "modelV2" to listOf(
            "frameDropPerc", "position", "laneLines", "laneLineProbs", "roadEdges", "leadsV3",
        ),
        "liveLocationKalman" to listOf(
            "status", "positionGeodetic", "velocityNED", "inputsOK", "gpsOK", "sensorsOK",
            "deviceStable", "excessiveResets",
        ),
        "navInstruction" to listOf(
            "maneuverPrimaryText", "maneuverDistance", "distanceRemaining", "speedLimit",
            "speedLimitSign", "lanes",
        ),
        "driverMonitoringState" to listOf("faceDetected", "isDistracted", "awarenessStatus"),
        "liveCalibration" to listOf("calStatus", "calPerc"),
        "longitudinalPlan" to listOf("hasLead", "fcw"),
    )

    fun fieldsFor(stream: String): List<String> = safetyFields[stream].orEmpty()

    fun visibleFields(stream: String, hiddenFields: Set<String>): List<String> =
        fieldsFor(stream).filterNot { fieldKey(stream, it) in hiddenFields }

    fun fieldKey(stream: String, field: String): String = "$stream.$field"
}
