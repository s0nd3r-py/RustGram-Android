#!/usr/bin/env python3
"""Execute production style policy and fade fallback with JVM Android fakes.

Requires JDK 17 plus a Kotlin compiler classpath and stdlib. The fade drawable,
base drawable, settings and sources compile unchanged; only Android/platform
dependencies are faked. This does not validate GPU output or Android linking.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

JAVA = Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--compiler-classpath", required=True)
parser.add_argument("--stdlib", required=True)
args = parser.parse_args()


def method(text, signature):
    start = text.index(signature)
    opening = text.index("{", start)
    depth, end = 1, opening + 1
    while depth:
        depth += (text[end] == "{") - (text[end] == "}")
        end += 1
    return text[start:end]


def source(path):
    return (JAVA / path).read_text()


engine = source("org/telegram/utils/glass/GlassEngine.java")
engine_policy = "\n".join(method(engine, signature) for signature in (
    "private static void checkGlassSettings()",
    "public static GlassSettings getCurrentGlassSettings()",
    "public static int getGlassSettingsGenerationId()",
))

SOURCES = {
    "org/telegram/utils/glass/GlassEngine.java": """
package org.telegram.utils.glass;
import org.telegram.messenger.LiteMode;
import me.s0nd3r.rustgram.design.InterfaceStyle;
public class GlassEngine {
    private static GlassSettings glassSettings;
    private static int glassSettingsGenerationId;
""" + engine_policy + "\n}",
    "me/s0nd3r/rustgram/design/InterfaceStyle.java": """
package me.s0nd3r.rustgram.design;
public class InterfaceStyle {
    public static int style=2;
    public static boolean isMaterial() { return style==3; }
    public static boolean isModern() { return style==1 || style==3; }
}
""",
    "org/telegram/messenger/LiteMode.java": """
package org.telegram.messenger;
public class LiteMode {
    public static final int FLAG_CHAT_BLUR=1, FLAG_LIQUID_GLASS=2;
    public static int flags=3;
    public static boolean isEnabled(int flag) { return (flags & flag)!=0; }
}
""",
    "android/os/Build.java": """
package android.os;
public class Build {
    public static class VERSION { public static int SDK_INT=33; }
    public static class VERSION_CODES { public static final int Q=29, S=31, TIRAMISU=33; }
}
""",
    "android/graphics/Rect.java": """
package android.graphics;
public class Rect {
    public int left,top,right,bottom;
    public int width() { return right-left; }
    public int height() { return bottom-top; }
    public boolean isEmpty() { return width()<=0 || height()<=0; }
    public void set(Rect r) { left=r.left; top=r.top; right=r.right; bottom=r.bottom; }
    public void set(int l,int t,int r,int b) { left=l; top=t; right=r; bottom=b; }
    public void setEmpty() { left=top=right=bottom=0; }
}
""",
    "android/graphics/RectF.java": """
package android.graphics;
public class RectF {
    public float left,top,right,bottom;
    public void set(Rect r) { left=r.left; top=r.top; right=r.right; bottom=r.bottom; }
    public void offset(float x,float y) { left+=x; right+=x; top+=y; bottom+=y; }
}
""",
    "android/graphics/Canvas.java": """
package android.graphics;
import java.util.*;
public class Canvas {
    public final List<RenderNode> drawn=new ArrayList<>();
    public int rects;
    public boolean hardware=true;
    public int save() { return 1; }
    public int saveLayer(float l,float t,float r,float b,Paint p) { return 1; }
    public void clipRect(Rect r) {}
    public void translate(float x,float y) {}
    public void scale(float x,float y) {}
    public boolean isHardwareAccelerated() { return hardware; }
    public void restore() {}
    public void restoreToCount(int n) {}
    public void drawColor(int c) {}
    public void drawRect(float l,float t,float r,float b,Paint p) { rects++; }
    public void drawRenderNode(RenderNode n) {
        if(!n.hasDisplayList()) throw new AssertionError("Missing display list");
        drawn.add(n);
    }
}
""",
    "android/graphics/RecordingCanvas.java": """
package android.graphics;
public class RecordingCanvas extends Canvas {}
""",
    "android/graphics/RenderNode.java": """
package android.graphics;
public class RenderNode {
    public final String name;
    public float alpha=1;
    public RecordingCanvas recording;
    private boolean recorded;
    public RenderNode(String n) {
        if(android.os.Build.VERSION.SDK_INT<29) throw new AssertionError("RenderNode before API29");
        name=n;
    }
    public void setAlpha(float a) { alpha=a; }
    public void setPosition(int l,int t,int r,int b) {}
    public void setPivotX(float x) {}
    public void setPivotY(float y) {}
    public void setScaleX(float x) {}
    public void setScaleY(float y) {}
    public void setTranslationX(float x) {}
    public void setTranslationY(float y) {}
    public RecordingCanvas beginRecording() { return recording=new RecordingCanvas(); }
    public void endRecording() { recorded=true; }
    public boolean hasDisplayList() { return recorded; }
    public void discardDisplayList() { recorded=false; }
    public void setRenderEffect(RenderEffect e) {}
}
""",
    "android/graphics/Shader.java": """
package android.graphics;
public class Shader {
    public enum TileMode { CLAMP }
    public void setLocalMatrix(Matrix m) {}
}
""",
    "android/graphics/LinearGradient.java": """
package android.graphics;
public class LinearGradient extends Shader {
    public LinearGradient(float x,float y,float xx,float yy,int[] c,float[] stops,TileMode mode) {}
}
""",
    "android/graphics/RuntimeShader.java": """
package android.graphics;
public class RuntimeShader extends Shader {
    public static int attempts, failure;
    public RuntimeShader(String agsl) {
        attempts++;
        if(android.os.Build.VERSION.SDK_INT<33) throw new AssertionError("RuntimeShader before API33");
        if(failure==1) throw new IllegalArgumentException("Injected AGSL compilation rejection");
        if(failure==2) throw new UnsatisfiedLinkError("Injected shader linkage failure");
    }
    public void setInputShader(String name,Shader shader) {}
    public void setFloatUniform(String name,float... values) {}
}
""",
    "android/graphics/RenderEffect.java": """
package android.graphics;
public class RenderEffect {
    public static RenderEffect createRuntimeShaderEffect(RuntimeShader shader,String name) {
        if(android.os.Build.VERSION.SDK_INT<33) throw new AssertionError("Shader effect before API33");
        return new RenderEffect();
    }
}
""",
    "android/graphics/Paint.java": """
package android.graphics;
public class Paint {
    public static final int ANTI_ALIAS_FLAG=1;
    private int alpha=255;
    public Paint() {}
    public Paint(int flags) {}
    public void setAlpha(int a) { alpha=a; }
    public int getAlpha() { return alpha; }
    public void setShader(Shader s) {}
    public void setXfermode(PorterDuffXfermode m) {}
    public void setBlendMode(BlendMode m) {}
    public void setColor(int c) {}
}
""",
    "android/graphics/Matrix.java": """
package android.graphics;
public class Matrix { public void setTranslate(float x,float y) {} }
""",
    "android/graphics/Color.java": """
package android.graphics;
public class Color {
    public static final int WHITE=-1;
    public static int red(int c) { return (c>>>16)&255; }
    public static int green(int c) { return (c>>>8)&255; }
    public static int blue(int c) { return c&255; }
}
""",
    "android/graphics/PorterDuff.java": """
package android.graphics;
public class PorterDuff { public enum Mode { DST_IN } }
""",
    "android/graphics/PorterDuffXfermode.java": """
package android.graphics;
public class PorterDuffXfermode { public PorterDuffXfermode(PorterDuff.Mode mode) {} }
""",
    "android/graphics/BlendMode.java": "package android.graphics; public enum BlendMode { DST_IN }",
    "android/graphics/PixelFormat.java": "package android.graphics; public class PixelFormat { public static final int TRANSLUCENT=-3; }",
    "android/graphics/ColorFilter.java": "package android.graphics; public class ColorFilter {}",
    "android/graphics/drawable/Drawable.java": """
package android.graphics.drawable;
import android.graphics.*;
public abstract class Drawable {
    private final Rect bounds=new Rect();
    public Rect getBounds() { return bounds; }
    public void setBounds(int l,int t,int r,int b) { bounds.set(l,t,r,b); onBoundsChange(bounds); }
    protected void onBoundsChange(Rect bounds) {}
    public void invalidateSelf() {}
    public abstract void draw(Canvas c);
    public abstract void setAlpha(int a);
    public abstract int getAlpha();
    public abstract void setColorFilter(ColorFilter f);
    public abstract int getOpacity();
}
""",
    "org/telegram/messenger/BuildConfig.java": "package org.telegram.messenger; public class BuildConfig { public static final boolean DEBUG_PRIVATE_VERSION=true; }",
    "org/telegram/messenger/FileLog.java": """
package org.telegram.messenger;
public class FileLog {
    public static int errors;
    public static void e(Throwable e) { errors++; }
}
""",
    "org/telegram/messenger/utils/GradientProtectionDrawable.java": """
package org.telegram.messenger.utils;
public class GradientProtectionDrawable {
    public static final Object DEFAULT_INTERPOLATOR=new Object();
    public static void fillColors(Object i,int c,int[] colors) { java.util.Arrays.fill(colors,c); }
}
""",
    "org/telegram/ui/ActionBar/Theme.java": """
package org.telegram.ui.ActionBar;
public class Theme {
    public static int multAlpha(int color,float a) { return (color&0xffffff) | (Math.round((color>>>24)*a)<<24); }
}
""",
}
for annotation in ("NonNull", "Nullable", "RequiresApi"):
    SOURCES[f"androidx/annotation/{annotation}.java"] = (
        f"package androidx.annotation; public @interface {annotation} {{ int value() default 0; }}")
SOURCES["org/intellij/lang/annotations/Language.java"] = (
    "package org.intellij.lang.annotations; public @interface Language { String value(); }")

# Compile the actual fade implementation and its shared production types.
for path in (
    "org/telegram/utils/glass/GlassSettings.java",
    "org/telegram/utils/glass/GlassDrawable.java",
    "org/telegram/utils/glass/fade/GlassFadeBlurredDrawable.java",
    "org/telegram/utils/glass/fade/GlassFadeDirection.java",
    "org/telegram/utils/glass/fade/GlassFadeRangeParams.java",
    "org/telegram/utils/glass/source/GlassSource.java",
    "org/telegram/utils/glass/source/GlassSourceColor.java",
    "org/telegram/utils/glass/source/GlassSourceEmpty.java",
):
    SOURCES[path] = source(path)

SOURCES["PolicyProbe.java"] = r'''
import android.graphics.*;
import android.os.Build;
import me.s0nd3r.rustgram.design.InterfaceStyle;
import org.telegram.messenger.*;
import org.telegram.utils.glass.*;
import org.telegram.utils.glass.fade.*;
import org.telegram.utils.glass.source.*;

public class PolicyProbe {
    static void policy() {
        GlassSettings previous=GlassEngine.getCurrentGlassSettings();
        int generation=GlassEngine.getGlassSettingsGenerationId();
        for(int style:new int[]{2,3,1,3,2}) for(int flags:new int[]{3,2,1,0,3}) {
            InterfaceStyle.style=style;
            LiteMode.flags=flags;
            // The generation query must observe changes even without an engine frame.
            int actualGeneration=GlassEngine.getGlassSettingsGenerationId();
            GlassSettings actual=GlassEngine.getCurrentGlassSettings();
            assert actual.isBlurEnabled==((flags&1)!=0) : "Style changed blur";
            assert actual.isLiquidGlassEnabled==(style!=1 && style!=3 && (flags&2)!=0) : "Liquid policy";
            assert LiteMode.flags==flags : "Persisted flags changed";
            assert actualGeneration==generation+(previous.equals(actual)?0:1) : "Stale generation";
            previous=actual; generation=actualGeneration;
        }
        System.out.println("PASS effective glass flags: all styles, blur/liquid combinations, live generation; saved flags retained");
    }

    static class Source implements GlassSource {
        int draws;
        public void draw(Canvas canvas,float l,float t,float r,float b) { draws++; }
    }

    static GlassFadeBlurredDrawable fade(Source source) {
        GlassFadeBlurredDrawable d=new GlassFadeBlurredDrawable(source);
        d.setInefficientRenderPathsAllowed(true);
        GlassSourceColor color=new GlassSourceColor(); color.setColor(0xff887766);
        d.setOverlayColorSource(color);
        d.setBounds(0,0,100,40);
        return d;
    }

    static void fadeCase(int sdk,int failure,int expectedNodes) {
        Build.VERSION.SDK_INT=sdk;
        RuntimeShader.failure=failure;
        int attempts=RuntimeShader.attempts;
        Source source=new Source();
        GlassFadeBlurredDrawable d=fade(source);
        assert RuntimeShader.attempts-attempts==(sdk>=33?1:0) : "Unchecked API33 shader construction";
        d.setAlpha(128);
        d.buildDisplayList();
        Canvas canvas=new Canvas(); canvas.hardware=sdk>=29;
        d.draw(canvas);
        assert source.draws==1 : "Fallback omitted content";
        assert canvas.drawn.size()==expectedNodes : "Unexpected renderer";
        for(RenderNode n:canvas.drawn) assert Math.abs(n.alpha-128/255f)<0.0001 : "Lost alpha";
        if(expectedNodes==2) {
            assert canvas.drawn.get(0).recording.rects>=1 : "No fade mask";
            assert canvas.drawn.get(1).recording.rects==1 : "No tint gradient";
        }
        // The same drawable still switches cleanly to overlay-only power saving.
        d.setGlassSettings(new GlassSettings(false,false));
        d.buildDisplayList();
        Canvas overlay=new Canvas(); overlay.hardware=sdk>=29;
        d.draw(overlay);
        assert source.draws==1 : "Blur-disabled renderer captured content";
        assert sdk>=29 ? overlay.drawn.size()==1 : overlay.rects==1;
        d.setGlassSettings(new GlassSettings(true,true));
        d.buildDisplayList();
        Canvas restored=new Canvas(); restored.hardware=sdk>=29;
        d.draw(restored);
        assert source.draws==2 : "Failed to restore content";
        assert restored.drawn.size()==expectedNodes;
    }

    public static void main(String[] args) {
        policy();
        InterfaceStyle.style=2; LiteMode.flags=3;
        fadeCase(28,0,0);
        fadeCase(31,0,2);
        fadeCase(32,0,2);
        assert RuntimeShader.attempts==0 : "Shader loaded on older API";
        // Empty source avoids the API33 renderer entirely.
        Build.VERSION.SDK_INT=33;
        new GlassFadeBlurredDrawable(GlassSourceEmpty.INSTANCE);
        assert RuntimeShader.attempts==0;
        fadeCase(33,1,2);
        fadeCase(35,2,2);
        assert FileLog.errors==1 : "Shader failures must log once";
        fadeCase(33,0,1);
        assert FileLog.errors==1;
        System.out.println("PASS actual fade constructor/draw: API28/31/32/33/35, AGSL and linkage failures, one log, content/mask/tint/alpha and blur-off restoration");
    }
}
'''

chats = source("uz/unnarsx/cherrygram/core/configs/CherrygramChatsConfig.kt")
chrome = chats[chats.index("    private var savedCenterChatTitle"):chats.index("    /** Chat shortcuts start */")]
chrome += chats[chats.index("    private var savedIosInputField"):chats.index("    var hideSendAsChannel")]
overlay = source("me/s0nd3r/rustgram/ui/RustInAppNotificationOverlay.kt")
permission = next(line.strip() for line in overlay.splitlines() if "factory.setLiquidGlassEffectAllowed(" in line)
restore_permission = method(overlay, "if (!InterfaceStyle.isModern())")
kotlin = r'''
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty
import me.s0nd3r.rustgram.design.InterfaceStyle

class Prefs {
    val values=mutableMapOf<String,Boolean>()
    var writes=0
    fun boolean(key:String, default:Boolean) = object:ReadWriteProperty<Any?,Boolean> {
        override fun getValue(thisRef:Any?,property:KProperty<*>) = values[key] ?: default
        override fun setValue(thisRef:Any?,property:KProperty<*>,value:Boolean) { values[key]=value; writes++ }
    }
}
object Chats {
    val sharedPreferences=Prefs()
''' + chrome + r'''
}
class Factory {
    var allowed=false
    fun setLiquidGlassEffectAllowed(value:Boolean) { allowed=value }
}
class Drawable {
    var allowed=false
    fun setLiquidGlassEffectAllowed() { allowed=true }
}
class LiveOverlay {
    val glassDrawable:Drawable?=Drawable()
    fun updateColors() {
''' + restore_permission + r'''
    }
}
fun liquidPermission():Boolean {
    val factory=Factory()
''' + permission + r'''
    return factory.allowed
}
fun main() {
    val live=LiveOverlay()
    for(style in listOf(3,2,3,1,2)) {
        InterfaceStyle.style=style
        live.updateColors()
        val effective=live.glassDrawable!!.allowed && org.telegram.utils.glass.GlassEngine.getCurrentGlassSettings().isLiquidGlassEnabled
        check(effective==(style!=1 && style!=3)) { "Live notification style transition failed for $style" }
    }
    fun flags()=listOf(Chats.centerChatTitle, Chats.unreadBadgeOnBackButton,
        Chats.unreadBadgeOnBackButton_iOS, Chats.iOSMessageInputField)
    for(style in listOf(2,3,1,2)) {
        InterfaceStyle.style=style
        check(flags()==List(4) { style==2 }) { "Incorrect default iOS chrome for $style" }
        check(liquidPermission()==(style!=1 && style!=3)) { "Modern style notification enabled liquid" }
    }
    check(Chats.sharedPreferences.writes==0)
    val keys=listOf("AP_CenterChatTitle_v2", "CP_UnreadBadgeOnBackButton",
        "CP_UnreadBadgeOnBackButton_iOS", "CP_iOSMessageInputField")
    for(bits in 0..15) {
        val saved=keys.mapIndexed { i,key -> key to (bits and (1 shl i)!=0) }.toMap()
        Chats.sharedPreferences.values.putAll(saved)
        for(style in listOf(2,3,1,3,2)) {
            InterfaceStyle.style=style
            check(flags()==keys.map { style==2 && saved.getValue(it) })
            check(Chats.sharedPreferences.values==saved)
            check(Chats.sharedPreferences.writes==0)
        }
    }
    InterfaceStyle.style=3
    Chats.centerChatTitle=true
    Chats.unreadBadgeOnBackButton=true
    Chats.unreadBadgeOnBackButton_iOS=true
    Chats.iOSMessageInputField=true
    check(flags()==List(4) { false })
    InterfaceStyle.style=2
    check(flags()==List(4) { true } && Chats.sharedPreferences.writes==4)
    println("PASS production Kotlin chrome getters and overlay permission: defaults, all 16 saved combinations, live notification style changes, AIOS restoration and setters; no switch-time preference writes")
}
'''

with tempfile.TemporaryDirectory(prefix="rustgram-material-glass-") as directory:
    tmp = Path(directory)
    for name, text in SOURCES.items():
        target = tmp / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text)
    (tmp / "ChromeProbe.kt").write_text(kotlin)
    commands = [
        ("production fade/policy javac", ["javac", "-encoding", "UTF-8", "-d", directory,
                                         *map(str, sorted(tmp.rglob("*.java")))]),
        ("glass/fade regression", ["java", "-ea", "-cp", directory, "PolicyProbe"]),
        ("production Kotlin getter/permission compile", ["java", "-cp", args.compiler_classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-nowarn",
            "-classpath", os.pathsep.join((directory, args.stdlib)), "-jvm-target", "17",
            "-d", directory, str(tmp / "ChromeProbe.kt")]),
        ("chrome/overlay regression", ["java", "-ea", "-cp", os.pathsep.join((directory, args.stdlib)), "ChromeProbeKt"]),
    ]
    for label, command in commands:
        result = subprocess.run(command)
        print(f"{label} exit={result.returncode}", flush=True)
        result.check_returncode()
