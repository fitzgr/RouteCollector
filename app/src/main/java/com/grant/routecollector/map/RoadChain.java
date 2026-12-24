package com.grant.routecollector.map;

import java.util.*;

/** A simple connected road centreline. Ambiguous branches and loops are not inferred. */
public final class RoadChain {
    public static final class Node {
        public final long id;
        public final double lat, lon;
        public Node(long id,double lat,double lon){this.id=id;this.lat=lat;this.lon=lon;}
    }
    public static final class Way {
        public final long id;
        public final String key;
        public final List<Node> nodes;
        public Way(long id,String key,List<Node> nodes){this.id=id;this.key=key;this.nodes=nodes;}
    }
    public static final class Projection {
        public final double metres,distance,bearing;
        Projection(double metres,double distance,double bearing){this.metres=metres;this.distance=distance;this.bearing=bearing;}
        public int direction(Double heading) {
            if(heading==null || !Double.isFinite(heading)) return 0;
            double difference=Math.abs(((heading-bearing+540)%360)-180);
            return difference<=45?1:difference>=135?-1:0;
        }
    }
    private final List<Node> nodes;
    private final Set<Long> wayIds;
    private RoadChain(List<Node> nodes,Set<Long> wayIds){this.nodes=nodes;this.wayIds=wayIds;}
    public boolean containsWay(long id){return wayIds.contains(id);}

    public static RoadChain connected(List<Way> ways, long seedId){
        Way seed=null;
        for(Way w:ways) if(w.id==seedId) {seed=w;break;}
        if(seed==null || seed.nodes.size()<2) return null;
        Map<Long,Node> all=new HashMap<>();
        Map<Long,Set<Long>> edges=new HashMap<>();
        Map<Long,Set<Long>> nodeWays=new HashMap<>();
        for(Way w:ways) {
            if(!seed.key.equals(w.key)) continue;
            for(int i=1;i<w.nodes.size();i++){
                Node a=w.nodes.get(i-1),b=w.nodes.get(i);
                if(a.id==b.id) continue;
                all.put(a.id,a);all.put(b.id,b);
                edges.computeIfAbsent(a.id,k->new HashSet<>()).add(b.id);
                edges.computeIfAbsent(b.id,k->new HashSet<>()).add(a.id);
                nodeWays.computeIfAbsent(a.id,k->new HashSet<>()).add(w.id);
                nodeWays.computeIfAbsent(b.id,k->new HashSet<>()).add(w.id);
            }
        }
        Set<Long> visited=new HashSet<>(), ids=new HashSet<>();
        ArrayDeque<Long> pending=new ArrayDeque<>();pending.add(seed.nodes.get(0).id);
        long start=Long.MAX_VALUE; int ends=0;
        while(!pending.isEmpty()){
            long id=pending.removeFirst();if(!visited.add(id))continue;
            Set<Long> neighbours=edges.get(id);
            if(neighbours==null || neighbours.size()>2)return null;
            if(neighbours.size()==1){ends++;start=Math.min(start,id);}
            ids.addAll(nodeWays.get(id));pending.addAll(neighbours);
        }
        if(ends!=2)return null;
        List<Node> ordered=new ArrayList<>();Long previous=null;long current=start;
        while(true){
            ordered.add(all.get(current));
            Long next=null;
            for(long candidate:edges.get(current))if(previous==null||candidate!=previous){next=candidate;break;}
            if(next==null)break;
            previous=current;current=next;
            if(ordered.size()>visited.size())return null;
        }
        return ordered.size()==visited.size()?new RoadChain(ordered,ids):null;
    }

    public Projection project(double lat,double lon,Double heading,double maxDistance){
        return projectNodes(nodes,lat,lon,heading,maxDistance);
    }
    public static Projection projectWay(Way way,double lat,double lon,Double heading,double maxDistance){
        return projectNodes(way.nodes,lat,lon,heading,maxDistance);
    }
    // Heading is optional. If supplied it must align with either direction of the road.
    private static Projection projectNodes(List<Node> nodes,double lat,double lon,Double heading,double maxDistance){
        double scale=111320*Math.cos(Math.toRadians(nodes.isEmpty()?lat:nodes.get(0).lat)),along=0;
        Projection best=null; List<Projection> candidates=new ArrayList<>();
        for(int i=1;i<nodes.size();i++){
            Node a=nodes.get(i-1),b=nodes.get(i);
            double ax=(a.lon-lon)*scale,ay=(a.lat-lat)*111320;
            double dx=(b.lon-a.lon)*scale,dy=(b.lat-a.lat)*111320;
            double length=Math.hypot(dx,dy);if(length<0.01)continue;
            double t=Math.max(0,Math.min(1,(-ax*dx-ay*dy)/(length*length)));
            Projection p=new Projection(along+t*length,Math.hypot(ax+t*dx,ay+t*dy),(Math.toDegrees(Math.atan2(dx,dy))+360)%360);
            along+=length;
            if(p.distance>maxDistance||heading!=null&&p.direction(heading)==0)continue;
            candidates.add(p);
            if(best==null||p.distance<best.distance)best=p;
        }
        if(best==null)return null;
        for(Projection p:candidates)if(p.distance<=best.distance+7&&Math.abs(p.metres-best.metres)>35)return null;
        return best;
    }
}
