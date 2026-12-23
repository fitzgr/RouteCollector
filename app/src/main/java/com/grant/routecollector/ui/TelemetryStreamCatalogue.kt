package com.grant.routecollector.ui

internal object TelemetryStreamCatalogue {
    const val schemaVersion = "Legacy catalogue + current Comma bridge"

    val liveStreams = setOf("carState", "controlsState", "radarState", "driverMonitoringState", "driverStateV2", "selfdriveState", "longitudinalPlan")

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
        "roadEncodeIdx", "selfdriveState", "sendcan", "temperatureSensor", "temperatureSensor2", "testJoystick",
        "thumbnail", "ubloxGnss", "ubloxRaw", "uiDebug", "uiPlan", "uploaderState", "userFlag",
        "wideRoadCameraState", "wideRoadEncodeData", "wideRoadEncodeIdx",
    )

    private val safetyFields = mapOf(
        "carState" to listOf(
            "vEgo", "vEgoCluster", "toyotaCanSpeedKph", "toyotaCanSpeedCapturedAtMs", "vCruise", "vCruiseCluster", "cruiseState.speed", "cruiseState.speedCluster", "cruiseState.available", "aEgo", "standstill", "brakePressed", "gasPressed", "steeringPressed",
            "steeringAngleDeg", "steerFaultTemporary", "steerFaultPermanent", "gearShifter",
            "doorOpen", "seatbeltUnlatched", "leftBlinker", "rightBlinker", "leftBlindspot",
            "rightBlindspot", "leftAdjacent", "leftApproaching", "rightAdjacent", "rightApproaching",
            "bsmAdjacentEnabled", "bsmApproachingEnabled", "stockAeb", "stockFcw", "canValid", "cruiseState.enabled",
        ),
        "controlsState" to listOf(
            "state", "enabled", "active", "longControlState", "vCruise", "alertText1",
            "alertText2", "alertStatus", "alertSize", "alertType",
        ),
        "radarState" to listOf(
            "leadOne.present", "leadOne.dRel", "leadOne.vRel", "leadOne.vLead", "leadOne.radar",
            "leadTwo.present", "leadTwo.dRel", "leadTwo.vRel", "leadTwo.vLead", "leadTwo.radar",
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
        "driverMonitoringState" to listOf("alertLevel", "activePolicy", "lockout", "visionPolicyState.faceDetected", "visionPolicyState.isDistracted", "visionPolicyState.awarenessPercent", "wheeltouchPolicyState.awarenessPercent", "wheeltouchPolicyState.driverInteracting"),
        "selfdriveState" to listOf("enabled", "active", "engageable", "state", "alertStatus"),
        "liveCalibration" to listOf("calStatus", "calPerc"),
        "longitudinalPlan" to listOf("hasLead", "fcw", "aTarget", "shouldStop"),
    )

    fun fieldsFor(stream: String): List<String> = safetyFields[stream].orEmpty()

}
