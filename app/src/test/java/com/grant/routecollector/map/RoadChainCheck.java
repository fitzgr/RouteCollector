package com.grant.routecollector.map;
import java.util.*;
public final class RoadChainCheck {
  static RoadChain.Node n(long id,double lat,double lon){return new RoadChain.Node(id,lat,lon);}
  static RoadChain.Way w(long id,String key,RoadChain.Node... nodes){return new RoadChain.Way(id,key,List.of(nodes));}
  static void require(boolean value){if(!value)throw new AssertionError();}
  public static void main(String[] args){
    var a=n(1,44,-77);var b=n(2,44.01,-77);var c=n(3,44.02,-77);
    var d=n(4,44.01,-76.99);var e=n(5,44.015,-76.99);
    var roads=List.of(w(1,"name:A",a,b),w(2,"name:A",c,b),w(3,"name:B",b,d),w(4,"name:A",d,e));
    var chain=RoadChain.connected(roads,1);require(chain!=null);require(chain.containsWay(2));require(!chain.containsWay(3));require(!chain.containsWay(4));
    var first=chain.project(44.005,-77,0.0,25);var later=chain.project(44.015,-77,180.0,25);
    require(first!=null&&later!=null&&first.metres<later.metres&&first.direction(0.0)==1&&later.direction(180.0)==-1);
    require(chain.project(44.01,-76.995,90.0,25)==null);
    require(RoadChain.connected(List.of(w(1,"A",a,b),w(2,"A",b,c),w(3,"A",b,d)),1)==null);
    require(RoadChain.connected(List.of(w(1,"A",a,b,c,a)),1)==null);
    System.out.println("RoadChain connected-way and ambiguity checks passed");
  }
}
