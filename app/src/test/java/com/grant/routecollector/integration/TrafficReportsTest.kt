package com.grant.routecollector.integration

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TrafficReportsTest {
    private val here = Fix(43.0, -79.0)
    private val base = Report("HWY 401", 0.0, listOf(Fix(43.08,-79.0)), "Road work", 1, 200000, "a")
    private fun matches(vararg items: Report) =
        TrafficReports.matches(items.toList(), setOf("401"), here, 359.0, 100000)

    @Test fun regionalAlertsRequireActiveWindow() {
        val o = JSONObject("""{"Message":"Regional notice","StartTime":90000,"LastUpdated":99999,"EndTime":100002}""")
        assertEquals("Regional notice", TrafficReports.regionalNotice(o,100000))
        assertNull(TrafficReports.regionalNotice(o,89999))
        assertNull(TrafficReports.regionalNotice(o,100002))
        assertNull(TrafficReports.regionalNotice(o.put("LastUpdated",1),100000))
    }

    @Test fun forwardOnly() {
        assertEquals(1, matches(base).size)
        for (point in listOf(Fix(43.091,-79.0), Fix(42.99,-79.0), Fix(43.08,-78.99), here))
            assertTrue(matches(base.copy(points = listOf(point))).isEmpty())
    }

    @Test fun uncertainAndStale() {
        assertTrue(matches(base.copy(road="401A"), base.copy(road=""), base.copy(direction=180.0),
            base.copy(expires=100000)).isEmpty())
        assertTrue(TrafficReports.matches(listOf(base), emptySet(), here, 0.0, 100000).isEmpty())
    }

    @Test fun prioritizeAndMerge() {
        val closure = base.copy(kind="Road closed", priority=5, id="b")
        assertEquals(listOf("b","a"), matches(base, closure, closure.copy(id="c")).map { it.report.id })
    }

    @Test fun eventValidity() {
        val o = JSONObject("""{"ID":42,"RoadwayName":"ON-401","DirectionOfTravel":"Northbound",
            "LastUpdated":99999,"Latitude":43.08,"Longitude":-79,"IsFullClosure":true}""")
        fun parse() = TrafficReports.ontario(o,false,100000)
        assertEquals(5, matches(parse()!!).single().report.priority)
        o.put("DirectionOfTravel","Unknown")
        assertNull(parse())
        o.put("DirectionOfTravel","Both Directions").put("PlannedEndDate",99999)
        assertNull(parse())
        o.remove("PlannedEndDate")
        o.put("LastUpdated",1)
        assertNull(parse())
    }

    @Test fun surfaceGeometry() {
        val o = JSONObject().put("Condition","snow covered").put("RoadwayName","17")
            .put("EncodedPolyline", org.json.JSONArray().put("_p~iF~ps|U")).put("LastUpdated",99999)
        assertEquals(Fix(38.5,-120.2), TrafficReports.ontario(o,true,100000)!!.points.single())
        assertNull(TrafficReports.ontario(o.put("Condition","bare and wet"),true,100000))
    }

    @Test fun tomtomLineOrder() {
        val o = JSONObject("""{"geometry":{"type":"LineString","coordinates":[[-79,43.01],[-79,43.02]]},
            "properties":{"roadNumbers":["401"],"iconCategory":1,"id":"sample"}}""")
        val r = TrafficReports.tomtom(o,100000)!!
        assertEquals(1, matches(r).size)
        assertTrue(matches(r.copy(direction=180.0)).isEmpty())
    }
}
