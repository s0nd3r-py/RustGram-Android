#!/usr/bin/env python3
"""Compile/run extracted production anchoring, follow policy and layout wrapper.

Run: python3 Tools/tests/chat_interaction_anchor.py (JDK 17+).
Uses small data/view stubs; Android RecyclerView fill/album rendering, animation
timing and actual incoming notification delivery remain device checks.
"""

from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
chat_path = JAVA / "org/telegram/ui/ChatActivity.java"
chat = chat_path.read_text()
linear = (JAVA / "androidx/recyclerview/widget/LinearLayoutManager.java").read_text()


def block(source, signature):
    start = source.index(signature)
    body = source.index("{", start)
    depth = 1
    end = body + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


methods = "\n".join(block(chat, signature) for signature in (
    "public boolean hasTextSelection()",
    "private void releaseInteractionAnchor()",
    "private boolean isInteractionMessagePresent(",
    "private boolean hasMessageInteraction()",
    "private MessageObject getInteractionTextMessage()",
    "private MessageObject getInteractionAnchorMessage()",
    "private void captureInteractionAnchor()",
    "private boolean applyInteractionAnchorToLayout(",
    "private void applyNewsAnchorToLayout(",
))
fields = chat[chat.index("    private int interactionAnchorMessageId;"):chat.index("    // The post opened from News:")]
layout_source = block(chat, "chatLayoutManager = new GridLayoutManagerFixed(")
layout_methods = "\n".join(block(layout_source, signature) for signature in (
    "public void setNeedFixGap(boolean value)",
    "public void scrollToPositionWithOffset(int position, int offset, boolean bottom)",
    "public void scrollToPosition(int position)",
    "public void smoothScrollToPosition(RecyclerView recyclerView, RecyclerView.State state, int position)",
    "public void onLayoutChildren(RecyclerView.Recycler recycler, RecyclerView.State state)",
))
process = block(chat, "private void processNewMessages(ArrayList<MessageObject> arr, final boolean animatedFromBottom)")
follow_start = process.index("                    if (hasFromMe) {")
follow_end = process.index("                } else {\n                    MessageObject scrollToMessage", follow_start)
follow = process[follow_start:follow_end]
assert process.index("captureInteractionAnchor();") < process.index("messages.add(placeToPaste, obj);")
popup_start = chat.index("            final ActionBarPopupWindow messagePopupWindow = scrimPopupWindow;")
popup_end = chat.index("            scrimPopupWindow.setPauseNotifications(true);", popup_start)
popup = chat[popup_start:popup_end]
deleted = block(chat, "private void processDeletedMessages(ArrayList<Integer> markAsDeletedMessages, long channelId, boolean sent, boolean thanos)")
deletion_start = deleted.index("        final long deletedDialogId =")
deletion_end = deleted.index("        if (replyingMessageObject", deletion_start)
deletion = deleted[deletion_start:deletion_end]
pending = block(linear, "public void setPendingScrollPositionNoLayout(")
geometry_start = linear.index("        if (mPendingScrollPositionBottom) {", linear.index("// override layout from end values"))
geometry_end = linear.index("        return true;", geometry_start)
geometry = linear[geometry_start:geometry_end]

# These lifecycle integration sites are too large for a small host harness.
assert "releaseInteractionAnchor();" in block(chat, "public void onFragmentDestroy()")
assert "releaseInteractionAnchor();" in block(chat, "public void clearSelectionMode(boolean")
assert "markAsDeletedMessages.contains(interactionAnchorMessageId)" in block(chat, "private void processDeletedMessages(ArrayList<Integer> markAsDeletedMessages, long channelId, boolean sent, boolean thanos)")
assert "interactionAnchorPopupMessage = null;" in block(chat, "private void processDeletedMessages(ArrayList<Integer> markAsDeletedMessages, long channelId, boolean sent, boolean thanos)")

