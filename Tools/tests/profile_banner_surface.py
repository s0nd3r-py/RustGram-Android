#!/usr/bin/env python3
"""Compile and exercise the production profile banner overlay and surface policy.

The Canvas fake samples Porter-Duff composition at requested coordinates. This
checks layer bounds, backdrop preservation, transitions and invalidation policy;
it is NOT evidence of Android GPU output, blur quality, latency or frame time.
Production APK screenshots with light/dark/custom colours and blur on/off remain
required on Android. Media decoding and crop geometry have separate regressions
in banner_header.py; this fixture supplies already-decoded rectangular media.
"""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
profile = Path(os.getenv("PROFILE_BANNER_SOURCE", JAVA / "org/telegram/ui/ProfileActivity.java")).read_text()
start = profile.index("        private final Paint rustBannerPaint")
fields = profile[start:profile.index("        public void setBackgroundColorId", start)]
start = profile.index("        public TopView(Context context)")
constructor = profile[start:profile.index("\n        @Override", start)]
start = profile.index("                if (rustBannerVisible && y1 > 0)")
overlay = profile[start:profile.index("                if (hasEmoji && !capturing)", start)]
start = profile.index("            peerResourcesProvider.profileCanvas = InterfaceStyle.isMaterial()")
surface = profile[start:profile.index("            listView.invalidate();", start)]

