#!/usr/bin/env python3
"""CI-only lifecycle tests using production Java send and callback methods.

No native transport or Android service runs here. Native cancellation delivery is
covered separately by the Rust manager tests; this checks the Java handoff races.
"""
from pathlib import Path
import subprocess
import tempfile
import re


ROOT = Path(__file__).resolve().parents[2]
source = (ROOT / "TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java").read_text()
start = source.index("    public int sendRequestSync(")
end = source.index("    public void cancelRequest(int token, boolean notifyServer) {", start)
registry = source[start:end]
cancel = source[source.index("    public void cancelRequest(int token, boolean notifyServer) {"):source.index("    public void cancelRequestsForGuid(")]
login = source[source.index("    public void setUserId(long id) {"):source.index("    public void checkConnection() {")]
inbound = source[source.index("    public static void onUnparsedMessageReceived("):source.index("    public static void onUpdate(")]
session_created = source[source.index("    public static void onSessionCreated("):source.index("    public static void onConnectionStateChanged(")]
constants = []
for name in ("RequestFlagWithoutLogin", "RequestFlagListenAfterCancel", "RequestFlagDownloadByteBudget",
             "ConnectionTypeGeneric", "ConnectionTypeDownload", "DownloadConnectionsCount"):
    match = re.search(r"(?m)^\s*public\s+(?:final\s+static|static\s+final)\s+int\s+" + name + r"\s*=.*?;", source)
    if match is None:
        raise AssertionError(f"production constant missing: {name}")
    constants.append(match.group(0))
