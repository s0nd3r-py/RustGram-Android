#!/usr/bin/env python3
"""Exercise production draw-only typing spans; does not emulate Canvas or an IME."""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SOURCES = {
    "android/content/Context.java": """
package android.content;
public class Context { public Object getContentResolver(){return null;} }
""",
    "android/os/Build.java": """
package android.os;
public class Build { public static class VERSION { public static int SDK_INT=35; } }
""",
    "android/os/SystemClock.java": """
package android.os;
public class SystemClock { public static long now; public static long uptimeMillis(){return now;} }
""",
    "android/provider/Settings.java": """
package android.provider;
public class Settings { public static class Global {
 public static String ANIMATOR_DURATION_SCALE="animator_duration_scale";
 public static float getFloat(Object resolver,String key,float fallback){return fallback;}
} }
""",
    "android/animation/ValueAnimator.java": """
package android.animation;
public class ValueAnimator {
 public static boolean enabled=true; public static ValueAnimator last;
 public interface Listener { void tick(ValueAnimator value); }
 Listener listener;
 public static boolean areAnimatorsEnabled(){return enabled;}
 public static ValueAnimator ofFloat(float... values){return last=new ValueAnimator();}
 public void setDuration(long duration){}
 public void addUpdateListener(Listener value){listener=value;}
 public void start(){listener.tick(this);} public void cancel(){}
 public void step(){listener.tick(this);}
}
""",
    "android/graphics/Canvas.java": "package android.graphics; public class Canvas {}",
    "android/text/NoCopySpan.java": "package android.text; public interface NoCopySpan {}",
    "android/text/style/UpdateAppearance.java": "package android.text.style; public interface UpdateAppearance {}",
    "android/text/Spanned.java": "package android.text; public interface Spanned { int SPAN_EXCLUSIVE_EXCLUSIVE=33; }",
    "android/text/Editable.java": """
package android.text;
import java.util.*;
public class Editable implements CharSequence {
 public String text=""; public boolean composing; public final Map<Object,Integer> spans=new LinkedHashMap<>(),ends=new LinkedHashMap<>(); public int updates;
 public int length(){return text.length();} public char charAt(int i){return text.charAt(i);}
 public CharSequence subSequence(int a,int b){return text.substring(a,b);}
 public void setSpan(Object span,int a,int b,int flags){spans.put(span,a);ends.put(span,b);updates++;}
 public void removeSpan(Object span){spans.remove(span);ends.remove(span);}
 public int getSpanStart(Object span){return spans.getOrDefault(span,-1);}
 public int getSpanEnd(Object span){return ends.getOrDefault(span,-1);}
}
""",
    "android/text/TextPaint.java": """
package android.text;
public class TextPaint { int alpha=255; public int getAlpha(){return alpha;} public void setAlpha(int value){alpha=value;} }
""",
    "android/text/style/CharacterStyle.java": """
package android.text.style;
public abstract class CharacterStyle { public abstract void updateDrawState(android.text.TextPaint paint); }
""",
    "android/view/inputmethod/BaseInputConnection.java": """
package android.view.inputmethod;
public class BaseInputConnection { public static int getComposingSpanStart(android.text.Editable text){return text.composing?0:-1;} }
""",
    "android/view/View.java": """
package android.view;
public class View { public interface OnAttachStateChangeListener {
 void onViewAttachedToWindow(View view); void onViewDetachedFromWindow(View view);
} }
""",
    "android/widget/EditText.java": """
package android.widget;
import android.text.Editable;
public class EditText extends android.view.View {
 public Editable text=new Editable(); public boolean shown=true,focus=true; public OnAttachStateChangeListener attach;
 public void addOnAttachStateChangeListener(OnAttachStateChangeListener listener){attach=listener;}
 public Editable getText(){return text;} public boolean isShown(){return shown;}
 public boolean isAttachedToWindow(){return true;} public boolean hasFocus(){return focus;}
 public int getSelectionStart(){return text.length();} public int getSelectionEnd(){return text.length();}
 public android.content.Context getContext(){return new android.content.Context();} public void invalidate(){}
}
""",
    "me/s0nd3r/rustgram/features/RustChatEffectsConfig.java": """
package me.s0nd3r.rustgram.features;
public class RustChatEffectsConfig { public static int style=1; public static int typingStyle(){return style;} }
""",
    "me/s0nd3r/rustgram/features/TypingEffectTest.java": """
package me.s0nd3r.rustgram.features;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.widget.EditText;
public class TypingEffectTest {
 static void check(boolean value,String why){if(!value)throw new AssertionError(why);}
 static int alpha(CharacterStyle span){TextPaint paint=new TextPaint();span.updateDrawState(paint);return paint.getAlpha();}
 public static void main(String[] args){
  for(int style=1;style<=3;style++){
   RustChatEffectsConfig.style=style;SystemClock.now=0;
   EditText host=new EditText();RustTypingEffect effect=new RustTypingEffect(host);
   host.text.text="a";effect.inserted(0,0,1);
   check(host.text.spans.size()==1,"Missing insertion span");
   CharacterStyle first=(CharacterStyle)host.text.spans.keySet().iterator().next();
   check(first instanceof android.text.style.UpdateAppearance,"Span cannot invalidate native text cache");
   int initial=alpha(first);check(initial>0&&initial<255,"Invisible or unanimated insertion");
   SystemClock.now=60;host.text.text="ab";effect.inserted(1,0,1);
   check(host.text.spans.size()==2,"Rapid input cancelled previous character");
   check(alpha(first)>initial,"Previous character restarted");
   int previous=alpha(first);
   int duration=style==2?240:style==3?280:180;
   for(int t=61;t<=duration;t++){SystemClock.now=t;int next=alpha(first);check(next>=previous,"Non-monotonic fade");previous=next;}
   int updates=host.text.updates;ValueAnimator.last.step();check(host.text.updates>updates,"Hardware text cache not refreshed");check(host.text.spans.size()==1,"Premature cleanup of later character");
   SystemClock.now=400;ValueAnimator.last.step();check(host.text.spans.isEmpty(),"Spans leaked after completion");
   int[] draws={0};effect.draw(new android.graphics.Canvas(),()->draws[0]++);check(draws[0]==1,"Editor drawn repeatedly");
   host.text.text="abc";host.text.composing=true;effect.inserted(2,0,1);check(host.text.spans.isEmpty(),"Composition animated");host.text.composing=false;
   effect.inserted(0,3,3);check(host.text.spans.isEmpty(),"Autocorrect replayed");
   host.text.text="á";effect.inserted(1,0,1);check(host.text.spans.isEmpty(),"Combining cluster split");
   host.text.text="ab";effect.inserted(0,0,1);check(host.text.spans.isEmpty(),"Middle edit animated");
   host.text.text="a";effect.inserted(0,0,1);host.attach.onViewDetachedFromWindow(host);check(host.text.spans.isEmpty(),"Detach leaked spans");
   ValueAnimator.enabled=false;effect.inserted(0,0,1);check(host.text.spans.isEmpty(),"System motion ignored");ValueAnimator.enabled=true;
   RustChatEffectsConfig.style=0;effect.inserted(0,0,1);check(host.text.spans.isEmpty(),"Disabled animation ran");
  }
  System.out.println("Typing spans passed: monotonic fades, rapid input, cleanup, composition, autocorrect, clusters, single draw and disabled motion");
 }
}
""",
}

with tempfile.TemporaryDirectory(prefix="rustgram-typing-") as directory:
    root = Path(directory)
    files = []
    for name, source in SOURCES.items():
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source)
        files.append(str(path))
    files.append(str(ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/RustTypingEffect.java"))
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(root), *files], check=True)
    subprocess.run(["java", "-cp", str(root), "me.s0nd3r.rustgram.features.TypingEffectTest"], check=True)
