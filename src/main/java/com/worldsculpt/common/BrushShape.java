package com.worldsculpt.common;

/** Same deterministic footprint for the preview and the server. Noise is anchored in world space. */
public record BrushShape(int mode, int x, int z, int radius) {
    public static final String[] NAMES = {"经典","风蚀边缘","林地斑块","山脊","河滩","碎岛","椭圆","方形","菱形"};
    private static final double[] CHANCE = {.005,.012,.025,.05,.09,.15,.25,.38,.55,.75};
    public static double density(int strength) { return CHANCE[Math.max(1, Math.min(10,strength))-1]; }

    public boolean contains(int dx,int dy,int dz) {
        double r = radius, u=dx/r, v=dz/r, h=dy/r;
        double d = u*u+v*v+h*h;
        if (mode==0) return d<=1.0000001;
        if (mode==7) return Math.max(Math.abs(dx),Math.max(Math.abs(dy),Math.abs(dz)))<=radius;
        if (mode==8) return Math.abs(dx)+Math.abs(dy)+Math.abs(dz)<=radius;
        if (d>1.0000001) return false;
        double a=(x+dx)/Math.max(2,r*.42), b=(z+dz)/Math.max(2,r*.42);
        double n=.66*noise(a,b)+.34*noise(a*2.6,b*2.6);
        return switch(mode) {
            case 1 -> d <= .62+.36*n;
            case 2 -> d < .85 && (n > -.25+d*.42 || d<.03);
            case 3 -> Math.abs(v-.47*u+.21*n)+Math.abs(h)*.52 <= .35*(1-.55*Math.abs(u));
            case 4 -> Math.abs(u+.22*Math.sin(4*v)+.12*n)+Math.abs(h) <= .43+.14*n;
            case 5 -> noise(2*a,2*b) > d*.65-.15 || d<.02;
            case 6 -> u*u+v*v*3.5+h*h*2<=1;
            default -> true;
        };
    }
    private static double hash(int x,int z) {
        long h=x*341873128712L+z*132897987541L;
        h=(h^(h>>>30))*0xbf58476d1ce4e5b9L;
        return ((h^(h>>>27)) & 65535)/32767.5-1;
    }
    private static double noise(double x,double z) {
        int i=(int)Math.floor(x), j=(int)Math.floor(z);
        double a=x-i,b=z-j;
        a=a*a*(3-2*a); b=b*b*(3-2*b);
        return (1-b)*((1-a)*hash(i,j)+a*hash(i+1,j))+b*((1-a)*hash(i,j+1)+a*hash(i+1,j+1));
    }
}
