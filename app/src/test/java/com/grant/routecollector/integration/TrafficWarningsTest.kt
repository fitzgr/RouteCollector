package com.grant.routecollector.integration

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TrafficWarningsTest {
    private val origin = Fix(44.0,-79.0)
    private val hazard = Report("Hwy 401",0.0,listOf(Fix(44.01,-79.0)),"Road work",1,100001,"on:1")
    private fun match(vararg items: Report) = TrafficReports.matches(items.toList(),setOf("401"),origin,0.0,100000)

    @Test fun corridorAndDirection() {
        assertEquals(1111.0, match(hazard).single().metres,2.0)
        for (pt in listOf(Fix(44.091,-79.0),Fix(43.99,-79.0),Fix(44.01,-79.01)))
            assertTrue(match(hazard.copy(points=listOf(pt))).isEmpty())
        assertTrue(match(hazard.copy(road="401A"), hazard.copy(direction=180.0), hazard.copy(expires=100000)).isEmpty())
    }

    @Test fun priorityAndDuplicates() {
        val closure = hazard.copy(kind="Road closed",priority=5,id="on:2")
        assertEquals(listOf(closure,hazard), match(hazard,closure,hazard.copy(id="tt:2")).map { it.report })
    }

    @Test fun ontarioValidity() {
        val o = JSONObject("""{"ID":1,"LastUpdated":99999,"Latitude":44.01,"Longitude":-79,"DirectionOfTravel":"Northbound","RoadwayName":"401","IsFullClosure":true}""")
        assertEquals(5, TrafficReports.ontario(o,false,100000)?.priority)
        assertNull(TrafficReports.ontario(o,false,200000))
        assertNull(TrafficReports.ontario(o.put("PlannedEndDate",99999),false,100000))
        assertNull(TrafficReports.ontario(o.put("PlannedEndDate",100100).put("DirectionOfTravel","Unknown"),false,100000))
    }

    @Test fun tomTomDirection() {
        val o = JSONObject("""{"properties":{"id":"a","roadNumbers":["401"],"timeValidity":"present","iconCategory":1},"geometry":{"type":"LineString","coordinates":[[-79,44.01],[-79,44.02]]}}""")
        val event = TrafficReports.tomtom(o,100000)!!
        assertEquals(1,match(event).size)
        assertTrue(match(event.copy(direction=180.0)).isEmpty())
    }

    @Test fun winterConditions() {
        val o = JSONObject("""{"RoadwayName":"401","LastUpdated":99999,"Condition":["Snow packed"],"EncodedPolyline":"_p~iF~ps|U_ulLnnqC"}""")
        val report = TrafficReports.ontario(o,true,100000)!!
        assertEquals(2, report.points.size)
        assertEquals(38.5, report.points.first().lat, 0.00001)
        assertNull(TrafficReports.ontario(o,true,121600))
        assertNull(TrafficReports.ontario(o.put("Condition","Bare and dry road"),true,100000))
    }

    @Test fun crossingAndReversedLines() {
        val across = listOf(Fix(44.01,-79.001),Fix(44.01,-78.999))
        assertTrue(match(hazard.copy(points=across,direction=null)).isEmpty())
        val reverse = listOf(Fix(44.02,-79.0),Fix(44.01,-79.0))
        assertTrue(match(hazard.copy(points=reverse,id="tt:1")).isEmpty())
        assertEquals(1,match(hazard.copy(points=reverse,direction=null)).size)
    }
    @Test fun currentSegmentFlow() {
        val segment = TomTomTraffic.Segment(TomTomTraffic.Flow(30,95,0.9,false,"FRC0"),
            listOf(TrafficPoint(43.999,-79.0),TrafficPoint(44.01,-79.0)), "test")
        fun warning(s: TomTomTraffic.Segment = segment, heading: Float = 0f, sampled: Long = 99999) =
            flowWarning(s, origin, heading, "401", 100000, sampled)
        assertTrue(warning()!!.message.contains("30 kilometres per hour"))
        assertNull(warning(heading = 180f))
        assertNull(warning(sampled = 99800))
        assertNull(warning(segment.copy(flow = segment.flow.copy(currentKph = 80))))
        assertNull(warning(segment.copy(flow = segment.flow.copy(confidence = 0.5))))
    }
}