support = r'''
import java.util.*;
class MessageObject {
    final int id; final long dialog, group; final int height; boolean deleted;
    MessageObject(int id,long dialog,long group,int height) { this.id=id;this.dialog=dialog;this.group=group;this.height=height; }
    int getId(){return id;} long getDialogId(){return dialog;} long getGroupId(){return group;}
}
class Sparse<T> {
    LinkedHashMap<Integer,T> map=new LinkedHashMap<>();
    T get(int id){return map.get(id);} void put(int id,T value){map.put(id,value);}
    int size(){return map.size();} T valueAt(int i){return new ArrayList<>(map.values()).get(i);}
    int indexOfKey(int id){return new ArrayList<>(map.keySet()).indexOf(id);} void clear(){map.clear();}
}
class View {
    int top,height; View(int top,int height){this.top=top;this.height=height;}
    int getTop(){return top;} int getBottom(){return top+height;}
}
class ChatMessageCell extends View {
    MessageObject message;
    ChatMessageCell(MessageObject m,int top){super(top,m.height);message=m;}
    MessageObject getMessageObject(){return message;}
}
class ListView {
    ArrayList<View> children=new ArrayList<>(); int paddingTop=24,paddingBottom=20,height=600;
    int getChildCount(){return children.size();} View getChildAt(int i){return children.get(i);}
    int getPaddingTop(){return paddingTop;} int getPaddingBottom(){return paddingBottom;} int getHeight(){return height;}
    boolean isFastScrollAnimationRunning(){return false;}
}
class Selection {
    boolean mode; int id; ChatMessageCell cell;
    boolean isInSelectionMode(){return mode;} ChatMessageCell getSelectedCell(){return cell;}
    boolean isSelected(MessageObject m){return m!=null&&m.id==id;}
}
class ActionBarPopupWindow {
    Runnable listener; boolean closing;
    void setOnDismissListener(Runnable listener){this.listener=listener;}
    void startDismiss(){closing=true;} void completeDismiss(){listener.run();}
}
class Adapter { boolean isFiltered; int messagesStartRow=2,notifications; void notifyDataSetChanged(boolean b){notifications++;} }
class BuildVars { static boolean DEBUG_PRIVATE_VERSION; }
class FileLog { static int errors; static void e(Exception e){errors++;} }
class AndroidUtilities { static int dp(int x){return x;} static void runOnUIThread(Runnable r){r.run();} }
class RecyclerView {
    Object getContext(){return this;}
    static class Recycler {} static class State { boolean preLayout; State(boolean p){preLayout=p;} }
}
class LinearSmoothScrollerCustom {
    static final int POSITION_MIDDLE=3; final Object context; final int mode; int target;
    LinearSmoothScrollerCustom(Object context,int mode){this.context=context;this.mode=mode;}
    void setTargetPosition(int position){target=position;}
}
class ChatActivitySideControlsButtonsLayout {
    static final int BUTTON_PAGE_DOWN=0; int count;
    void setButtonCount(int button,int count,boolean animate){this.count=count;}
}
class Orientation {
    int start=24,end=580;
    int getStartAfterPadding(){return start;} int getEndAfterPadding(){return end;}
}
class Saved {void invalidateAnchor(){}}
class AnchorInfo {int mCoordinate;}
class LinearLayoutManager {
    int mPendingScrollPosition=-1,mPendingScrollPositionOffset;
    boolean mPendingScrollPositionBottom,needFixGap=true,throwLayout; int requestLayouts;
    Saved mPendingSavedState; Orientation mOrientationHelper=new Orientation(); Runnable layout;
    LinearSmoothScrollerCustom scroller;
    int getPaddingTop(){return mOrientationHelper.start;}
    void startSmoothScroll(LinearSmoothScrollerCustom scroller){this.scroller=scroller;}
    void setNeedFixGap(boolean b){needFixGap=b;}
    void scrollToPositionWithOffset(int p,int o,boolean b){mPendingScrollPosition=p;mPendingScrollPositionOffset=o;mPendingScrollPositionBottom=b;requestLayouts++;}
    void scrollToPosition(int p){scrollToPositionWithOffset(p,0,true);}
    void smoothScrollToPosition(RecyclerView rv,RecyclerView.State state,int p){scrollToPosition(p);}
    void onLayoutChildren(RecyclerView.Recycler r,RecyclerView.State s){if(throwLayout)throw new IllegalStateException("injected");layout.run();}
    __PENDING__
    int coordinate(){AnchorInfo anchorInfo=new AnchorInfo(); __GEOMETRY__ return anchorInfo.mCoordinate;}
}
'''.replace('__PENDING__', pending).replace('__GEOMETRY__', geometry)

