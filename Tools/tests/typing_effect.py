#!/usr/bin/env python3
"""Exercise production draw-only typing spans; does not emulate Canvas or an IME."""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SOURCES = {
    "android/content/Context.java": """
package android.content;
public class Context {
 public static final int MODE_PRIVATE=0; public Object getContentResolver(){return null;}
 public final SharedPreferences preferences=new SharedPreferences();
 public SharedPreferences getSharedPreferences(String name,int mode){return preferences;}
}
""",
    "android/content/SharedPreferences.java": """
package android.content;
public class SharedPreferences {
 final java.util.Map<String,Object> values=new java.util.HashMap<>();
 public int getInt(String key,int fallback){return (Integer)values.getOrDefault(key,fallback);}
 public long getLong(String key,long fallback){return (Long)values.getOrDefault(key,fallback);}
 public boolean getBoolean(String key,boolean fallback){return (Boolean)values.getOrDefault(key,fallback);}
 public Editor edit(){return new Editor();}
 public class Editor {
  public Editor putInt(String key,int value){values.put(key,value);return this;}
  public Editor putLong(String key,long value){values.put(key,value);return this;}
  public Editor putBoolean(String key,boolean value){values.put(key,value);return this;}
  public void apply(){}
 }
}
""",
    "org/telegram/messenger/ApplicationLoader.java": """
package org.telegram.messenger;
public class ApplicationLoader {public static android.content.Context applicationContext=new android.content.Context();}
""",
    "org/telegram/messenger/UserConfig.java": """
package org.telegram.messenger;
public class UserConfig {public static UserConfig getInstance(int a){return new UserConfig();}public long getClientUserId(){return 1;}}
""",
    "org/telegram/tgnet/TLRPC.java": """
package org.telegram.tgnet;
public class TLRPC {public static class EmojiStatus {}public static class TL_emojiStatus extends EmojiStatus {public long document_id;}}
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
 public static float scale=1f; public static float getFloat(Object resolver,String key,float fallback){return scale;}
} }
""",
    "android/animation/Animator.java": "package android.animation; public class Animator {}",
    "android/animation/AnimatorListenerAdapter.java": """
package android.animation;
public class AnimatorListenerAdapter {public void onAnimationEnd(Animator animation){} public void onAnimationCancel(Animator animation){}}
""",
    "android/animation/ValueAnimator.java": """
package android.animation;
public class ValueAnimator extends Animator {
 public static boolean enabled=true; public static ValueAnimator last;
 public static float scale=1;long duration,started;public boolean running;
 final java.util.List<AnimatorListenerAdapter> ends=new java.util.ArrayList<>();
 public interface Listener { void tick(ValueAnimator value); }
 Listener listener;
 public static boolean areAnimatorsEnabled(){return enabled;}
 public static ValueAnimator ofFloat(float... values){return last=new ValueAnimator();}
 public void setDuration(long duration){this.duration=duration;}
 public void addUpdateListener(Listener value){listener=value;}
 public void addListener(AnimatorListenerAdapter value){ends.add(value);}
 public void start(){started=android.os.SystemClock.now;running=true;listener.tick(this);}
 public void cancel(){if(!running)return;running=false;for(AnimatorListenerAdapter e:ends)e.onAnimationCancel(this);endCallback();}
 public void endCallback(){for(AnimatorListenerAdapter e:ends)e.onAnimationEnd(this);}
 public void step(){if(!running)return;listener.tick(this);if(running&&android.os.SystemClock.now-started>=duration*scale){running=false;endCallback();}}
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
  public Editable text=new Editable(); public boolean shown=true,focus=true,attached=true; public int selection=-1; public Runnable posted; public OnAttachStateChangeListener attach;
 public void addOnAttachStateChangeListener(OnAttachStateChangeListener listener){attach=listener;}
 public Editable getText(){return text;} public boolean isShown(){return shown;}
  public boolean isAttachedToWindow(){return attached;} public boolean hasFocus(){return focus;}
  public int getSelectionStart(){return selection<0?text.length():selection;} public int getSelectionEnd(){return getSelectionStart();}
  public boolean post(Runnable r){posted=r;return true;} public boolean removeCallbacks(Runnable r){if(posted==r)posted=null;return true;}
  public void flush(){Runnable r=posted;posted=null;if(r!=null)r.run();}
 public android.content.Context getContext(){return new android.content.Context();} public void invalidate(){}
}
""",
    "me/s0nd3r/rustgram/features/RustControlCenterConfig.java": """
package me.s0nd3r.rustgram.features;
public class RustControlCenterConfig {public static boolean vanilla;public static boolean isVanillaMode(){return vanilla;}}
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
   check(RustChatEffectsConfig.typingStyle()==0&&RustChatEffectsConfig.sendStyle()==0&&!RustChatEffectsConfig.localPremium(),"Effects are not off by default");
   RustChatEffectsConfig.setTypingStyle(2);RustChatEffectsConfig.setSendStyle(3);RustChatEffectsConfig.setLocalPremium(true);
   RustControlCenterConfig.vanilla=true;check(RustChatEffectsConfig.typingStyle()==0&&RustChatEffectsConfig.sendStyle()==0&&!RustChatEffectsConfig.localPremium(),"Vanilla mode enables effects");
   RustControlCenterConfig.vanilla=false;check(RustChatEffectsConfig.typingStyle()==2&&RustChatEffectsConfig.sendStyle()==3&&RustChatEffectsConfig.localPremium(),"Vanilla mode destroyed saved choices");
   for(int style=1;style<=3;style++){
   RustChatEffectsConfig.setTypingStyle(style);SystemClock.now=0;
   EditText host=new EditText();RustTypingEffect effect=new RustTypingEffect(host);
    host.text.text="a";effect.inserted(0,0,1);check(host.text.spans.isEmpty(),"Modified text during IME callback");host.flush();
   check(host.text.spans.size()==1,"Missing insertion span");
   CharacterStyle first=(CharacterStyle)host.text.spans.keySet().iterator().next();
   check(first instanceof android.text.style.UpdateAppearance,"Span cannot invalidate native text cache");
   int initial=alpha(first);check(initial>0&&initial<255,"Invisible or unanimated insertion");
    SystemClock.now=60;host.text.text="ab";effect.inserted(1,0,1);host.flush();
   check(host.text.spans.size()==2,"Rapid input cancelled previous character");
   check(alpha(first)>initial,"Previous character restarted");
   int previous=alpha(first);
   int duration=style==2?240:style==3?280:180;
   for(int t=61;t<=duration;t++){SystemClock.now=t;int next=alpha(first);check(next>=previous,"Non-monotonic fade");previous=next;}
   int updates=host.text.updates;ValueAnimator.last.step();check(host.text.updates>updates,"Hardware text cache not refreshed");check(host.text.spans.size()==1,"Premature cleanup of later character");
   SystemClock.now=400;ValueAnimator.last.step();check(host.text.spans.isEmpty(),"Spans leaked after completion");
   int[] draws={0};effect.draw(new android.graphics.Canvas(),()->draws[0]++);check(draws[0]==1,"Editor drawn repeatedly");
    host.text.text="abc";host.text.composing=true;effect.inserted(2,0,1);host.flush();
    check(host.text.spans.size()==1&&host.text.composing&&host.text.text.equals("abc"),"Composing append changed IME/text or did not animate");effect.stop();
    effect.beforeChanged(host.text,0,3,4);host.text.text="abcd";effect.inserted(0,3,4);host.flush();
    check(host.text.spans.size()==1,"Composing word append not animated");
    Object append=host.text.spans.keySet().iterator().next();check(host.text.getSpanStart(append)==3&&host.text.getSpanEnd(append)==4,"Replayed composing word");effect.stop();
    effect.beforeChanged(host.text,0,4,5);host.text.text="about";effect.inserted(0,4,5);host.flush();check(host.text.spans.isEmpty(),"Autocorrection with more characters replayed");host.text.composing=false;
   effect.inserted(0,3,3);check(host.text.spans.isEmpty(),"Autocorrect replayed");
    host.text.text="á";effect.inserted(1,0,1);host.flush();check(host.text.spans.isEmpty(),"Combining cluster split");
    host.text.text="ab";effect.inserted(0,0,1);host.flush();check(host.text.spans.isEmpty(),"Middle edit animated");
    host.text.text="a";effect.inserted(0,0,1);host.flush();host.attach.onViewDetachedFromWindow(host);check(host.text.spans.isEmpty(),"Detach leaked spans");
    effect.inserted(0,0,1);host.attach.onViewDetachedFromWindow(host);host.flush();check(host.text.spans.isEmpty(),"Queued insertion survived detach");
    effect.inserted(0,0,1);host.selection=0;host.flush();check(host.text.spans.isEmpty()&&host.selection==0,"Deferred effect changed selection");host.selection=-1;
    effect.inserted(0,0,1);host.text=new android.text.Editable();host.text.text="z";host.flush();check(host.text.spans.isEmpty(),"Deferred insertion targeted another Editable");
    ValueAnimator.enabled=false;effect.inserted(0,0,1);host.flush();check(host.text.spans.isEmpty(),"System motion ignored");ValueAnimator.enabled=true;
    android.os.Build.VERSION.SDK_INT=25;android.provider.Settings.Global.scale=0;effect.inserted(0,0,1);host.flush();check(host.text.spans.isEmpty(),"Legacy system scale ignored");android.os.Build.VERSION.SDK_INT=35;android.provider.Settings.Global.scale=1;
     RustChatEffectsConfig.setTypingStyle(0);effect.inserted(0,0,1);host.flush();check(host.text.spans.isEmpty(),"Disabled animation ran");
   }
   RustChatEffectsConfig.setTypingStyle(1);EditText ime=new EditText();RustTypingEffect effect=new RustTypingEffect(ime);
   ime.text.text="word";effect.inserted(0,0,4);
   Object composing=new Object(),formatting=new Object();ime.text.setSpan(composing,0,4,0);ime.text.setSpan(formatting,1,3,0);ime.text.composing=true;
   ime.flush();check(ime.text.spans.size()==3,"IME-installed composing span prevented appended glyph reveal");effect.stop();
   check(ime.text.spans.size()==2&&ime.text.getSpanStart(composing)==0&&ime.text.getSpanEnd(composing)==4
       &&ime.text.getSpanStart(formatting)==1&&ime.text.getSpanEnd(formatting)==3&&ime.text.text.equals("word")&&ime.text.composing,
        "Effect changed composing/formatting spans or exact text");
   for(int style=1;style<=3;style++){
    RustChatEffectsConfig.setTypingStyle(style);ValueAnimator.scale=.5f;SystemClock.now=0;
    EditText scaled=new EditText();RustTypingEffect scaledEffect=new RustTypingEffect(scaled);
    scaled.text.text="a";scaledEffect.inserted(0,0,1);scaled.flush();ValueAnimator old=ValueAnimator.last;
    CharacterStyle fading=(CharacterStyle)scaled.text.spans.keySet().iterator().next();SystemClock.now=150;
    check(alpha(fading)<255,"Regression did not exercise unfinished wall-clock fade");old.step();
    check(scaled.text.spans.isEmpty()&&!old.running,"Natural scaled end left partial opacity span");
    scaled.text.text="ab";scaledEffect.inserted(1,0,1);scaled.flush();ValueAnimator current=ValueAnimator.last;
    old.endCallback();check(scaled.text.spans.size()==1&&current.running,"Old animation end cleared new reveal");
    scaled.text.text="abc";scaledEffect.inserted(2,0,1);scaled.flush();ValueAnimator replacement=ValueAnimator.last;
    check(scaled.text.spans.size()==2&&!current.running&&replacement.running,"Restart cancellation cleared rapid input");
    current.endCallback();check(scaled.text.spans.size()==2,"Cancelled callback cleared replacement animator");
    scaledEffect.stop();replacement.endCallback();check(scaled.text.spans.isEmpty()&&!replacement.running,"Stop/end reentrancy leaked spans or animator");
   }
   ValueAnimator.scale=1;
   System.out.println("Typing spans passed: defaults, Vanilla mode, monotonic fades, rapid input, deferred cleanup, composition appends, autocorrect, clusters, selection, single draw and disabled motion");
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
    files.append(str(ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/RustChatEffectsConfig.java"))
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(root), *files], check=True)
    subprocess.run(["java", "-cp", str(root), "me.s0nd3r.rustgram.features.TypingEffectTest"], check=True)
