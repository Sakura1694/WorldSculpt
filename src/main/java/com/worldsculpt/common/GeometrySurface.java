package com.worldsculpt.common;

import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.List;

/** A local-space reference surface. Rings are sampled independently of the voxel preview budget. */
public final class GeometrySurface {
    private static final double TAU=2*Math.PI;
    public record Edge(Vec3 a,Vec3 b,boolean accent) {}
    public record Face(Vec3 a,Vec3 b,Vec3 c,float light) {}
    public final List<Edge> edges=new ArrayList<>();
    public final List<Face> faces=new ArrayList<>();
    private final GeometryParams p;

    public GeometrySurface(GeometryParams params) {
        p=params;
        switch (p.shapeType) {
            case GeometryParams.SHAPE_TORUS -> torus();
            case GeometryParams.SHAPE_SPHERE_DOME -> dome();
            case GeometryParams.SHAPE_LINE_CURVE -> curve();
            default -> frustum();
        }
    }

    private Vec3 axis(double x,double y,double z) {
        return switch (p.axis) {
            case 1 -> new Vec3(y,x,z);
            case 2 -> new Vec3(x,z,y);
            default -> new Vec3(x,y,z);
        };
    }

    private void edge(Vec3 a,Vec3 b,boolean accent) {
        if (a.distanceToSqr(b)>1e-10) edges.add(new Edge(a,b,accent));
    }

    private void face(Vec3 a,Vec3 b,Vec3 c) {
        var n=b.subtract(a).cross(c.subtract(a));
        if (n.lengthSqr()<1e-12) return;
        float light=(float)Math.abs(n.normalize().dot(new Vec3(.35,.85,-.38)));
        faces.add(new Face(a,b,c,light));
    }

    private void join(Vec3[] a,Vec3[] b,int step,boolean solid) {
        for (int i=0;i<a.length;i++) {
            int j=(i+1)%a.length;
            if (step>0 && i%step==0) edge(a[i],b[i],false);
            if (solid) {
                face(a[i],a[j],b[i]);
                face(b[i],a[j],b[j]);
            }
        }
    }

    private void ring(Vec3[] loop,boolean accent) {
        for (int i=0;i<loop.length;i++) edge(loop[i],loop[(i+1)%loop.length],accent);
    }

    private void cap(Vec3[] loop,Vec3 center) {
        for (int i=0;i<loop.length;i++) face(center,loop[i],loop[(i+1)%loop.length]);
    }

    private void torus() {
        double radius=p.torusMinorRadius+.35;
        int count=p.torusMajorRadius>24 ? 96 : 64;
        Vec3[] last=null;
        for (int i=0;i<=count;i++) {
            double theta=TAU*i/count;
            var outer=section(theta,radius);
            if (i%4==0 && i<count) ring(outer,i==0);
            if (last!=null) join(last,outer,3,true);
            if (i% (count/4)==0 && i<count && p.hollow && radius-p.wallThickness>.25) {
                var inner=section(theta,radius-p.wallThickness);
                ring(inner,true);
                join(inner,outer,6,false);
            }
            last=outer;
        }
    }

    private Vec3[] section(double theta,double r) {
        Vec3[] points=new Vec3[24];
        for (int j=0;j<points.length;j++) {
            double phi=TAU*j/points.length;
            double distance=Math.max(0,p.torusMajorRadius+r*Math.cos(phi));
            points[j]=axis(distance*Math.cos(theta),r*Math.sin(phi),distance*Math.sin(theta));
        }
        return points;
    }