loader_source = (ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/FileLoadOperation.java").read_text()
clear_operation = loader_source[loader_source.index("    private void discardBackloggedDownloads("):loader_source.index("    private void cleanup()")]
clear_operation += loader_source[loader_source.index("    private void clearOperation("):loader_source.index("    private void requestReference(")]

# Service-boundary fake: runStorageTask always runs under the supplied token,
# including stale/zero tokens. Acceptance is checked separately by the cache sink.
# Kotlin dispatcher/storage behavior has its own identity suite.
dispatcher_fixture = r'''
package me.s0nd3r.rustgram.core;
import java.util.*;
public final class RustEventDispatcher {
 private static final Map<Integer,Long> current=new HashMap<>();
 private static final ThreadLocal<Map<Integer,Long>> work=new ThreadLocal<>();
 public static void reset(){current.clear();work.remove();}
 public static void setGeneration(int account,long generation){current.put(account,generation);}
 public static long captureStorageGeneration(int account){
  Map<Integer,Long> context=work.get();
  return context!=null && context.containsKey(account)?context.get(account):current.getOrDefault(account,0L);
 }
 public static void runStorageTask(int account,long generation,Runnable task){
  Map<Integer,Long> previous=work.get(),context=previous==null?new HashMap<>():new HashMap<>(previous);
  context.put(account,generation);work.set(context);
  try{task.run();}finally{if(previous==null)work.remove();else work.set(previous);}
 }
 public static boolean acceptsCacheWrite(int account,long token){return token!=0 && token==current.getOrDefault(account,0L);}
}
'''

fixture = r'''
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import me.s0nd3r.rustgram.core.RustEventDispatcher;
public class CallbackTest {
 static final class PluginHost {
  static boolean fail;
  static void request(int account, Object request, boolean complete, int errorCode) {
      if (fail) throw new IllegalStateException("observer failed");
  }
 }
 interface RequestDelegateInternal {
  void run(long response,int errorCode,String errorText,int networkType,long timestamp,long requestMsgId,int dcId);
 }
 interface QuickAckDelegate {void run();}
  interface WriteToSocketDelegate {void run();}
  interface RequestDelegate {void run(TLObject response,TLRPC.TL_error error);}
  interface RequestDelegateTimestamp {void run(TLObject response,TLRPC.TL_error error,long timestamp);}
  static class TLObject {
   int networkType,serialized,decoded,frees; boolean disableFree,serializeThrows,decodeThrows;
   TLObject answer; Runnable parseHook,serializeHook;
   int getObjectSize(){return 4;}
   void serializeToStream(NativeByteBuffer b){serialized++;if(serializeHook!=null)serializeHook.run();if(serializeThrows)throw new IllegalStateException("serialize");}
   TLObject deserializeResponse(NativeByteBuffer b,int magic,boolean strict){decoded++;if(parseHook!=null)parseHook.run();if(decodeThrows)throw new IllegalStateException("decode");return answer;}
   void freeResources(){if(!disableFree)frees++;}
  }
  static class TLRPC {
   static class TL_error extends TLObject {int code;String text;}
   static class Updates extends TLObject {
    static Updates next;static Runnable decodeHook;static int decoded;
    static Updates TLdeserialize(NativeByteBuffer buffer,int constructor,boolean strict){
     check(buffer.borrowed && buffer.reused,"inbound decode must borrow the JNI buffer");
     decoded++;if(decodeHook!=null)decodeHook.run();return next;
    }
   }
   static class TL_upload_getFile extends TLObject {int limit;}
   static class TL_upload_getWebFile extends TLObject {int limit;}
   static class TL_upload_getCdnFile extends TLObject {int limit;}
   static class TL_upload_file extends TLObject {}
   static class TL_upload_webFile extends TLObject {}
   static class TL_upload_cdnFile extends TLObject {}
  }
  static class NativeByteBuffer {
   static int allocations,releases,detaches,borrowedReleases;static Runnable wrapHook;long address;boolean reused,borrowed;
   NativeByteBuffer(int size){address=++allocations;}
   static class Borrowed extends NativeByteBuffer implements AutoCloseable {
    Borrowed(long address){super(0);allocations--;this.address=address;borrowed=true;reused=true;}
    public void close(){address=0;}
   }
   static Borrowed borrow(long address){if(wrapHook!=null)wrapHook.run();return new Borrowed(address);}
   void setDataSourceType(int type){} int limit(){return 4;}int readInt32(boolean strict){return 0;}
   long detach(){long result=address;if(result!=0){address=0;detaches++;}return result;}
   void reuse(){if(address!=0){address=0;if(borrowed)borrowedReleases++;else releases++;}}
  }
  static class TLDataSourceType {static final int NETWORK=0;}
  static class StageQueue {
   final Deque<Runnable> pending=new ArrayDeque<>();boolean rejectNext,throwNext;
   boolean postRunnable(Runnable task){if(throwNext){throwNext=false;throw new RejectedExecutionException("fixture");}if(rejectNext){rejectNext=false;return false;}pending.addLast(task);return true;}
   void one(){Runnable task=pending.pollFirst();check(task!=null,"missing queued work");task.run();}
   void all(){while(!pending.isEmpty())one();}
  }
  static class Utilities {static final StageQueue stageQueue=new StageQueue();}
  static class BuildVars {static boolean LOGS_ENABLED=false,DEBUG_PRIVATE_VERSION=false;}
  static class FileLog {static void d(String s){}static void e(String s){}static void e(Exception e){}static void fatal(Exception e){}static void dumpResponseAndRequest(int a,TLObject q,TLObject r,TLRPC.TL_error e,long m,long s,int t){}static void dumpUnparsedMessage(TLRPC.Updates u,long messageId,int account){}}
  static class CherrygramDebugConfig {static final CherrygramDebugConfig INSTANCE=new CherrygramDebugConfig();boolean getShowRPCErrors(){return false;}}
  static class CherrygramCoreConfig {static boolean isStandaloneStableBuild(){return true;}static boolean isPlayStoreBuild(){return false;}}
  static class ErrorDatabaseHelper {static final ErrorDatabaseHelper INSTANCE=new ErrorDatabaseHelper();void showErrorToast(TLObject r,String s){}}
  static class VideoPlayer {static final List<Object> activePlayers=new ArrayList<>();}
  static class ApplicationLoader {static final Object applicationContext=new Object();}
  static class DefaultBandwidthMeter {
      static boolean fail;
      static int samples;
      static DefaultBandwidthMeter getSingletonInstance(Object o){return new DefaultBandwidthMeter();}
      void onTransfer(long size,long delta){samples++;if(fail)throw new IllegalStateException("meter failed");}
  }
  static class KeepAliveJob {static void finishJob(){}}
  static class UserConfig {boolean isClientActivated(){return true;}}
  static class AccountInstance {
   static final AccountInstance[] accounts={new AccountInstance(0),new AccountInstance(1)};
   final int account;final List<Long> updateTokens=new ArrayList<>(),differenceTokens=new ArrayList<>(),cacheWrites=new ArrayList<>();
   AccountInstance(int account){this.account=account;}
   static AccountInstance getInstance(int i){return accounts[i];}AccountInstance getMessagesController(){return this;}
   void processUpdates(TLRPC.Updates update,boolean fromQueue){
    long token=RustEventDispatcher.captureStorageGeneration(account);updateTokens.add(token);
    if(RustEventDispatcher.acceptsCacheWrite(account,token))cacheWrites.add(token);
   }
   void getDifference(){differenceTokens.add(RustEventDispatcher.captureStorageGeneration(account));}
  }
  static class AndroidUtilities {static void runOnUIThread(Runnable r){r.run();}}
  static class DownloadSpeedEstimator {static boolean isFast(){return true;}}
  static class ConnectionsManager {
   static final ConnectionsManager[] accounts={new ConnectionsManager(0),new ConnectionsManager(1)};
   static ConnectionsManager getInstance(int account){return accounts[account];}
   final int currentAccount;final AtomicInteger lastRequestToken=new AtomicInteger(1);int submissions,cancels,cleanups;
   ConnectionsManager(int account){currentAccount=account;}
   UserConfig getUserConfig(){return new UserConfig();}
   long native_getCurrentPingTime(int account){return 0;}
   boolean rejectSubmission;
   void native_sendRequest(int account,long pointer,int flags,int dc,int type,boolean immediate,int token,int size){
    check(pointer!=0,"detached pointer missing");submissions++;
    if(rejectSubmission)throw new IllegalStateException("native queue rejected request");
   }
   int notifiedCancels;
   void native_cancelRequest(int account,int token,boolean notify){cancels++;if(notify)notifiedCancels++;}
   void native_cleanUp(int account,boolean reset){cleanups++;}
   void native_setUserId(int account,long id){}
   void discardConnection(int dc,int type){}
   void seed(int token,RequestDelegateInternal response,QuickAckDelegate ack,WriteToSocketDelegate write){beginRequest(token,0);listen(token,response,ack,write);}
   __CONSTANTS__
  __REGISTRY__
   __CANCEL__
   __LOGIN__
   __INBOUND__
   __SESSION_CREATED__
  }
  static class FileLoadOperation {
   static class RequestInfo {
    long offset;int chunkSize=1024,requestToken,sentDatacenterId=2,connectionType=ConnectionsManager.ConnectionTypeDownload;
    boolean cancelling,cancelled;Runnable whenCancelled;
    TLRPC.TL_upload_file response;TLRPC.TL_upload_webFile responseWeb;TLRPC.TL_upload_cdnFile responseCdn;
   }
   int currentAccount,datacenterId=2,cdnDatacenterId=3,requestsCount;boolean isPreloadVideoOperation,isCdn;
   long requestedBytesCount,downloadedBytes,totalPreloadedBytes;Object notRequestedBytesRanges,notLoadedBytesRanges;
   final Map<Long,Boolean> requestedPreloadedBytesRanges=new HashMap<>();final Set<Integer> uiRequestTokens=new HashSet<>();
   final ArrayList<RequestInfo> requestInfos=new ArrayList<>(),cancelledRequestInfos=new ArrayList<>(),delayedRequestInfos=new ArrayList<>();
   void removePart(Object ranges,long start,long end){}int getMaxCancelledBytesPerConnection(){return 1024*1024;}
   RequestInfo priorityRequestInfo;
   __CLEAR_OPERATION__
  }
 static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
 static void complete(int account,int token){ConnectionsManager.onRequestComplete(account,token,0,0,null,0,0,0,0);}
 public static void main(String[] args)throws Exception {
  ConnectionsManager manager=ConnectionsManager.getInstance(0);
  AtomicInteger clear=new AtomicInteger();
   manager.seed(1,null,null,null);
  manager.listenCancel(1,clear::incrementAndGet);
  ConnectionsManager.onRequestClear(0,1,true);
  ConnectionsManager.onRequestClear(0,1,true);
  check(clear.get()==1 && manager.requestCallbacks.isEmpty(),"clear exactly once");
  manager.listenCancel(1,clear::incrementAndGet);
  check(clear.get()==2,"late waiter after clear");

  List<String> order=new ArrayList<>();
   manager.seed(2,(a,b,c,d,e,f,g)->order.add("response"),null,null);
  manager.listenCancel(2,()->order.add("cancel1"));
  manager.listenCancel(2,()->order.add("cancel2"));
  complete(0,2);complete(0,2);ConnectionsManager.onRequestClear(0,2,true);
  check(order.equals(Arrays.asList("response","cancel1","cancel2")),"response/cancel ordering");
   manager.listenCancel(2,()->order.add("late"));
   check(order.size()==4,"late waiter after response");

   manager.seed(6,null,null,null);AtomicInteger afterThrow=new AtomicInteger();
   manager.listenCancel(6,()->{throw new IllegalStateException("waiter");});
   manager.listenCancel(6,afterThrow::incrementAndGet);
   try {ConnectionsManager.onRequestClear(0,6,true);throw new AssertionError("missing waiter failure");}
   catch(IllegalStateException expected){}
   check(afterThrow.get()==1 && manager.requestCallbacks.isEmpty(),"throwing waiter dropped next listener");

   manager.seed(3,(a,b,c,d,e,f,g)->{throw new IllegalStateException("fixture");},null,null);
  manager.listenCancel(3,clear::incrementAndGet);
  try {complete(0,3);throw new AssertionError("missing callback exception");}
  catch(IllegalStateException expected){}
  check(clear.get()==3 && manager.requestCallbacks.isEmpty(),"throwing response releases waiter");
   manager.seed(4,null,null,null);manager.listenCancel(4,clear::incrementAndGet);
  ConnectionsManager.onRequestClear(0,4,false);
  check(clear.get()==4,"cleanup discharges waiter");

  ConnectionsManager other=ConnectionsManager.getInstance(1);
   manager.seed(5,null,null,null);other.seed(5,null,null,null);
  manager.listenCancel(5,clear::incrementAndGet);
  ConnectionsManager.onRequestClear(1,5,true);
  check(clear.get()==4 && manager.requestCallbacks.size()==1,"account isolation");
  ConnectionsManager.onRequestClear(0,5,true);
  check(clear.get()==5,"owner account clear");

  for(boolean response:new boolean[]{false,true})for(int i=0;i<200;i++) {
   int token=100+i; AtomicInteger waiter=new AtomicInteger(),responses=new AtomicInteger();
    manager.seed(token,(a,b,c,d,e,f,g)->responses.incrementAndGet(),null,null);
   CountDownLatch ready=new CountDownLatch(2),go=new CountDownLatch(1);
   Thread register=new Thread(()->{ready.countDown();await(go);manager.listenCancel(token,waiter::incrementAndGet);});
   Thread terminal=new Thread(()->{ready.countDown();await(go);if(response)complete(0,token);else ConnectionsManager.onRequestClear(0,token,true);});
   register.start();terminal.start();ready.await();go.countDown();register.join();terminal.join();
   check(waiter.get()==1 && manager.requestCallbacks.isEmpty(),"racing waiter leaked/duplicated");
   check(responses.get()==(response?1:0),"terminal response count");
  }
   lifecycleTests();
   deferredCancellationTests();
   decodeFailureTests();
       submissionFailureTests();
   downloadWriteDuringDelivery();
   storageRequestDuringDelivery();
   inboundStorageGenerationTests();
   System.out.println("Production Java lifecycle passed: generation guards, inbound storage ownership, deferred terminal ownership, cancellation/file handoff, failures and registry races");
  }
  static ConnectionsManager fresh(){Utilities.stageQueue.pending.clear();ConnectionsManager manager=new ConnectionsManager(0);ConnectionsManager.accounts[0]=manager;return manager;}
  static TLObject request(){TLObject request=new TLObject();request.answer=new TLRPC.TL_upload_file();return request;}
  static int send(ConnectionsManager manager,TLObject request,int flags,RequestDelegate response){return manager.sendRequest(request,response,null,null,null,flags,2,ConnectionsManager.ConnectionTypeGeneric,true);}
  static int sync(ConnectionsManager manager,TLObject request,RequestDelegate response){return manager.sendRequestSync(request,response,null,null,ConnectionsManager.RequestFlagListenAfterCancel,2,ConnectionsManager.ConnectionTypeDownload,true);}
  static void response(int token){ConnectionsManager.onRequestComplete(0,token,99,0,null,0,0,0,2);}
  static void deferredCancellationTests(){
   for(boolean completeFirst:new boolean[]{false,true}){
    ConnectionsManager manager=fresh();TLObject chunk=request();List<String> order=new ArrayList<>();
    int token=sync(manager,chunk,(r,e)->order.add("response"));
    manager.cancelRequest(token,true,()->order.add("cancel"));
    // The actor reaches a terminal state while cancellation waits on stageQueue.
    if(completeFirst)response(token);else ConnectionsManager.onRequestClear(0,token,true);
    Utilities.stageQueue.all();
    check(manager.cancels==0,"deferred cancellation submitted after terminal callback");
    check(order.equals(completeFirst?Arrays.asList("response","cancel"):Arrays.asList("cancel")) && manager.requestCallbacks.isEmpty(),"terminal race lost a callback");
   }
   for(boolean notifyFirst:new boolean[]{false,true}){
    ConnectionsManager manager=fresh();AtomicInteger waiters=new AtomicInteger();
    int token=sync(manager,request(),(r,e)->{throw new AssertionError("unexpected response");});
    manager.cancelRequest(token,notifyFirst,waiters::incrementAndGet);
    manager.cancelRequest(token,true,waiters::incrementAndGet);
    manager.cancelRequest(token,true,waiters::incrementAndGet);
    Utilities.stageQueue.all();
    check(manager.cancels==(notifyFirst?1:2) && manager.notifiedCancels==1,"duplicate or missing server cancellation");
    check(waiters.get()==0,"released late listener before native clear");
    ConnectionsManager.onRequestClear(0,token,true);Utilities.stageQueue.all();
    check(waiters.get()==3 && manager.requestCallbacks.isEmpty(),"coalesced cancellation lost waiters");
   }
  }
  static void decodeFailureTests(){
   for(boolean failWrap:new boolean[]{false,true}){
    ConnectionsManager manager=fresh();TLObject malformed=request();malformed.decodeThrows=!failWrap;
    List<String> order=new ArrayList<>();
    RequestDelegate failure=(r,e)->{
     check(r==null && e!=null && e.code<0 && "RESPONSE_DECODE_FAILED".equals(e.text),"decode error reported as success or leaked details");
     order.add("error");
    };
    int token=failWrap?manager.sendRequest(malformed,null,(r,e,t)->{check(t==73,"lost timestamp");failure.run(r,e);},null,null,0,2,ConnectionsManager.ConnectionTypeGeneric,true):send(manager,malformed,0,failure);
    Utilities.stageQueue.all();manager.listenCancel(token,()->order.add("waiter"));
    if(failWrap)NativeByteBuffer.wrapHook=()->{throw new IllegalStateException("wrap");};
    try{ConnectionsManager.onRequestComplete(0,token,99,0,null,0,73,0,2);}finally{NativeByteBuffer.wrapHook=null;}
    ConnectionsManager.onRequestClear(0,token,true);response(token);
    check(order.isEmpty(),"decode failure bypassed stage queue");Utilities.stageQueue.all();
    check(order.equals(Arrays.asList("error","waiter")) && manager.requestCallbacks.isEmpty() && NativeByteBuffer.borrowedReleases==0,"decode failure lost callback or released borrowed JNI buffer");
   }
   ConnectionsManager manager=fresh();TLObject stale=request();stale.decodeThrows=true;AtomicInteger waiter=new AtomicInteger();
   int token=sync(manager,stale,(r,e)->{throw new AssertionError("stale decode error delivered");});
   manager.listenCancel(token,waiter::incrementAndGet);response(token);manager.cleanup(false);Utilities.stageQueue.all();
   check(waiter.get()==1 && manager.requestCallbacks.isEmpty(),"stale decode error leaked waiter");
  }
  static void submissionFailureTests(){
   for(String mode : Arrays.asList("async", "sync", "timestamp", "cancel", "logout", "stale", "reject")) {
    ConnectionsManager manager=fresh();TLObject broken=request();broken.serializeThrows=true;
    int beforeRelease=NativeByteBuffer.releases,beforeDetach=NativeByteBuffer.detaches;
    List<String> order=new ArrayList<>(); int[] owner={0};
    RequestDelegate failure=(r,e)->{
     check(r==null && e!=null && e.code==-1002 && "REQUEST_SERIALIZATION_FAILED".equals(e.text),"invalid local failure");
     order.add("error");
    };
    if(mode.equals("cancel"))broken.serializeHook=()->manager.cancelRequest(owner[0],true);
    if(mode.equals("logout"))broken.serializeHook=()->manager.cleanup(false);
    if(mode.equals("reject"))broken.serializeHook=()->Utilities.stageQueue.rejectNext=true;
    if(mode.equals("timestamp"))owner[0]=manager.sendRequest(broken,null,(r,e,t)->{check(t==0,"local timestamp");failure.run(r,e);},null,null,0,2,ConnectionsManager.ConnectionTypeGeneric,true);
    else owner[0]=mode.equals("sync")?sync(manager,broken,failure):send(manager,broken,0,failure);
    manager.listenCancel(owner[0],()->order.add("waiter"));
    if(!mode.equals("sync"))Utilities.stageQueue.one();
    if(mode.equals("stale"))manager.cleanup(false);
    check(!order.contains("error"),"local failure bypassed stage queue");
    response(owner[0]);ConnectionsManager.onRequestClear(0,owner[0],true);Utilities.stageQueue.all();
    boolean deliver=Arrays.asList("async","sync","timestamp").contains(mode);
    check(order.equals(deliver?Arrays.asList("error","waiter"):Arrays.asList("waiter")),"serialization order: "+mode+order);
    check(broken.frees==1&&NativeByteBuffer.releases==beforeRelease+1&&NativeByteBuffer.detaches==beforeDetach
     &&manager.requestCallbacks.isEmpty()&&manager.submissions==0&&manager.cancels==0,"serialization leaked owners: "+mode);
   }
   ConnectionsManager manager=fresh();int samples=DefaultBandwidthMeter.samples;
   AtomicInteger delivered=new AtomicInteger();TLObject payload=request();
   PluginHost.fail=true;DefaultBandwidthMeter.fail=true;
   try {
    int token=sync(manager,payload,(r,e)->{check(e==null&&r==payload.answer,"observer changed response");delivered.incrementAndGet();});
    response(token);Utilities.stageQueue.all();
   } finally { PluginHost.fail=false;DefaultBandwidthMeter.fail=false; }
   check(delivered.get()==1&&DefaultBandwidthMeter.samples==samples+1&&payload.answer.frees==1&&manager.requestCallbacks.isEmpty(),"observer suppressed terminal response");
   for(boolean empty:new boolean[]{false,true}) {
    TLObject bad=request();bad.answer=null;
    int token=sync(manager,bad,(r,e)->{check(r==null&&e!=null&&e.code<0&&e.text!=null,"missing response reported success");delivered.incrementAndGet();});
    if(empty)complete(0,token);else response(token);
    Utilities.stageQueue.all();
   }
   check(delivered.get()==3 && DefaultBandwidthMeter.samples==samples+1 && manager.requestCallbacks.isEmpty(),"malformed response sampled as successful download");
  }
  static void downloadWriteDuringDelivery() throws Exception {
   ConnectionsManager manager=fresh();
   int download=sync(manager,request(),(r,e)->{});
   // A retry emits onRequestWriteToSocket synchronously even though the
   // download supplied no write delegate. The actor must be free to continue.
   FutureTask<Void> retry=new FutureTask<>(()->{ConnectionsManager.onRequestWriteToSocket(0,download);return null;});
   int other=send(manager,request(),0,(r,e)->{
    Thread actor=new Thread(retry,"fixture-network");actor.setDaemon(true);actor.start();
    try{retry.get(5,TimeUnit.SECONDS);}
    catch(TimeoutException timeout){throw new AssertionError("empty write callback blocked the network actor behind a response",timeout);}
    catch(Exception failure){throw new AssertionError(failure);}
   });
   Utilities.stageQueue.one();response(other);Utilities.stageQueue.all();
   response(download);Utilities.stageQueue.all();
   check(retry.isDone() && manager.requestCallbacks.isEmpty(),"download retry lost terminal ownership");
  }
  static void storageRequestDuringDelivery() throws Exception {
   // A channel response can wait for getDialogReadMax behind a storage job
   // that must first enqueue a media-count or missing draft reply request.
   ConnectionsManager manager=fresh();
   TLObject channel=request(),media=request();
   CountDownLatch reading=new CountDownLatch(1);
   FutureTask<Integer> storage=new FutureTask<>(()->{
    await(reading);
    return send(manager,media,0,(r,e)->{});
   });
   int token=send(manager,channel,0,(r,e)->{
    reading.countDown();
    try {storage.get(5,TimeUnit.SECONDS);}
    catch(TimeoutException timeout){throw new AssertionError("stage response blocked storage request admission",timeout);}
    catch(Exception failure){throw new AssertionError(failure);}
    check(r.frees==0,"response released during storage lookup");
   });
   Utilities.stageQueue.one();
   response(token);
   Thread worker=new Thread(storage,"fixture-storage");
   worker.setDaemon(true);
   worker.start();
   Utilities.stageQueue.one();
   int mediaToken=storage.get(5,TimeUnit.SECONDS);
   Utilities.stageQueue.one();
   check(channel.answer.frees==1 && manager.submissions==2,"channel response or nested send lost");
   response(mediaToken);Utilities.stageQueue.all();
   check(media.answer.frees==1 && manager.requestCallbacks.isEmpty(),"nested response leaked");
  }
  static void lifecycleTests(){
   ConnectionsManager manager=fresh();TLObject old=request();AtomicInteger callbacks=new AtomicInteger();
   send(manager,old,0,(r,e)->callbacks.incrementAndGet());
   manager.cleanup(false);manager.setUserId(42);Utilities.stageQueue.all();
   check(old.serialized==0 && old.frees==1 && manager.submissions==0 && manager.requestCallbacks.isEmpty(),"old queued send reached serialization/registry/native");
   TLObject current=request();send(manager,current,0,(r,e)->{});Utilities.stageQueue.all();
   check(current.serialized==1 && manager.submissions==1,"new generation rejected");

   manager=fresh();TLObject neverQueued=request();Utilities.stageQueue.rejectNext=true;
   try {send(manager,neverQueued,0,(r,e)->{});throw new AssertionError("missing send rejection");}catch(IllegalStateException expected){}
   check(neverQueued.frees==1 && manager.submissions==0 && manager.requestCallbacks.isEmpty(),"rejected send leaked request/registry");

   manager=fresh();TLObject reentrant=request();final ConnectionsManager cleanupOwner=manager;
   reentrant.serializeHook=()->cleanupOwner.cleanup(false);int reentrantToken=send(manager,reentrant,0,(r,e)->{throw new AssertionError("invalidated send delivered");});
   ConnectionsManager.RequestCallbacks reentrantCallbacks=manager.requestCallbacks.get(reentrantToken);Utilities.stageQueue.all();
   check(reentrant.serialized==1 && reentrant.frees==1 && !reentrantCallbacks.submitted && reentrantCallbacks.onComplete==null && manager.submissions==0 && manager.requestCallbacks.isEmpty(),"cleanup during serialization registered/submitted stale send");

   manager=fresh();TLObject login=request(),without=request();
   send(manager,login,0,(r,e)->{});manager.setUserId(42);Utilities.stageQueue.all();
   check(login.serialized==1 && manager.submissions==1,"initial login invalidated accepted work");
   send(manager,without,ConnectionsManager.RequestFlagWithoutLogin,(r,e)->callbacks.incrementAndGet());
   manager.cleanup(false);Utilities.stageQueue.all();
   check(without.serialized==1 && manager.submissions==2,"WITHOUT_LOGIN invalidated");
   response(2);manager.cleanup(false);Utilities.stageQueue.all();
   check(callbacks.get()==1 && without.answer.frees==1,"WITHOUT_LOGIN completion invalidated");

   manager=fresh();TLObject stale=request();int staleToken=sync(manager,stale,(r,e)->callbacks.incrementAndGet());
   response(staleToken);check(stale.answer.frees==0,"response freed before stage delivery");
   manager.cleanup(false);Utilities.stageQueue.all();
   check(callbacks.get()==1 && stale.answer.frees==1 && manager.requestCallbacks.isEmpty(),"stale queued completion delivered/leaked");
   ConnectionsManager.onRequestClear(0,staleToken,true);response(staleToken);
   check(stale.answer.frees==1,"duplicate terminal released response twice");

   manager=fresh();TLObject notDecoded=request();int notDecodedToken=sync(manager,notDecoded,(r,e)->callbacks.incrementAndGet());
   manager.cleanup(false);response(notDecodedToken);Utilities.stageQueue.all();
   check(notDecoded.decoded==0 && callbacks.get()==1 && manager.requestCallbacks.isEmpty(),"stale native completion deserialized/delivered");

   manager=fresh();TLObject timestamped=request();AtomicInteger timestamps=new AtomicInteger();
   int timestampToken=manager.sendRequest(timestamped,null,(r,e,t)->timestamps.incrementAndGet(),null,null,0,2,ConnectionsManager.ConnectionTypeGeneric,true);Utilities.stageQueue.all();
   response(timestampToken);manager.cleanup(false);Utilities.stageQueue.all();
   check(timestamps.get()==0 && timestamped.answer.frees==1,"stale timestamp completion delivered/leaked");

   manager=fresh();TLObject acknowledged=request();AtomicInteger acks=new AtomicInteger(),writes=new AtomicInteger();
   int acknowledgedToken=manager.sendRequestSync(acknowledged,null,acks::incrementAndGet,writes::incrementAndGet,0,2,ConnectionsManager.ConnectionTypeGeneric,true);
   ConnectionsManager.onRequestQuickAck(0,acknowledgedToken);ConnectionsManager.onRequestWriteToSocket(0,acknowledgedToken);
   manager.cleanup(false);ConnectionsManager.onRequestQuickAck(0,acknowledgedToken);ConnectionsManager.onRequestWriteToSocket(0,acknowledgedToken);
   check(acks.get()==1 && writes.get()==1,"stale auxiliary callback delivered");

   manager=fresh();TLObject cancelled=request();AtomicInteger waiter=new AtomicInteger();
   int cancelledToken=send(manager,cancelled,0,(r,e)->callbacks.incrementAndGet());
   manager.cancelRequest(cancelledToken,true,waiter::incrementAndGet);Utilities.stageQueue.all();
   check(cancelled.serialized==0 && cancelled.frees==1 && manager.submissions==0 && manager.cancels==0 && waiter.get()==1,"cancel before admission resurrected send/lost waiter");

   manager=fresh();final ConnectionsManager owner=manager;TLObject racing=request();List<String> order=new ArrayList<>();
   int token=sync(manager,racing,(r,e)->{check(r.frees==0,"response freed early");order.add("chunk");});
   racing.parseHook=()->{owner.cancelRequest(token,true,()->{check(racing.answer.frees==1,"waiter ran before response release");order.add("cancel");});Utilities.stageQueue.one();check(order.isEmpty(),"waiter ran during native decoding");};
   response(token);ConnectionsManager.onRequestClear(0,token,true);response(token);
   check(order.isEmpty() && racing.decoded==1,"terminal handoff duplicated/delivered inline");
   Utilities.stageQueue.all();check(order.equals(Arrays.asList("chunk","cancel")) && manager.requestCallbacks.isEmpty(),"response/cancellation handoff order");

   for(boolean fail:new boolean[]{false,true}) {
    manager=fresh();FileLoadOperation operation=new FileLoadOperation();FileLoadOperation.RequestInfo info=new FileLoadOperation.RequestInfo();TLObject chunk=request();
    info.requestToken=sync(manager,chunk,(r,e)->{check(!info.cancelled && r.frees==0,"clearOperation cancelled/freed chunk before consumption");if(fail)throw new IllegalStateException("consumer");});
    operation.requestInfos.add(info);operation.clearOperation(null,false,true);Utilities.stageQueue.all();
    check(info.cancelling && !info.cancelled && operation.cancelledRequestInfos.contains(info),"late chunk listener not retained");
    response(info.requestToken);check(!info.cancelled,"native callback discharged file waiter early");
    ConnectionsManager.onRequestClear(0,info.requestToken,true);
    try {Utilities.stageQueue.one();check(!fail,"missing consumer failure");}catch(IllegalStateException expected){check(fail,"unexpected consumer failure");}
    check(chunk.answer.frees==1 && !info.cancelled,"response release/waiter ordering");Utilities.stageQueue.all();
    check(info.cancelled && operation.cancelledRequestInfos.isEmpty() && manager.requestCallbacks.isEmpty(),"clearOperation waiter dropped");
   }

   manager=fresh();FileLoadOperation retained=new FileLoadOperation();FileLoadOperation.RequestInfo delayed=new FileLoadOperation.RequestInfo();TLObject held=request();
   int heldToken=sync(manager,held,(r,e)->{r.disableFree=true;delayed.response=(TLRPC.TL_upload_file)r;retained.delayedRequestInfos.add(delayed);});
   response(heldToken);Utilities.stageQueue.all();check(held.answer.frees==0,"retained file response freed");
   retained.clearOperation(null,false,false);check(held.answer.frees==1,"retained file response not released by owner");

   for(boolean throwsPost:new boolean[]{false,true}) {
    manager=fresh();TLObject rejected=request();AtomicInteger rejectedWaiter=new AtomicInteger();int rejectedToken=sync(manager,rejected,(r,e)->{throw new AssertionError("rejected callback delivered");});
    manager.listenCancel(rejectedToken,rejectedWaiter::incrementAndGet);Utilities.stageQueue.rejectNext=!throwsPost;Utilities.stageQueue.throwNext=throwsPost;response(rejectedToken);
    check(rejected.answer.frees==1 && rejectedWaiter.get()==1 && manager.requestCallbacks.isEmpty(),"post failure leaked response/waiter");
   }

   manager=fresh();manager.rejectSubmission=true;TLObject refused=request();List<String> refusal=new ArrayList<>();
   int refusedToken=sync(manager,refused,(r,e)->{
    check(r==null && e!=null && e.code==-1002 && "REQUEST_SUBMISSION_FAILED".equals(e.text),"wrong submission failure");
    refusal.add("error");
   });
   manager.listenCancel(refusedToken,()->refusal.add("waiter"));response(refusedToken);
   check(refusal.isEmpty(),"submission failure bypassed stage queue");Utilities.stageQueue.all();
   check(refusal.equals(Arrays.asList("error","waiter")) && refused.frees==1 && refused.decoded==0 && manager.requestCallbacks.isEmpty(),"native rejection lost completion, waiter or request");

   }
  static void resetInbound(long generation){
   fresh();RustEventDispatcher.reset();RustEventDispatcher.setGeneration(0,generation);
   NativeByteBuffer.wrapHook=null;TLRPC.Updates.decodeHook=null;TLRPC.Updates.next=new TLRPC.Updates();TLRPC.Updates.decoded=0;
   for(AccountInstance account:AccountInstance.accounts){account.updateTokens.clear();account.differenceTokens.clear();account.cacheWrites.clear();}
  }
  static void inboundStorageGenerationTests(){
   final long accountA=101L,accountB=202L;AccountInstance sink=AccountInstance.getInstance(0);
   int borrowedReleases=NativeByteBuffer.borrowedReleases,detaches=NativeByteBuffer.detaches;

   resetInbound(accountA);ConnectionsManager.onUnparsedMessageReceived(99,0,7);
   check(sink.updateTokens.isEmpty() && TLRPC.Updates.decoded==1,"inbound update bypassed stage queue");
   RustEventDispatcher.setGeneration(0,accountB);Utilities.stageQueue.all();
   check(sink.updateTokens.equals(Arrays.asList(accountA)) && sink.cacheWrites.isEmpty(),"queued A update adopted B storage generation");
   check(RustEventDispatcher.captureStorageGeneration(0)==accountB,"inbound task leaked A context");

   resetInbound(accountA);ConnectionsManager.onUnparsedMessageReceived(99,0,8);Utilities.stageQueue.all();
   check(sink.updateTokens.equals(Arrays.asList(accountA)) && sink.cacheWrites.equals(Arrays.asList(accountA)),"uninterrupted inbound update lost storage write");

   resetInbound(accountA);TLRPC.Updates.decodeHook=()->RustEventDispatcher.setGeneration(0,accountB);
   ConnectionsManager.onUnparsedMessageReceived(99,0,9);Utilities.stageQueue.all();
   check(sink.updateTokens.equals(Arrays.asList(accountA)) && sink.cacheWrites.isEmpty(),"generation captured after TL decode");

   resetInbound(accountA);NativeByteBuffer.wrapHook=()->RustEventDispatcher.setGeneration(0,accountB);
   ConnectionsManager.onUnparsedMessageReceived(99,0,10);NativeByteBuffer.wrapHook=null;Utilities.stageQueue.all();
   check(sink.updateTokens.equals(Arrays.asList(accountA)) && sink.cacheWrites.isEmpty(),"generation captured after JNI buffer wrapping");

   resetInbound(0L);ConnectionsManager.onUnparsedMessageReceived(99,0,11);
   RustEventDispatcher.setGeneration(0,accountB);Utilities.stageQueue.all();
   check(sink.updateTokens.equals(Arrays.asList(0L)) && sink.cacheWrites.isEmpty(),"unowned inbound update adopted later login");

   resetInbound(accountA);ConnectionsManager.onSessionCreated(0);
   RustEventDispatcher.setGeneration(0,accountB);Utilities.stageQueue.all();
   check(sink.differenceTokens.equals(Arrays.asList(accountA)),"session difference request adopted B generation");
   resetInbound(accountA);ConnectionsManager.onSessionCreated(0);Utilities.stageQueue.all();
   check(sink.differenceTokens.equals(Arrays.asList(accountA)),"uninterrupted session difference lost its owner");
   check(NativeByteBuffer.borrowedReleases==borrowedReleases && NativeByteBuffer.detaches==detaches,"inbound callback released/detached a borrowed JNI buffer");
  }
 static void await(CountDownLatch latch){try{latch.await();}catch(InterruptedException error){throw new AssertionError(error);}}
}
'''.replace("__REGISTRY__", registry).replace("__CANCEL__", cancel).replace("__LOGIN__", login).replace("__CONSTANTS__", "\n".join(constants)).replace("__CLEAR_OPERATION__", clear_operation).replace("__INBOUND__", inbound).replace("__SESSION_CREATED__", session_created)

with tempfile.TemporaryDirectory(prefix="rustgram-callbacks-") as directory:
    path = Path(directory) / "CallbackTest.java"
    path.write_text(fixture)
    dispatcher_path = Path(directory) / "RustEventDispatcher.java"
    dispatcher_path.write_text(dispatcher_fixture)
    subprocess.run(["javac", "-d", directory, str(dispatcher_path), str(path)], check=True, timeout=90)
    subprocess.run(["java", "-cp", directory, "CallbackTest"], check=True, timeout=60)