SOURCES = {
    "android/graphics/Color.java": """
package android.graphics;
public class Color { public static final int TRANSPARENT=0, BLACK=0xff000000; }
""",
    "android/graphics/Shader.java": """
package android.graphics;
public abstract class Shader {
    public enum TileMode { CLAMP }
    public abstract int at(float y);
}
""",
    "android/graphics/LinearGradient.java": """
package android.graphics;
public class LinearGradient extends Shader {
    final float top, bottom; final int[] colors; final float[] stops;
    public LinearGradient(float x1,float y1,float x2,float y2,int a,int b,TileMode mode) {
        this(x1,y1,x2,y2,new int[]{a,b},new float[]{0,1},mode);
    }
    public LinearGradient(float x1,float y1,float x2,float y2,int[] c,float[] s,TileMode mode) {
        top=y1; bottom=y2; colors=c; stops=s;
    }
    public int at(float y) {
        float p=Math.max(0,Math.min(1,(y-top)/(bottom-top)));
        int i=1; while(i<stops.length-1 && p>stops[i]) i++;
        float t=Math.max(0,Math.min(1,(p-stops[i-1])/(stops[i]-stops[i-1])));
        int color=0;
        for(int shift:new int[]{0,8,16,24}) {
            int a=(colors[i-1]>>>shift)&255, b=(colors[i]>>>shift)&255;
            color|=Math.round(a+(b-a)*t)<<shift;
        }
        return color;
    }
}
""",
    "android/graphics/PorterDuff.java": """
package android.graphics;
public class PorterDuff { public enum Mode { DST_OUT, CLEAR } }
""",
    "android/graphics/PorterDuffXfermode.java": """
package android.graphics;
public class PorterDuffXfermode {
    public final PorterDuff.Mode mode;
    public PorterDuffXfermode(PorterDuff.Mode mode) { this.mode=mode; }
}
""",
    "android/graphics/Paint.java": """
package android.graphics;
public class Paint {
    public static final int ANTI_ALIAS_FLAG=1;
    public int color=0xff000000, alpha=255; public Shader shader;
    public PorterDuffXfermode xfermode;
    public Paint(int flags) {}
    public void setColor(int value) { color=value; alpha=value>>>24; }
    public void setAlpha(int value) { alpha=value; }
    public void setShader(Shader value) { shader=value; }
    public void setXfermode(PorterDuffXfermode value) { xfermode=value; }
    public void setFilterBitmap(boolean value) {}
    public void setDither(boolean value) {}
}
""",
    "android/graphics/RectF.java": """
package android.graphics;
public class RectF {
    public float left,top,right,bottom;
    public void set(float l,float t,float r,float b) { left=l;top=t;right=r;bottom=b; }
}
""",
    "android/graphics/Bitmap.java": """
package android.graphics;
public class Bitmap {
    public final int width,height,color;
    public Bitmap(int width,int height,int color) { this.width=width;this.height=height;this.color=color; }
    public boolean isRecycled() { return false; }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
}
""",
    "android/graphics/Movie.java": """
package android.graphics;
public class Movie {
    public int duration() { return 1000; }
    public int width() { return 320; }
    public int height() { return 800; }
    public void setTime(int time) {}
    public void draw(Canvas canvas,float x,float y) {}
}
""",
    "android/os/SystemClock.java": """
package android.os;
public class SystemClock { public static long uptimeMillis() { return 10; } }
""",
    "android/graphics/Canvas.java": """
package android.graphics;
import java.util.ArrayDeque;
public class Canvas {
    private record State(float[] pixel,boolean visible,int alpha,boolean layer) {}
    private final ArrayDeque<State> stack=new ArrayDeque<>();
    private float[] pixel; private boolean visible=true;
    public final float x,y;
    public int layers; public float layerWidth,layerHeight;
    public Canvas(float x,float y,int backdrop) { this.x=x;this.y=y;pixel=rgba(backdrop,1); }
    private static float[] rgba(int c,float alpha) {
        float a=(c>>>24)/255f*alpha;
        return new float[]{((c>>>16)&255)/255f*a,((c>>>8)&255)/255f*a,(c&255)/255f*a,a};
    }
    private static float[] over(float[] dst,float[] src) {
        float[] out=new float[4];
        for(int i=0;i<4;i++) out[i]=src[i]+dst[i]*(1-src[3]);
        return out;
    }
    public int saveLayerAlpha(float l,float t,float r,float b,int alpha) {
        stack.push(new State(pixel,visible,alpha,true));
        pixel=new float[4]; clipRect(l,t,r,b);
        layers++; layerWidth=r-l; layerHeight=b-t; return stack.size();
    }
    public void save() { stack.push(new State(pixel.clone(),visible,255,false)); }
    public void restore() {
        State state=stack.pop();
        if(state.layer) {
            for(int i=0;i<4;i++) pixel[i]*=state.alpha/255f;
            pixel=over(state.pixel,pixel);
        }
        visible=state.visible;
    }
    public void clipRect(float l,float t,float r,float b) { visible &= x>=l && x<r && y>=t && y<b; }
    public void drawRect(float l,float t,float r,float b,Paint paint) {
        if(!visible || x<l || x>=r || y<t || y>=b) return;
        int color=paint.shader==null ? (paint.color|0xff000000) : paint.shader.at(y);
        float[] src=rgba(color,paint.alpha/255f);
        if(paint.xfermode!=null && paint.xfermode.mode==PorterDuff.Mode.DST_OUT) {
            for(int i=0;i<4;i++) pixel[i]*=1-src[3];
        } else pixel=over(pixel,src);
    }
    public void drawBitmap(Bitmap bitmap,Object source,RectF rect,Paint paint) {
        Paint image=new Paint(0); image.setColor(bitmap.color); image.setAlpha(paint.alpha);
        drawRect(rect.left,rect.top,rect.right,rect.bottom,image);
    }
    public void drawColor(int color,PorterDuff.Mode mode) {}
    public void scale(float x,float y) {}
    public int color() {
        int c=0; for(int i=0;i<4;i++) c|=Math.round(pixel[i]*255)<<(i==3?24:16-i*8); return c;
    }
    public boolean balanced() { return stack.isEmpty(); }
}
""",
    "me/s0nd3r/rustgram/presence/RustPresenceSync.java": """
package me.s0nd3r.rustgram.presence;
import android.graphics.RectF;
public class RustPresenceSync {
    // A supplied decoded rectangle, not a replacement test for crop geometry.
    public static void computeBannerDrawRect(float w,float h,int bw,int bh,float scale,
            float x,float y,float parallax,RectF out) { out.set(0,0,w,h); }
}
""",
    "ProfileBannerSurfaceTest.java": """
import android.graphics.*;

class Context {}
class Base {
    Base(Context context) {}
    void setWillNotDraw(boolean value) {}
}
class Utilities { static float clamp01(float value) { return Math.max(0,Math.min(1,value)); } }
class AndroidUtilities { static int statusBarHeight=24; }
class ColorUtils {
    static int setAlphaComponent(int color,int alpha) { return (color&0xffffff)|(alpha<<24); }
}
class Playback {
    int changes; boolean visible;
    void setVisible(boolean value) { changes++;visible=value; }
}
class Video {
    int alpha=255; RectF rect=new RectF();
    int getIntrinsicWidth() { return 320; }
    int getIntrinsicHeight() { return 800; }
    void setAlpha(int alpha) { this.alpha=alpha; }
    void setBounds(int l,int t,int r,int b) { rect.set(l,t,r,b); }
    void draw(Canvas canvas) {
        Paint p=new Paint(0); p.setColor(0xffc8dcaa); p.setAlpha(alpha);
        canvas.drawRect(rect.left,rect.top,rect.right,rect.bottom,p);
    }
}
class TopView extends Base {
    int currentColor=0xff121212, y1=420, height=80;
    float extraHeight=340,searchTransitionOffset=0,v=420,avatarAnimationProgress=1;
    int playProfileAnimation;
    boolean rustBannerVisible=true,hasColorById=true,hasEmoji,capturing,rustBannerActive=true;
    int rustBannerGradColor1=0xff17669a,rustBannerGradColor2=0xff153c61;
    float rustBannerScale=1,rustBannerOffsetX,rustBannerOffsetY;
    long rustBannerMovieStartMs;
    Bitmap rustBannerBitmap, rustBannerMovieBmp;
    Movie rustBannerMovie;
    Canvas rustBannerMovieCanvas;
    Video rustBannerVideoDrawable;
    Playback rustBannerPlayback=new Playback();
    int redraws;
    int dp(int value) { return value; }
    int getMeasuredWidth() { return 320; }
    void postInvalidateDelayed(int delay) { redraws++; }
""" + fields + constructor + """
    void draw(Canvas canvas) {
""" + overlay + """
    }
    void media(int kind) {
        rustBannerBitmap=null;rustBannerMovie=null;rustBannerMovieBmp=null;rustBannerVideoDrawable=null;
        if(kind==0) rustBannerBitmap=new Bitmap(320,800,0xffc8dcaa);
        if(kind==1) {
            rustBannerMovie=new Movie();rustBannerMovieBmp=new Bitmap(320,800,0xffc8dcaa);
            rustBannerMovieCanvas=new Canvas(0,0,0);
        }
        if(kind==2) rustBannerVideoDrawable=new Video();
        hasColorById=kind!=3;
    }
}
class InterfaceStyle {
    static boolean material,custom;
    static boolean isMaterial() { return material; }
    static boolean hasCustomColors() { return custom; }
}
class ProfileSurface { static int materialContainer() { return 0xffe1e4f1; } }
class Theme { static int key_windowBackgroundGray=1; }
class ListView { int color;void setBackgroundColor(int color) { this.color=color; } }
class Provider { Integer profileCanvas; }
class SurfacePolicy {
    Provider peerResourcesProvider=new Provider();
    ListView listView=new ListView(),topView=new ListView();
    boolean isPulledDown;
    int getThemedColor(int key) {
        return peerResourcesProvider.profileCanvas!=null ? peerResourcesProvider.profileCanvas : 0xff326e7b;
    }
    void update() {
""" + surface + """
    }
}
public class ProfileBannerSurfaceTest {
    static int checks;
    static void require(boolean ok,String message) { checks++;if(!ok) throw new AssertionError(message); }
    static boolean near(int a,int b) {
        for(int shift:new int[]{0,8,16,24}) if(Math.abs(((a>>>shift)&255)-((b>>>shift)&255))>2) return false;
        return true;
    }
    static int mix(int a,int b,float t) {
        int c=0;for(int shift:new int[]{0,8,16,24}) c|=Math.round(((a>>>shift)&255)*(1-t)+((b>>>shift)&255)*t)<<shift;
        return c;
    }
    static Canvas render(TopView view,int base,float y) {
        Canvas canvas=new Canvas(160,y,base); view.draw(canvas);
        require(canvas.balanced(),"Canvas state leaked");
        if(canvas.layers>0) {
            require(canvas.layers==1,"Nested banner layers");
            require(canvas.layerWidth==320 && canvas.layerHeight<=view.y1*.621f,
                    "Layer grew beyond visible banner");
        }
        return canvas;
    }
    public static void main(String[] args) {
        int[] backgrounds={0xff98463e,0xff16191d,0xfff4f4f4,0xff326e7b};
        for(int kind=0;kind<4;kind++) for(int base:backgrounds) for(int h:new int[]{180,420,800}) {
            TopView view=new TopView(new Context());view.media(kind);
            view.y1=h;view.v=h;view.extraHeight=h-view.height;
            int full=render(view,base,h*.30f).color();
            require(full!=base,"Visible banner disappeared");
            for(float p:new float[]{.62f,.75f,.99f})
                require(render(view,base,h*p).color()==base,"Banner replaced selected backdrop below fade");
            require(near(render(view,base,h*.6199f).color(),base),"Seam at fade boundary");
            view.playProfileAnimation=1;view.avatarAnimationProgress=.5f;
            require(near(render(view,base,h*.30f).color(),mix(base,full,128/255f)),
                    "Transition opacity applied separately to media/scrims");
            view.capturing=true;int changes=view.rustBannerPlayback.changes,redraws=view.redraws;
            int capture=render(view,base,h*.30f).color();
            require(changes==view.rustBannerPlayback.changes && redraws==view.redraws,
                    "Glass capture advanced playback or scheduled a frame");
            view.capturing=false;
            require(near(capture,render(view,base,h*.30f).color()),"Glass captured different banner colours");
            view.rustBannerActive=false;redraws=view.redraws;render(view,base,h*.30f);
            require(redraws==view.redraws,"Inactive banner scheduled animation");
            if(kind==2) require(!view.rustBannerPlayback.visible,"Inactive video remained visible");
            view.extraHeight=0;view.v=view.height;view.y1=view.height;
            require(render(view,base,40).layers==0,"Collapsed banner allocated layer");
            view.rustBannerVisible=false;view.y1=420;view.v=420;view.extraHeight=340;
            require(render(view,base,100).layers==0,"Disabled banner allocated layer");
        }
        SurfacePolicy policy=new SurfacePolicy();
        InterfaceStyle.material=true;InterfaceStyle.custom=false;policy.update();
        require(policy.listView.color==ProfileSurface.materialContainer(),"Material canvas missing");
        InterfaceStyle.custom=true;policy.update();
        require(policy.peerResourcesProvider.profileCanvas==null && policy.listView.color==0xff326e7b,
                "Material canvas replaced imported theme");
        InterfaceStyle.material=false;InterfaceStyle.custom=false;policy.update();
        require(policy.peerResourcesProvider.profileCanvas==null,"Material canvas leaked into another style");
        System.out.println("Profile banner production-block host checks passed: "+checks+
                " assertions; photo/GIF/video/gradient, 4 backdrops, 3 header heights, transition/capture/hidden/collapsed and custom-theme policy.");
        System.out.println("Scope: sampled host Porter-Duff model; Android GPU/blur/decoding/screenshots NOT validated here.");
    }
}
""",
}

