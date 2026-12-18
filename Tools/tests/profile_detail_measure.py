#!/usr/bin/env python3
"""Execute TextDetailCell's production constructor/measurement with host stubs.

The fake TextView has deterministic glyph widths/line metrics and FrameLayout
implements child measure specs and gravity. This checks wrapping, height budgets,
anchoring and reserved widths, not Android font rasterization or device clipping.
APK compilation and visual checks belong to the Android validation run.
Set TEXT_DETAIL_CELL_SOURCE to exercise another revision of the Java source.
"""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SOURCE = Path(os.environ.get("TEXT_DETAIL_CELL_SOURCE", ROOT / "TMessagesProj/src/main/java/org/telegram/ui/Cells/TextDetailCell.java"))
source = SOURCE.read_text()


def method(signature):
    start = source.index(signature)
    opening = source.index("{", start)
    depth = 1
    end = opening + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


fields = source[source.index("    public final SpoilersTextView"):source.index("    public TextDetailCell(Context context)")]
constructor = method("    public TextDetailCell(Context context, int horizPadding,").replace("public TextDetailCell(", "public Cell(")
production = "\n".join([
    fields, constructor,
    method("    protected void onMeasure("),
    method("    public void setTextAndValue(CharSequence text, CharSequence value, boolean divider)"),
    method("    public void setTextAndValue(CharSequence text, CharSequence value, CharSequence value2, boolean divider)"),
    method("    public void setImage(Drawable drawable, CharSequence imageContentDescription)"),
    method("    public boolean hasImage()"),
]).replace("TextDetailCell.this", "Cell.this")

