#!/usr/bin/env python3
"""Compile the actual sendMessage hook prefix with JVM boundary stubs.

Only the continuation after the hook is replaced with a send recorder. This
checks text/entity identity at that boundary, not serialization or Android UI.
"""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
source = (ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/SendMessagesHelper.java").read_text()
start = source.index("        String message = sendMessageParams.message;", source.index("public void sendMessage(SendMessageParams sendMessageParams)"))
end = source.index("        String caption = sendMessageParams.caption;", start)
prefix = source[start:end]

STUBS = {
    "me/s0nd3r/rustgram/core/RustPluginHookOutcome.java": """
package me.s0nd3r.rustgram.core;
public record RustPluginHookOutcome(boolean cancelled, boolean modified, String text) {
 public boolean getCancelled(){return cancelled;}
 public boolean getModified(){return modified;}
 public String getText(){return text;}
}
""",
    "me/s0nd3r/rustgram/core/RustPluginController.java": """
package me.s0nd3r.rustgram.core;
public class RustPluginController {
 public static RustPluginHookOutcome outcome;
 public static int calls;
 public static String input;
 public static RustPluginHookOutcome onSendMessageHook(String text){calls++;input=text;return outcome;}
}
""",
    "MessageHookTest.java": r'''
import java.util.*;
import me.s0nd3r.rustgram.core.*;
public class MessageHookTest {
 static class Entity {
  final String type; final int offset, length; final long documentId;
  Entity(String t,int o,int l,long d){type=t;offset=o;length=l;documentId=d;}
 }
 static class Params {
  String message; ArrayList<Entity> entities;
  Params(String m,ArrayList<Entity> e){message=m;entities=e;}
 }
 static int sent, cases;
 static String wireText;
 static ArrayList<Entity> wireEntities;
 static void send(Params sendMessageParams) {
''' + prefix + r'''
  sent++; wireText=message; wireEntities=sendMessageParams.entities;
 }
 static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);}
 static void run(String text,ArrayList<Entity> entities,RustPluginHookOutcome outcome,String expected,boolean cancelled) {
  Params p=new Params(text,entities);
  Entity[] original=entities==null?null:entities.toArray(new Entity[0]);
  RustPluginController.outcome=outcome; RustPluginController.calls=0; sent=0;
  send(p); cases++;
  check(sent==(cancelled?0:1),"send/cancellation: "+text);
  check(RustPluginController.calls==((text==null||text.isEmpty())?0:1),"hook invocation");
  if(text!=null&&!text.isEmpty())check(Objects.equals(RustPluginController.input,text),"original hook input");
  check(Objects.equals(p.message,expected),"params text: "+text);
  check(p.entities==entities,"params entity list identity");
  if(!cancelled){check(Objects.equals(wireText,expected),"local continuation text");check(wireEntities==entities,"wire entity list identity");}
  if(original!=null){
   check(entities.size()==original.length,"entity count");
   for(int i=0;i<original.length;i++)check(entities.get(i)==original[i],"entity/document identity");
  }
 }
 public static void main(String[] args) {
  String emoji="\uD83E\uDDE9";
  for(String text:List.of("${name} "+emoji,emoji+" ${name}","${name} "+emoji+" ${name}")) {
   int offset=text.indexOf(emoji);
   Entity custom=new Entity("customemoji",offset,2,987654321012345678L);
   Entity bold=new Entity("bold",0,text.length(),0);
   ArrayList<Entity> entities=new ArrayList<>(List.of(custom,bold));
   run(text,entities,new RustPluginHookOutcome(false,true,text.replace("${name}","Ada Lovelace")),text,false);
   check(custom.offset==offset&&custom.length==2&&custom.documentId==987654321012345678L,"customemoji UTF16/document");
   check(text.substring(custom.offset,custom.offset+custom.length).equals(emoji),"UTF16 slice");
   run(text,entities,new RustPluginHookOutcome(true,true,"changed"),text,true);
  }
  // A supplementary character before the custom emoji occupies two UTF-16 units.
  String rich="\uD83D\uDE80 ${name} "+emoji;
  run(rich,new ArrayList<>(List.of(new Entity("customemoji",rich.indexOf(emoji),2,42))),new RustPluginHookOutcome(false,true,"Ada "+emoji),rich,false);
  run("${name}",new ArrayList<>(List.of(new Entity("bold",0,7,0))),new RustPluginHookOutcome(false,true,"Ada"),"${name}",false);
  for(ArrayList<Entity> entities:Arrays.<ArrayList<Entity>>asList(null,new ArrayList<>())) {
   run("${name}",entities,new RustPluginHookOutcome(false,true,"Ada"),"Ada",false);
   run("plain",entities,new RustPluginHookOutcome(true,true,"changed"),"plain",true);
   run("plain",entities,new RustPluginHookOutcome(true,false,"plain"),"plain",true);
   run("plain",entities,new RustPluginHookOutcome(false,false,"ignored"),"plain",false);
   run("plain",entities,null,"plain",false);
  }
  run("",null,new RustPluginHookOutcome(true,true,"changed"),"",false);
  run(null,null,new RustPluginHookOutcome(true,true,"changed"),null,false);
  System.out.println("PASS message hook: "+cases+" cases; original source prefix compiled; rich text, UTF16, document/list identity, plain edits and cancellation");
 }
}
''',
}

with tempfile.TemporaryDirectory(prefix="rustgram-message-hook-") as directory:
    tmp = Path(directory)
    paths = []
    for name, text in STUBS.items():
        path = tmp / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        paths.append(str(path))
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", directory, *paths], check=True)
    subprocess.run(["java", "-cp", directory, "MessageHookTest"], check=True)
