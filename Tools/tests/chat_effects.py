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
 public final Map<String,Object> data=new HashMap<>(),disk=new HashMap<>(); public boolean fail;
 public final List<Map<String,Object>> writes=new ArrayList<>();
 public void restart(){writes.clear();data.clear();data.putAll(disk);}
 public void flush(){while(!writes.isEmpty()){Map<String,Object> snapshot=writes.remove(0);if(!fail){disk.clear();disk.putAll(snapshot);}}}
 public String getString(String k,String d){return (String)data.getOrDefault(k,d);}
 public long getLong(String k,long d){return ((Number)data.getOrDefault(k,d)).longValue();}
 public boolean contains(String k){return data.containsKey(k);}
 public Editor edit(){return new Editor();}
 public class Editor {
  final Map<String,Object> pending=new HashMap<>();
  public Editor putString(String k,String v){pending.put(k,v);return this;}
  public Editor putLong(String k,long v){pending.put(k,v);return this;}
  public Editor remove(String k){pending.put(k,null);return this;}
  private void updateMemory(){
   pending.forEach((k,v)->{if(v==null)data.remove(k);else data.put(k,v);});
   writes.add(new HashMap<>(data));
  }
  public void apply(){updateMemory();}
  public boolean commit(){updateMemory();flush();return !fail;}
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
 public static void runOnUIThread(Runnable r){runOnUIThread(r,0);}
 public static void runOnUIThread(Runnable r,long delay){queue.add(r);delays.add(delay);}
 public static void cancelRunOnUIThread(Runnable r){for(int i=queue.size()-1;i>=0;i--)if(queue.get(i)==r){queue.remove(i);delays.remove(i);}}
 public static int getPeerLayerVersion(int layer){return layer;}
 public static void step(){Runnable r=queue.remove(0);delays.remove(0);r.run();}
 public static boolean ready(){for(int i=0;i<queue.size();i++)if(delays.get(i)==0){Runnable r=queue.remove(i);delays.remove(i);r.run();return true;}return false;}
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
  public static class Queue {
   public final java.util.List<Runnable> pending=new java.util.ArrayList<>();
   public void postRunnable(Runnable r){pending.add(r);}
   public void step(){pending.remove(0).run();}
   public void flush(){while(!pending.isEmpty())pending.remove(0).run();}
  }
 public static Queue globalQueue=new Queue(),stageQueue=new Queue();
 public static Integer parseInt(CharSequence s){return Integer.parseInt(s.toString().replaceAll("[^0-9]",""));}
 public static byte[] hexToBytes(String s){return new byte[0];}
}
""",
    "org/telegram/messenger/MessagesController.java": """
package org.telegram.messenger;
import org.telegram.tgnet.TLRPC;
public class MessagesController {
 static final MessagesController instance=new MessagesController(); public static MessagesController getInstance(int a){return instance;}
  public Object getInputPeer(long peer){return peer;} public void processUpdates(TLRPC.Updates updates,boolean unused){}
 public TLRPC.EncryptedChat getEncryptedChat(int id){return null;}
 public MessagesController getTopicsController(){return this;}public void processEditedMessage(Object m){}
}
""",
    "org/telegram/tgnet/TLRPC.java": """
package org.telegram.tgnet;
import java.util.*;
public class TLRPC {
  public static class Message { public int id,flags,quick_reply_shortcut_id,ttl_period,date,schedule_repeat_period,send_state,errorNewPriceStars,errorAllowedPriceStars,local_id,reqId; public long dialog_id; public String message,attachPath; public MessageMedia media; public ArrayList<MessageEntity> entities=new ArrayList<>();public HashMap<String,String> params;public boolean invert_media; }
  public static class TL_messageEmpty extends Message {}
  public static class MessageMedia {public int flags;public Photo photo,video_cover;public Document document;public WebPage webpage;public boolean spoiler,force_small_media,force_large_media;}
  public static class TL_messageMediaEmpty extends MessageMedia {}
  public static class TL_messageMediaWebPage extends MessageMedia {}
  public static class TL_messageMediaPhoto extends MessageMedia {}
  public static class TL_messageMediaDocument extends MessageMedia {}
  public static class TL_messageMediaPaidMedia extends MessageMedia {}
  public static class TL_messageMediaToDo extends MessageMedia {public Object todo;}
  public static class TL_messageMediaPoll extends MessageMedia {public TL_poll poll=new TL_poll();}
  public static class TL_poll {public ArrayList<TL_pollAnswer> answers=new ArrayList<>();}
  public static class TL_pollAnswer {public Object text,option;public MessageMedia media;}
  public static class TL_inputPollAnswer {public Object text,option;public InputMedia input_media;}
  public static class Photo {public int date;public long id,access_hash;public byte[] file_reference;public ArrayList<PhotoSize> sizes=new ArrayList<>();}
  public static class TL_photo extends Photo {}
  public static class Document {public long id,access_hash;public byte[] file_reference;public String mime_type;public ArrayList<Object> attributes=new ArrayList<>();public ArrayList<PhotoSize> thumbs=new ArrayList<>();}
  public static class TL_document extends Document {}
  public static class PhotoSize {public FileLocation location;}
  public static class TL_photoStrippedSize extends PhotoSize {}
  public static class FileLocation {}
  public static class WebPage {public String url;}
  public static class TL_webPageEmpty extends WebPage {}
  public static class InputMedia {public int flags;public String mime_type;public ArrayList<Object> attributes,stickers=new ArrayList<>();public boolean spoiler,nosound_video;public InputPhoto video_cover;}
  public static class TL_inputMediaEmpty extends InputMedia {}
  public static class TL_inputMediaWebPage extends InputMedia {public String url;public boolean force_small_media,force_large_media;}
  public static class TL_inputMediaUploadedPhoto extends InputMedia {}
  public static class TL_inputMediaUploadedDocument extends InputMedia {}
  public static class TL_inputMediaPhoto extends InputMedia {public InputPhoto id;}
  public static class TL_inputMediaDocument extends InputMedia {public TL_inputDocument id;}
  public static class TL_inputMediaDocumentExternal extends InputMedia {}
  public static class TL_inputMediaTodo extends InputMedia {public Object todo;}
  public static class InputPhoto {public long id,access_hash;public byte[] file_reference;}
  public static class TL_inputPhoto extends InputPhoto {}
  public static class InputDocument {public static Object TLdeserialize(Object d,int magic,boolean exception){return null;}}
  public static class TL_inputDocument extends InputDocument {public long id,access_hash;public byte[] file_reference;}
  public static class EncryptedChat {public int layer;}
  public static class MessageEntity {}
  public static class TL_inputUserEmpty {}
  public static class TL_messages_editMessage extends TLObject {public Object peer;public int id,flags,quick_reply_shortcut_id,schedule_date,schedule_repeat_period;public ArrayList<MessageEntity> entities;public InputMedia media;public String message;public boolean no_webpage,invert_media;}
  public static class TL_messages_getMessages extends TLObject {public ArrayList<Integer> id=new ArrayList<>();}
  public static class TL_messages_addPollAnswer extends TLObject {public TL_inputPollAnswer answer;public int msg_id;public Object peer;}
  public static class TL_messages_sendMedia extends TLObject {public InputMedia media;}
  public static class TL_messages_sendMessage extends TLObject {}
 public static class messages_Messages {public ArrayList<Message> messages=new ArrayList<>();}
  public static class Update {}
  public static class Updates {public ArrayList<Update> updates=new ArrayList<>();}
 public static class Error {public String text;public Error(String s){text=s;}}
}
""",
    "org/telegram/tgnet/TLObject.java": "package org.telegram.tgnet; public class TLObject {public static final int FLAG_18=1<<18;}",
    "org/telegram/tgnet/tl/TL_ephemeral.java": """