fixture = r'''
public class AnchorFixture {
    long dialog_id=10,mergeDialogId=20;
    float chatListViewPaddingTop=57.5f; boolean scrollByTouch=true;
    ArrayList<MessageObject> messages=new ArrayList<>();
    @SuppressWarnings("unchecked") Sparse<MessageObject>[] messagesDict=new Sparse[]{new Sparse<MessageObject>(),new Sparse<MessageObject>()};
    @SuppressWarnings("unchecked") Sparse<MessageObject>[] selectedMessagesIds=new Sparse[]{new Sparse<MessageObject>(),new Sparse<MessageObject>()};
    ListView chatListView=new ListView(); Adapter chatAdapter=new Adapter(); Selection textSelectionHelper=new Selection();
    ActionBarPopupWindow scrimPopupWindow;
    int newsAnchorMessageId,newsAnchorTop=Integer.MIN_VALUE;
    static final int MODE_SCHEDULED=1;
    int chatMode,newUnreadMessageCount,prevSetUnreadCount,pageDownUpdates,followCalls;
    boolean firstLoading,paused,scrollToTopOnResume,forceScrollToTop,canShowPagedownButton;
    ChatActivitySideControlsButtonsLayout sideControlsButtonsLayout=new ChatActivitySideControlsButtonsLayout();
    static class Draft {boolean hasAdditionalHeight(){return false;}} Draft botDraftHeightController=new Draft();
    __FIELDS__
    __METHODS__
    class Layout extends LinearLayoutManager {
        private boolean fixGaps=true;
        __LAYOUT_METHODS__
    }
    Layout lm=new Layout();
    AnchorFixture(){lm.layout=this::place;}
    void updatePagedownButtonVisibility(boolean b){pageDownUpdates++;}
    void moveScrollToLastMessage(boolean skip){followCalls++;lm.scrollToPositionWithOffset(0,0,true);}
    void follow(boolean hasFromMe,int lastVisible,int diff,boolean hasDraftsReplaces){ __FOLLOW__ }
    void open(MessageObject message){scrimPopupWindow=new ActionBarPopupWindow(); __POPUP__ }
    void delete(ArrayList<Integer> markAsDeletedMessages,int loadIndex){
        __DELETION__
        for(int id:markAsDeletedMessages){MessageObject m=messagesDict[loadIndex].get(id);if(m!=null){m.deleted=true;messages.remove(m);chatAdapter.notifications++;}}
    }
    void insert(MessageObject m){messages.add(0,m);messagesDict[m.dialog==dialog_id?0:1].put(m.id,m);chatAdapter.notifications++;}
    ChatMessageCell visible(MessageObject m,int top){ChatMessageCell c=new ChatMessageCell(m,top);chatListView.children.add(c);return c;}
    void incoming(int id,int height,int lastVisible){captureInteractionAnchor();insert(new MessageObject(id,10,0,height));newUnreadMessageCount++;follow(false,lastVisible,0,false);}
    void pass(boolean pre){lm.onLayoutChildren(new RecyclerView.Recycler(),new RecyclerView.State(pre));}
    // Small deterministic fill surrogate; production decides index, coordinate and gap policy.
    void place(){
        if(lm.mPendingScrollPosition<0)return;
        int index=lm.mPendingScrollPosition-chatAdapter.messagesStartRow;
        if(index<0||index>=messages.size())return;
        MessageObject m=messages.get(index); int top=lm.coordinate();
        if(lm.mPendingScrollPositionBottom)top-=m.height;
        if(lm.needFixGap){int total=messages.stream().mapToInt(x->x.height).sum();if(total<chatListView.height-44)top=580-m.height;}
        for(View v:chatListView.children)if(v instanceof ChatMessageCell&&((ChatMessageCell)v).message.id==m.id&&((ChatMessageCell)v).message.dialog==m.dialog)v.top=top;
    }
    static int checks;
    static void check(boolean b,String why){checks++;if(!b)throw new AssertionError(why);}
    static MessageObject msg(int id,int height){return new MessageObject(id,10,0,height);}
    static void bursts(){
        for(int height:new int[]{48,900})for(int top:new int[]{28,410})for(int last:new int[]{0,8}){
            AnchorFixture f=new AnchorFixture();MessageObject target=msg(42,height);f.insert(target);ChatMessageCell cell=f.visible(target,top);f.open(target);
            f.incoming(100,32,last);f.incoming(101,140,last);f.incoming(102,60,last);
            check(f.messages.size()==4&&f.chatAdapter.notifications==4,"insertion/adapter updates continue");
            check(f.newUnreadMessageCount==3&&f.sideControlsButtonsLayout.count==3&&f.pageDownUpdates==3,"counter and page-down continue");
            check(f.followCalls==0,"menu suppresses automatic follow at bottom/scrolled");
            f.pass(true);f.pass(false);f.pass(false);f.pass(false);
            check(f.lm.mPendingScrollPosition==5,"new adapter index includes three inserts and header rows");
            check(cell.top==top,"burst and repeated idle layouts preserve short/tall top");
            check(f.lm.requestLayouts==0,"pre-layout anchoring never requests layout");
            check(f.lm.needFixGap,"gap policy restored after each pass");
        }
        System.out.println("PASS bursts: bottom/scrolled x short/tall x near-top/lower + predictive/final/idle layouts");
    }
    static void selections(){
        AnchorFixture f=new AnchorFixture();MessageObject a=msg(1,48),b=msg(2,56);f.insert(a);f.insert(b);
        f.visible(a,320);ChatMessageCell cell=f.visible(b,260);f.selectedMessagesIds[0].put(a.id,a);f.selectedMessagesIds[0].put(b.id,b);
        f.textSelectionHelper.mode=true;f.textSelectionHelper.id=b.id;f.textSelectionHelper.cell=cell;
        f.incoming(90,70,0);check(f.interactionAnchorMessageId==2,"word selection wins over another selected row");
        f.textSelectionHelper.cell=null;f.pass(true);f.pass(false);check(cell.top==260,"detached text cell retains identity during layout");
        f.incoming(91,50,0);f.pass(false);check(cell.top==260&&f.followCalls==0,"detached selection survives another actual data insertion");
        f.textSelectionHelper.mode=false;f.selectedMessagesIds[0].clear();f.pass(false);check(!f.interactionAnchorPending,"selection exit clears anchor");
        f.incoming(92,40,0);check(f.followCalls==1&&f.newUnreadMessageCount==0,"selection exit resumes normal follow");
        AnchorFixture n=new AnchorFixture();n.textSelectionHelper.mode=true;n.textSelectionHelper.cell=null;n.incoming(1,60,0);n.pass(false);
        check(n.followCalls==1&&!n.interactionAnchorPending,"selection with no cell or stored identity is null-safe");
        AnchorFixture multi=new AnchorFixture();MessageObject selected=msg(8,80);multi.insert(selected);ChatMessageCell selectedCell=multi.visible(selected,330);multi.selectedMessagesIds[0].put(8,selected);
        multi.incoming(9,45,0);multi.pass(false);multi.pass(false);check(selectedCell.top==330&&multi.followCalls==0,"multiselect without popup/text selection anchors");
        System.out.println("PASS ordinary text/multiselect: priority, temporarily detached/null cell, selection exit then normal follow");
    }
    static void albumsAndIdentity(){
        AnchorFixture f=new AnchorFixture();MessageObject a=new MessageObject(1,10,77,110),b=new MessageObject(2,10,77,110),other=new MessageObject(2,20,77,110);
        f.insert(a);f.insert(b);f.insert(other);ChatMessageCell otherCell=f.visible(other,70),aCell=f.visible(a,240),bCell=f.visible(b,350);f.open(b);
        f.incoming(90,60,0);check(f.interactionAnchorMessageId==2&&f.interactionAnchorDialogId==10,"album exact target beats visible sibling and same id in merged dialog");
        MessageObject replacement=new MessageObject(2,10,77,110);f.messages.set(f.messages.indexOf(b),replacement);f.messagesDict[0].put(2,replacement);
        f.pass(false);check(bCell.top==350&&otherCell.top==70&&aCell.top==240,"updated dictionary object resolves exact dialog/id, not cached object/index");
        AnchorFixture g=new AnchorFixture();g.insert(a);g.insert(b);ChatMessageCell sibling=g.visible(a,215);g.open(b);
        g.incoming(92,65,0);g.pass(false);check(g.interactionAnchorMessageId==1&&sibling.top==215,"offscreen album target anchors visible sibling identity");
        g.messages.remove(a);g.pass(false);check(!g.interactionAnchorPending,"missing album anchor releases instead of anchoring next row");
        AnchorFixture stale=new AnchorFixture();MessageObject target=msg(13,90);stale.insert(target);stale.visible(target,300);stale.open(target);stale.incoming(14,50,0);
        stale.messagesDict[0].put(13,new MessageObject(13,99,0,90));stale.pass(false);check(!stale.interactionAnchorPending,"stale dictionary with wrong dialog rejected");
        System.out.println("PASS albums/identity: exact member, visible sibling fallback, object replacement, merged-dialog collision, removed/stale anchor");
    }
    static void popupAndDeletion(){
        AnchorFixture f=new AnchorFixture();MessageObject target=msg(7,90);f.insert(target);ChatMessageCell c=f.visible(target,340);f.open(target);ActionBarPopupWindow popup=f.scrimPopupWindow;
        f.textSelectionHelper.mode=true;f.textSelectionHelper.cell=c;f.textSelectionHelper.id=7;
        f.incoming(8,30,0);popup.startDismiss();f.scrimPopupWindow=null;f.textSelectionHelper.mode=false;f.textSelectionHelper.cell=null;
        f.incoming(9,60,0);f.pass(false);check(c.top==340&&f.followCalls==0,"popup word-selection dismissal keeps anchor throughout exit");
        popup.completeDismiss();check(f.interactionAnchorPopupWindow==null&&!f.interactionAnchorPending,"actual dismissal completion releases");
        f.incoming(10,35,0);check(f.followCalls==1,"dismissal then incoming follows normally");
        AnchorFixture d=new AnchorFixture();MessageObject deleted=msg(22,70);d.insert(deleted);d.visible(deleted,400);d.open(deleted);d.incoming(23,30,0);
        d.delete(new ArrayList<>(List.of(22)),0);check(!d.interactionAnchorPending&&d.interactionAnchorPopupMessage==null,"production deletion hook immediately clears anchor and popup target");
        d.pass(false);check(!d.interactionAnchorPending,"deleted target stays released through layout");
        d.incoming(24,40,0);check(d.followCalls==1,"deleted selection no longer suppresses normal follow");
        AnchorFixture merged=new AnchorFixture();MessageObject main=msg(51,60),sameId=new MessageObject(51,20,0,60);merged.insert(main);merged.insert(sameId);merged.visible(main,310);merged.open(main);merged.incoming(52,40,0);
        merged.delete(new ArrayList<>(List.of(51)),1);merged.pass(false);check(merged.interactionAnchorMessageId==51&&merged.interactionAnchorDialogId==10,"deleting same id in merged dialog preserves main-dialog interaction");
        AnchorFixture replacement=new AnchorFixture();MessageObject a=msg(31,80),b=msg(32,80);replacement.insert(a);replacement.insert(b);replacement.visible(a,300);replacement.visible(b,210);replacement.open(a);
        ActionBarPopupWindow old=replacement.scrimPopupWindow;replacement.incoming(33,30,0);replacement.open(b);old.completeDismiss();replacement.incoming(34,30,0);replacement.pass(false);
        check(replacement.interactionAnchorMessageId==32,"older popup completion cannot release newer popup's anchor");
        System.out.println("PASS popup word selection: exit lifetime, dismissal then follow, deleted target then follow, overlapping popup ownership");
    }
    static void gapsAndNavigation(){
        for(boolean gap:new boolean[]{false,true})for(boolean debug:new boolean[]{false,true}){
            AnchorFixture f=new AnchorFixture();MessageObject target=msg(5,55);f.insert(target);f.visible(target,360);f.open(target);f.incoming(6,35,0);
            f.newsAnchorMessageId=5;f.newsAnchorTop=70;f.lm.setNeedFixGap(gap);BuildVars.DEBUG_PRIVATE_VERSION=debug;
            f.pass(false);check(f.lm.needFixGap==gap&&f.lm.coordinate()==360,"interaction precedes news and restores exact enclosing gap policy");
            f.lm.throwLayout=true;boolean threw=false;try{f.pass(false);}catch(IllegalStateException expected){threw=true;}
            check(threw==debug&&f.lm.needFixGap==gap,"debug throw/release catch restores gap policy in finally");
            f.lm.throwLayout=false;f.lm.scrollToPositionWithOffset(4,7,false);check(!f.interactionAnchorPending,"explicit reply/page-down offset navigation cancels pending anchor");
            check(f.lm.mPendingScrollPositionOffset==40&&!f.lm.mPendingScrollPositionBottom,"existing top offset subtracts physical padding, adds chat padding and truncates");
            f.lm.scrollToPositionWithOffset(4,7,true);check(f.lm.mPendingScrollPositionOffset==7&&f.lm.mPendingScrollPositionBottom,"existing bottom offset remains unchanged");
            f.captureInteractionAnchor();f.lm.scrollToPosition(3);check(!f.interactionAnchorPending,"explicit position navigation cancels anchor");
            f.captureInteractionAnchor();RecyclerView recycler=new RecyclerView();f.lm.smoothScrollToPosition(recycler,new RecyclerView.State(false),2);check(!f.interactionAnchorPending,"explicit smooth navigation cancels anchor");
            check(!f.scrollByTouch&&f.lm.scroller.target==2&&f.lm.scroller.mode==LinearSmoothScrollerCustom.POSITION_MIDDLE&&f.lm.scroller.context==recycler,"existing custom middle-target smooth scroller preserved");
            f.captureInteractionAnchor();f.follow(true,8,0,false);check(f.followCalls==1&&!f.interactionAnchorPending,"explicit outgoing send still follows");
        }
        BuildVars.DEBUG_PRIVATE_VERSION=false;
        System.out.println("PASS gap policy/news precedence: both prior policies, normal/exception passes; explicit send/offset/position/smooth navigation");
    }
    public static void main(String[] args){bursts();selections();albumsAndIdentity();popupAndDeletion();gapsAndNavigation();System.out.println("PASS "+checks+" assertions over extracted production code");}
}
'''
fixture = fixture.replace('__FIELDS__', fields).replace('__METHODS__', methods).replace('__LAYOUT_METHODS__', layout_methods).replace('__FOLLOW__', follow).replace('__POPUP__', popup).replace('__DELETION__', deletion)