with tempfile.TemporaryDirectory(prefix="rustgram-profile-surface-", dir=os.getenv("TMPDIR")) as folder:
    tmp = Path(folder)
    sources = []
    for name, text in SOURCES.items():
        path = tmp / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        sources.append(str(path))
    subprocess.run(["javac", "--release", "17", "-d", str(tmp / "classes"), *sources], check=True)
    subprocess.run(["java", "-cp", str(tmp / "classes"), "ProfileBannerSurfaceTest"], check=True)
    android_jar = os.getenv("PROFILE_ANDROID_JAR")
    if android_jar:
        # Compile the same production fields, constructor and drawing block against
        # the real Android APIs. Application dependencies are small wrapper stubs;
        # no sampled Canvas/Paint/Bitmap/Movie implementation is on this classpath.
        text = SOURCES["ProfileBannerSurfaceTest.java"]
        text = text[:text.index("    void media(int kind)")] + "}\n"
        target = tmp / "ProfileBannerSurfaceCompile.java"
        target.write_text(text)
        command = ["javac", "--release", "17", "-classpath", android_jar,
                   "-d", str(tmp / "android-classes"), str(target),
                   str(tmp / "me/s0nd3r/rustgram/presence/RustPresenceSync.java")]
        print("Android API subset compile:", " ".join(command), flush=True)
        subprocess.run(command, check=True)
        print("Production banner block compiles against real android.jar; full ProfileActivity/APK not compiled here.")
