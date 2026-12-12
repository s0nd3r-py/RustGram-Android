#!/usr/bin/env python3
"""Run production history merge against sends racing a history response."""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
with tempfile.TemporaryDirectory(prefix="rustgram-pending-") as directory:
    tmp = Path(directory)
    stub = tmp / "org/telegram/messenger/MessageObject.java"
    stub.parent.mkdir(parents=True)
    stub.write_text("""
package org.telegram.messenger;
public class MessageObject {
 public static class Owner {public int date,send_state;}
 public Owner messageOwner=new Owner(); public boolean isDateObject; int id;long dialog;
 public MessageObject(int id,long dialog,int date,int state){this.id=id;this.dialog=dialog;messageOwner.date=date;messageOwner.send_state=state;}
 public int getId(){return id;} public long getDialogId(){return dialog;}
}
""")
    test = tmp / "PendingTest.java"
    test.write_text("""
import java.util.*;import org.telegram.messenger.MessageObject;
import me.s0nd3r.rustgram.core.RustPendingMessages;
public class PendingTest {
 static MessageObject m(int id,long did,int date,int state){return new MessageObject(id,did,date,state);}
 public static void main(String[] args){
  ArrayList<MessageObject> loaded=new ArrayList<>(Arrays.asList(m(3,10,99,0),m(2,10,98,0)));
  MessageObject queued=m(-1,10,100,1),failed=m(-2,10,101,2),older=m(-3,10,97,1);
  ArrayList<MessageObject> visible=new ArrayList<>(Arrays.asList(queued,failed,older,m(-4,20,102,1),m(4,10,103,0),m(-5,10,103,0)));
  ArrayList<MessageObject> merged=RustPendingMessages.retain(loaded,visible,10);
  if(loaded.size()!=2)throw new AssertionError("source mutated");
  if(merged.size()!=5||merged.get(0)!=failed||merged.get(1)!=queued||merged.get(4)!=older)throw new AssertionError("pending/order/scope");
  if(RustPendingMessages.retain(merged,visible,10)!=merged)throw new AssertionError("duplicate allocation");
  if(RustPendingMessages.retain(loaded,new ArrayList<>(),10)!=loaded)throw new AssertionError("empty allocation");
  System.out.println("Pending history merge passed: sends racing reload, failed sends, ordering, deduplication and dialog isolation");
 }
}
""")
    subprocess.run(["javac", "-d", directory, str(stub), str(test), str(ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustPendingMessages.java")], check=True)
    subprocess.run(["java", "-cp", directory, "PendingTest"], check=True)
