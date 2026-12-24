package com.grant.routecollector.map;
import org.junit.Test;
public class PermanentRoadMappingTest {
    @Test public void roadBoundaryRules() { PermanentSpeedZonesCheck.main(new String[0]); }
    @Test public void connectedRoadGeometry() { RoadChainCheck.main(new String[0]); }
}
