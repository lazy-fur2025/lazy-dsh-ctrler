package io.github.lazy.connect;

import android.hardware.Camera;
import android.os.*;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.util.Comparator;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@SuppressWarnings("deprecation")
final class QrReader implements SurfaceHolder.Callback, AutoCloseable {
    private final SurfaceView surface;
    private final Consumer<String> onResult;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService decoder=Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy=new AtomicBoolean();
    private Camera camera;
    private boolean ended;
    QrReader(SurfaceView surface, Consumer<String> onResult) {
        this.surface=surface; this.onResult=onResult;
        surface.getHolder().addCallback(this);
    }
    @Override public void surfaceCreated(SurfaceHolder holder) {
        if (ended) return;
        try {
            Camera.CameraInfo info=new Camera.CameraInfo();
            int id=0;
            for (;id<Camera.getNumberOfCameras();id++) {
                Camera.getCameraInfo(id,info);
                if (info.facing==Camera.CameraInfo.CAMERA_FACING_BACK) break;
            }
            camera=Camera.open(id);
            Camera.Parameters p=camera.getParameters();
            Camera.Size size=p.getSupportedPreviewSizes().stream().min(Comparator.comparingInt(
                s->Math.abs(s.width-1280)+Math.abs(s.height-960))).orElseThrow(IllegalStateException::new);
            p.setPreviewSize(size.width,size.height);
            p.setPreviewFormat(android.graphics.ImageFormat.NV21);
            if (p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            camera.setParameters(p);
            int rotation=((android.app.Activity)surface.getContext()).getWindowManager().getDefaultDisplay().getRotation()*90;
            camera.setDisplayOrientation((info.orientation-rotation+360)%360);
            camera.setPreviewDisplay(holder);
            camera.setPreviewCallback((data,cam)->{
                if (ended || data==null || !busy.compareAndSet(false,true)) return;
                decoder.execute(()->{
                    try {
                        var src=new PlanarYUVLuminanceSource(data,size.width,size.height,0,0,size.width,size.height,false);
                        String text=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(src))).getText();
                        if ((text.startsWith("DSH2|") || text.startsWith("DSH3|")) && text.length()<=110)
                            main.post(()->{ if (!ended) onResult.accept(text); });
                    } catch (Exception ignored) { }
                    finally { busy.set(false); }
                });
            });
            camera.startPreview();
        } catch (Exception e) { main.post(()->{if (!ended) onResult.accept("");}); }
    }
    @Override public void surfaceChanged(SurfaceHolder h,int f,int w,int he) {}
    @Override public void surfaceDestroyed(SurfaceHolder h) { close(); }
    @Override public void close() {
        if (ended) return;
        ended=true;
        surface.getHolder().removeCallback(this);
        if (camera!=null) {
            try { camera.setPreviewCallback(null); camera.stopPreview(); } catch (RuntimeException ignored) {}
            camera.release(); camera=null;
        }
        decoder.shutdownNow();
    }
}
