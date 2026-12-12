#!/usr/bin/env python3
"""Run production text frames and edit lifecycle against a deterministic host transport.

No Telegram requests are sent. Android drawing/IME and the real server are outside
this harness; the full APK build checks integration with the actual Telegram API.
"""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
FEATURES = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/features"
SOURCES = {
    "android/content/Context.java": """
package android.content;
public class Context {
 public static final int MODE_PRIVATE=0;
 public final SharedPreferences preferences=new SharedPreferences();
 public SharedPreferences getSharedPreferences(String name,int mode){return preferences;}
}
""",
    "android/content/SharedPreferences.java": """
package android.content;
import java.util.*;
public class SharedPreferences {
 public final Map<String,Object> data=new HashMap<>(); public boolean fail;
 public String getString(String k,String d){return (String)data.getOrDefault(k,d);}
 public long getLong(String k,long d){return ((Number)data.getOrDefault(k,d)).longValue();}
 public boolean contains(String k){return data.containsKey(k);}
 public Editor edit(){return new Editor();}
 public class Editor {
  final Map<String,Object> pending=new HashMap<>();
  public Editor putString(String k,String v){pending.put(k,v);return this;}
  public Editor putLong(String k,long v){pending.put(k,v);return this;}
  public Editor remove(String k){pending.put(k,null);return this;}
  public void apply(){commit();}
  public boolean commit(){if(fail)return false; pending.forEach((k,v)->{if(v==null)data.remove(k);else data.put(k,v);});return true;}
 }
}
""",
    "android/os/SystemClock.java": """
package android.os;
public class SystemClock { public static long now=100; public static long elapsedRealtime(){return now;} }
""",
    "org/json/JSONObject.java": """
package org.json;
import java.util.*;
public class JSONObject {
 static final Map<String,Map<String,Object>> saved=new HashMap<>(); final Map<String,Object> data;
 public JSONObject(){data=new HashMap<>();}
 public JSONObject(String s){data=new HashMap<>(saved.get(s));}
 public JSONObject put(String k,Object v){data.put(k,v);return this;}
 public String getString(String k){return (String)data.get(k);}
 public long getLong(String k){return ((Number)data.get(k)).longValue();}
 public int getInt(String k){return ((Number)data.get(k)).intValue();}
 public String toString(){String k="entry"+saved.size();saved.put(k,new HashMap<>(data));return k;}
}
""",
    "org/telegram/messenger/ApplicationLoader.java": """
package org.telegram.messenger;
public class ApplicationLoader { public static android.content.Context applicationContext=new android.content.Context(); public static boolean mainInterfacePaused; }
""",
    "org/telegram/messenger/AndroidUtilities.java": """
package org.telegram.messenger;
import java.util.*;
public class AndroidUtilities {
 public static final List<Runnable> queue=new ArrayList<>(); public static final List<Long> delays=new ArrayList<>();
 public static void runOnUIThread(Runnable r){r.run();}
 public static void runOnUIThread(Runnable r,long delay){queue.add(r);delays.add(delay);}
 public static void cancelRunOnUIThread(Runnable r){for(int i=queue.size()-1;i>=0;i--)if(queue.get(i)==r){queue.remove(i);delays.remove(i);}}
 public static void step(){Runnable r=queue.remove(0);delays.remove(0);r.run();}
}
""",
    "org/telegram/messenger/UserConfig.java": """
package org.telegram.messenger;
public class UserConfig {
 public static final int MAX_ACCOUNT_COUNT=2; static final UserConfig[] all={new UserConfig(1),new UserConfig(2)};
 public long userId; UserConfig(long id){userId=id;}
 public static UserConfig getInstance(int a){return all[a];}
 public long getClientUserId(){return userId;} public boolean isClientActivated(){return userId>0;}
}
""",
    "org/telegram/messenger/Utilities.java": """
package org.telegram.messenger;
public class Utilities {
 public static class Queue { public void postRunnable(Runnable r){r.run();} }
 public static Queue globalQueue=new Queue(),stageQueue=new Queue();
 public static Integer parseInt(CharSequence s){return Integer.parseInt(s.toString().replaceAll("[^0-9]",""));}
}
""",
    "org/telegram/messenger/MessagesController.java": """
package org.telegram.messenger;
import org.telegram.tgnet.TLRPC;
public class MessagesController {
 static final MessagesController instance=new MessagesController(); public static MessagesController getInstance(int a){return instance;}
 public Object getInputPeer(long peer){return peer;} public void processUpdates(TLRPC.Updates updates,boolean unused){}
}
""",
    "org/telegram/tgnet/TLRPC.java": """
package org.telegram.tgnet;
import java.util.*;
public class TLRPC {
 public static class Message { public int id,quick_reply_shortcut_id,ttl_period; public long dialog_id; public String message; public Object media; public ArrayList<Object> entities=new ArrayList<>(); }
 public static class TL_messageEmpty extends Message {}
 public static class TL_messageMediaEmpty {}
 public static class TL_messages_editMessage {public Object peer;public int id,flags;public String message;public boolean no_webpage;}
 public static class TL_messages_getMessages {public ArrayList<Integer> id=new ArrayList<>();}
 public static class messages_Messages {public ArrayList<Message> messages=new ArrayList<>();}
 public static class Updates {}
 public static class Error {public String text;public Error(String s){text=s;}}
}
""",
    "org/telegram/tgnet/ConnectionsManager.java": """
package org.telegram.tgnet;
import java.util.*;
public class ConnectionsManager {
 public interface Callback {void accept(Object response,TLRPC.Error error);}
 static final ConnectionsManager instance=new ConnectionsManager();public static ConnectionsManager getInstance(int a){return instance;}
 public static final List<Object> requests=new ArrayList<>(); public static final List<Callback> callbacks=new ArrayList<>();
 public int sendRequest(Object req,Callback callback){requests.add(req);callbacks.add(callback);return callbacks.size();}
 public void cancelRequest(int id,boolean notify){}
 public static void respond(String error){Callback c=callbacks.remove(0);c.accept(error==null?new TLRPC.Updates():null,error==null?null:new TLRPC.Error(error));}
 public static void current(TLRPC.Message message){TLRPC.messages_Messages result=new TLRPC.messages_Messages();if(message!=null)result.messages.add(message);callbacks.remove(0).accept(result,null);}
}
""",
    "me/s0nd3r/rustgram/features/RustChatEffectsConfig.java": """
package me.s0nd3r.rustgram.features;
public class RustChatEffectsConfig {public static int style=1; public static int sendStyle(){return style;}}
""",
    "me/s0nd3r/rustgram/features/RustTypingEffect.java": """
package me.s0nd3r.rustgram.features;
public class RustTypingEffect {public static boolean motion=true;public static boolean motionAllowed(android.content.Context context){return motion;}}
""",
    "me/s0nd3r/rustgram/features/ChatEffectsTest.java": """
package me.s0nd3r.rustgram.features;
import java.util.*;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
public class ChatEffectsTest {
 static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
 static TLRPC.Message message(String text){TLRPC.Message m=new TLRPC.Message();m.id=42;m.dialog_id=7;m.message=text;return m;}
  static android.content.SharedPreferences prefs(){return ApplicationLoader.applicationContext.preferences;}
  static void restart(){Map<String,Object> disk=new HashMap<>(prefs().data);RustSendTextEffect.cleanup(0);prefs().data.clear();prefs().data.putAll(disk);ConnectionsManager.callbacks.clear();AndroidUtilities.queue.clear();AndroidUtilities.delays.clear();}
  static void reset(){RustSendTextEffect.cleanup(0);RustSendTextEffect.cleanup(1);prefs().data.clear();prefs().fail=false;ConnectionsManager.requests.clear();ConnectionsManager.callbacks.clear();AndroidUtilities.queue.clear();AndroidUtilities.delays.clear();RustChatEffectsConfig.style=1;RustTypingEffect.motion=true;ApplicationLoader.mainInterfacePaused=false;UserConfig.getInstance(0).userId=1;}
 static String last(){return ((TLRPC.TL_messages_editMessage)ConnectionsManager.requests.get(ConnectionsManager.requests.size()-1)).message;}
 static void frames(){
  String[] samples={"", "a", "Привет 👨‍👩‍👧‍👦!", "áb", "👍🏽🇷🇺", "العربية", "one\\r\\ntwo", "x".repeat(512)};
  for(String text:samples)for(int s=1;s<=10;s++){
    for(int f=0;f<3;f++){String out=RustTextFrames.frame(text,s,f);check(out.startsWith(text),"Effect hides or scrambles message");check(out.length()<=text.length()+2,"Unbounded frame");for(int i=0;i<out.length();i++){char c=out.charAt(i);if(Character.isHighSurrogate(c))check(++i<out.length()&&Character.isLowSurrogate(out.charAt(i)),"Broken surrogate");else check(!Character.isLowSurrogate(c),"Orphan surrogate");}}
   check(RustTextFrames.frame(text,s,3).equals(text),"Final text changed");
  }
  check(RustTextFrames.glyphs("👨‍👩‍👧‍👦👍🏽🇷🇺á").size()==4,"Split emoji/combining cluster");
  check(RustTextFrames.glyphs("\\r\\n").size()==1,"Split CRLF");
 }
 public static void main(String[] args){
   frames();reset();String text="hello 👨‍👩‍👧‍👦";
   RustChatEffectsConfig.style=0;RustSendTextEffect.start(0,message(text),1);check(AndroidUtilities.queue.isEmpty()&&!prefs().contains("1"),"Disabled outgoing effect created a journal");RustChatEffectsConfig.style=1;
  RustSendTextEffect.start(0,message(text),1);check(prefs().contains("1"),"Missing durable recovery");
  for(int f=0;f<4;f++){check(AndroidUtilities.delays.get(0)==2000,"Edit pacing");AndroidUtilities.step();check(last().equals(RustTextFrames.frame(text,1,f)),"Wrong frame");ConnectionsManager.respond(null);}
  check(!prefs().contains("1")&&AndroidUtilities.queue.isEmpty(),"Sequence did not end");
  RustSendTextEffect.start(0,message(text),1);check(AndroidUtilities.queue.isEmpty(),"Cooldown ignored");
  reset();RustSendTextEffect.start(0,message(text),1);AndroidUtilities.step();ConnectionsManager.respond("FLOOD_WAIT_3600");
  check(AndroidUtilities.delays.get(0)>3599000,"Flood wait ignored");RustSendTextEffect.finish(0);check(AndroidUtilities.delays.get(0)>3599000,"Pause bypassed flood wait");
   reset();RustTypingEffect.motion=false;RustSendTextEffect.start(0,message(text),1);check(AndroidUtilities.queue.isEmpty()&&!prefs().contains("1"),"Started outgoing effect with system motion disabled");
   reset();RustSendTextEffect.start(0,message(text),1);AndroidUtilities.step();ConnectionsManager.respond(null);RustTypingEffect.motion=false;AndroidUtilities.step();check(last().equals(text),"Motion disabled mid-sequence did not restore original");ConnectionsManager.respond(null);
   reset();String waiting=new org.json.JSONObject().put("peer",7L).put("id",42).put("text",text).toString();prefs().data.put("1",waiting);prefs().data.put("wait_1",System.currentTimeMillis()+3600000L);
   RustSendTextEffect.recover(0);check(ConnectionsManager.requests.isEmpty()&&AndroidUtilities.delays.get(0)>3599000L,"Restart bypassed durable flood wait");
   RustSendTextEffect.finish(0);check(AndroidUtilities.queue.size()==1&&AndroidUtilities.delays.get(0)>3599000L,"Finish bypassed durable recovery wait");
    restart();RustSendTextEffect.recover(0);check(ConnectionsManager.requests.isEmpty()&&AndroidUtilities.delays.get(0)>3599000L,"Second process restart bypassed wait");
    prefs().data.put("wait_1",0L);restart();RustTypingEffect.motion=false;RustChatEffectsConfig.style=0;
    RustSendTextEffect.recover(0);ConnectionsManager.current(message(RustTextFrames.frame(text,1,0)));check(last().equals(text),"Waited recovery did not restore with effects disabled");ConnectionsManager.respond(null);
   reset();prefs().data.put("1",waiting);RustSendTextEffect.recover(0);ConnectionsManager.respond("FLOOD_WAIT_3600");check(prefs().contains("wait_1")&&AndroidUtilities.delays.get(0)>3599000L,"Recovery read lost FLOOD_WAIT");
  reset();RustSendTextEffect.start(0,message(text),1);AndroidUtilities.step();RustSendTextEffect.finish(0);check(ConnectionsManager.requests.size()==1,"Overlapping edits");ConnectionsManager.respond(null);AndroidUtilities.step();check(last().equals(text),"Pause failed to restore");ConnectionsManager.respond(null);
  reset();RustSendTextEffect.start(0,message(text),1);AndroidUtilities.step();check(text.equals(RustSendTextEffect.originalText(0,7,42)),"Editor lost original text");RustSendTextEffect.userEditing(0,7,42);ConnectionsManager.respond(null);check(AndroidUtilities.queue.isEmpty()&&!prefs().contains("1"),"Animation overwrote manual edit");
  reset();prefs().fail=true;RustSendTextEffect.start(0,message(text),1);check(AndroidUtilities.queue.isEmpty()&&ConnectionsManager.requests.isEmpty(),"Edited without journal");
  reset();TLRPC.Message formatted=message(text);formatted.entities.add(new Object());RustSendTextEffect.start(0,formatted,1);check(AndroidUtilities.queue.isEmpty(),"Formatted message animated");
  formatted=message(text);formatted.ttl_period=60;RustSendTextEffect.start(0,formatted,1);check(AndroidUtilities.queue.isEmpty(),"Disappearing message animated");
   for(int recovery=0;recovery<3;recovery++){
    boolean foreign=recovery==0;
   reset();String saved=new org.json.JSONObject().put("peer",7L).put("id",42).put("text",text).toString();prefs().data.put("1",saved);
   RustSendTextEffect.recover(0);check(ConnectionsManager.requests.get(0) instanceof TLRPC.TL_messages_getMessages,"Recovery omitted conflict check");
    ConnectionsManager.current(message(foreign?"user edited elsewhere":recovery==1?RustTextFrames.frame(text,9,1):RustTextFrames.legacyFrame(text,9,1)));
   if(foreign)check(ConnectionsManager.requests.size()==1&&!prefs().contains("1"),"Recovery overwrote foreign edit");
   else {check(last().equals(text),"Recovery failed final text");ConnectionsManager.respond(null);check(!prefs().contains("1"),"Recovery journal retained");}
  }
  reset();RustSendTextEffect.start(0,message(text),1);UserConfig.getInstance(0).userId=99;AndroidUtilities.step();check(ConnectionsManager.requests.isEmpty(),"Edited as another user");
  reset();RustSendTextEffect.start(0,message(text),1);RustSendTextEffect.start(1,message("second"),2);check(prefs().contains("1")&&prefs().contains("2"),"Accounts shared recovery");
   reset();System.out.println("Chat effects passed: 10 styles, Unicode clusters, pacing, journal failure, durable flood wait across restarts, system motion, pause, cancellation, recovery conflicts and account isolation");
 }
}
""",
}

with tempfile.TemporaryDirectory(prefix="rustgram-chat-effects-") as directory:
    root = Path(directory)
    files = []
    for name, source in SOURCES.items():
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source)
        files.append(str(path))
    files += [str(FEATURES / name) for name in ("RustTextFrames.java", "RustSendTextEffect.java")]
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(root), *files], check=True)
    subprocess.run(["java", "-cp", str(root), "me.s0nd3r.rustgram.features.ChatEffectsTest"], check=True)