package org.telegram.tgnet.tl;
 public class TL_ephemeral {
  public static class TL_editMessage extends org.telegram.tgnet.TLRPC.TL_messages_editMessage {public Object receiver_id;public boolean welcome;}
  public static class TL_sendMessage extends org.telegram.tgnet.TLObject {public org.telegram.tgnet.TLRPC.InputMedia media;}
 }
""",
    "org/telegram/messenger/MessageObject.java": """
package org.telegram.messenger;
public class MessageObject {
 public final org.telegram.tgnet.TLRPC.Message messageOwner;
 public static final int TYPE_TEXT=0,TYPE_EMOJIS=19,TYPE_VIDEO=3,TYPE_VOICE=2,MESSAGE_SEND_STATE_EDITING=3,MESSAGE_SEND_STATE_SENT=0;
 public boolean cancelEditing,attachPathExists,scheduled,editingMessageSearchWebPage;
 public int type=TYPE_TEXT;public CharSequence editingMessage,caption;
 public java.util.ArrayList<org.telegram.tgnet.TLRPC.MessageEntity> editingMessageEntities,previousMessageEntities;
 public org.telegram.tgnet.TLRPC.MessageMedia previousMedia;public String previousMessage,previousAttachPath;
 public VideoEditedInfo videoEditedInfo;public org.telegram.tgnet.TLRPC.TL_document documentToPollAddOption;
 public MessageObject(org.telegram.tgnet.TLRPC.Message message){messageOwner=message;}
 public long getDialogId(){return messageOwner.dialog_id;}public int getId(){return messageOwner.id;}
 public boolean isEphemeral(){return false;}public static int ephemeralMessageIdUnpack(int id){return id;}
 public static boolean isVideoDocument(Object d){return false;}public boolean isGif(){return false;}
 public static org.telegram.tgnet.TLRPC.MessageMedia getMedia(org.telegram.tgnet.TLRPC.Message m){return m.media;}
 public static String getQuickReplyName(Object m){return "";}public static int getQuickReplyId(Object m){return 0;}
 public void generateCaption(){}public void setType(){type=TYPE_TEXT;}public void resetLayout(){}public void checkLayout(){}public void createMessageSendInfo(boolean b){}
}
""",
    "org/telegram/ui/ActionBar/BaseFragment.java": "package org.telegram.ui.ActionBar; public class BaseFragment {public Object getParentActivity(){return this;}}",
    "org/telegram/ui/Components/AlertsCreator.java": """
package org.telegram.ui.Components;
public class AlertsCreator {public static void processError(int a,org.telegram.tgnet.TLRPC.Error e,Object fragment,Object req){}}
""",
    "org/telegram/tgnet/ConnectionsManager.java": """
package org.telegram.tgnet;
import java.util.*;
public class ConnectionsManager {
 public static final int RequestFlagFailOnServerErrors=2,RequestFlagCanCompress=4,RequestFlagInvokeAfter=64,RequestFlagNeedQuickAck=128;
 public interface Callback {void accept(Object response,TLRPC.Error error);}
 final int account;ConnectionsManager(int a){account=a;}static final ConnectionsManager[] instances={new ConnectionsManager(0),new ConnectionsManager(1)};public static ConnectionsManager getInstance(int a){return instances[a];}
 public static final List<Object> requests=new ArrayList<>(); public static final List<Callback> callbacks=new ArrayList<>();
 public static final List<Integer> requestFlags=new ArrayList<>(),requestAccounts=new ArrayList<>();
 public int sendRequest(Object req,Callback callback,int flags){
  if(flags!=RequestFlagFailOnServerErrors)throw new AssertionError("Effect/recovery request lost its exact fail-on-server-errors flag");
  return record(req,callback,flags);
 }
 private int record(Object req,Callback callback,int flags){
  if((flags&RequestFlagFailOnServerErrors)==0||(flags&65536)!=0)throw new AssertionError("Transport would consume FLOOD_WAIT instead of delivering it to the durable journal");
  requests.add(req);requestFlags.add(flags);requestAccounts.add(account);callbacks.add(callback);return callbacks.size();
 }
 public int sendRequest(Object req,Callback callback,Runnable ack,int flags){
  if(flags!=(RequestFlagCanCompress|RequestFlagInvokeAfter|RequestFlagFailOnServerErrors))throw new AssertionError("Composer lost its exact request flags");
  return record(req,callback,flags);
 }
 public int getCurrentTime(){return 0;}
 public void cancelRequest(int id,boolean notify){}
 public static void respond(String error){respondAt(0,error);}
 public static void respondAt(int index,String error){Callback c=callbacks.remove(index);c.accept(error==null?new TLRPC.Updates():null,error==null?null:new TLRPC.Error(error));}
 public static void current(TLRPC.Message message){TLRPC.messages_Messages result=new TLRPC.messages_Messages();if(message!=null)result.messages.add(message);callbacks.remove(0).accept(result,null);}
}
""",
    "android/text/TextUtils.java": """