parser = r'''
import java.nio.file.*;
import java.util.*;
import javax.tools.*;
import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
class ParseChat {
    public static void main(String[] args) throws Exception {
        JavaCompiler compiler=ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics=new DiagnosticCollector<>();
        try(StandardJavaFileManager files=compiler.getStandardFileManager(diagnostics,null,null)) {
            JavacTask task=(JavacTask)compiler.getTask(null,files,diagnostics,List.of("-proc:none"),null,files.getJavaFileObjects(Path.of(args[0])));
            int[] managers={0};
            for(CompilationUnitTree unit:task.parse())new TreeScanner<Void,Void>() {
                @Override public Void visitNewClass(NewClassTree tree,Void unused) {
                    if(tree.getIdentifier().toString().equals("GridLayoutManagerFixed")&&tree.getClassBody()!=null) {
                        managers[0]++;
                        Set<String> signatures=new HashSet<>();
                        for(Tree member:tree.getClassBody().getMembers())if(member instanceof MethodTree method) {
                            String signature=method.getName()+method.getParameters().stream().map(p->p.getType().toString()).toList().toString();
                            if(!signatures.add(signature))throw new AssertionError("duplicate anonymous LM method: "+signature);
                        }
                    }
                    return super.visitNewClass(tree,unused);
                }
            }.scan(unit,null);
            if(managers[0]!=1)throw new AssertionError("expected exactly one actual anonymous GridLayoutManagerFixed, got "+managers[0]);
        }
        for(Diagnostic<?> d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)throw new AssertionError(d.toString());
        System.out.println("PASS full ChatActivity.java javac syntax parse (no dependency/type analysis)");
        System.out.println("PASS actual anonymous GridLayoutManagerFixed has no duplicate method signatures");
    }
}
'''