HARNESS = r"""
import java.util.*;

public class ProfileDetailMeasureTest {
    static float density = 1, metrics = 1;
    static int dp(float n) { return (int) Math.ceil(n * density); }
    static class Context {}
    static class Drawable {}
    static class Color { static final int TRANSPARENT = 0; }
    static class Gravity {
        static final int LEFT=3, RIGHT=5, BOTTOM=80, CENTER_VERTICAL=16, END=0x800005;
        static final int VERTICAL_GRAVITY_MASK=112, HORIZONTAL_GRAVITY_MASK=7;
    }
    static class HapticFeedbackConstants { static final int LONG_PRESS=0, FLAG_IGNORE_VIEW_SETTING=0; }
    static class TypedValue { static final int COMPLEX_UNIT_DIP=1; }
    static class TextUtils {
        enum TruncateAt { END }
        static boolean isEmpty(CharSequence s) { return s == null || s.length() == 0; }
    }
    static class LocaleController { static boolean isRTL; }
    static class Theme {
        static class ResourcesProvider {}
        static final int key_listSelector=0;
        static int getColor(int key, ResourcesProvider p) { return 0; }
        static Object createSimpleSelectorCircleDrawable(int size,int a,int b) { return null; }
    }
    static class ThemeBind {
        static Object of(int key) { return null; }
        static void selectorBackground(View v,Object a,Object b,Object c,Theme.ResourcesProvider p) {}
    }
    static class MeasureSpec {
        static final int UNSPECIFIED=0, EXACTLY=0x40000000, AT_MOST=0x80000000;
        static int makeMeasureSpec(int size,int mode) { return size | mode; }
        static int getSize(int spec) { return spec & 0x3fffffff; }
        static int getMode(int spec) { return spec & 0xc0000000; }
    }
    static class MarginLayoutParams {
        int width,height,leftMargin,rightMargin,topMargin,bottomMargin;
    }
    static class View {
        static final int GONE=8, VISIBLE=0, IMPORTANT_FOR_ACCESSIBILITY_NO=2, IMPORTANT_FOR_ACCESSIBILITY_YES=1;
        FrameLayout.LayoutParams params;
        int measuredWidth,measuredHeight,left,top,visibility=VISIBLE,minimumHeight;
        Object getLayoutParams() { return params; }
        int getMeasuredWidth() { return measuredWidth; }
        int getMeasuredHeight() { return measuredHeight; }
        int getVisibility() { return visibility; }
        void setVisibility(int v) { visibility=v; }
        void setMinimumHeight(int h) { minimumHeight=h; }
        void setImportantForAccessibility(int v) {}
        void setFocusable(boolean v) {}
        void setContentDescription(CharSequence s) {}
        void setBackground(Object v) {}
        void requestLayout() {}
        void setWillNotDraw(boolean b) {}
        void performHapticFeedback(int a,int b) {}
        static int resolveSize(int desired,int spec) {
            return MeasureSpec.getMode(spec)==MeasureSpec.EXACTLY ? MeasureSpec.getSize(spec)
                : MeasureSpec.getMode(spec)==MeasureSpec.AT_MOST ? Math.min(desired,MeasureSpec.getSize(spec)) : desired;
        }
        void measure(int w,int h) { onMeasure(w,h); }
        protected void onMeasure(int w,int h) { measuredWidth=resolveSize(0,w); measuredHeight=resolveSize(0,h); }
    }
    static class FrameLayout extends View {
        static class LayoutParams extends MarginLayoutParams { int gravity; }
        final ArrayList<View> children = new ArrayList<>();
        FrameLayout(Context c) {}
        void addView(View v,LayoutParams p) { v.params=p; children.add(v); }
        static int childSpec(int spec,int margins,int dimension) {
            int mode=MeasureSpec.getMode(spec), available=Math.max(0,MeasureSpec.getSize(spec)-margins);
            if (dimension>=0) return MeasureSpec.makeMeasureSpec(dimension,MeasureSpec.EXACTLY);
            if (mode==MeasureSpec.UNSPECIFIED) return MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED);
            return MeasureSpec.makeMeasureSpec(available,dimension==-1 && mode==MeasureSpec.EXACTLY ? MeasureSpec.EXACTLY : MeasureSpec.AT_MOST);
        }
        @Override protected void onMeasure(int w,int h) {
            int naturalWidth=0,naturalHeight=minimumHeight;
            for (View v:children) {
                if (v.visibility==GONE) continue;
                LayoutParams p=v.params;
                v.measure(childSpec(w,p.leftMargin+p.rightMargin,p.width),childSpec(h,p.topMargin+p.bottomMargin,p.height));
                naturalWidth=Math.max(naturalWidth,v.measuredWidth+p.leftMargin+p.rightMargin);
                naturalHeight=Math.max(naturalHeight,v.measuredHeight+p.topMargin+p.bottomMargin);
            }
            measuredWidth=resolveSize(naturalWidth,w); measuredHeight=resolveSize(naturalHeight,h);
        }
        void layoutChildren() {
            for (View v:children) {
                LayoutParams p=v.params;
                v.left=(p.gravity & Gravity.HORIZONTAL_GRAVITY_MASK)==Gravity.RIGHT
                    ? measuredWidth-p.rightMargin-v.measuredWidth : p.leftMargin;
                v.top=(p.gravity & Gravity.VERTICAL_GRAVITY_MASK)==Gravity.BOTTOM
                    ? measuredHeight-p.bottomMargin-v.measuredHeight : p.topMargin;
            }
        }
    }
    static class Span { void onClick(View v) {} }
    interface LinkListener { void accept(Span span); }
    static class TextView extends View {
        CharSequence text="";
        float textSize=16;
        int padLeft,padTop,padRight,padBottom, maxLines=Integer.MAX_VALUE, lines;
        boolean singleLine;
        void setText(CharSequence t) { text=t; }
        CharSequence getText() { return text; }
        void setLines(int n) { maxLines=n; }
        void setMaxLines(int n) { maxLines=n; }
        void setSingleLine(boolean b) { singleLine=b; }
        void setEllipsize(TextUtils.TruncateAt e) {}
        void setTextSize(int unit,float size) { textSize=size; }
        void setGravity(int g) {}
        void setPadding(int l,int t,int r,int b) { padLeft=l;padTop=t;padRight=r;padBottom=b; }
        void setOnLinkLongPressListener(LinkListener listener) {}
        int naturalHeight() { return lines * (int)Math.ceil(textSize*density*1.15*metrics)+padTop+padBottom; }
        @Override protected void onMeasure(int w,int h) {
            int glyph=(int)Math.ceil(textSize*density*.5), length=TextUtils.isEmpty(text)?0:text.length();
            int naturalWidth=length*glyph+padLeft+padRight;
            measuredWidth=resolveSize(naturalWidth,w);
            int contentWidth=Math.max(1,measuredWidth-padLeft-padRight);
            lines=singleLine ? 1 : Math.min(maxLines,Math.max(1,(length*glyph+contentWidth-1)/contentWidth));
            measuredHeight=resolveSize(naturalHeight(),h);
        }
    }
    static class SpoilersTextView extends TextView { SpoilersTextView(Context c,Theme.ResourcesProvider p) {} }
    static class LinkSpanDrawable {
        static class LinksTextView extends TextView {
            LinksTextView(Context c,Theme.ResourcesProvider p) {}
            protected int processColor(int c) { return c; }
            public int overrideColor() { return 0; }
        }
    }
    static class ImageView extends View {
        enum ScaleType { CENTER }
        Drawable drawable;
        ImageView(Context c) {}
        void setScaleType(ScaleType t) {}
        void setImageDrawable(Drawable d) { drawable=d; }
        Drawable getDrawable() { return drawable; }
    }
    static class LayoutHelper {
        static final int WRAP_CONTENT=-2, MATCH_PARENT=-1;
        static FrameLayout.LayoutParams createFrame(int w,int h,int gravity,float l,float t,float r,float b) {
            FrameLayout.LayoutParams p=new FrameLayout.LayoutParams();
            p.width=w<0?w:dp(w); p.height=h<0?h:dp(h); p.gravity=gravity;
            p.leftMargin=dp(l);p.topMargin=dp(t);p.rightMargin=dp(r);p.bottomMargin=dp(b);return p;
        }
        static FrameLayout.LayoutParams createFrameRelatively(int w,int h,int g,float s,float t,float e,float b) {
            return createFrame(w,h,(g & ~Gravity.END) | (LocaleController.isRTL?Gravity.LEFT:Gravity.RIGHT),
                LocaleController.isRTL?e:s,t,LocaleController.isRTL?s:e,b);
        }
    }
    static class Cell extends FrameLayout {
        void updateColors() {}
        int processColor(int c) { return c; }
        // PRODUCTION
    }
    static void require(boolean value,String message) { if (!value) throw new AssertionError(message); }
    static Cell cell(boolean textMulti,boolean valueMulti,int padding) {
        return new Cell(new Context(),padding,null,textMulti,valueMulti);
    }
    static void measure(Cell c,int width) {
        c.measure(MeasureSpec.makeMeasureSpec(dp(width),MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
        c.layoutChildren();
    }
    static void fits(Cell c) {
        for (TextView v:new TextView[]{c.textView,c.valueTextView,c.rightValueTextView}) {
            if (v.visibility==View.GONE || TextUtils.isEmpty(v.text)) continue;
            require(v.measuredHeight>=v.naturalHeight(),"text height constrained: "+v.text);
            require(v.top+v.measuredHeight<=c.measuredHeight,"text outside cell");
        }
        int titleBottom=c.textView.top+c.textView.measuredHeight;
        require(titleBottom<=c.valueTextView.top,"primary/secondary rows overlap");
        if (c.rightValueTextView.visibility!=View.GONE && !TextUtils.isEmpty(c.rightValueTextView.text)) {
            TextView a=c.valueTextView,b=c.rightValueTextView;
            require(titleBottom<=b.top,"title/right value overlap");
            require(LocaleController.isRTL ? b.left+b.measuredWidth+dp(8)<=a.left : a.left+a.measuredWidth+dp(8)<=b.left,"secondary values overlap");
        }
    }
    public static void main(String[] args) {
        int cases=0;
        for (float d:new float[]{1,2,3}) for (boolean rtl:new boolean[]{false,true}) {
            density=d;metrics=1;LocaleController.isRTL=rtl;
            Cell c=cell(false,false,18);
            c.setTextAndValue("+7 999 123 45 67","Телефон",false);measure(c,360);
            require(c.measuredHeight==dp(60),"normal baseline changed");fits(c);cases++;
            c.setTextAndValue("12 декабря 1990","Дата рождения",true);measure(c,360);
            require(c.measuredHeight==dp(60)+1,"divider baseline changed");fits(c);cases++;
            c.setTextAndValue("Очень длинное название профиля ".repeat(5),"Длинная подпись ".repeat(8),false);measure(c,180);
            require(c.textView.lines>1 && c.valueTextView.lines>1,"long text did not wrap");
            require(c.measuredHeight>dp(60),"wrapped cell did not grow");fits(c);cases++;
            c.setTextAndValue("Телефон","Мобильный",false);metrics=2;measure(c,360);
            require(c.measuredHeight>dp(60),"tall metrics did not grow");fits(c);metrics=1;cases++;
            for (boolean tm:new boolean[]{false,true}) for (boolean vm:new boolean[]{false,true}) {
                c=cell(tm,vm,23);
                c.setTextAndValue("Длинный заголовок ".repeat(4),"Основное значение ".repeat(5),"Правое значение ".repeat(8),false);
                c.setImage(new Drawable(),"action");measure(c,260);fits(c);
                require(c.rightValueTextView.lines>1,"long right value did not wrap");
                require(((c.valueTextView.params.gravity & Gravity.VERTICAL_GRAVITY_MASK)==Gravity.BOTTOM)==tm,"bottom anchor changed");
                for (TextView v:new TextView[]{c.textView,c.valueTextView,c.rightValueTextView}) {
                    require(rtl ? v.left>=dp(60) : v.left+v.measuredWidth<=c.measuredWidth-dp(60),"text overlaps icon");
                }
                int narrowHeight=c.measuredHeight;measure(c,260);fits(c);
                require(c.measuredHeight==narrowHeight,"repeat measure drifted");
                measure(c,500);fits(c);measure(c,260);fits(c);
                require(c.measuredHeight==narrowHeight,"width change did not restore geometry");
                if (tm) {
                    c.measure(MeasureSpec.makeMeasureSpec(dp(260),MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(narrowHeight+dp(100),MeasureSpec.EXACTLY));
                    c.layoutChildren();fits(c);
                    require(c.valueTextView.top+c.valueTextView.measuredHeight==c.measuredHeight-c.valueTextView.params.bottomMargin,"bottom anchor lost in taller parent");
                }
                c.setImage(null,null);c.setTextAndValue("Коротко","Подпись",false);measure(c,360);fits(c);
                require(c.measuredHeight==dp(60),"reuse did not restore baseline");
                require(c.valueTextView.params.leftMargin==dp(23) && c.valueTextView.params.rightMargin==dp(23),"stale icon/right-value margins");cases++;
            }
            c=cell(false,false,18);c.setImage(new Drawable(),null);measure(c,360);
            c.setImage(null,null);c.setTextAndValue("Имя","Подпись",false);measure(c,360);
            require(c.textView.params.leftMargin==dp(12) && c.textView.params.rightMargin==dp(12),"custom padding lost on icon removal");cases++;
            c.measure(MeasureSpec.makeMeasureSpec(dp(360),MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(dp(40),MeasureSpec.AT_MOST));
            require(c.measuredHeight==dp(40),"parent AT_MOST ignored");cases++;
        }
        System.out.println("PASS: "+cases+" source-extracted TextDetailCell measurement cases (host geometry, not Android rasterization)");
    }
}
"""

with tempfile.TemporaryDirectory(prefix="profile-detail-measure-") as temporary:
    root = Path(temporary)
    java = root / "ProfileDetailMeasureTest.java"
    java.write_text(HARNESS.replace("        // PRODUCTION", production))
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(root), str(java)], check=True)
    subprocess.run(["java", "-cp", str(root), "ProfileDetailMeasureTest"], check=True)
