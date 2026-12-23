#!/usr/bin/env python3
"""Compile and exercise the production profile banner overlay and surface policy.

The Canvas fake samples Porter-Duff composition at requested coordinates. This
checks layer bounds, transparent guard samples, backdrop preservation, transitions and invalidation policy;
it is NOT evidence of Android GPU output, blur quality, latency or frame time.
Production APK screenshots with light/dark/custom colours and blur on/off remain
required on Android. Media decoding and crop geometry have separate regressions
in banner_header.py; this fixture supplies already-decoded rectangular media.
Coordinates are point samples, including subpixel coordinates, NOT pixel-area
coverage or antialiased clipping. A HEAD failure on the integer guard contract
does not reproduce the Android fractional-edge artifact.
The status cases execute the actual onlineTextView.setTextColor override with
independent endpoint/contrast oracles. No Android text rasterization is modeled.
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
start = profile.index("            public void setTextColor(int color) {", profile.index("        onlineTextView = new AnimatedClickableSmallTextView"))
status_setter = profile[start:profile.index("\n        };", start)]
settings = (JAVA / "org/telegram/ui/SettingsActivity.java").read_text()
start = settings.index("    private int bannerContentHeight;")
banner_status = settings[start:settings.index("    private boolean actionBarVisible;", start)]
android_utilities = (JAVA / "org/telegram/messenger/AndroidUtilities.java").read_text()
start = android_utilities.index("    public static float computePerceivedBrightness(int color) {")
brightness = android_utilities[start:android_utilities.index("\n    }", start) + 6]
base_fragment = (JAVA / "org/telegram/ui/ActionBar/BaseFragment.java").read_text()
start = base_fragment.index("    public int getNavigationBarColor() {")
base_navigation = base_fragment[start:base_fragment.index("\n    public void setNavigationBarColor", start)]
start = profile.find("    public int getNavigationBarColor() {")
# Before the fix ProfileActivity inherits BaseFragment's actual method. This
# fallback lets CI exercise the baseline bug rather than fail source extraction.
navigation = base_navigation if start < 0 else profile[start:profile.index("\n    @Override", start)]
start = profile.find("    private void updateProfileNavigationBarColor() {")
navigation_refresh = "    private void updateProfileNavigationBarColor() {}\n" if start < 0 else profile[start:profile.index("\n    }", start) + 6]
start = profile.index("    private MessagesController.PeerColor getProfileTintColor(")
profile_tint = profile[start:profile.index("\n    private MessagesController.PeerColor resolvePeerColor", start)]

# The navigation regression job supplies a pre-fix ProfileActivity with its own Movie buffer.
photo_class = JAVA / "me/s0nd3r/rustgram/presence/RustBannerPhoto.java"
movie_class = JAVA / "me/s0nd3r/rustgram/presence/RustBannerMovie.java"
if "rustBannerMovie.frame(" in overlay:
    movie_fields = """
    me.s0nd3r.rustgram.presence.RustBannerMovie rustBannerMovie;
    float mediaHeaderAnimationProgress, headerBlurFactor;
"""
    movie_setup = """
            rustBannerMovie=new me.s0nd3r.rustgram.presence.RustBannerMovie(new android.view.View() {
                public boolean postDelayed(Runnable callback,long delay) {
                    redraws++;return super.postDelayed(callback,delay);
                }
            },new Movie(),new Bitmap(320,800,0xffc8dcaa));
"""
else:
    movie_fields = """
    long rustBannerMovieStartMs;
    Bitmap rustBannerMovieBmp;
    Movie rustBannerMovie;
    Canvas rustBannerMovieCanvas;
"""
    movie_setup = """
            rustBannerMovie=new Movie();rustBannerMovieBmp=new Bitmap(320,800,0xffc8dcaa);
            rustBannerMovieCanvas=new Canvas(0,0,0);
"""

SOURCES = {
    "android/graphics/Color.java": """
package android.graphics;
public class Color {
    public static final int TRANSPARENT=0, BLACK=0xff000000;
    public static int red(int c) { return (c>>>16)&255; }
    public static int green(int c) { return (c>>>8)&255; }
    public static int blue(int c) { return c&255; }
}
""",
    "android/os/Build.java": """
package android.os;
public class Build { public static class VERSION { public static int SDK_INT=35; } }
""",
    "android/graphics/Matrix.java": """
package android.graphics;
public class Matrix {
    float sx=1,sy=1,dx,dy;
    public void setScale(float x,float y) { sx=x;sy=y;dx=dy=0; }
    public void postTranslate(float x,float y) { dx+=x;dy+=y; }
}
""",
    "android/graphics/BitmapShader.java": """
package android.graphics;
public class BitmapShader extends Shader {
    public static final int FILTER_MODE_LINEAR=2;
    public static int created;
    public static BitmapShader last;
    final Bitmap bitmap;
    public BitmapShader(Bitmap bitmap,TileMode x,TileMode y) { this.bitmap=bitmap;last=this;created++; }
    public void setFilterMode(int mode) {}
    public int at(float y) { return bitmap.color; }
}
""",
    "android/graphics/ComposeShader.java": """
package android.graphics;
public class ComposeShader extends Shader {
    public static int created;
    final Shader dst,src;
    final PorterDuff.Mode mode;
    public ComposeShader(Shader dst,Shader src,PorterDuff.Mode mode) {
        this.dst=dst;this.src=src;this.mode=mode;created++;
    }
    public int at(float y) {
        int a=dst.at(y), b=src.at(y);
        float retained=(a>>>24)*(1-(b>>>24)/255f);
        if(mode==PorterDuff.Mode.DST_OUT) return (a&0xffffff)|(Math.round(retained)<<24);
        if(mode!=PorterDuff.Mode.SRC_OVER) throw new AssertionError("Unexpected blend mode");
        float opacity=(b>>>24)+retained;
        int result=Math.round(opacity)<<24;
        if(opacity>0) for(int shift=0;shift<=16;shift+=8) {
            float color=((b>>>shift)&255)*(b>>>24)+((a>>>shift)&255)*retained;
            result|=Math.round(color/opacity)<<shift;
        }
        return result;
    }
}
""",
    "android/graphics/Shader.java": """
package android.graphics;
public abstract class Shader {
    public enum TileMode { CLAMP }
    public float sx=1,sy=1,dx,dy;
    public void setLocalMatrix(Matrix m) { sx=m.sx;sy=m.sy;dx=m.dx;dy=m.dy; }
    public abstract int at(float y);
}
""",
    "android/graphics/LinearGradient.java": """
