package com.grant.routecollector.map;
import java.util.*;

public final class PermanentSpeedZonesCheck {
    static PermanentSpeedZones.Observation m(long id, double position, int speed, int direction) {
        return new PermanentSpeedZones.Observation(id, id, position, speed, direction);
    }
    static void check(List<PermanentSpeedZones.Observation> markers, double position, int expected) {
        PermanentSpeedZones.Observation got = PermanentSpeedZones.at(markers, position);
        if (got == null || got.speed != expected) throw new AssertionError("At "+position+" expected "+expected+" received "+(got==null?"null":got.speed));
    }
    public static void main(String[] args) {
        var a=m(1,1000,80,1); var b=m(2,2000,60,1); var c=m(3,3000,50,1);
        check(List.of(a), -5000, 80); check(List.of(a), 50000, 80);
        check(List.of(a,b), 1500,80); check(List.of(a,b), 2300,60);
        check(List.of(a,b,c), 1500,80); check(List.of(a,b,c), 2500,60); check(List.of(a,b,c), 3500,50);
        var reverse=m(4,1800,40,-1);
        check(List.of(a,b,c,reverse), 1100,40); check(List.of(a,b,c,reverse), 1900,80); check(List.of(a,b,c,reverse),900,80);
        var noBehind=m(2,500,30,1);
        check(List.of(a,noBehind),100,30); check(List.of(a,noBehind),900,30); check(List.of(a,noBehind),1001,80);
        check(List.of(a,m(2,1400,30,0)),1600,80);
        check(List.of(c,b,a),2500,60);
        var firstReverse=m(1,1000,80,-1); var secondReverse=m(2,500,60,-1);
        check(List.of(firstReverse,secondReverse), 800,80); check(List.of(firstReverse,secondReverse), 0,60);
        if(PermanentSpeedZones.at(List.of(),0)!=null) throw new AssertionError("unmarked road");
        System.out.println("PermanentSpeedZones boundary checks passed");
    }
}
