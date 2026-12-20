package com.grant.routecollector.integration

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class HereTrafficReportsTest {
    private val now = 100000L
    private val here = Fix(44.0, -79.0)
    private fun flow(): JSONObject = JSONObject("""{"speed":5.0,"freeFlow":25.0,"jamFactor":8.5,"confidence":0.98,"traversability":"open"}""")
    private fun incident(): JSONObject = JSONObject("""{"originalId":"collision-1","type":"accident","roadClosed":false}""")
    private fun point(lat: Double, lon: Double = -79.0) = JSONObject().put("lat",lat).put("lng",lon)
    private fun link(vararg points: JSONObject) = JSONObject().put("points",JSONArray(points.toList()))
    private fun response(payload: JSONObject, endpoint: String, updated: Long = now-30,
        links: JSONArray = JSONArray().put(link(point(44.01),point(44.02))),
        road: String = "Highway 401"): JSONObject {
        val item = JSONObject().put("location",JSONObject().put("description",road)
            .put("shape",JSONObject().put("links",links)))
            .put(if (endpoint=="flow") "currentFlow" else "incidentDetails",payload)
        return JSONObject().put("sourceUpdated",Instant.ofEpochSecond(updated).toString())
            .put("results",JSONArray().put(item))
    }
    private fun matches(reports: List<Report>, heading: Double = 0.0, time: Long = now) =
        TrafficReports.matches(reports,setOf("401"),here,heading,time)

    @Test fun collisionAppearsInSharedTickerOnlyOnMatchingRoadAndDirection() {
        val reports = HereTrafficReports.parse(response(incident(),"incidents"),"incidents",now,10000.0)
        val found = matches(reports).single()
        assertEquals("Collision reported",found.report.kind)
        assertTrue(found.tickerMessage.startsWith("HERE:"))
        assertTrue(found.canSpeak(true))
        assertFalse(found.canSpeak(false))
        assertTrue(matches(reports,180.0).isEmpty())
        assertTrue(matches(reports.map { it.copy(road="Highway 402") }).isEmpty())
        assertTrue(matches(reports,time=now+600).isEmpty())
    }

    @Test fun duplicateProviderReportsAreMergedAndVoiceSettingRespected() {
        val hereReports = HereTrafficReports.parse(response(incident(),"incidents"),"incidents",now,10000.0)
        val other = Report("401",0.0,listOf(Fix(44.01,-79.0)),"Collision reported",4,now+60,"on:123")
        val merged = matches(hereReports + other).single()
        assertEquals(setOf("HERE","Ontario 511"),merged.sources)
        assertTrue(merged.tickerMessage.contains("Ontario 511"))
        assertEquals(2,merged.ids.size)
        assertTrue(merged.canSpeak(false))
        val tomReport = TrafficReports.tomtom(JSONObject("""{"properties":{"id":"139","iconCategory":1,
            "roadNumbers":["401"],"timeValidity":"present"},"geometry":{"type":"LineString",
            "coordinates":[[-79,44.01],[-79,44.02]]}}"""),now)!!
        val all = matches(hereReports + other + tomReport).single()
        assertEquals(setOf("Ontario 511","HERE","TomTom"),all.sources)
        assertEquals(3,all.ids.size)
    }

    @Test fun severeFlowConvertsMetresPerSecondToKilometresPerHour() {
        val reports = HereTrafficReports.parse(response(flow(),"flow"),"flow",now,5000.0)
        val alert = matches(reports).single()
        assertEquals("Congestion",alert.report.kind)
        assertTrue(alert.message.contains("18 kilometres per hour"))
        assertTrue(alert.message.contains("90"))
        assertTrue(matches(HereTrafficReports.parse(response(flow(),"flow"),"flow",now,500.0)).isEmpty())
        assertTrue(HereTrafficReports.parse(response(flow().put("confidence",0.49),"flow"),"flow",now,5000.0).isEmpty())
        assertTrue(HereTrafficReports.parse(response(flow().put("speed",24),"flow"),"flow",now,5000.0).isEmpty())
    }

    @Test fun rejectsStaleFutureInactiveAndMalformedIncidentData() {
        fun parse(data: JSONObject, updated: Long = now-30) =
            HereTrafficReports.parse(response(data,"incidents",updated),"incidents",now,10000.0)
        assertTrue(parse(incident(),now-601).isEmpty())
        assertTrue(parse(incident(),now+61).isEmpty())
        assertTrue(parse(incident().put("startTime",Instant.ofEpochSecond(now+10).toString())).isEmpty())
        assertTrue(parse(incident().put("endTime",Instant.ofEpochSecond(now-1).toString())).isEmpty())
        assertTrue(parse(incident().put("status","inactive")).isEmpty())
        assertTrue(parse(incident().put("endTime","invalid")).isEmpty())
        assertEquals("Road closed",parse(incident().put("roadClosed",true)).single().kind)
        assertEquals("Weather-related road hazard reported",parse(incident().put("type","weather")).single().kind)
        assertTrue(HereTrafficReports.parse(response(incident(),"incidents",
            links=JSONArray().put(link(point(44.01),point(100.0)))),"incidents",now,10000.0).isEmpty())
    }

    @Test fun disjointLinksAreNotJoinedAndBehindGeometryIsNotAnnounced() {
        val links = JSONArray().put(link(point(43.98),point(43.99)))
            .put(link(point(44.02,-78.99),point(44.03,-78.99)))
        val reports = HereTrafficReports.parse(response(incident(),"incidents",links=links),"incidents",now,10000.0)
        assertEquals(2,reports.size)
        assertTrue(matches(reports).isEmpty())
    }
}