package android.graphics;
public class LinearGradient extends Shader {
    public static int created;
    final float top, bottom; final int[] colors; final float[] stops;
    public LinearGradient(float x1,float y1,float x2,float y2,int a,int b,TileMode mode) {
        this(x1,y1,x2,y2,new int[]{a,b},new float[]{0,1},mode);
    }
    public LinearGradient(float x1,float y1,float x2,float y2,int[] c,float[] s,TileMode mode) {
        created++; top=y1; bottom=y2; colors=c; stops=s;
    }
    public int at(float y) {
        y=(y-dy)/sy;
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
public class PorterDuff { public enum Mode { DST_OUT, CLEAR, SRC_OVER } }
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
    public static final int ANTI_ALIAS_FLAG=1, FILTER_BITMAP_FLAG=2, DITHER_FLAG=4;
    public int color=0xff000000, alpha=255; public Shader shader;
    public PorterDuffXfermode xfermode;
    public Paint(int flags) {}
    public void setColor(int value) { color=value; alpha=value>>>24; }
    public void setAlpha(int value) { alpha=value; }
    public void setShader(Shader value) { shader=value; }
    public Shader getShader() { return shader; }
    public void setXfermode(PorterDuffXfermode value) { xfermode=value; }
    public void setFilterBitmap(boolean value) {}
    public void setDither(boolean value) {}
}
""",
    "android/graphics/RectF.java": """
package android.graphics;
public class RectF {
    public float left,top,right,bottom;
    public float width() { return right-left; }
    public float height() { return bottom-top; }
    public void set(RectF r) { set(r.left,r.top,r.right,r.bottom); }
    public boolean equals(Object other) {
        return other instanceof RectF r && left==r.left && top==r.top && right==r.right && bottom==r.bottom;
    }
    public void set(float l,float t,float r,float b) { left=l;top=t;right=r;bottom=b; }
}
""",
    "android/graphics/Bitmap.java": """
package android.graphics;
public class Bitmap {
    public final int width,height,color;
    public Bitmap(int width,int height,int color) { this.width=width;this.height=height;this.color=color; }
    boolean recycled;
    public boolean isRecycled() { return recycled; }
    public void recycle() { recycled = true; }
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
    public int frames;
    public boolean setTime(int time) { return true; }
    public void draw(Canvas canvas,float x,float y) { frames++; }
}
""",
    "android/os/SystemClock.java": """
package android.os;
public class SystemClock { public static long now=10; public static long uptimeMillis() { return now; } }
""",
    "android/view/View.java": """
package android.view;
public class View {
    public Runnable posted;
    public int invalidations;
    public boolean shown=true;
    public boolean isShown() { return shown; }
    public void invalidate() { invalidations++; }
    public boolean postDelayed(Runnable task, long delay) {
        if (posted != null || delay <= 0) throw new AssertionError("Duplicate/immediate GIF callback");
        posted=task;return true;
    }
    public boolean removeCallbacks(Runnable task) {
        if (posted==task) posted=null;
        return true;
    }
    public void fire() { Runnable task=posted;posted=null;task.run(); }
}
""",
    "BannerMovieTest.java": """
import android.graphics.Bitmap;
import android.graphics.Movie;
import android.os.SystemClock;
import android.view.View;
import me.s0nd3r.rustgram.presence.RustBannerMovie;

public class BannerMovieTest {
    private static void require(boolean check, String message) {
        if (!check) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        View host = new View();
        Bitmap buffer = new Bitmap(10,20,0);
        Movie gif = new Movie();
        RustBannerMovie animation = new RustBannerMovie(host, gif, buffer);
        SystemClock.now = 0;
        for (int i=0;i<120;i++) require(animation.frame(true,false)==buffer, "Lost GIF frame");
        require(gif.frames==1 && host.posted!=null,"Repeated draws decoded extra frames");
        SystemClock.now = 33;
        host.fire();
        require(host.invalidations==1,"Missing GIF tick");
        animation.frame(true,true);
        require(gif.frames==1 && host.posted==null,"A capture advanced animation");
        animation.frame(true,false);
        require(gif.frames==2 && host.posted!=null,"GIF did not advance");
        animation.pause();
        require(host.posted==null,"Paused GIF kept its timer");
        SystemClock.now = 500;
        animation.frame(false,false);
        require(gif.frames==2 && host.posted==null,"Hidden GIF kept decoding");
        animation.frame(true,false);
        host.shown=false;
        host.fire();
        require(host.invalidations==1,"Hidden GIF invalidated its parent");
        host.shown=true;
        animation.frame(true,false);
        animation.release();
        require(host.posted==null && buffer.isRecycled(),"Released GIF retained callback or buffer");
        Movie still = new Movie() { public int duration() { return 0; } };
        animation = new RustBannerMovie(host,still,new Bitmap(10,20,0));
        animation.frame(true,false);
        SystemClock.now += 1000;
        animation.frame(true,false);
        require(still.frames==1 && host.posted==null,"Static GIF started timer");
        animation.release();
        System.out.println("PASS GIF frame pacing, capture, pause/resume and release");
    }
}
""",
    "android/graphics/Canvas.java": """
package android.graphics;
import java.util.ArrayDeque;
public class Canvas {
    private record State(float[] pixel,boolean visible,int alpha,boolean layer,float scaleY) {}
    private float scaleY=1f;
    private final ArrayDeque<State> stack=new ArrayDeque<>();
    private float[] pixel; private boolean visible=true;
    public final float x,y;
    public boolean accelerated;
    public boolean isHardwareAccelerated() { return accelerated; }
    public int layers; public float layerWidth,layerHeight;
    public boolean sampledInsideLayer; public float isolatedLayerAlpha=Float.NaN;
    public Canvas(Bitmap bitmap) { this(0,0,bitmap.color); }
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
        stack.push(new State(pixel,visible,alpha,true,scaleY));
        pixel=new float[4]; clipRect(l,t,r,b);
        sampledInsideLayer=visible;
        layers++; layerWidth=r-l; layerHeight=b-t; return stack.size();
    }
    public void save() { stack.push(new State(pixel.clone(),visible,255,false,scaleY)); }
    public void restore() {
        State state=stack.pop();
        if(state.layer) {
            isolatedLayerAlpha=pixel[3];
            for(int i=0;i<4;i++) pixel[i]*=state.alpha/255f;
            pixel=over(state.pixel,pixel);
        }
        visible=state.visible;
        scaleY=state.scaleY;
    }
    public void clipRect(float l,float t,float r,float b) { visible &= x>=l && x<r && y>=t && y<b; }
    public void drawRect(float l,float t,float r,float b,Paint paint) {
        float localY=y/scaleY;
        if(!visible || x<l || x>=r || localY<t || localY>=b) return;
        int color=paint.shader==null ? (paint.color|0xff000000) : paint.shader.at(localY);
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
    public void scale(float x,float y) { scaleY*=y; }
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
    "SettingsBannerStatusTest.java": """
class SettingsBase {
    boolean lightTheme = true;
    public boolean isLightStatusBar() { return lightTheme; }
}
class SettingsBannerStatusTest extends SettingsBase {
    static class AndroidUtilities { static int statusBarHeight = 24; }
    static class NotificationCenter {
        static final int needCheckSystemBarColors = 1;
        static final NotificationCenter instance = new NotificationCenter();
        static NotificationCenter getGlobalInstance() { return instance; }
        void postNotificationName(int id, boolean current) { }
    }
    static class Banner {
        boolean darkIcons;
        boolean getUseDarkStatusBarIcons() { return darkIcons; }
    }
    static class ListView {
        int posts;
        void postOnAnimation(Runnable task) { posts++; }
        void removeCallbacks(Runnable task) { }
    }
    final ListView listView = new ListView();
    final Banner rustBannerRenderer = new Banner();
    float materialBarFactor;
    int dp(int value) { return value; }
""" + banner_status + """
    void check(int height, float opacity, boolean darkIcons, int expectedPosts) {
        bannerContentHeight = height;
        materialBarFactor = opacity;
        updateBannerStatusBar();
        if (isLightStatusBar() != darkIcons || listView.posts != expectedPosts) {
            throw new AssertionError("Wrong status icon contrast or redundant window refresh at height " + height);
        }
    }
    public static void main(String[] args) {
        SettingsBannerStatusTest page = new SettingsBannerStatusTest();
        page.check(0, 0f, true, 0);
        page.check(180, 0f, false, 1);
        page.check(160, 0.3f, false, 1);
        page.check(140, 0.6f, true, 2);
        page.check(40, 0f, true, 2);
        page.lightTheme = false;
        page.rustBannerRenderer.darkIcons = true;
        page.check(180, 0f, true, 3);
        page.check(0, 0f, false, 4);
    }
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
class AndroidUtilities {
    static int statusBarHeight=24;
""" + brightness + """
}
class ColorUtils {
    static int setAlphaComponent(int color,int alpha) { return (color&0xffffff)|(alpha<<24); }
    static int blendARGB(int a,int b,float t) {
        int c=0;for(int s:new int[]{0,8,16,24}) c|=(int)(((a>>>s)&255)*(1-t)+((b>>>s)&255)*t)<<s;
        return c;
    }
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
    Bitmap rustBannerBitmap;
""" + movie_fields + """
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
        rustBannerBitmap=null;rustBannerMovie=null;rustBannerVideoDrawable=null;
        if(kind==0) rustBannerBitmap=new Bitmap(320,800,0xffc8dcaa);
        if(kind==1) {
""" + movie_setup + """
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
class Theme {
    static int key_windowBackgroundGray=1,key_windowBackgroundWhiteGrayText=2,key_windowBackgroundWhite=3;
    static int getColor(int key,NavProvider provider) { return provider.color; }
    static int multAlpha(int c,float alpha) { return c; }
    static int adaptHSV(int c,float s,float v) { return c; }
}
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
class CherrygramAppearanceConfig {
    static final CherrygramAppearanceConfig INSTANCE=new CherrygramAppearanceConfig();
    static final int PROFILE_DESIGN_CHERRYGRAM=1;
    int design=1;
    boolean profileBackgroundColor=true;
    int getProfileDesign() { return design; }
    boolean getProfileBackgroundColor() { return profileBackgroundColor; }
}
class StatusBase {
    int rendered;
    public void setTextColor(int color) { rendered=color; }
}
class StatusTop { boolean hasColorById=true; int color1,color2; }
class StatusPolicy extends StatusBase {
    int onlineTextColor,blurContent=0xff394a55;
    float contentLight,backdropProgress,headerBlurFactor;
    boolean[] isOnline={false};
    // Banner media is intentionally not a contrast-policy input. A selected
    // header has the same status background after its photo fades away.
    boolean rustBannerVisible;
    StatusTop topView=new StatusTop();
    StatusBase showStatusButton;
    float getBackdropProgress() { return backdropProgress; }
    int getContentColor(int key) { return blurContent; }
""" + status_setter + """
}
class NavProvider {
    int color;boolean tinting;
    NavProvider(int color) { this.color=color; }
    boolean isTinting() { return tinting; }
}
interface AttachedSheet {
    boolean attachedToParent();
    int getNavigationBarColor(int color);
}
class NavBase {
    java.util.ArrayList<AttachedSheet> sheetsStack;
    NavProvider outer=new NavProvider(0xfff3f4f5);
    NavProvider getResourceProvider() { return outer; }
""" + base_navigation + """
}
class NavView { boolean shown=true;boolean isShown() { return shown; } }
class MessagesController { static class PeerColor {} }
class NotificationCenter {
    static final int needCheckSystemBarColors=1;
    static final NotificationCenter instance=new NotificationCenter();
    int requests;
    static NotificationCenter getGlobalInstance() { return instance; }
    void postNotificationName(int event,boolean current) { requests++; }
}
class NavPolicy extends NavBase {
    NavProvider peerResourcesProvider=new NavProvider(0xff203e50);
    boolean fullyVisible=true,last=true;
    NavView fragmentView=new NavView();
    MessagesController.PeerColor peerColor=new MessagesController.PeerColor();
    boolean settings;
    Integer lastProfileNavigationBarColor;
    boolean isLastFragment() { return last; }
    boolean isSettings() { return settings; }
    void resolveTint() { peerResourcesProvider.tinting=getProfileTintColor(peerColor)!=null; }
    int getThemedColor(int key) {
        if(key!=Theme.key_windowBackgroundWhite) throw new AssertionError("Must match navigation protection surface");
        return peerResourcesProvider.color;
    }
""" + profile_tint + navigation + navigation_refresh + """
    void refresh() { updateProfileNavigationBarColor(); }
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
            float firstFullTailRow=(float)Math.ceil(view.y1*.62f);
            require(canvas.layerWidth==320 && canvas.layerHeight==Math.rint(canvas.layerHeight)
                    && canvas.layerHeight>=Math.min(view.y1,firstFullTailRow+1),
                    "Missing integer-aligned guard with a fully erased row beyond fadeEnd (geometry only)");
            require(canvas.layerHeight<=Math.min(view.y1,firstFullTailRow+2),
                    "Banner guard exceeded two rows beyond ceil(fadeEnd)");
        }
        return canvas;
    }
    static double linear(int channel) {
        double c=channel/255.0;
        return c<=.04045 ? c/12.92 : Math.pow((c+.055)/1.055,2.4);
    }
    static double luminance(int c) {
        return .2126*linear((c>>>16)&255)+.7152*linear((c>>>8)&255)+.0722*linear(c&255);
    }
    static double contrast(int foreground,int background) {
        int rendered=mix(background,foreground,(foreground>>>24)/255f);
        double a=luminance(rendered),b=luminance(background);
        return (Math.max(a,b)+.05)/(Math.min(a,b)+.05);
    }
    static void statusCases() {
        final int incoming=0xff456c80, dark=0xff284e68;
        for(boolean banner:new boolean[]{false,true}) for(boolean online:new boolean[]{false,true}) {
            CherrygramAppearanceConfig.INSTANCE.design=1;
            StatusPolicy p=new StatusPolicy();p.rustBannerVisible=banner;p.isOnline[0]=online;
            p.topView.color1=p.topView.color2=dark;
            p.setTextColor(incoming);
            int expected=online ? 0xffffffff : 0xccffffff;
            require(p.rendered==expected,"Design1 dark selected status endpoint");
            require(contrast(p.rendered,dark)>=4.5,"Small status text lacks 4.5:1 contrast");
            require(p.onlineTextColor==incoming,"Raw header-state cache overwritten");
            // Subsequent theme/status/layout writers still go through this setter.
            p.setTextColor(0xff35546b);
            require(p.rendered==expected,"Normal status update lost selected-header contrast");
            p.headerBlurFactor=.5f;p.setTextColor(incoming);
            require(near(p.rendered,mix(expected,p.blurContent,.5f)),"Intermediate header blur changed");
            p.headerBlurFactor=1;p.setTextColor(incoming);
            require(p.rendered==p.blurContent,"Collapsed glass foreground must use its content colour");
            p.headerBlurFactor=0;p.topView.color1=p.topView.color2=0xfff6eadb;p.setTextColor(incoming);
            require(p.rendered==incoming,"Light selected profile was whitened");
            p.topView.hasColorById=false;p.topView.color1=p.topView.color2=dark;p.setTextColor(incoming);
            require(p.rendered==incoming,"Unselected/custom theme status was changed");
            p.topView=null;p.setTextColor(incoming);
            require(p.rendered==incoming,"Missing header changed theme status");
            CherrygramAppearanceConfig.INSTANCE.design=2;p.topView=new StatusTop();
            p.topView.color1=p.topView.color2=dark;p.contentLight=1;p.backdropProgress=1;
            p.setTextColor(incoming);
            require(p.rendered==expected,"Design2 existing coloured-backdrop endpoint changed");
            p.contentLight=0;p.setTextColor(incoming);
            require(p.rendered==incoming,"Design2 existing light-background policy changed");
            p.contentLight=1;p.backdropProgress=.5f;p.setTextColor(incoming);
            require(near(p.rendered,mix(incoming,expected,.5f)),"Design2 backdrop transition changed");
            p.headerBlurFactor=1;p.setTextColor(incoming);
            require(p.rendered==p.blurContent,"Design2 collapsed glass colour changed");
            CherrygramAppearanceConfig.INSTANCE.design=0;p.contentLight=0;p.headerBlurFactor=0;
            p.setTextColor(incoming);
            require(p.rendered==incoming,"Disabled profile design was changed");
        }
    }
    static void navigationCases() {
        NavPolicy p=new NavPolicy();
        CherrygramAppearanceConfig.INSTANCE.design=1;
        CherrygramAppearanceConfig.INSTANCE.profileBackgroundColor=true;p.resolveTint();
        require(p.getNavigationBarColor()==0xff203e50,"Dark peer profile inherited light outer navigation");
        require(AndroidUtilities.computePerceivedBrightness(p.getNavigationBarColor())<.721f,
                "Dark peer surface would request dark Android icons");
        p.outer.color=0xff111213;
        require(p.getNavigationBarColor()==0xff203e50,"Outer dark theme replaced selected navigation surface");
        p.peerResourcesProvider.color=0xffe5ede7;
        require(p.getNavigationBarColor()==0xffe5ede7,"Light selected navigation surface was forced dark");
        // Execute the production tint-selection method for each inactive case.
        for(String inactive:new String[]{"unselected","background-off","design2","settings"}) {
            p.peerColor=inactive.equals("unselected") ? null : new MessagesController.PeerColor();
            CherrygramAppearanceConfig.INSTANCE.profileBackgroundColor=!inactive.equals("background-off");
            CherrygramAppearanceConfig.INSTANCE.design=inactive.equals("design2") ? 2 : 1;
            p.settings=inactive.equals("settings");p.resolveTint();p.outer.color=0xfff3f4f5;
            require(!p.peerResourcesProvider.tinting,inactive+" activated profile tint");
            require(p.getNavigationBarColor()==0xfff3f4f5,inactive+" lost outer theme fallback");
        }
        CherrygramAppearanceConfig.INSTANCE.profileBackgroundColor=true;
        CherrygramAppearanceConfig.INSTANCE.design=1;p.settings=false;
        p.peerResourcesProvider.tinting=true;p.peerResourcesProvider.color=0xff203e50;
        p.sheetsStack=new java.util.ArrayList<>();
        java.util.ArrayList<Integer> inputs=new java.util.ArrayList<>();
        p.sheetsStack.add(new AttachedSheet() {
            public boolean attachedToParent() { return true; }
            public int getNavigationBarColor(int color) { inputs.add(color);return 0xffaabbcc; }
        });
        p.sheetsStack.add(new AttachedSheet() {
            public boolean attachedToParent() { return false; }
            public int getNavigationBarColor(int color) { throw new AssertionError("Detached sheet applied"); }
        });
        p.sheetsStack.add(new AttachedSheet() {
            public boolean attachedToParent() { return true; }
            public int getNavigationBarColor(int color) { inputs.add(color);return 0xffddeeff; }
        });
        require(p.getNavigationBarColor()==0xffddeeff,"Attached sheets lost final navigation ownership");
        require(inputs.equals(java.util.List.of(0xff203e50,0xffaabbcc)),"Sheet transforms lost order/peer base");
        p.peerResourcesProvider.tinting=false;inputs.clear();p.getNavigationBarColor();
        require(inputs.equals(java.util.List.of(0xfff3f4f5,0xffaabbcc)),"Fallback skipped/duplicated sheets");
        p.sheetsStack=null;p.peerResourcesProvider.tinting=true;
        int requests=NotificationCenter.instance.requests;
        p.refresh();require(NotificationCenter.instance.requests==requests+1,"Visible tint change did not refresh system bars");
        p.refresh();require(NotificationCenter.instance.requests==requests+1,"Unchanged navigation caused repeated notifications");
        p.peerResourcesProvider.tinting=false;p.refresh();
        require(NotificationCenter.instance.requests==requests+2,"Removing peer tint did not restore system bars");
        p.fullyVisible=false;p.peerResourcesProvider.tinting=true;p.refresh();
        require(NotificationCenter.instance.requests==requests+2,"Hidden profile refreshed system bars");
        p.fullyVisible=true;p.last=false;p.refresh();
        require(NotificationCenter.instance.requests==requests+2,"Covered profile refreshed system bars");
        p.last=true;p.fragmentView.shown=false;p.refresh();
        require(NotificationCenter.instance.requests==requests+2,"Unshown root refreshed system bars");
        p.fragmentView.shown=true;p.refresh();
        require(NotificationCenter.instance.requests==requests+3,"Visible return failed to apply current tint");
    }
    static void transparentTailCases() {
        // Nonintegral fade endpoints exercise the production mask inside the
        // extended layer, rather than accepting unchanged samples outside it.
        for(int h:new int[]{181,359,421,799}) for(int kind=0;kind<4;kind++)
                for(int base:new int[]{0,0xff98463e,0xff16191d,0xfff4f4f4,0xff326e7b})
                for(float progress:new float[]{.5f,1f}) for(boolean capture:new boolean[]{false,true}) {
            TopView view=new TopView(new Context());view.media(kind);
            view.y1=h;view.v=h;view.extraHeight=h-view.height;
            view.playProfileAnimation=1;view.avatarAnimationProgress=progress;view.capturing=capture;
            float end=h*.62f;
            require(end!=Math.floor(end),"Expected a fractional fade endpoint");
            Canvas probe=render(view,base,end);
            // Includes the exact endpoint, subpixel tail positions, and centres
            // of both complete guard rows, right up to the integer clip edge.
            for(float y:new float[]{end,Math.nextUp(end),end+.125f,
                    (float)Math.ceil(end)+.5f,probe.layerHeight-.5f,Math.nextDown(probe.layerHeight)}) {
                Canvas canvas=render(view,base,y);
                require(canvas.sampledInsideLayer,"Tail sample bypassed the banner layer");
                require(canvas.isolatedLayerAlpha==0f,
                        "Banner guard retained alpha beyond fadeEnd: h="+h+" y="+y+" kind="+kind);
                require(canvas.color()==base,
                        "Erased banner guard changed backdrop: h="+h+" y="+y+" kind="+kind);
            }
            // The assertion above cannot pass merely because all media vanished.
            require(render(view,base,h*.30f).color()!=base,"Visible banner disappeared in tail case");
            require(render(view,base,probe.layerHeight).color()==base,"Content escaped integer layer edge");
        }
    }
    static void hardwareBannerCases(int kind) {
        TopView view=new TopView(new Context());view.media(kind);
        int base=0xff31547e;
        int textures=BitmapShader.created,compositions=ComposeShader.created;
        for(int h:new int[]{420,320,181,124,782,420}) {
            view.y1=h;view.v=h;view.extraHeight=h-view.height;
            for(boolean capture:new boolean[]{true,false}) for(float progress:new float[]{.4f,1f}) {
                view.capturing=capture;view.playProfileAnimation=1;view.avatarAnimationProgress=progress;
                for(float fraction:new float[]{0,.04f,.2f,.3f,.43f,.55f,.619f,.62f,.63f,.98f}) {
                    float y=h*fraction;
                    Canvas soft=render(view,base,y),fast=new Canvas(160,y,base);
                    fast.accelerated=true;view.draw(fast);
                    require(soft.layers==1 && fast.balanced() && fast.layers==0,"Banner used an extra layer for kind "+kind);
                    require(near(soft.color(),fast.color()),"Mask or scrim changed for kind "+kind+" at "+y+" / "+h);
                    if(kind==0) require(Math.abs(BitmapShader.last.sy-h/800f)<.0001f,"Stale photo scale");
                }
            }
        }
        android.os.Build.VERSION.SDK_INT=27;
        Canvas legacy=new Canvas(160,64,base);legacy.accelerated=true;view.draw(legacy);
        require(legacy.layers==1,"Unsupported shader composition before API 28");
        android.os.Build.VERSION.SDK_INT=35;
        if(kind==3) {
            require(BitmapShader.created==textures && ComposeShader.created==compositions+1,
                    "Resizing recreated a gradient shader");
            view.rustBannerGradColor1=0xffeb2897;
            Canvas updated=new Canvas(160,0,base);updated.accelerated=true;view.draw(updated);
            require(updated.color()==view.rustBannerGradColor1 && ComposeShader.created==compositions+2,
                    "An old theme gradient stayed in the mask");
            return;
        }
        require(BitmapShader.created==textures+1 && ComposeShader.created==compositions+2,
                "Resizing recreated a photo shader");
        view.rustBannerBitmap=new Bitmap(320,500,0xff224488);
        Canvas replaced=new Canvas(160,64,base);replaced.accelerated=true;view.draw(replaced);
        require(near(replaced.color(),render(view,base,64).color()) && BitmapShader.created==textures+2,
                "Previous photo retained");
        var photo=new me.s0nd3r.rustgram.presence.RustBannerPhoto();
        RectF crop=new RectF();crop.set(-10,2,350,500);
        require(!photo.draw(replaced,view.rustBannerBitmap,crop,320,420,263,88,255),
                "Uncovered top edge stretched");
        crop.set(-10,-12,350,248);
        require(!photo.draw(replaced,view.rustBannerBitmap,crop,320,420,263,88,255),
                "Uncovered bottom edge stretched");
        crop.set(-10,-12,350,488);
        require(photo.draw(replaced,view.rustBannerBitmap,crop,320,420,263,88,255)
                && BitmapShader.last.dx==-10 && BitmapShader.last.dy==-12,"Lost photo offset");
        photo.clear();textures=BitmapShader.created;
        require(photo.draw(replaced,view.rustBannerBitmap,crop,320,420,263,88,255)
                && BitmapShader.created==textures+1,"Cleared photo kept a stale texture");
    }
    static void repeatedScroll() {
        for(int kind=0;kind<4;kind++) {
            TopView view=new TopView(new Context());view.media(kind);
            int base=0xff326e7b;
            render(view,base,120f);
            int count=android.graphics.LinearGradient.created;
            for(int i=0;i<120;i++) {
                int h=420-i*2;
                view.y1=h;view.v=h;view.extraHeight=h-view.height;
                require(render(view,base,h*.30f).color()!=base,"Scroll hid banner");
                require(render(view,base,h*.62f).color()==base,"Scroll shifted fade");
            }
            require(android.graphics.LinearGradient.created==count,"Scroll allocated gradients");
            if(kind==3) {
                view.rustBannerGradColor1=0xffff0000;
                require(render(view,base,0f).color()==0xffff0000,"Stale gradient after theme change");
            }
        }
    }
    public static void main(String[] args) {
        navigationCases();
        if (""" + ("true" if "drawRustStaticPhoto(" in overlay else "false") + """) hardwareBannerCases(0);
        if (""" + ("true" if "rustFadedGradient" in fields else "false") + """) hardwareBannerCases(3);
        if (""" + ("true" if "drawRustBannerMask(" in overlay else "false") + """) repeatedScroll();
        statusCases();
        transparentTailCases();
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
                " assertions; production navigation/tint/sheet/visible-refresh policy; status setter dark/light/selected/banner/blur/design preservation; photo/GIF/video/gradient, 4 backdrops, 3 header heights, transition/capture/hidden/collapsed and custom-theme policy; fractional fade endpoint tails at 4 additional heights, transparent + 4 opaque backdrops, half/full transition and capture on/off.");
        System.out.println("Scope: point-sampled host Porter-Duff and integer guard geometry model; Android edge coverage/GPU/blur/decoding/screenshots NOT validated here.");
    }
}
""",
}

# The comparison job also supplies a revision predating the transition helpers.
if "    private void drawTransitionText(" in profile:
    def transition_method(signature):
        start = profile.index("    private " + signature)
        return profile[start:profile.index("\n    }", start) + 6]