temp_root = os.environ.get("RUNNER_TEMP") or os.environ.get("TMPDIR") or tempfile.gettempdir()
with tempfile.TemporaryDirectory(prefix="chat-interaction-anchor-", dir=temp_root) as directory:
    tmp = Path(directory)
    (tmp / "AnchorFixture.java").write_text(support + fixture)
    (tmp / "ParseChat.java").write_text(parser)
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(tmp), str(tmp / "AnchorFixture.java"), str(tmp / "ParseChat.java")], check=True)
    subprocess.run(["java", "-ea", "-cp", str(tmp), "AnchorFixture"], check=True)
    subprocess.run(["java", "-cp", str(tmp), "ParseChat", str(chat_path)], check=True)
    # The oracle must reject the exact duplicate-override failure missed by syntax-only parsing.
    insertion = chat.index("{", chat.index("chatLayoutManager = new GridLayoutManagerFixed(")) + 1
    for signature in (
        "public void scrollToPositionWithOffset(int position, int offset, boolean bottom)",
        "public void smoothScrollToPosition(RecyclerView recyclerView, RecyclerView.State state, int position)",
    ):
        duplicate = block(layout_source, signature)
        mutated = chat[:insertion] + "\n" + duplicate + "\n" + chat[insertion:]
        (tmp / "ChatActivity.java").write_text(mutated)
        rejected = subprocess.run(["java", "-cp", str(tmp), "ParseChat", str(tmp / "ChatActivity.java")], text=True, capture_output=True)
        name = signature.split("(")[0].split()[-1]
        assert rejected.returncode != 0 and "duplicate anonymous LM method: " + name in rejected.stderr, rejected.stdout + rejected.stderr
    overload = "public void scrollToPositionWithOffset(int position, int offset) {}"
    (tmp / "ChatActivity.java").write_text(chat[:insertion] + "\n" + overload + "\n" + chat[insertion:])
    accepted = subprocess.run(["java", "-cp", str(tmp), "ParseChat", str(tmp / "ChatActivity.java")], text=True, capture_output=True)
    assert accepted.returncode == 0, accepted.stdout + accepted.stderr
    print("PASS anonymous-LM signature controls: both duplicate overrides rejected, distinct overload accepted", flush=True)