package android.text;
public class TextUtils {public static boolean isEmpty(CharSequence s){return s==null||s.length()==0;}public static boolean equals(CharSequence a,CharSequence b){return java.util.Objects.equals(a==null?null:a.toString(),b==null?null:b.toString());}}
""",
    "android/util/Base64.java": "package android.util;public class Base64 {public static final int DEFAULT=0;public static String encodeToString(byte[] b,int flags){return \"previous-message\";}}",
    "org/telegram/tgnet/SerializedData.java": """
package org.telegram.tgnet;
public class SerializedData {public SerializedData(boolean b){}public SerializedData(int length){}public SerializedData(byte[] b){}public int length(){return 0;}public byte[] toByteArray(){return new byte[0];}public void cleanup(){}public int readInt32(boolean b){return 0;}}
""",
    "org/telegram/tgnet/tl/TL_update.java": """
package org.telegram.tgnet.tl;
import org.telegram.tgnet.TLRPC;
public class TL_update {
 public static class TL_updateEditMessage extends TLRPC.Update {public TLRPC.Message message;}
 public static class TL_updateEditChannelMessage extends TLRPC.Update {public TLRPC.Message message;}
 public static class TL_updateNewScheduledMessage extends TLRPC.Update {public TLRPC.Message message;}
 public static class TL_updateQuickReplyMessage extends TLRPC.Update {public TLRPC.Message message;}
}
""",
    "org/telegram/messenger/VideoEditedInfo.java": "package org.telegram.messenger;public class VideoEditedInfo {public boolean muted,isSticker;public String getString(){return \"\";}}",
    "org/telegram/messenger/DialogObject.java": "package org.telegram.messenger;public class DialogObject {public static boolean isEncryptedDialog(long d){return false;}public static int getEncryptedChatId(long d){return 0;}}",
    "org/telegram/messenger/BuildVars.java": "package org.telegram.messenger;public class BuildVars {public static final boolean DEBUG_VERSION=false;}",
    "org/telegram/messenger/FileLog.java": "package org.telegram.messenger;public class FileLog {public static void e(Exception e){throw new AssertionError(e);}public static void d(String s){}}",
    "org/telegram/messenger/FileLoader.java": "package org.telegram.messenger;public class FileLoader {public static FileLoader getInstance(int a){return new FileLoader();}public java.io.File getPathToAttach(Object o,boolean b){return new java.io.File(\"unused\");}}",
    "org/telegram/messenger/ImageLoader.java": """
package org.telegram.messenger;
import org.telegram.tgnet.TLRPC;
public class ImageLoader {public static class PhotoSizeFromPhoto extends TLRPC.PhotoSize {public TLRPC.TL_photo photo;public TLRPC.InputPhoto inputPhoto;}public static void saveMessageThumbs(Object m){}}
""",
    "org/telegram/messenger/MediaDataController.java": "package org.telegram.messenger;public class MediaDataController {public java.util.ArrayList<org.telegram.tgnet.TLRPC.MessageEntity> getEntities(CharSequence[] text,boolean supports){return null;}}",
    "org/telegram/messenger/MessagesStorage.java": "package org.telegram.messenger;public class MessagesStorage {public void putMessages(Object messages,boolean a,boolean b,boolean c,int d,int e,int f){}}",
    "org/telegram/messenger/NotificationCenter.java": "package org.telegram.messenger;public class NotificationCenter {public static final int replaceMessagesObjects=1,messageReceivedByAck=2;public void postNotificationName(int id,Object... args){}}",
    "org/telegram/messenger/BotForumHelper.java": "package org.telegram.messenger;public class BotForumHelper {public static BotForumHelper getInstance(int a){return new BotForumHelper();}public boolean beforeSendingFinalRequest(Object r,Object m,Runnable retry){return true;}}",
    "org/telegram/messenger/utils/EphemeralMessagesHelper.java": """
package org.telegram.messenger.utils;
public class EphemeralMessagesHelper {public static EphemeralMessagesHelper getInstance(int a){return new EphemeralMessagesHelper();}public boolean beforeSendingFinalRequest(org.telegram.tgnet.TLObject r,Object m,java.util.function.Consumer<org.telegram.tgnet.TLObject> retry){return true;}}
""",
    "org/telegram/ui/Stars/StarsController.java": """
package org.telegram.ui.Stars;
public class StarsController {
 public static boolean defer;public static Runnable retry;
 public static StarsController getInstance(int a){return new StarsController();}
 public boolean beforeSendingFinalRequest(Object r,Object m,Runnable next){if(defer){retry=next;return false;}return true;}
}
""",
    "org/telegram/ui/Business/QuickRepliesController.java": "package org.telegram.ui.Business;public class QuickRepliesController {public static QuickRepliesController getInstance(int a){return new QuickRepliesController();}public void processUpdate(Object u,String n,int id){}}",
    "org/telegram/ui/Components/poll/PollAttachedMediaPack.java": "package org.telegram.ui.Components.poll;public class PollAttachedMediaPack {public static void setAttachPath(Object m,String path,int... index){}}",
    "org/telegram/messenger/FileRefController.java": """