    SOURCES["ProfileTransitionTextTest.java"] = """
public class ProfileTransitionTextTest {
    static class Canvas {
        int depth, clips, alpha, layers;
        float dx;
        int save() { return depth++; }
        void translate(float x,float y) { dx=x; }
        void saveLayerAlpha(int l,int t,int w,int h,int a) { depth++;layers++;alpha=a; }
        void clipRect(int l,int t,int w,int h) { clips++; }
        void restoreToCount(int count) { depth=count; }
    }
    static class View {
        static final int VISIBLE=0;
        int visibility, draws, width=180;
        int getVisibility() { return visibility; }
        int getMeasuredWidth() { return width; }
        int getMeasuredHeight() { return 22; }
        void draw(Canvas canvas) { draws++; }
    }
    static class SimpleTextView extends View {
        Object icon;
        Object getLeftDrawable() { return icon; }
    }
    static class ChatAvatarContainer {
        boolean centered, different;
        boolean[] statusMadeShorter={false};
        View text;
        View getSubtitleTextView() { return text; }
        boolean isCentered() { return centered; }
    }
    View nameTextView=new View(),onlineTextView=new View();
    Object cgPrevTitleRect,cgPrevSubtitleRect;
    boolean cgPrevTitleCaptured,cgPrevSubtitleCaptured;
    float transitionOnlineTextOffsetX=7;
    boolean isPreviousTopicsSubtitleDifferent(ChatAvatarContainer header) { return header.different; }
    void cgTranslateToTransitionText(Canvas c,View v,boolean captured,Object rect,boolean title) {
        if(v!=(title?nameTextView:onlineTextView)) throw new AssertionError("Wrong target");
    }
""" + transition_method("void drawTransitionText(") + transition_method("boolean shouldCrossfadeSubtitle(") + """
    public static void main(String[] args) {
        var page=new ProfileTransitionTextTest();
        var header=new ChatAvatarContainer();
        var subtitle=new SimpleTextView();
        if(page.shouldCrossfadeSubtitle(null) || page.shouldCrossfadeSubtitle(header)) throw new AssertionError("No header");
        header.text=subtitle;
        if(page.shouldCrossfadeSubtitle(header)) throw new AssertionError("Static subtitle");
        header.centered=true;
        if(!page.shouldCrossfadeSubtitle(header)) throw new AssertionError("Centered subtitle");
        subtitle.visibility=8;
        if(page.shouldCrossfadeSubtitle(header)) throw new AssertionError("Hidden subtitle");
        subtitle.icon=new Object();
        if(!page.shouldCrossfadeSubtitle(header)) throw new AssertionError("Status icon");
        var canvas=new Canvas();
        page.drawTransitionText(canvas,null,true,120);
        page.drawTransitionText(canvas,subtitle,false,0);
        subtitle.width=0;
        page.drawTransitionText(canvas,subtitle,false,120);
        if(subtitle.draws!=0 || canvas.layers!=0 || canvas.depth!=0) throw new AssertionError("Empty draw");
        subtitle.width=180;
        page.drawTransitionText(canvas,subtitle,true,255);
        if(subtitle.draws!=1 || canvas.layers!=0 || canvas.clips!=1 || canvas.depth!=0) throw new AssertionError("Opaque title");
        page.drawTransitionText(canvas,subtitle,false,112);
        if(subtitle.draws!=2 || canvas.layers!=1 || canvas.alpha!=112 || canvas.dx!=7 || canvas.depth!=0)
            throw new AssertionError("Subtitle transition");
    }
}
"""

avatar_source = (JAVA / "org/telegram/ui/ProfileActivity.java").read_text()
start = avatar_source.index("        public float getCircularPhotoRadius() {")
avatar_mask = avatar_source[start:avatar_source.index("        public void setRoundRadiusForExpand", start)]
gift_dir = JAVA / "uz/unnarsx/cherrygram/profile"
effects = (gift_dir / "CGProfileAvatarEffectsLayout.java").read_text()
start = effects.index("    private void setActive(boolean active) {")
music_methods = effects[start:effects.index("    @Override\n    protected void dispatchDraw", start)].replace("    @Override\n", "")
frame_update = next(line for line in effects.splitlines() if "updateMusicFrame();" in line)
SOURCES["androidx/media3/common/C.java"] = """
package androidx.media3.common;
public class C {
    public static final int ENCODING_PCM_8BIT=1, ENCODING_PCM_16BIT=2, ENCODING_PCM_24BIT=3,
        ENCODING_PCM_32BIT=4, ENCODING_PCM_FLOAT=5;
}
"""
SOURCES["ProfileMusicStateTest.java"] = """
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import uz.unnarsx.cherrygram.profile.CGProfileMusicBeat;
public class ProfileMusicStateTest implements CGProfileMusicBeat.Listener {
    static class SystemClock { static long now=1000; static long uptimeMillis(){ return now; } }
    static class NotificationCenter {
        static final NotificationCenter instance=new NotificationCenter();
        static NotificationCenter getInstance(int account){return instance;}
        int count;
        void addObserver(Object target,int event){count++;}
        void removeObserver(Object target,int event){count--;}
    }
    static class MessageObject { int currentAccount=1; boolean isMusic(){return true;} }
    static class MediaController {
        static final MediaController instance=new MediaController();
        static MediaController getInstance(){ return instance; }
        MessageObject track;
        boolean paused,downloading;
        int reads;
        MessageObject getPlayingMessageObject(){reads++; return track;}
        boolean isMessagePaused(){return paused;}
        boolean isDownloadingCurrentMessage(){return downloading;}
    }
    static class Gifts {
        float visibility=1f;
        int beats;
        float getMusicVisibility(){return visibility;}
        void setMusicLevel(float l,float p){}
        void onMusicBeat(float l){beats++;}
    }
    interface Callback { void run(boolean playing); }
    static final int[] PLAYER_EVENTS={1,2,3};
    int currentAccount=1, frames, callbacks;
    int roundRadiusExpand,clipWidth,clipHeight,clipRadius;
    float clipInset;
""" + avatar_mask + """
    boolean headerVisible=true,active,playing,listening;
    float level,heldPeak,holdTime,presence,amplitude,musicVisibility;
    long lastSampleTime,lastFrameTime;
    Gifts giftsView=new Gifts();
    ProfileMusicStateTest patternView=this;
    Callback onPlayingChanged=playing -> callbacks++;
    boolean isAttachedToWindow(){return true;}
    void invalidate(){}
    void postInvalidateOnAnimation(){frames++;}
    void draw(){
        SystemClock.now+=16;
""" + frame_update + """
    }
""" + music_methods + """
    static void check(boolean value,String message){ if (!value) throw new AssertionError(message); }
    void settle(){
        for(int i=0;i<300;i++){
            int before=frames;
            draw();
            if (frames==before) return;
        }
        throw new AssertionError("Music animation never settled");
    }
    public static void main(String[] args){
        var player=MediaController.instance;
        var header=new ProfileMusicStateTest();
        header.clipWidth=header.clipHeight=100;
        header.roundRadiusExpand=50;
        check(header.getCircularPhotoRadius()==0f,"Custom path got a circular reflection");
        header.clipRadius=50;
        check(header.getCircularPhotoRadius()==50f,"Circle lost the reflection");
        header.clipInset=3.5f;
        check(header.getCircularPhotoRadius()==46.5f,"Story inset ignored");
        header.clipRadius=38;
        check(header.getCircularPhotoRadius()==0f,"Rounded forum got a circular reflection");
        header.clipRadius=50;
        header.roundRadiusExpand=0;
        check(header.getCircularPhotoRadius()==0f,"Expanded photo kept the reflection");
        header.setActive(true);
        int reads=player.reads;
        header.draw();
        check(player.reads==reads && !CGProfileMusicBeat.hasListeners(),"Idle draw polled player");
        header.setActive(false);
        player.track=new MessageObject();
        header.setActive(true);
        check(header.callbacks==2 && NotificationCenter.instance.count==3,"Duplicate activation");
        header.settle();
        check(header.presence==1f && CGProfileMusicBeat.hasListeners(),"Missing visible playback");
        int settled=header.frames;
        header.didReceivedNotification(1,1);
        CGProfileMusicBeat.dispatch(0f);
        check(header.frames==settled && header.callbacks==2,"Duplicate state woke idle view");
        CGProfileMusicBeat.dispatch(0.8f);
        header.draw();
        check(header.level>0f && header.giftsView.beats==1,"Beat failed to wake view");
        header.giftsView.visibility=0f;
        header.draw();
        check(header.level==0f && header.presence==0f && !CGProfileMusicBeat.hasListeners(),"Collapsed header listened");
        header.giftsView.visibility=1f;
        header.draw();
        check(CGProfileMusicBeat.hasListeners() && header.level==0f,"Reopen kept stale beat");
        player.paused=true;
        header.didReceivedNotification(2,1);
        header.settle();
        check(!CGProfileMusicBeat.hasListeners() && header.presence==0f,"Pause left listeners");
        player.paused=false;
        player.downloading=true;
        header.didReceivedNotification(2,1);
        header.draw();
        check(!header.playing,"Pending download treated as playback");
        player.downloading=false;
        header.didReceivedNotification(1,1);
        header.draw();
        player.track.currentAccount=2;
        header.draw();
        check(!CGProfileMusicBeat.hasListeners(),"Playback moved to another account");
        player.track.currentAccount=1;
        header.didReceivedNotification(1,1);
        header.draw();
        header.setActive(false);
        check(!CGProfileMusicBeat.hasListeners() && NotificationCenter.instance.count==0,"Detached header leaked");

        var detector=new CGProfileMusicBeat();
        detector.configure(48000,1,androidx.media3.common.C.ENCODING_PCM_16BIT);
        var silence=ByteBuffer.allocate(960);
        var tone=ByteBuffer.allocate(960).order(ByteOrder.LITTLE_ENDIAN);
        for (int i=0;i<480;i++) tone.putShort(i*2,(short)(28000*Math.sin(i*Math.PI/240)));
        check(detector.consume(silence)<0,"Silent audio scheduled work");
        check(detector.consume(tone)>0 && tone.position()==0,"Lost pulse or consumed player buffer");
        int ends=0;
        for (int i=0;i<200;i++) if (detector.consume(silence)==0f) ends++;
        check(ends==1 && detector.consume(silence)<0,"Repeated or missing fade signal");
    }
}
"""

# Exercise the real foreground draw and invalidation paths with a counted parent.
base_gifts = (JAVA / "org/telegram/ui/Stars/ProfileGiftsView.java").read_text()
carousel = (gift_dir / "CGProfileGiftsView.java").read_text()
base_layer = base_gifts[base_gifts.index("    public View getFrontLayer() {"):base_gifts.index("    public float expandProgress,")]
custom_layer = carousel[carousel.index("    public View getFrontLayer() {"):carousel.index("    void setMusicLevel(")]
custom_draw = carousel[carousel.index("    protected void drawFrontLayer("):carousel.index("    private void drawAvatarLight(")]
SOURCES["ProfileGiftLayerTest.java"] = """
public class ProfileGiftLayerTest {
    static class Canvas {
        int saved, layers;
        void saveLayerAlpha(int l,int t,int r,int b,int alpha){ saved++; layers++; }
        void restore(){ saved--; }
    }
    static class View {
        static final int IMPORTANT_FOR_ACCESSIBILITY_NO=2;
        int invalidations;
        float alpha=1f;
        View parent;
        View(){}
        View(Object context){}
        Object getContext(){ return null; }
        View getParent(){ return parent; }
        int getWidth(){ return 540; }
        int getHeight(){ return 1140; }
        void setImportantForAccessibility(int value){}
        void setAlpha(float value){ alpha=value; }
        float getAlpha(){ return alpha; }
        void invalidate(){ invalidations++; }
        protected void onDraw(Canvas canvas){}
    }
    static class CGProfileAvatarEffectsLayout extends View {
        float getAvatarScale(){ return 1.08f; }
    }
    static class TelegramGifts extends View {
        boolean bubbles, visible=true;
        int draws;
        private View frontLayer;
        boolean canDrawGifts(){ return visible; }
        void stopOrbitInteraction(){}
        void syncEmojiObservers(){}
        void drawBubbles(Canvas canvas,boolean front){ if (front) draws++; }
""" + base_layer.replace("@NonNull ", "") + """
    }
    static class Carousel extends TelegramGifts {
        final java.util.List<Integer> drawOrder=new java.util.ArrayList<>();
        float scale;
        boolean canDrawBubbles(){ return visible; }
        void drawAvatarLight(Canvas canvas,float value){ scale=value; }
        void drawLayer(Canvas canvas,boolean front){ if (front) draws++; }
""" + custom_layer + custom_draw.replace("@NonNull ", "") + """
    }
    public static void main(String[] args){
        var canvas=new Canvas();
        var flat=new TelegramGifts();
        if (flat.getFrontLayer()!=null) throw new AssertionError("Flat gifts requested a layer");
        flat.bubbles=true;
        flat.setAlpha(0.5f);
        flat.getFrontLayer().onDraw(canvas);
        if (canvas.saved!=0 || canvas.layers!=1 || flat.draws!=1) throw new AssertionError("Telegram transparency");
        var host=new CGProfileAvatarEffectsLayout();
        var carousel=new Carousel();
        carousel.parent=host;
        var front=carousel.getFrontLayer();
        if (front!=carousel.getFrontLayer()) throw new AssertionError("Reallocated foreground");
        carousel.invalidate();
        if (carousel.invalidations!=1 || front.invalidations!=1 || host.invalidations!=0) throw new AssertionError("Invalidated header");
        front.onDraw(canvas);
        carousel.drawOrder.add(1);
        carousel.visible=false;
        front.onDraw(canvas);
        if (carousel.draws!=0 || carousel.scale!=0f) throw new AssertionError("Drew hidden or empty layer");
        carousel.visible=true;
        front.onDraw(canvas);
        if (carousel.draws!=1 || carousel.scale!=1.08f || canvas.layers!=1) throw new AssertionError("Lost foreground or music scale");
    }
}
"""

start = avatar_source.index("    private ViewTreeObserver headerDrawObserver;")
header_methods = avatar_source[start:avatar_source.index("    private void setupHeaderGlass()", start)]
start = avatar_source.index("    private void setProfileMediaActive(")
media_methods = avatar_source[start:avatar_source.index("    private void updateRustBannerPlayback()", start)]
SOURCES["ProfileHeaderLifecycleTest.java"] = """
public class ProfileHeaderLifecycleTest {
    static class ViewTreeObserver {
        interface OnPreDrawListener { boolean onPreDraw(); }
        final java.util.List<OnPreDrawListener> callbacks = new java.util.ArrayList<>();
        boolean alive = true;
        boolean isAlive(){ return alive; }
        void addOnPreDrawListener(OnPreDrawListener listener){ callbacks.add(listener); }
        void removeOnPreDrawListener(OnPreDrawListener listener){
            if (!alive || !callbacks.remove(listener)) throw new AssertionError("Wrong observer");
        }
        void draw(){ for (var callback: callbacks) if (!callback.onPreDraw()) throw new AssertionError("Draw cancelled"); }
    }
    static class View {
        boolean shown=true, attached, paused;
        ViewTreeObserver window = new ViewTreeObserver();
        boolean isShown(){ return shown; }
        boolean isAttachedToWindow(){ return attached; }
        ViewTreeObserver getViewTreeObserver(){ return window; }
        void setRenderingPaused(boolean value){ paused=value; }
        void setPaused(boolean value){ paused=value; }
    }
    boolean isPaused=true, isFinished, rustBannerActive, playing;
    View contentView=new View(), fragmentView=contentView, giftsView=new View(), rustBannerParticles=new View();
    int checks, layouts, colors, heights, views;
    void checkListViewScroll(){ checks++; }
    void needLayout(boolean force){ if (force) layouts++; }
    void updateHeaderBlurHeight(){ heights++; }
    void updateHeaderBlurViews(){ views++; }
    void updateHeaderButtonsColors(){ colors++; }
    void updateRustBannerPlayback(){ playing=rustBannerActive; }
""" + header_methods + media_methods + """
    void exercise(ViewTreeObserver window){
        contentView.window=window;
        observeHeaderDraws(contentView);
        contentView.attached=true;
        observeHeaderDraws(contentView);
        if (!window.callbacks.isEmpty()) throw new AssertionError("Preloaded tab retained a listener");
        isPaused=false;
        observeHeaderDraws(contentView);
        observeHeaderDraws(contentView);
        if (window.callbacks.size()!=1) throw new AssertionError("Duplicate header observer");
        fixLayout(); fixLayout();
        contentView.shown=false;
        window.draw();
        if (heights+checks+layouts+colors+views!=0) throw new AssertionError("Hidden profile did work");
        contentView.shown=true;
        window.draw(); window.draw();
        if (heights!=2 || colors!=2 || views!=2 || checks!=1 || layouts!=1) throw new AssertionError("Lost or repeated layout");
        setProfileMediaActive(false);
        if (!giftsView.paused || !rustBannerParticles.paused || playing) throw new AssertionError("Hidden media still running");
        isPaused=true;
        observeHeaderDraws(null);
        observeHeaderDraws(contentView);
        if (!window.callbacks.isEmpty()) throw new AssertionError("Cancelled swipe leaked listener");
        isPaused=false;
        observeHeaderDraws(contentView);
        setProfileMediaActive(true);
        if (giftsView.paused || rustBannerParticles.paused || !playing) throw new AssertionError("Media remained paused");
        var replacement=contentView.window=new ViewTreeObserver();
        observeHeaderDraws(contentView);
        if (!window.callbacks.isEmpty() || replacement.callbacks.size()!=1) throw new AssertionError("Window changed");
        replacement.alive=false;
        observeHeaderDraws(null);
        replacement.draw();
        isFinished=true;
        contentView.window=window;
        observeHeaderDraws(contentView);
        if (!window.callbacks.isEmpty() || colors!=2) throw new AssertionError("Finished profile still updates");
    }
    public static void main(String[] args){
        var window=new ViewTreeObserver();
        for (int i=0;i<100;i++) new ProfileHeaderLifecycleTest().exercise(window);
    }
}
"""

with tempfile.TemporaryDirectory(prefix="rustgram-profile-surface-", dir=os.getenv("TMPDIR")) as folder:
    tmp = Path(folder)
    sources = [str(movie_class), str(photo_class), str(gift_dir / "CGProfileMusicBeat.java")]
    for name, text in SOURCES.items():
        path = tmp / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        sources.append(str(path))
    subprocess.run(["javac", "--release", "17", "-d", str(tmp / "classes"), *sources], check=True)
    subprocess.run(["java", "-cp", str(tmp / "classes"), "ProfileBannerSurfaceTest"], check=True)
    subprocess.run(["java", "-cp", str(tmp / "classes"), "BannerMovieTest"], check=True)
    subprocess.run(["java", "-cp", str(tmp / "classes"), "SettingsBannerStatusTest"], check=True)
    subprocess.run(["java", "-cp", str(tmp / "classes"), "ProfileMusicStateTest"], check=True)
    subprocess.run(["java", "-cp", str(tmp / "classes"), "ProfileGiftLayerTest"], check=True)
    subprocess.run(["java", "-cp", str(tmp / "classes"), "ProfileHeaderLifecycleTest"], check=True)
    if "ProfileTransitionTextTest.java" in SOURCES:
        subprocess.run(["java", "-cp", str(tmp / "classes"), "ProfileTransitionTextTest"], check=True)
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
                   str(movie_class), str(photo_class), str(tmp / "me/s0nd3r/rustgram/presence/RustPresenceSync.java")]
        print("Android API subset compile:", " ".join(command), flush=True)
        subprocess.run(command, check=True)
        print("Production banner block compiles against real android.jar; full ProfileActivity/APK not compiled here.")
