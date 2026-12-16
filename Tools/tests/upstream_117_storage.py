"""Host fixtures for the 11.7 storage port; production methods and SQLite JNI.

Run: python3 Tools/tests/upstream_117_storage.py
Android scheduling, identity validation and TL payloads use explicit doubles.
The five production migration steps, feed methods and optional index transaction
are extracted unchanged. No account data or device is accessed.
"""
from pathlib import Path
import subprocess
import tempfile

from database_recovery import method
from native_buffer_ownership import JAVA, REPO, build, write


def sources(root):
    storage = (JAVA / 'org/telegram/messenger/MessagesStorage.java').read_text()
    migration = (JAVA / 'org/telegram/messenger/DatabaseMigrationHelper.java').read_text()
    indexes = storage[storage.index('    private static final String[][] DEFERRED_INDEXES'):storage.index('    private boolean isStorageTargetCurrent')]
    methods = '\n'.join(method(storage, name) for name in (
        'isStorageTargetCurrent', 'indexExists', 'onDeferredIndexReady',
        'stepStorageStatement', 'executeStorageStatement', 'buildDeferredIndex',
        'buildDeferredIndexesDuringMigration', 'checkDeferredIndexes',
        'scheduleDeferredIndexBuild', 'onDatabaseMigrationEnabled',
        'canBuildDeferredIndex', 'buildDeferredIndexes', 'putNewsFeedCache',
        'updateNewsFeedState', 'getNewsFeedCache'))
    cache = storage[storage.index('    public static class NewsFeedCache'):storage.index('    public void putNewsFeedCache')]
    steps = migration[migration.index('        if (version == 181)'):migration.index('        return version;')]
    write(root, 'fixtures/org/telegram/messenger/MessagesStorage.java', '''
        package org.telegram.messenger;
        import java.io.*;
        import java.util.*;
        import android.text.TextUtils;
        import org.telegram.SQLite.*;
        import org.telegram.tgnet.*;
        import org.telegram.tgnet.tl.TL_feed;
        public class MessagesStorage {
            SQLiteDatabase database;
            File cacheFile;
            int currentAccount;
            Throwable failure;
            final Queue storageQueue = new Queue();
            void checkSQLException(Throwable e) {
                if (database.isInTransaction()) throw new AssertionError("error before rollback", e);
                failure = e;
            }
            MessagesController getMessagesController() { return new MessagesController(); }
            void addLoadPeerInfo(Object p, Object u, Object c) {}
            void addUsersAndChatsFromMessage(Object m,Object u,Object c,Object x) {}
            void getChatsInternal(String ids,Object result) {}
            void getUsersInternal(Object ids,Object result) {}
            public static class Queue {
                final ArrayList<Runnable> tasks = new ArrayList<>();
                void postRunnable(Runnable r) { tasks.add(r); }
                void postRunnable(Runnable r,long delay) { tasks.add(r); }
                void cancelRunnable(Runnable r) { tasks.remove(r); }
                void run() { Runnable r=tasks.remove(0); r.run(); }
            }
    ''' + indexes + cache + methods + '\n}\n')
    write(root, 'fixtures/org/telegram/messenger/Migration117.java', '''
        package org.telegram.messenger;
        import org.telegram.SQLite.*;
        public class Migration117 {
            public static int migrate(SQLiteDatabase database,int version)throws Exception {
    ''' + steps + 'return version;\n}\n' + method(migration, 'executeTimed') + '\n' + method(migration, 'executeMigrationStatement') + '\n}\n')
    doubles = {
        'me/s0nd3r/rustgram/core/RustEventDispatcher.java': '''
            package me.s0nd3r.rustgram.core;
            public class RustEventDispatcher {
                public static long generation=1;
                public static long captureStorageGeneration(int account){return generation;}
                public static boolean isStorageGenerationCurrent(int account,long value){return value!=0 && value==generation;}
            }
        ''',
        'org/telegram/messenger/AndroidUtilities.java': '''
            package org.telegram.messenger;
            public class AndroidUtilities {
                public static final java.util.ArrayList<Runnable> ui=new java.util.ArrayList<>();
                public static void runOnUIThread(Runnable r){ui.add(r);}
            }
        ''',
        'org/telegram/messenger/MessagesController.java': '''
            package org.telegram.messenger;
            public class MessagesController {
                public static boolean enabled=true;
                public static MessagesController getMainSettings(int a){return new MessagesController();}
                public boolean getBoolean(String k,boolean d){return enabled;}
            }
        ''',
        'org/telegram/messenger/MessageObject.java': '''
            package org.telegram.messenger;
            public class MessageObject {public static long getDialogId(Object m){return 1;}}
        ''',
        'org/telegram/messenger/voip/VoIPService.java': '''
            package org.telegram.messenger.voip;
            public class VoIPService {public static Object getSharedInstance(){return null;}}
        ''',
        'android/text/TextUtils.java': '''
            package android.text;
            public class TextUtils {public static String join(String s,Object o){return "";}}
        ''',
        'org/telegram/tgnet/TLRPC.java': '''
            package org.telegram.tgnet;
            public class TLRPC {
                public static class User {} public static class Chat {}
                public static class Message extends TLObject {
                    public Object peer_id=new Object(); public int id=2,date=3;
                    public int getObjectSize(){return 4;}
                    public void serializeToStream(OutputSerializedData s){s.writeInt32(id);}
                    public static Message TLdeserialize(InputSerializedData s,int id,boolean e){return new TL_messageEmpty();}
                }
                public static class TL_messageEmpty extends Message {}
            }
        ''',
        'org/telegram/tgnet/tl/TL_feed.java': '''
            package org.telegram.tgnet.tl;
            import org.telegram.tgnet.*;
            public class TL_feed {
                public static class FeedPosition extends TLObject {
                    public Object peer=new Object(); public boolean fail;
                    public int getObjectSize(){return 4;}
                    public void serializeToStream(OutputSerializedData s){if(fail)throw new IllegalStateException("metadata serialization");s.writeInt32(1);}
                    public static FeedPosition TLdeserialize(InputSerializedData s,int c,boolean e){return new FeedPosition();}
                }
            }
        ''',
    }
    for name, text in doubles.items():
        write(root, 'fixtures/' + name, text)
    return list((root / 'fixtures').rglob('*.java'))


def main():
    with tempfile.TemporaryDirectory(prefix='rustgram-upstream117-') as temp:
        root = Path(temp)
        test_sources = sources(root)
        test_sources += [REPO / 'Tools/tests/upstream_117_storage/Storage117Test.java',
                         REPO / 'Tools/tests/native_buffer_ownership/NativeBufferOwnershipTest.java']
        # Reuse the production JNI builder, supplying only service-specific doubles.
        import native_buffer_ownership as host
        old_utilities = host.STUBS['org/telegram/messenger/Utilities.java']
        old_application = host.STUBS['org/telegram/messenger/ApplicationLoader.java']
        host.STUBS['org/telegram/messenger/Utilities.java'] = old_utilities.replace(
            'public final class Utilities {', 'public final class Utilities { public interface Callback<T>{void run(T value);}')
        host.STUBS['org/telegram/messenger/ApplicationLoader.java'] = old_application.replace(
            'public final class ApplicationLoader {', 'public final class ApplicationLoader { public static boolean mainInterfacePaused=true;')
        classes, library = build(root, test_sources)
        subprocess.run(['java', '-Xcheck:jni', '-cp', str(classes),
                        'org.telegram.messenger.Storage117Test', str(library), str(root)], check=True)


if __name__ == '__main__':
    main()
