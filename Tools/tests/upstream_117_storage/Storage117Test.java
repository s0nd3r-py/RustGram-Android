package org.telegram.messenger;

import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.telegram.SQLite.*;
import org.telegram.tgnet.*;
import org.telegram.tgnet.tl.TL_feed;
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
    public static void main(String[] args)throws Exception{
        System.load(args[0]);Method register=NativeBufferOwnershipTest.class.getDeclaredMethod("register");register.setAccessible(true);
        check((boolean)register.invoke(null),"buffer JNI registration");
        migrations();migrationFailures();feedFailures();indexes(new File(args[1]));
    }
}