    private void dome() {
        int first=p.domeMode==1 ? 0 : -12;
        int last=p.domeMode==2 ? 0 : 12;
        Vec3[] prev=null;
        for (int j=first;j<=last;j++) {
            double angle=j*Math.PI/24;
            Vec3[] loop=new Vec3[48];
            double y=(p.height+.35)*Math.sin(angle);
            for (int i=0;i<loop.length;i++) {
                double t=TAU*i/loop.length;
                loop[i]=new Vec3((p.bottomRadiusX+.35)*Math.cos(angle)*Math.cos(t),y,
                        (p.bottomRadiusZ+.35)*Math.cos(angle)*Math.sin(t));
            }
            if (j%3==0) ring(loop,j==0);
            if (prev!=null) join(prev,loop,4,true);
            if (j==0 && p.domeMode!=0) {
                if (!p.hollow || (p.domeMode==1?p.capBottom:p.capTop)) cap(loop,Vec3.ZERO);
                else {
                    var inside=new Vec3[loop.length];
                    for (int i=0;i<loop.length;i++) inside[i]=loop[i].multiply(
                            Math.max(0,1-p.wallThickness/(p.bottomRadiusX+.35)),1,
                            Math.max(0,1-p.wallThickness/(p.bottomRadiusZ+.35)));
                    ring(inside,false);
                    join(inside,loop,0,true);
                }
            }
            prev=loop;
        }
    }

    private void frustum() {
        int steps=Math.min(24,Math.max(1,p.height-1));
        Vec3[] prev=null;
        for (int j=0;j<=steps;j++) {
            double t=(double)j/steps;
            double k=p.ease(p.height==1?0:t);
            double y=p.height==1 ? t-.5 : t*(p.height-1);
            double rx=p.bottomRadiusX+(p.topRadiusX-p.bottomRadiusX)*k;
            double rz=p.bottomRadiusZ+(p.topRadiusZ-p.bottomRadiusZ)*k;
            var outer=polygon(rx,rz,y);
            if (j==0 || j==steps || j%Math.max(1,steps/5)==0) ring(outer,j==0 || j==steps);
            if (prev!=null) join(prev,outer,p.sides<3?4:1,true);
            if (j==0 || j==steps) {
                if (!p.hollow || (j==0?p.capBottom:p.capTop) || Math.min(rx,rz)<=p.wallThickness+.25)
                    cap(outer,axis(0,y,0));
                else {
                    var inner=polygon(rx-p.wallThickness,rz-p.wallThickness,y);
                    ring(inner,false);
                    join(inner,outer,0,true);
                }
            }
            prev=outer;
        }
    }

    private Vec3[] polygon(double rx,double rz,double y) {
        int n=p.sides<3?48:p.sides;
        double phase=p.sides<3?0:Math.PI/n;
        var loop=new Vec3[n];
        double rotation=Math.toRadians(p.rotationDeg);
        for (int i=0;i<n;i++) {
            double angle=phase+TAU*i/n;
            double x=Math.cos(angle)*(rx+.35)/Math.cos(phase),z=Math.sin(angle)*(rz+.35)/Math.cos(phase);
            loop[i]=axis(x*Math.cos(rotation)-z*Math.sin(rotation),y,x*Math.sin(rotation)+z*Math.cos(rotation));
        }
        return loop;
    }

    private void curve() {
        Vec3 delta=Vec3.atLowerCornerOf(p.endPos.subtract(p.origin));
        double h=switch (p.curveType) {
            case GeometryParams.CURVE_LINE -> 0;
            case GeometryParams.CURVE_CATENARY -> -Math.abs(p.curveArchHeight);
            default -> p.curveArchHeight;
        };
        Vec3 side=new Vec3(-delta.z,0,delta.x).normalize();
        if (side.lengthSqr()==0) side=new Vec3(1,0,0);
        Vec3[] prev=null;
        for (int i=0;i<=48;i++) {
            double t=i/48.0;
            Vec3 center=delta.scale(t).add(0,4*h*t*(1-t),0);
            Vec3 tangent=delta.add(0,4*h*(1-2*t),0).normalize();
            Vec3 up=tangent.cross(side).normalize();
            if (up.lengthSqr()==0) up=new Vec3(0,0,1);
            Vec3[] loop=new Vec3[12];
            for (int j=0;j<loop.length;j++) {
                double a=TAU*j/loop.length,r=p.curveThickness-.5;
                loop[j]=center.add(side.scale(r*Math.cos(a))).add(up.scale(r*Math.sin(a)));
            }
            if (prev!=null) join(prev,loop,3,true);
            if (i%6==0) ring(loop,i==0 || i==48);
            if (i==0 || i==48) cap(loop,center);
            prev=loop;
        }
    }
}
