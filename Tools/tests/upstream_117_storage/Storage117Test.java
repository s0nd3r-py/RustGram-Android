package org.telegram.messenger;

import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.telegram.SQLite.*;
import org.telegram.tgnet.*;
import org.telegram.tgnet.tl.TL_feed;
import org.telegram.messenger.support.LongSparseIntArray;
import me.s0nd3r.rustgram.core.RustEventDispatcher;

public class Storage117Test {
    static void check(boolean value,String label){if(!value)throw new AssertionError(label);}
    static void sql(SQLiteDatabase db,String text)throws Exception{db.executeFast(text).stepThis().dispose();}
    static void migrations()throws Exception{
        for(int start=181;start<=185;start++){
            SQLiteDatabase db=new SQLiteDatabase(":memory:");
            sql(db,"CREATE TABLE dialogs(did INTEGER PRIMARY KEY,folder_id INTEGER,pinned INTEGER,date INTEGER)");
            sql(db,"INSERT INTO dialogs VALUES(7,1,2,123),(-8,0,0,456)");
            sql(db,"CREATE TABLE stickersets2(id INTEGER PRIMARY KEY,short_name TEXT,data BLOB)");
            sql(db,"INSERT INTO stickersets2 VALUES(9,'seed',X'00FF0102')");
            sql(db,"CREATE TABLE messages_v2(mid INTEGER PRIMARY KEY,data BLOB)");
            sql(db,"INSERT INTO messages_v2 VALUES(-1,X'123456')");
            // Produce each historical starting schema from the production steps.
            int version=181;
            if(start>181){
                Migration117.migrate(db,181);
                if(start<186)sql(db,"PRAGMA user_version="+start);
                if(start<186){sql(db,"DROP INDEX dialog_filter_cache_idx");sql(db,"DROP INDEX folder_users_date_idx_dialogs");sql(db,"DROP TABLE dialog_filter_cache");}
                if(start<185){sql(db,"DROP TABLE news_feed_messages");sql(db,"DROP TABLE news_feed_state");}
                if(start<184)sql(db,"DROP INDEX stickersets2_short_name");
                if(start<183)sql(db,"DROP INDEX folder_pinned_date_idx_dialogs");
                sql(db,"INSERT INTO onchain_offer_intents VALUES('seed',100,60,77,88)");
                if(start>=185){sql(db,"INSERT INTO news_feed_messages VALUES(1,0,7,1,123,X'0102')");sql(db,"INSERT INTO news_feed_state VALUES(1,X'03',X'04',555)");}
            }
            sql(db,"PRAGMA user_version="+start);
            check(Migration117.migrate(db,start)==186,"version result "+start);
            check(db.executeInt("PRAGMA user_version")==186,"version persisted");
            check(db.executeInt("SELECT count(*) FROM dialogs WHERE date IN(123,456)")==2,"dialog data");
            check(db.executeInt("SELECT count(*) FROM stickersets2 WHERE hex(data)='00FF0102'")==1,"sticker bytes");
            check(db.executeInt("SELECT count(*) FROM messages_v2 WHERE hex(data)='123456'")==1,"queued bytes");
            if(start>=182)check(db.executeInt("SELECT random_id FROM onchain_offer_intents WHERE slug='seed'")==77,"offer seed");
            if(start>=185)check(db.executeInt("SELECT updated_at FROM news_feed_state WHERE feed_type=1")==555,"feed seed");
            check(db.executeInt("SELECT count(*) FROM sqlite_master WHERE name IN('onchain_offer_intents','folder_pinned_date_idx_dialogs','stickersets2_short_name','news_feed_messages','news_feed_state','dialog_filter_cache','dialog_filter_cache_idx','folder_users_date_idx_dialogs')")==8,"schema closure");
            sql(db,"INSERT INTO onchain_offer_intents VALUES('pk',1,2,3,4)");
            try{sql(db,"INSERT INTO onchain_offer_intents VALUES('pk',1,2,5,6)");throw new AssertionError("composite PK");}catch(SQLiteException expected){}
            db.close();System.out.println("PASS migration "+start+" ->186 seeded rows/bytes");
        }
    }
    static class FaultDb extends SQLiteDatabase{
        String negative;boolean failCommit;boolean negativeDisposed;
        FaultDb()throws Exception{super(":memory:");}
        @Override public SQLitePreparedStatement executeFast(String text)throws SQLiteException{
            if(negative!=null&&text.startsWith(negative))return new SQLitePreparedStatement(this,text){
                @Override public int step(){return -1;}
                @Override public void dispose(){super.dispose();negativeDisposed=true;}
            };
            return super.executeFast(text);
        }
        @Override public void commitTransaction(){if(failCommit)throw new IllegalStateException("commit fault");super.commitTransaction();}
    }
    static void migrationFailures()throws Exception{
        String[][] faults={
            {"181","CREATE TABLE IF NOT EXISTS onchain_offer_intents"},{"181","PRAGMA user_version = 182"},
            {"182","CREATE INDEX IF NOT EXISTS folder_pinned_date_idx_dialogs"},{"182","PRAGMA user_version = 183"},
            {"183","CREATE INDEX IF NOT EXISTS stickersets2_short_name"},{"183","PRAGMA user_version = 184"},
            {"184","CREATE TABLE IF NOT EXISTS news_feed_messages"},{"184","CREATE TABLE IF NOT EXISTS news_feed_state"},
            {"184","PRAGMA user_version = 185"},
            {"185","CREATE TABLE IF NOT EXISTS dialog_filter_cache"},{"185","CREATE INDEX IF NOT EXISTS dialog_filter_cache_idx"},
            {"185","CREATE INDEX IF NOT EXISTS folder_users_date_idx_dialogs"},{"185","PRAGMA user_version = 186"}
        };
        for(String[] fault:faults){
            FaultDb db=new FaultDb();
            sql(db,"CREATE TABLE dialogs(did INTEGER PRIMARY KEY,folder_id INTEGER,pinned INTEGER,date INTEGER)");
            sql(db,"CREATE TABLE stickersets2(id INTEGER PRIMARY KEY,short_name TEXT,data BLOB)");
            sql(db,"PRAGMA user_version=181");db.negative=fault[1];
            try{Migration117.migrate(db,181);throw new AssertionError("negative migration accepted: "+fault[1]);}
            catch(SQLiteException expected){}
            int stopped=db.executeInt("PRAGMA user_version");
            check(stopped==Integer.parseInt(fault[0]),"no false version advance: "+fault[1]);
            check(db.negativeDisposed,"negative migration statement disposed");
            db.negative=null;
            check(Migration117.migrate(db,stopped)==186&&db.executeInt("PRAGMA user_version")==186,"migration retry");
            check(db.executeInt("SELECT count(*) FROM sqlite_master WHERE name IN('onchain_offer_intents','folder_pinned_date_idx_dialogs','stickersets2_short_name','news_feed_messages','news_feed_state','dialog_filter_cache','dialog_filter_cache_idx','folder_users_date_idx_dialogs')")==8,"retry schema closure");
            db.close();System.out.println("PASS negative migration no advance/disposal/retry "+fault[1]);
        }
    }
    static MessagesStorage storage(FaultDb db)throws Exception{
        RustEventDispatcher.generation=1;AndroidUtilities.ui.clear();
        MessagesStorage s=new MessagesStorage();s.database=db;
        sql(db,"CREATE TABLE news_feed_messages(feed_type INTEGER,pos INTEGER,uid INTEGER,mid INTEGER,date INTEGER,data BLOB,PRIMARY KEY(feed_type,pos))");
        sql(db,"CREATE TABLE news_feed_state(feed_type INTEGER PRIMARY KEY,offset_pos BLOB,read_pos BLOB,updated_at INTEGER)");
        sql(db,"INSERT INTO news_feed_messages VALUES(1,0,7,99,123,X'01020304')");
        sql(db,"INSERT INTO news_feed_state VALUES(1,NULL,NULL,456)");return s;
    }
    static ArrayList<TLRPC.Message> messages(){return new ArrayList<>(List.of(new TLRPC.Message()));}
    static void oldRows(FaultDb db)throws Exception{
        check(!db.isInTransaction(),"transaction cleanup");
        check(db.executeInt("SELECT mid FROM news_feed_messages")==99,"old message retained");
        check(db.executeInt("SELECT updated_at FROM news_feed_state")==456,"old metadata retained");
    }
    static void feedFailures()throws Exception{
        for(String fault:List.of("delete","insert","metadata","negative","commit")){
            FaultDb db=new FaultDb();MessagesStorage s=storage(db);TL_feed.FeedPosition pos=new TL_feed.FeedPosition();
            if(fault.equals("delete"))sql(db,"CREATE TRIGGER fail BEFORE DELETE ON news_feed_messages BEGIN SELECT RAISE(ABORT,'delete'); END");
            if(fault.equals("insert"))sql(db,"CREATE TRIGGER fail BEFORE INSERT ON news_feed_messages BEGIN SELECT RAISE(ABORT,'insert'); END");
            if(fault.equals("metadata"))pos.fail=true;
            if(fault.equals("negative"))db.negative="REPLACE INTO news_feed_messages";
            if(fault.equals("commit"))db.failCommit=true;
            s.putNewsFeedCache(1,messages(),pos,null);s.storageQueue.run();
            check(s.failure!=null,"reported "+fault);oldRows(db);db.failCommit=false;db.close();
            System.out.println("PASS feed rollback "+fault);
        }
        FaultDb db=new FaultDb();MessagesStorage s=storage(db);
        s.putNewsFeedCache(1,messages(),null,null);s.storageQueue.run();
        check(db.executeInt("SELECT mid FROM news_feed_messages")==2,"successful feed");
        s.putNewsFeedCache(1,messages(),null,null);RustEventDispatcher.generation=2;s.storageQueue.run();
        check(db.executeInt("SELECT mid FROM news_feed_messages")==2,"stale writer");
        s.updateNewsFeedState(1,null,null);RustEventDispatcher.generation=3;s.storageQueue.run();
        boolean[] called={false};s.getNewsFeedCache(1,c->called[0]=true);s.storageQueue.run();
        check(AndroidUtilities.ui.size()==1,"queued result");RustEventDispatcher.generation=4;AndroidUtilities.ui.remove(0).run();
        check(!called[0],"stale UI result");
        s.getNewsFeedCache(1,c->called[0]=true);RustEventDispatcher.generation=5;s.storageQueue.run();
        check(AndroidUtilities.ui.isEmpty(),"stale read task");
        db.beginTransaction();s.putNewsFeedCache(1,messages(),null,null);s.storageQueue.run();
        check(db.isInTransaction(),"foreign transaction untouched");db.rollbackTransaction();db.close();
        System.out.println("PASS feed success/stale task/stale callback/foreign transaction");
    }
    static void indexes(File root)throws Exception{
        FaultDb db=new FaultDb();MessagesStorage s=storage(db);
        sql(db,"CREATE TABLE media_topics(uid INTEGER,topic_id INTEGER,type INTEGER,date INTEGER,mid INTEGER)");
        sql(db,"CREATE INDEX uid_type_date_mid_idx_media_topics ON media_topics(uid,topic_id,type,date,mid)");
        Method build=MessagesStorage.class.getDeclaredMethod("buildDeferredIndex",SQLiteDatabase.class,long.class,String[].class);build.setAccessible(true);
        String[] broken={"new_index","DROP INDEX uid_type_date_mid_idx_media_topics","CREATE INDEX new_index ON absent(uid)"};
        check(!(boolean)build.invoke(s,db,1L,broken),"index failure");
        check(db.executeInt("SELECT count(*) FROM sqlite_master WHERE name='uid_type_date_mid_idx_media_topics'")==1,"old index rollback");
        sql(db,"CREATE TABLE messages_v2(uid INTEGER,mid INTEGER,date INTEGER,\"out\" INTEGER,read_state INTEGER,send_state INTEGER)");
        check(db.executeInt("SELECT count(*) FROM messages_v2 WHERE out=0")==0,"missing index query");
        String[] good={"unread_idx_messages_v2","CREATE INDEX unread_idx_messages_v2 ON messages_v2(uid,mid,date) WHERE out=0 AND read_state IN(0,2)"};
        check((boolean)build.invoke(s,db,1L,good),"index success");
        Field ready=MessagesStorage.class.getDeclaredField("unreadIndexedBy");ready.setAccessible(true);
        check(ready.get(s).toString().contains("INDEXED BY"),"index readiness");
        File small=new File(root,"small-size-only");small.createNewFile();s.cacheFile=small;
        sql(db,"CREATE TABLE messages_topics(uid INTEGER,topic_id INTEGER,mid INTEGER,date INTEGER,\"out\" INTEGER,read_state INTEGER)");
        Method task=MessagesStorage.class.getDeclaredMethod("buildDeferredIndexes",SQLiteDatabase.class,long.class);task.setAccessible(true);
        MessagesController.enabled=false;task.invoke(s,db,1L);
        check(db.executeInt("SELECT count(*) FROM sqlite_master WHERE name='unread_idx_messages_topics'")==0,"disabled feature skips build");
        check(s.storageQueue.tasks.isEmpty(),"disabled feature skips scheduling");MessagesController.enabled=true;
        ApplicationLoader.mainInterfacePaused=false;task.invoke(s,db,1L);
        check(db.executeInt("SELECT count(*) FROM sqlite_master WHERE name='unread_idx_messages_topics'")==0,"foreground skips build");
        check(s.storageQueue.tasks.size()==1,"foreground defers build");
        ApplicationLoader.mainInterfacePaused=true;s.storageQueue.tasks.clear();
        task.invoke(s,db,1L);
        check(db.executeInt("SELECT count(*) FROM sqlite_master WHERE name='unread_idx_messages_topics'")==1,"first missing index built");
        check(db.executeInt("SELECT count(*) FROM sqlite_master WHERE name='unsent_idx_messages_v2'")==0,"one missing index per task");
        check(s.storageQueue.tasks.size()==1,"continuation scheduled");s.storageQueue.run();
        check(db.executeInt("SELECT count(*) FROM sqlite_master WHERE name='unsent_idx_messages_v2'")==1,"next task builds next index");
        s.storageQueue.tasks.clear();
        ready.set(s,"");RustEventDispatcher.generation=2;
        check(!(boolean)build.invoke(s,db,1L,good)&&ready.get(s).equals(""),"stale readiness");
        File large=new File(root,"large-size-only");try(RandomAccessFile file=new RandomAccessFile(large,"rw")){file.setLength(1024L*1024*1024);}
        s.cacheFile=large;
        task.invoke(s,db,2L);
        check(s.storageQueue.tasks.isEmpty(),"large database no deferred task");
        large.delete();small.delete();db.close();System.out.println("PASS optional index rollback/readiness/generation/one-per-task/large DB");
    }
    static final long FORUM=-41, OTHER=-42;
    static String rows(SQLiteDatabase db,String query)throws Exception{
        SQLiteCursor cursor=db.queryFinalized(query);
        ArrayList<String> result=new ArrayList<>();
        try{while(cursor.next())result.add(cursor.stringValue(0));}finally{cursor.dispose();}
        return result.toString();
    }
    static String snapshot(SQLiteDatabase db,long did)throws Exception{
        return rows(db,"SELECT did||':'||unread_count||':'||inbox_max||':'||last_mid||':'||unread_count_i FROM dialogs WHERE did="+did)
                +rows(db,"SELECT topic_id||':'||max_read_id||':'||top_message||':'||unread_count||':'||unread_mentions FROM topics WHERE did="+did+" ORDER BY topic_id")
                +rows(db,"SELECT mid||':'||read_state||':'||hex(replies_data) FROM messages_v2 WHERE uid="+did+" ORDER BY mid")
                +rows(db,"SELECT topic_id||':'||mid||':'||read_state||':'||mention||':'||hex(data) FROM messages_topics WHERE uid="+did+" ORDER BY topic_id,mid")
                +rows(db,"SELECT mid||':'||date||':'||hex(data) FROM unread_push_messages WHERE uid="+did+" ORDER BY mid");
    }
    static MessagesStorage forumFixture(int account)throws Exception{
        AndroidUtilities.ui.clear();
        MessagesStorage s=new MessagesStorage();s.currentAccount=account;s.lastSavedDate=500;
        s.database=new SQLiteDatabase(":memory:");s.forumType=MessagesStorage.FORUM_TYPE_CHAT;
        sql(s.database,"CREATE TABLE dialogs(did INTEGER PRIMARY KEY,unread_count INTEGER,inbox_max INTEGER,last_mid INTEGER,unread_count_i INTEGER)");
        sql(s.database,"CREATE TABLE topics(did INTEGER,topic_id INTEGER,max_read_id INTEGER,top_message INTEGER,unread_count INTEGER,unread_mentions INTEGER,PRIMARY KEY(did,topic_id))");
        sql(s.database,"CREATE TABLE messages_v2(uid INTEGER,mid INTEGER,date INTEGER,out INTEGER,read_state INTEGER,replies_data BLOB,PRIMARY KEY(uid,mid))");
        sql(s.database,"CREATE TABLE messages_topics(uid INTEGER,topic_id INTEGER,mid INTEGER,date INTEGER,out INTEGER,read_state INTEGER,data BLOB,mention INTEGER DEFAULT 1,PRIMARY KEY(uid,topic_id,mid))");
        sql(s.database,"CREATE TABLE unread_push_messages(uid INTEGER,mid INTEGER,date INTEGER,data BLOB,PRIMARY KEY(uid,mid))");
        for(long did:new long[]{FORUM,OTHER}){
            sql(s.database,"INSERT INTO dialogs VALUES("+did+",3,80,120,7)");
            sql(s.database,"INSERT INTO topics VALUES("+did+",10,100,120,2,2)");
            for(int mid:new int[]{90,110,120}){
                sql(s.database,"INSERT INTO messages_v2 VALUES("+did+","+mid+",100,0,0,X'0123FF')");
                sql(s.database,"INSERT INTO unread_push_messages VALUES("+did+","+mid+",100,X'ABCD')");
            }
            sql(s.database,"INSERT INTO messages_topics VALUES("+did+",10,110,100,0,0,X'45FF',1)");
            sql(s.database,"INSERT INTO messages_topics VALUES("+did+",10,120,100,0,0,X'67FF',1)");
        }
        return s;
    }
    static void topic(SQLiteDatabase db,long id,int max,int unread,int mentions)throws Exception{
        check(rows(db,"SELECT max_read_id||':'||unread_count||':'||unread_mentions FROM topics WHERE did="+FORUM+" AND topic_id="+id)
                .equals("["+max+":"+unread+":"+mentions+"]"),"topic persisted boundary/counts "+id);
    }
    static void quietAccepted(MessagesStorage s){
        check(s.failure==null,"accepted SQL failure: "+s.failure);
        check(AndroidUtilities.ui.isEmpty(),"accepted path queued absolute UI update");
        check(s.filterUpdates==0&&s.bulkResets==0&&s.controller.dialogResets==0,"accepted path reset a forum/dialog badge");
        check(s.controller.events.isEmpty(),"accepted path sent topic counter callback");
    }
    static void replyRead(MessagesStorage s,long id,boolean accepted)throws Exception{
        replyRead(s,id,100,accepted);
    }
    static void replyRead(MessagesStorage s,long id,int boundary,boolean accepted)throws Exception{
        Method method=accepted
                ?MessagesStorage.class.getDeclaredMethod("updateRepliesMaxReadIdInternal",long.class,long.class,int.class,int.class,boolean.class)
                :MessagesStorage.class.getDeclaredMethod("updateRepliesMaxReadIdInternal",long.class,long.class,int.class,int.class);
        method.setAccessible(true);
        if(accepted)method.invoke(s,FORUM,id,boundary,-1,true);else method.invoke(s,FORUM,id,boundary,-1);
    }
    static void acceptedForum(String scenario)throws Exception{
        MessagesStorage s=forumFixture(0),otherAccount=forumFixture(1);
        SQLiteDatabase db=s.database;
        String unrelated=snapshot(db,OTHER),account=snapshot(otherAccount.database,FORUM);
        long topicId=10;
        if(scenario.startsWith("mono-")){
            topicId=scenario.endsWith("positive")?4294967303L:-4294967303L;
            s.forumType=MessagesStorage.FORUM_TYPE_DIRECT;
            sql(db,"UPDATE topics SET topic_id="+topicId+",max_read_id=80,unread_count=4,unread_mentions=4 WHERE did="+FORUM);
            sql(db,"UPDATE messages_topics SET topic_id="+topicId+" WHERE uid="+FORUM);
            for(int mid:new int[]{90,100})sql(db,"INSERT INTO messages_topics VALUES("+FORUM+","+topicId+","+mid+",100,0,0,X'CC',1)");
            long low=topicId>0?7:-7;
            sql(db,"INSERT INTO topics VALUES("+FORUM+","+low+",150,160,1,1)");
            sql(db,"INSERT INTO messages_topics VALUES("+FORUM+","+low+",160,100,0,0,X'DD',1)");
        }else if(scenario.startsWith("covered-")){
            sql(db,"UPDATE topics SET max_read_id=70,top_message=100 WHERE did="+FORUM);
            sql(db,"DELETE FROM messages_topics WHERE uid="+FORUM);
            if(!scenario.endsWith("absent"))sql(db,"INSERT INTO messages_topics VALUES("+FORUM+",10,90,100,0,0,X'67FF',1)");
            if(scenario.endsWith("complete"))sql(db,"INSERT INTO messages_topics VALUES("+FORUM+",10,80,100,0,0,X'45FF',1)");
            if(scenario.endsWith("absent"))sql(db,"UPDATE topics SET unread_count=4,unread_mentions=4 WHERE did="+FORUM);
        }else{
            if(scenario.startsWith("advance-")){
                sql(db,"UPDATE topics SET max_read_id=80,unread_count=4,unread_mentions=4 WHERE did="+FORUM);
                if(!scenario.endsWith("absent"))sql(db,"INSERT INTO messages_topics VALUES("+FORUM+",10,100,100,0,0,X'CC',1)");
                if(scenario.endsWith("complete"))sql(db,"INSERT INTO messages_topics VALUES("+FORUM+",10,90,100,0,0,X'DD',1)");
            }
            if(scenario.endsWith("sparse"))sql(db,"DELETE FROM messages_topics WHERE uid="+FORUM+" AND mid=110");
            if(scenario.endsWith("absent"))sql(db,"DELETE FROM messages_topics WHERE uid="+FORUM);
        }
        boolean absent=scenario.endsWith("absent");
        if(!absent){
            // Read/mention bits and outgoing rows are separate contracts, even below the boundary.
            sql(db,"INSERT INTO messages_topics VALUES("+FORUM+","+topicId+",60,100,0,3,X'EEEE',1)");
            sql(db,"INSERT INTO messages_topics VALUES("+FORUM+","+topicId+",70,100,1,0,X'FFFF',1)");
        }
        String newer=rows(db,"SELECT topic_id||':'||mid||':'||read_state||':'||mention||':'||hex(data) FROM messages_topics WHERE uid="+FORUM+" AND mid>100 ORDER BY topic_id,mid");
        String before=snapshot(db,FORUM);
        s.processPendingRead(FORUM,100,0,0,true);
        check(s.storageQueue.tasks.size()==1&&snapshot(db,FORUM).equals(before),"accepted read ran before storage queue");
        s.storageQueue.run();
        if(scenario.startsWith("covered-"))topic(db,10,100,0,0);
        else if(scenario.startsWith("advance-")){
            int expected=scenario.endsWith("complete")?2:scenario.endsWith("sparse")?3:4;
            topic(db,10,100,expected,expected);
        }else topic(db,topicId,100,2,2);
        check(rows(db,"SELECT topic_id||':'||mid||':'||read_state||':'||mention||':'||hex(data) FROM messages_topics WHERE uid="+FORUM+" AND mid>100 ORDER BY topic_id,mid").equals(newer),"incoming above accepted boundary changed");
        check(db.executeInt("SELECT count(*) FROM messages_topics WHERE uid="+FORUM+" AND mid<=100 AND mid NOT IN(60,70) AND read_state<>3")==0,"covered cached incoming not read");
        if(absent)check(db.executeInt("SELECT count(*) FROM messages_topics WHERE uid="+FORUM)==0,"absent cache gained rows");
        else{
            check(db.executeInt("SELECT read_state FROM messages_topics WHERE uid="+FORUM+" AND mid=60")==3,"already-read sentinel");
            check(db.executeInt("SELECT read_state FROM messages_topics WHERE uid="+FORUM+" AND mid=70")==0,"outgoing sentinel");
        }
        check(rows(db,"SELECT mid||':'||read_state FROM messages_v2 WHERE uid="+FORUM+" ORDER BY mid").equals("[90:1, 110:0, 120:0]"),"dialog inbox boundary");
        check(rows(db,"SELECT mid FROM unread_push_messages WHERE uid="+FORUM+" ORDER BY mid").equals("[110, 120]"),"date pruning consumed newer pushes");
        check(db.executeInt("SELECT unread_count FROM dialogs WHERE did="+FORUM)==2,"newer dialog unread count");
        check(db.executeInt("SELECT unread_count_i FROM dialogs WHERE did="+FORUM)==7,"forum badge sentinel");
        if(scenario.startsWith("mono-"))topic(db,topicId>0?7:-7,150,1,1);
        String completed=snapshot(db,FORUM);
        s.processPendingRead(FORUM,100,0,0,true);s.storageQueue.run();
        check(snapshot(db,FORUM).equals(completed),"duplicate accepted boundary changed rows/counts");
        replyRead(s,topicId,80,true);
        check(snapshot(db,FORUM).equals(completed),"regressive accepted boundary changed rows/counts");
        quietAccepted(s);
        check(!db.isInTransaction(),"accepted transaction retained");
        check(snapshot(db,OTHER).equals(unrelated),"unrelated dialog changed");
        check(snapshot(otherAccount.database,FORUM).equals(account),"other account database changed");
        db.close();otherAccount.database.close();
    }
    static void mentionRead(String scenario)throws Exception{
        MessagesStorage s=forumFixture(0);SQLiteDatabase db=s.database;
        boolean voice=scenario.equals("mention-voice");
        sql(db,"UPDATE topics SET max_read_id=90,unread_count=4,unread_mentions=1 WHERE did="+FORUM);
        sql(db,"DELETE FROM messages_topics WHERE uid="+FORUM);
        sql(db,"INSERT INTO messages_topics VALUES("+FORUM+",10,95,100,0,0,X'95',"+(voice?0:1)+"),("+FORUM+",10,120,100,0,0,X'12',"+(voice?1:0)+")");
        String unrelated=snapshot(db,OTHER),dialog=rows(db,"SELECT unread_count||':'||inbox_max FROM dialogs WHERE did="+FORUM);
        replyRead(s,10,true);
        // Four persisted unread, only one newly covered cached row: unknown history survives.
        topic(db,10,100,3,voice?1:0);
        check(rows(db,"SELECT mid||':'||read_state||':'||mention FROM messages_topics WHERE uid="+FORUM+" ORDER BY mid")
                .equals(voice?"[95:3:0, 120:0:1]":"[95:3:1, 120:0:0]"),"voice/mention boundary bits");
        String completed=snapshot(db,FORUM);replyRead(s,10,true);replyRead(s,10,90,true);
        check(snapshot(db,FORUM).equals(completed),"duplicate/regressive mention delta repeated");
        check(snapshot(db,OTHER).equals(unrelated)&&rows(db,"SELECT unread_count||':'||inbox_max FROM dialogs WHERE did="+FORUM).equals(dialog),"topic read changed unrelated scope");
        quietAccepted(s);db.close();
    }
    static void counterExclusions(String scenario)throws Exception{
        MessagesStorage s=forumFixture(0);SQLiteDatabase db=s.database;
        boolean clamp=scenario.equals("counter-clamp");
        sql(db,"UPDATE topics SET max_read_id=90,unread_count="+(clamp?0:5)+",unread_mentions="+(clamp?0:5)+" WHERE did="+FORUM);
        sql(db,"INSERT INTO messages_topics VALUES("+FORUM+",10,89,100,0,0,X'89',1),"
                +"("+FORUM+",10,91,100,0,3,X'91',1),("+FORUM+",10,92,100,1,0,X'92',1),"
                +"("+FORUM+",10,93,100,0,1,X'93',0),("+FORUM+",10,94,100,0,2,X'94',1),"
                +"("+FORUM+",10,95,100,0,1,X'95',1),("+FORUM+",20,96,100,0,0,X'96',1)");
        sql(db,"INSERT INTO topics VALUES("+FORUM+",20,90,120,9,9)");
        String unrelated=snapshot(db,OTHER);
        replyRead(s,10,true);topic(db,10,100,clamp?0:4,clamp?0:4);topic(db,20,90,9,9);
        check(rows(db,"SELECT mid||':'||read_state FROM messages_topics WHERE uid="+FORUM+" ORDER BY mid")
                .equals("[89:3, 91:3, 92:0, 93:3, 94:3, 95:3, 96:0, 110:0, 120:0]"),"counter read-state/outgoing/topic exclusions");
        check(snapshot(db,OTHER).equals(unrelated),"counter update crossed dialog");quietAccepted(s);db.close();
    }
    static Map<Long,Integer> topicMap(LongSparseIntArray topics){
        Map<Long,Integer> result=new TreeMap<>();
        for(int i=0;i<topics.size();i++)result.put(topics.keyAt(i),topics.valueAt(i));
        return result;
    }
    static void topicLookup(String scenario)throws Exception{
        MessagesStorage s=forumFixture(0);SQLiteDatabase db=s.database;
        boolean mono=scenario.equals("lookup-mono");
        if(mono){
            s.forumType=MessagesStorage.FORUM_TYPE_DIRECT;
            sql(db,"DELETE FROM topics WHERE did="+FORUM);sql(db,"DELETE FROM messages_topics WHERE uid="+FORUM);
            sql(db,"INSERT INTO topics VALUES("+FORUM+",4294967303,100,120,2,2),("+FORUM+",-4294967303,100,120,2,2)");
        }else{
            sql(db,"INSERT INTO topics VALUES("+FORUM+",130,0,140,1,1),("+FORUM+",0,0,50,1,1)");
            sql(db,"INSERT INTO messages_topics VALUES("+FORUM+",20,90,100,0,0,X'01',1),("+FORUM+",30,110,100,0,0,X'02',1)");
        }
        int boundary=scenario.equals("lookup-zero")?0:scenario.equals("lookup-negative")?-1:100;
        ArrayList<Map<Long,Integer>> calls=new ArrayList<>();
        s.loadTopics(FORUM,boundary,topics->{
            check(!db.isInTransaction(),"lookup callback in transaction");
            if(mono)check(s.controller.events.equals(List.of("users","chats")),"peer caches not installed before mono callback");
            calls.add(topicMap(topics));
        });
        check(calls.isEmpty()&&AndroidUtilities.ui.isEmpty(),"lookup callback bypassed storage queue");
        sql(db,"UPDATE topics SET top_message=160 WHERE did="+FORUM+" AND topic_id<>0");
        String before=snapshot(db,FORUM),unrelated=snapshot(db,OTHER);
        s.storageQueue.run();
        if(mono){
            check(calls.isEmpty()&&AndroidUtilities.ui.size()==1,"mono callback bypassed UI peer-cache handoff");
            check(s.peerLoads.equals(List.of("users:4294967303","chats:4294967303")),"mono peer access-hash lookup narrowed IDs");
            AndroidUtilities.ui.remove(0).run();
        }
        Map<Long,Integer> expected=boundary<=0?Map.of():mono?Map.of(4294967303L,100,-4294967303L,100):Map.of(10L,100,20L,100);
        check(calls.equals(List.of(expected)),"frozen RPC lookup keys/boundary: "+calls);
        check(s.failure==null&&snapshot(db,FORUM).equals(before)&&snapshot(db,OTHER).equals(unrelated),"lookup changed storage or failed");
        db.close();
    }
    static void topicWriteAbort()throws Exception{
        MessagesStorage s=forumFixture(0);SQLiteDatabase db=s.database;
        sql(db,"UPDATE topics SET max_read_id=80 WHERE did="+FORUM);
        String before=snapshot(db,FORUM),unrelated=snapshot(db,OTHER);
        sql(db,"CREATE TRIGGER reject_accepted_topic BEFORE UPDATE ON topics WHEN OLD.did="+FORUM+" BEGIN SELECT RAISE(ABORT,'accepted-topic-write'); END");
        replyRead(s,10,true);
        check(s.failure instanceof SQLiteException&&s.failure.getMessage().contains("accepted-topic-write"),"real SQLite abort not reported");
        check(snapshot(db,FORUM).equals(before)&&snapshot(db,OTHER).equals(unrelated),"failed topic write changed rows/counters");
        check(!db.isInTransaction()&&AndroidUtilities.ui.isEmpty()&&s.bulkResets==0&&s.filterUpdates==0&&s.controller.events.isEmpty(),"failed write emitted completion/reset");
        sql(db,"DROP TRIGGER reject_accepted_topic");s.failure=null;replyRead(s,10,true);
        topic(db,10,100,2,2);quietAccepted(s);db.close();
    }
    static void legacyRead(String scenario)throws Exception{
        MessagesStorage s=forumFixture(0);SQLiteDatabase db=s.database;
        String unrelated=snapshot(db,OTHER);
        if(scenario.equals("legacy-pending")){
            s.processPendingRead(FORUM,100,0,0);s.storageQueue.run();
            topic(db,10,100,2,2);
            check(db.executeInt("SELECT count(*) FROM unread_push_messages WHERE uid="+FORUM)==0,"legacy date pruning changed");
            check(rows(db,"SELECT mid||':'||read_state FROM messages_v2 WHERE uid="+FORUM+" ORDER BY mid").equals("[90:1, 110:0, 120:0]"),"legacy dialog read boundary");
            check(AndroidUtilities.ui.isEmpty(),"ordinary forum legacy read changed topic UI");
        }else{
            sql(db,"DELETE FROM messages_topics WHERE uid="+FORUM+" AND mid=110");
            replyRead(s,10,false);topic(db,10,100,1,1);
            check(AndroidUtilities.ui.size()==1&&s.controller.events.isEmpty(),"legacy topic UI ordering");
            check(s.filterUpdates==1&&s.controller.dialogResets==1,"legacy forum badge path changed");
            AndroidUtilities.ui.remove(0).run();
            check(s.controller.events.equals(List.of("topic:41:10:100:1:1")),"legacy absolute topic callback changed");
        }
        check(s.failure==null&&snapshot(db,OTHER).equals(unrelated),"legacy read failure/isolation");db.close();
    }
    public static void main(String[] args)throws Exception{
        System.load(args[0]);Method register=NativeBufferOwnershipTest.class.getDeclaredMethod("register");register.setAccessible(true);
        check((boolean)register.invoke(null),"buffer JNI registration");
        if(args.length==2){migrations();migrationFailures();feedFailures();indexes(new File(args[1]));return;}
        String scenario=args[2];
        if(scenario.startsWith("lookup-"))topicLookup(scenario);
        else if(scenario.startsWith("mention-"))mentionRead(scenario);
        else if(scenario.startsWith("counter-"))counterExclusions(scenario);
        else if(scenario.equals("topic-write-abort"))topicWriteAbort();
        else if(scenario.startsWith("legacy-"))legacyRead(scenario);
        else acceptedForum(scenario);
        System.out.println("PASS bundled SQLite accepted forum "+scenario);
    }
}