package org.telegram.messenger;
import org.telegram.tgnet.TLObject;
public class FileRefController {
 public static Object[] retry;
 public static boolean isFileRefError(String e){return e!=null&&e.startsWith("FILE_REFERENCE_");}
 public static boolean isFileRefErrorCover(String e){return "FILE_REFERENCE_COVER".equals(e);}
 public void requestReference(Object parent,TLObject req,MessageObject msg,String path,SendMessagesHelper.DelayedMessage pm,boolean check,SendMessagesHelper.DelayedMessage dm,boolean scheduled){retry=new Object[]{req,msg,path,pm,check,dm,parent,scheduled};}
 public static void retry(SendMessagesHelper helper){Object[] r=retry;retry=null;helper.retryReference(r);}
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
  static void idle(){while(true){if(!Utilities.globalQueue.pending.isEmpty()){Utilities.globalQueue.pending.remove(0).run();continue;}if(!Utilities.stageQueue.pending.isEmpty()){Utilities.stageQueue.pending.remove(0).run();continue;}if(AndroidUtilities.ready())continue;if(!prefs().writes.isEmpty()){prefs().flush();continue;}break;}}
  static void start(String text){RustSendTextEffect.start(0,message(text),1);idle();}
  static void step(){AndroidUtilities.step();idle();}
  static void respond(String error){ConnectionsManager.respond(error);idle();}
  static void current(TLRPC.Message message){ConnectionsManager.current(message);idle();}
  static void complete(RustSendTextEffect.UserEdit edit,boolean accepted,String error){edit.complete(accepted,error);idle();}
  static void restart(){Map<String,Object> disk=new HashMap<>(prefs().disk);RustSendTextEffect.cleanup(0);Utilities.globalQueue.pending.clear();Utilities.stageQueue.pending.clear();prefs().disk.clear();prefs().disk.putAll(disk);prefs().restart();ConnectionsManager.callbacks.clear();AndroidUtilities.queue.clear();AndroidUtilities.delays.clear();}
  static void reset(){RustSendTextEffect.cleanup(0);RustSendTextEffect.cleanup(1);Utilities.globalQueue.pending.clear();Utilities.stageQueue.pending.clear();prefs().writes.clear();prefs().data.clear();prefs().disk.clear();prefs().fail=false;ConnectionsManager.requests.clear();ConnectionsManager.requestFlags.clear();ConnectionsManager.requestAccounts.clear();ConnectionsManager.callbacks.clear();AndroidUtilities.queue.clear();AndroidUtilities.delays.clear();RustChatEffectsConfig.style=1;RustTypingEffect.motion=true;ApplicationLoader.mainInterfacePaused=false;UserConfig.getInstance(0).userId=1;UserConfig.getInstance(1).userId=2;org.telegram.ui.Stars.StarsController.defer=false;org.telegram.ui.Stars.StarsController.retry=null;FileRefController.retry=null;}
  static String last(){return ((TLRPC.TL_messages_editMessage)ConnectionsManager.requests.get(ConnectionsManager.requests.size()-1)).message;}
  static void editHook(String text){
   reset();start(text);step();respond(null);
   SendMessagesHelper helper=new SendMessagesHelper();String manual="manual draft 👨‍👩‍👧‍👦";
   helper.editMessage(new MessageObject(message(text)),manual,false,new org.telegram.ui.ActionBar.BaseFragment(),null,0,0);
   check(last().equals(manual)&&prefs().contains("1")&&AndroidUtilities.queue.isEmpty(),"Production hook changed manual text, removed journal or resumed animation");
   respond("FLOOD_WAIT_3600");check(prefs().disk.containsKey("1")&&prefs().disk.containsKey("wait_1")&&AndroidUtilities.delays.get(0)>3599000L,"Production hook lost failed edit recovery/wait");
   prefs().edit().putLong("wait_1",0L).commit();restart();RustSendTextEffect.recover(0);current(message(RustTextFrames.frame(text,1,0)));check(last().equals(text),"Production failed edit did not recover suffix");respond(null);
   reset();start(text);
   helper.editMessage(new MessageObject(message(text)),manual,false,new org.telegram.ui.ActionBar.BaseFragment(),null,0,0);
   respond(null);RustSendTextEffect.recover(0);check(ConnectionsManager.requests.size()==1&&!prefs().contains("1")&&AndroidUtilities.queue.isEmpty(),"Production successful edit restored original");
   check(last().equals(manual),"Production success replaced explicit text");
   reset();start(text);
   helper.editMessage(new MessageObject(message(text)),manual,false,new org.telegram.ui.ActionBar.BaseFragment(),null,0,0);
   respond("MESSAGE_NOT_MODIFIED");RustSendTextEffect.recover(0);check(!prefs().contains("1")&&ConnectionsManager.requests.size()==1,"Accepted unchanged manual edit recovered old text");
  }
  static MessageObject composerEdit(SendMessagesHelper helper,String text){
   MessageObject obj=new MessageObject(message(text));obj.editingMessage="user's exact save 👨‍👩‍👧‍👦";
   helper.editMessage(obj,null,null,null,null,null,null,false,false,null);
   return obj;
  }
  static void composerHook(String text){
   SendMessagesHelper helper=new SendMessagesHelper();
   // This is the composer overload, starting while the effect is waiting on a flood.
   reset();start(text);step();respond("FLOOD_WAIT_3600");MessageObject obj=composerEdit(helper,text);
   String manual=obj.messageOwner.message;
   check(last().equals(manual)&&manual.equals("user's exact save 👨‍👩‍👧‍👦")&&AndroidUtilities.queue.isEmpty(),"Composer failed to stop flood-wait timer or changed manual text");
   check(ConnectionsManager.requestFlags.get(1)==(ConnectionsManager.RequestFlagCanCompress|ConnectionsManager.RequestFlagInvokeAfter|ConnectionsManager.RequestFlagFailOnServerErrors),"Composer changed existing send flags or omitted fail-on-server-errors");
   ConnectionsManager.respond(null);
   check(prefs().disk.containsKey("1")&&!AndroidUtilities.queue.isEmpty(),"Terminal response was incorrectly synchronous");
   RustSendTextEffect.finish(0);RustSendTextEffect.recover(0);idle();
   check(!prefs().disk.containsKey("1")&&!prefs().disk.containsKey("wait_1")&&AndroidUtilities.queue.isEmpty(),"Accepted composer edit left flood timer or journal");
   int acceptedRequests=ConnectionsManager.requests.size();restart();RustSendTextEffect.recover(0);idle();
   check(ConnectionsManager.requests.size()==acceptedRequests&&obj.messageOwner.message.equals(manual),"Accepted composer save recovered old text after restart");
   reset();start(text);obj=composerEdit(helper,text);respond("FLOOD_WAIT_3600");
   check(prefs().disk.containsKey("1")&&prefs().disk.containsKey("wait_1")&&AndroidUtilities.delays.get(0)>3599000L,"Failed composer save lost durable recovery/wait");
   restart();RustSendTextEffect.recover(0);check(ConnectionsManager.requests.size()==1&&AndroidUtilities.delays.get(0)>3599000L,"Failed composer save restart bypassed wait");
   prefs().edit().putLong("wait_1",0L).commit();restart();RustSendTextEffect.recover(0);current(message(RustTextFrames.frame(text,1,0)));
   check(last().equals(text),"Failed composer save did not restore owned suffix after checking server");respond(null);
   reset();start(text);composerEdit(helper,text);respond("NETWORK_ERROR");
   check(ConnectionsManager.requests.get(1) instanceof TLRPC.TL_messages_getMessages,"Failed composer save skipped checked recovery");
   current(message("saved on another device"));check(ConnectionsManager.requests.size()==2&&!prefs().disk.containsKey("1"),"Failed composer save overwrote foreign edit");
   // Keep one request/token through a deferred send gate and a file-reference retry.
   reset();start(text);org.telegram.ui.Stars.StarsController.defer=true;obj=composerEdit(helper,text);
   check(ConnectionsManager.requests.isEmpty()&&AndroidUtilities.queue.isEmpty()&&prefs().disk.containsKey("1"),"Send gate lost composer ownership");
   org.telegram.ui.Stars.StarsController.defer=false;org.telegram.ui.Stars.StarsController.retry.run();
   TLObject req=(TLObject)ConnectionsManager.requests.get(0);
   // Exercise the actual cover-removal retry on this already-owned request.
   ((TLRPC.TL_messages_editMessage)req).media=new TLRPC.TL_inputMediaUploadedDocument();
   ((TLRPC.TL_messages_editMessage)req).media.video_cover=new TLRPC.TL_inputPhoto();
   ConnectionsManager.respond("FILE_REFERENCE_COVER");idle();
   check(ConnectionsManager.requests.size()==2&&ConnectionsManager.requests.get(1)==req&&prefs().disk.containsKey("1")&&AndroidUtilities.queue.isEmpty(),"Retry retired or replaced composer token");
   check(((TLRPC.TL_messages_editMessage)req).media.video_cover==null,"Production cover-removal retry was not exercised");
   respond(null);check(!prefs().disk.containsKey("1")&&AndroidUtilities.queue.isEmpty(),"Retried composer save did not retire journal");
   org.telegram.ui.Stars.StarsController.retry.run();check(ConnectionsManager.requests.size()==2,"Completed composer request was submitted again by a late retry");
   reset();start(text);obj=new MessageObject(message(text));obj.editingMessage="manual with retry";
   helper.editMessage(obj,null,null,null,null,null,null,false,false,new Object());respond("FILE_REFERENCE_EXPIRED");
   check(FileRefController.retry!=null&&prefs().disk.containsKey("1")&&AndroidUtilities.queue.isEmpty(),"File-ref refresh ended ownership before terminal response");
   FileRefController.retry(helper);respond("FLOOD_WAIT_3600");
   check(prefs().disk.containsKey("wait_1")&&AndroidUtilities.delays.get(0)>3599000L,"Retried composer failure lost wait/token");
   // A retry for a superseded edit must not submit stale text to the server.
   reset();start(text);obj=new MessageObject(message(text));obj.editingMessage="older save";
   helper.editMessage(obj,null,null,null,null,null,null,false,false,new Object());respond("FILE_REFERENCE_EXPIRED");
   Object[] olderReference=FileRefController.retry;
   MessageObject newer=composerEdit(helper,text);int beforeRetry=ConnectionsManager.requests.size();FileRefController.retry(helper);
   check(ConnectionsManager.requests.size()==beforeRetry,"Superseded composer request retried stale text");respond(null);
   check(!prefs().disk.containsKey("1")&&newer.messageOwner.message.equals("user's exact save 👨‍👩‍👧‍👦"),"Newest composer save lost ownership");
   helper.retryReference(olderReference);check(ConnectionsManager.requests.size()==beforeRetry,"Repeated superseded retry lost its ownership guard");
   // Queue an effect callback before the explicit save; it must be inert when UI runs.
   reset();start(text);step();ConnectionsManager.respond("FLOOD_WAIT_3600");obj=composerEdit(helper,text);
   ConnectionsManager.respond(null);idle();check(!prefs().disk.containsKey("1")&&AndroidUtilities.queue.isEmpty(),"Queued old flood response revived accepted composer animation");
   // Reverse terminal response order: newest succeeds before the older request fails.
   reset();start(text);composerEdit(helper,text);obj=composerEdit(helper,text);
   ConnectionsManager.respondAt(1,null);idle();ConnectionsManager.respond("FLOOD_WAIT_3600");idle();
   check(!prefs().disk.containsKey("1")&&AndroidUtilities.queue.isEmpty()&&ConnectionsManager.requests.size()==2,"Stale composer terminal failure restored old text");
   // Pending journal IO/UI may both trail a successful or failed composer save.
   for(boolean accepted:new boolean[]{true,false}){
    reset();RustSendTextEffect.start(0,message(text),1);obj=composerEdit(helper,text);ConnectionsManager.respond(accepted?null:"NETWORK_ERROR");
    check(prefs().disk.isEmpty(),"Journal IO ran inline in queue regression");
    AndroidUtilities.ready();Utilities.globalQueue.step();Utilities.globalQueue.step();
    // Run initial journal UI completion before edit completion, as Android's FIFO does.
    idle();
    if(accepted)check(!prefs().disk.containsKey("1")&&AndroidUtilities.queue.isEmpty(),"Queued commit resurrected accepted composer edit");
    else {check(ConnectionsManager.requests.get(1) instanceof TLRPC.TL_messages_getMessages,"Queued commit lost failed composer recovery");current(message(text));}
   }
   // Failed commit still updates memory. Its result, not contains(), must gate recovery.
   reset();prefs().fail=true;RustSendTextEffect.start(0,message(text),1);obj=composerEdit(helper,text);ConnectionsManager.respond("NETWORK_ERROR");
   AndroidUtilities.ready();Utilities.globalQueue.step();
   check(prefs().contains("1")&&!prefs().disk.containsKey("1"),"Preferences stub hid failed-commit memory/disk split");
   Utilities.globalQueue.step();idle();
   check(ConnectionsManager.requests.size()==1&&!prefs().contains("1"),"Failed composer save restored without a durable journal");
   prefs().fail=false;RustSendTextEffect.recover(0);idle();check(ConnectionsManager.requests.size()==1,"Failed commit memory became recoverable journal");
   // apply() can trail accepted-save handling on disk; recovery must still check the server.
   reset();start(text);obj=composerEdit(helper,text);ConnectionsManager.respond(null);
   AndroidUtilities.ready();Utilities.globalQueue.step();AndroidUtilities.ready();
   check(!prefs().contains("1")&&prefs().disk.containsKey("1")&&!prefs().writes.isEmpty(),"Preferences stub made apply() synchronous");
   restart();RustSendTextEffect.recover(0);current(message("user's exact save 👨‍👩‍👧‍👦"));
   check(ConnectionsManager.requests.size()==2&&!prefs().disk.containsKey("1"),"Restart before journal deletion overwrote accepted composer save");
   reset();start(text);RustSendTextEffect.start(1,message("second account"),2);idle();
   composerEdit(new SendMessagesHelper(1),"second account");
   check(ConnectionsManager.requestAccounts.get(0)==1,"Composer saved with the wrong Telegram account");respond(null);
   check(prefs().disk.containsKey("1")&&!prefs().disk.containsKey("2")&&AndroidUtilities.queue.size()==1,"Composer save retired another account's journal/timer");
   reset();start(text);obj=composerEdit(helper,text);UserConfig.getInstance(0).userId=99;respond(null);
   check(prefs().disk.containsKey("1")&&ConnectionsManager.requests.size()==1,"Composer callback crossed a user/account change");
  }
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
   start(text);check(prefs().disk.containsKey("1"),"Missing durable recovery");
   for(int f=0;f<4;f++){check(AndroidUtilities.delays.get(0)==2000,"Edit pacing");step();check(last().equals(RustTextFrames.frame(text,1,f)),"Wrong frame");respond(null);}
   check(!prefs().contains("1")&&AndroidUtilities.queue.isEmpty(),"Sequence did not end");
   RustSendTextEffect.start(0,message(text),1);check(AndroidUtilities.queue.isEmpty(),"Cooldown ignored");
   reset();start(text);step();respond("FLOOD_WAIT_3600");
   check(AndroidUtilities.delays.get(0)>3599000,"Flood wait ignored");RustSendTextEffect.finish(0);check(AndroidUtilities.delays.get(0)>3599000,"Pause bypassed flood wait");
    reset();RustTypingEffect.motion=false;RustSendTextEffect.start(0,message(text),1);check(AndroidUtilities.queue.isEmpty()&&!prefs().contains("1"),"Started outgoing effect with system motion disabled");
    reset();start(text);step();respond(null);RustTypingEffect.motion=false;step();check(last().equals(text),"Motion disabled mid-sequence did not restore original");respond(null);
    reset();String waiting=new org.json.JSONObject().put("peer",7L).put("id",42).put("text",text).toString();prefs().edit().putString("1",waiting).putLong("wait_1",System.currentTimeMillis()+3600000L).commit();
   RustSendTextEffect.recover(0);check(ConnectionsManager.requests.isEmpty()&&AndroidUtilities.delays.get(0)>3599000L,"Restart bypassed durable flood wait");
   RustSendTextEffect.finish(0);check(AndroidUtilities.queue.size()==1&&AndroidUtilities.delays.get(0)>3599000L,"Finish bypassed durable recovery wait");
    restart();RustSendTextEffect.recover(0);check(ConnectionsManager.requests.isEmpty()&&AndroidUtilities.delays.get(0)>3599000L,"Second process restart bypassed wait");
     prefs().edit().putLong("wait_1",0L).commit();restart();RustTypingEffect.motion=false;RustChatEffectsConfig.style=0;
     RustSendTextEffect.recover(0);current(message(RustTextFrames.frame(text,1,0)));check(last().equals(text),"Waited recovery did not restore with effects disabled");respond(null);
    reset();prefs().edit().putString("1",waiting).commit();RustSendTextEffect.recover(0);respond("FLOOD_WAIT_3600");check(prefs().disk.containsKey("wait_1")&&AndroidUtilities.delays.get(0)>3599000L,"Recovery read lost FLOOD_WAIT");
   reset();start(text);step();RustSendTextEffect.finish(0);check(ConnectionsManager.requests.size()==1,"Overlapping edits");respond(null);check(last().equals(text),"Pause failed to restore");respond(null);
    reset();start(text);step();check(text.equals(RustSendTextEffect.originalText(0,7,42)),"Editor lost original text");
    RustSendTextEffect.UserEdit edit=RustSendTextEffect.userEditing(0,7,42);respond(null);
   check(AndroidUtilities.queue.isEmpty()&&prefs().contains("1"),"Pending manual edit lost journal or resumed animation");
   RustSendTextEffect.recover(0);RustSendTextEffect.finish(0);check(ConnectionsManager.requests.size()==1&&AndroidUtilities.queue.isEmpty(),"Recovery raced pending manual edit");
     complete(edit,true,null);RustSendTextEffect.recover(0);check(!prefs().contains("1")&&ConnectionsManager.requests.size()==1,"Accepted explicit edit recovered old text");
     reset();start(text);step();edit=RustSendTextEffect.userEditing(0,7,42);complete(edit,true,null);respond(null);
    RustSendTextEffect.recover(0);check(!prefs().contains("1")&&AndroidUtilities.queue.isEmpty()&&ConnectionsManager.requests.size()==1,"Late animation response resurrected accepted explicit edit");
    reset();start(text);step();edit=RustSendTextEffect.userEditing(0,7,42);
    complete(edit,false,"FLOOD_WAIT_3600");check(prefs().disk.containsKey("1")&&prefs().disk.containsKey("wait_1")&&AndroidUtilities.delays.get(0)>3599000L,"Failed explicit edit discarded journal/wait");
    respond(null);check(AndroidUtilities.queue.size()==1,"Late animation callback resumed failed manual edit");
   restart();RustSendTextEffect.recover(0);check(ConnectionsManager.requests.size()==1&&AndroidUtilities.delays.get(0)>3599000L,"Restart bypassed failed explicit edit wait");
    prefs().edit().putLong("wait_1",0L).commit();restart();RustSendTextEffect.recover(0);current(message(RustTextFrames.frame(text,1,0)));
    check(last().equals(text),"Failed explicit edit did not restore suffix after checked recovery");respond(null);check(!prefs().contains("1"),"Failed edit recovery leaked journal");
    reset();start(text);edit=RustSendTextEffect.userEditing(0,7,42);complete(edit,false,"NETWORK_ERROR");
   check(ConnectionsManager.requests.get(0) instanceof TLRPC.TL_messages_getMessages,"Failed explicit edit skipped conflict check");
    current(message("user's accepted edit on another client"));check(ConnectionsManager.requests.size()==1&&!prefs().contains("1"),"Failed edit recovery overwrote foreign text");
    reset();start(text);edit=RustSendTextEffect.userEditing(0,7,42);
    RustSendTextEffect.UserEdit newerEdit=RustSendTextEffect.userEditing(0,7,42);complete(edit,false,"FLOOD_WAIT_3600");
     check(!prefs().contains("wait_1")&&AndroidUtilities.queue.isEmpty(),"Stale explicit edit callback took ownership");complete(newerEdit,true,null);check(!prefs().contains("1"),"Newest accepted edit did not retire journal");
     reset();RustSendTextEffect.start(0,message(text),1);edit=RustSendTextEffect.userEditing(0,7,42);complete(edit,true,null);
     check(!prefs().contains("1")&&AndroidUtilities.queue.isEmpty(),"Late journal commit resurrected accepted edit recovery");
     reset();RustSendTextEffect.start(0,message(text),1);edit=RustSendTextEffect.userEditing(0,7,42);complete(edit,false,"NETWORK_ERROR");
     check(prefs().disk.containsKey("1")&&ConnectionsManager.requests.get(0) instanceof TLRPC.TL_messages_getMessages,"Pending journal commit lost failed edit recovery");
     current(message(RustTextFrames.frame(text,1,0)));check(last().equals(text),"Committed failed edit did not restore");respond(null);
     reset();prefs().fail=true;RustSendTextEffect.start(0,message(text),1);edit=RustSendTextEffect.userEditing(0,7,42);complete(edit,false,"NETWORK_ERROR");
     check(ConnectionsManager.requests.isEmpty()&&!prefs().contains("1"),"Failed explicit edit restored without committed journal");prefs().fail=false;
    reset();start(text);edit=RustSendTextEffect.userEditing(0,7,42);UserConfig.getInstance(0).userId=99;complete(edit,true,null);check(prefs().contains("1"),"Explicit edit callback changed another user's journal");
   reset();prefs().fail=true;start(text);check(AndroidUtilities.queue.isEmpty()&&ConnectionsManager.requests.isEmpty()&&!prefs().contains("1")&&prefs().disk.isEmpty(),"Edited without journal or retained failed commit in memory");
   reset();TLRPC.Message formatted=message(text);formatted.entities.add(new TLRPC.MessageEntity());RustSendTextEffect.start(0,formatted,1);check(AndroidUtilities.queue.isEmpty(),"Formatted message animated");
  formatted=message(text);formatted.ttl_period=60;RustSendTextEffect.start(0,formatted,1);check(AndroidUtilities.queue.isEmpty(),"Disappearing message animated");
   for(int recovery=0;recovery<3;recovery++){
    boolean foreign=recovery==0;
    reset();String saved=new org.json.JSONObject().put("peer",7L).put("id",42).put("text",text).toString();prefs().edit().putString("1",saved).commit();
   RustSendTextEffect.recover(0);check(ConnectionsManager.requests.get(0) instanceof TLRPC.TL_messages_getMessages,"Recovery omitted conflict check");
     current(message(foreign?"user edited elsewhere":recovery==1?RustTextFrames.frame(text,9,1):RustTextFrames.legacyFrame(text,9,1)));
   if(foreign)check(ConnectionsManager.requests.size()==1&&!prefs().contains("1"),"Recovery overwrote foreign edit");
    else {check(last().equals(text),"Recovery failed final text");respond(null);check(!prefs().contains("1"),"Recovery journal retained");}
  }
   reset();start(text);UserConfig.getInstance(0).userId=99;step();check(ConnectionsManager.requests.isEmpty(),"Edited as another user");
    reset();start(text);RustSendTextEffect.start(1,message("second"),2);idle();check(prefs().disk.containsKey("1")&&prefs().disk.containsKey("2"),"Accounts shared recovery");
   check(RustSendTextEffect.userEditing(0,8,42)==null&&RustSendTextEffect.userEditing(0,7,43)==null,"Unrelated explicit edit took ownership");
    edit=RustSendTextEffect.userEditing(0,7,42);complete(edit,true,null);check(!prefs().contains("1")&&prefs().contains("2")&&AndroidUtilities.queue.size()==1,"Accepted edit retired another account's effect");
    editHook(text);composerHook(text);reset();System.out.println("Chat effects passed: 10 styles, Unicode clusters, pacing, memory/disk journal failure, flagged transport, durable flood wait across restarts, actual composer overload/retries/terminal ownership, queued UI callbacks, system motion, pause, cancellation, recovery conflicts and account isolation");
 }
}
""",
}

# Compile the entire actual composer edit overload, the String overload, and the
# production edit transport (including retry gates, callback and request flags).
# Only unrelated poll/new-send branches are omitted from the transport extraction.
helper = (ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/SendMessagesHelper.java").read_text()
composer_start = helper.index("    public void editMessage(MessageObject messageObject, TLRPC.TL_photo")
string_start = helper.index("    public int editMessage(MessageObject messageObject, String message,", composer_start)
string_end = helper.index("    public int editRichMessage(", string_start)
transport_start = helper.index("    protected void performSendMessageRequest(final TLObject req,")
poll_start = helper.index("        if (req instanceof TLRPC.TL_messages_addPollAnswer)", transport_start)
gates_start = helper.index("        if (!(req instanceof TLRPC.TL_messages_editMessage))", poll_start)
dice_start = helper.index("            if (error != null && req instanceof TLRPC.TL_messages_sendMedia &&", gates_start)
edit_start = helper.index("            } else if (req instanceof TLRPC.TL_messages_editMessage) {", dice_start)
edit_end = helper.index("            } else {\n                AndroidUtilities.runOnUIThread(() -> {\n\n                    boolean currentSchedule", edit_start)
tail_start = helper.index("        }, () -> {\n            final int msg_id = newMsgObj.id;", edit_end)
transport_end = helper.index("    private boolean removeCoverFromRequest(", tail_start)
cover_end = helper.index("    private void updateMediaPaths(", transport_end)
transport = (helper[transport_start:poll_start] + helper[gates_start:dice_start]
             + "            if (req instanceof TLRPC.TL_messages_editMessage) {"
             + helper[edit_start + len("            } else if (req instanceof TLRPC.TL_messages_editMessage) {"):edit_end]
             + "            }\n" + helper[tail_start:transport_end])
revert_start = helper.index("    private void revertEditingMessageObject(")
revert_end = helper.index("    public void cancelSendingMessage(MessageObject object)", revert_start)
wrapper_start = helper.index("    private void performSendMessageRequest(final TLObject req,")
wrapper_end = helper.index("    private DelayedMessage findMaxDelayedMessageForMessageId(", wrapper_start)
ownership_field = next(line for line in helper.splitlines() if "rustEffectEdits = " in line)
composer = (ROOT / "TMessagesProj/src/main/java/org/telegram/ui/Components/ChatActivityEnterView.java").read_text()
assert ".editMessage(editingMessageObject, null, null, null, null, null, null, false, editingMessageObject.hasMediaSpoilers(), null)" in composer, "Composer save callpath changed; update integration harness"
SOURCES["org/telegram/messenger/SendMessagesHelper.java"] = """
package org.telegram.messenger;
import java.util.*;
import android.text.TextUtils;
import android.util.Base64;
import org.telegram.tgnet.*;
import org.telegram.tgnet.tl.TL_ephemeral;
import org.telegram.tgnet.tl.TL_update;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Business.QuickRepliesController;
import org.telegram.ui.Stars.StarsController;
import org.telegram.messenger.utils.EphemeralMessagesHelper;
import org.telegram.ui.Components.poll.PollAttachedMediaPack;
public class SendMessagesHelper {
 final int currentAccount;
 public SendMessagesHelper(){this(0);}public SendMessagesHelper(int account){currentAccount=account;}
 public static class DelayedMessage {
  public int type;public boolean performMediaUpload,performCoverUpload,scheduled;
  public String originalPath,httpLocation;public MessageObject obj;public Object parentObject,locationParent;public TLRPC.PhotoSize photoSize,coverPhotoSize;public TLRPC.InputMedia inputUploadMedia;public VideoEditedInfo videoEditedInfo;public TLObject sendRequest;
  public ArrayList<Object> requests;
  public DelayedMessage(long peer){}public void markAsError(){}public void sendDelayedRequests(){}
  public void addDelayedRequest(Object... args){}
 }
 ConnectionsManager getConnectionsManager(){return ConnectionsManager.getInstance(currentAccount);}
 MessagesController getMessagesController(){return MessagesController.getInstance(currentAccount);}
 MessagesStorage getMessagesStorage(){return new MessagesStorage();}MediaDataController getMediaDataController(){return new MediaDataController();}
 NotificationCenter getNotificationCenter(){return new NotificationCenter();}FileRefController getFileRefController(){return new FileRefController();}
 void writePreviousMessageData(TLRPC.Message m,SerializedData d){}void processSentMessage(int id){}void putToSendingMessages(TLRPC.Message m,boolean s){}void removeFromSendingMessages(int id,boolean s){}
 void updateMediaPaths(Object... args){}void performSendDelayedMessage(DelayedMessage d){}
 DelayedMessage findMaxDelayedMessageForMessageId(int id,long peer){return null;}
 public void retryReference(Object[] r){performSendMessageRequest((TLObject)r[0],(MessageObject)r[1],(String)r[2],(DelayedMessage)r[3],(Boolean)r[4],(DelayedMessage)r[5],null,null,(Boolean)r[7]);}
""" + ownership_field + "\n" + helper[composer_start:string_end] + helper[revert_start:revert_end] + helper[wrapper_start:wrapper_end] + transport + helper[transport_end:cover_end] + "}\n"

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
