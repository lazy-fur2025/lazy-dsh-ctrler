// TailRemote web/input-touch.js:6-13,171-195 (AGPL-3.0), Android port 2026-12-28.
package io.github.lazy.connect;

// Relative motion is local to the phone. Only an explicit click/scroll uses these
// normalized coordinates through the existing single-frame request protocol.
final class VirtualPointer {
    private float x=500, y=500;
    private boolean tracking;
    private float lastX,lastY;
    private long lastTime;
    private double velocity;
    int x(){ return Math.round(x); }
    int y(){ return Math.round(y); }
    void reset(){ cancel(); x=y=500; }
    void cancel(){ tracking=false;lastTime=0;velocity=0; }
    void begin(float px,float py){
        tracking=Float.isFinite(px) && Float.isFinite(py);
        lastX=px; lastY=py;
    }
    private static float bound(float v){ return Math.max(0,Math.min(1000,v)); }
    private static double clamp(double v){return Math.max(0,Math.min(1,v));}
    static double mouseGain(double width,double speed){
        if (!Double.isFinite(width) || !Double.isFinite(speed)) return 1;
        double zoom=clamp((width-400)/800), t=clamp((speed-0.14)/0.96);
        return 1 + 0.5*zoom + (1-0.2*zoom)*t*t*(3-2*t);
    }
    boolean move(float px,float py,float width,float height){
        return move(px,py,width,height,0,1);
    }
    boolean move(float px,float py,float width,float height,long now,float density){
        if (!tracking || !(width>0 && height>0) || !Float.isFinite(px) || !Float.isFinite(py)) {
            cancel();
            return false;
        }
        double dist=Math.hypot(px-lastX,py-lastY)/density;
        long dt=lastTime==0 ? 0 : now-lastTime;
        lastTime=now;
        if (dist==0 || dt>80) velocity=0;
        else if (dt>0) {
            double speed=dist/Math.max(4,dt);
            velocity=velocity>0 ? velocity*0.55+speed*0.45 : speed;
        }
        float gain=now>0 ? (float)mouseGain(width/density,velocity) : 1;
        x=bound(x+(px-lastX)*gain*1000/width);
        y=bound(y+(py-lastY)*gain*1000/height);
        lastX=px; lastY=py;
        return true;
    }
}
