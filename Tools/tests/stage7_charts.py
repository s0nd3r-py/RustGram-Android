"""Compare actual chart constructors to the pre-migration Java classes on the host."""
from pathlib import Path
from subprocess import check_output, run
from tempfile import TemporaryDirectory
import sys

ROOT = Path(__file__).resolve().parents[2]
BASE = 'TMessagesProj/src/main/java/'
DATA = 'org/telegram/ui/Charts/data/'
STUBS = {
    'android.graphics.Color': 'public static int WHITE,BLACK; public static int parseColor(String s){return 0;}',
    'android.text.TextUtils': 'public static boolean isEmpty(String s){return s==null||s.isEmpty();}',
    'androidx.core.graphics.ColorUtils': 'public static int blendARGB(int a,int b,float c){return 0;}',
    'org.telegram.ui.ActionBar.ThemeColors': 'public static int stringKeyToInt(String s){return 0;}',
    'org.telegram.ui.Stars.StarsController': 'public static String currency="XTR";',
    'org.json.JSONException': 'extends Exception {}',
    'org.json.JSONObject': '''public JSONArray columns;
        public JSONArray getJSONArray(String k){return columns;}
        public JSONObject optJSONObject(String k){return null;}
        public String getString(String k){return null;}''',
    'org.json.JSONArray': '''public String key; public long[] values; public JSONArray[] cols;
        public int length(){return cols==null?values.length+1:cols.length;}
        public JSONArray getJSONArray(int i){return cols[i];}
        public String getString(int i){return key;}
        public long getLong(int i){return values[i-1];}'''
}
HARNESS = '''package org.telegram.ui.Charts.data;
import java.util.*;
import org.json.*;
import me.s0nd3r.rustgram.core.RustLayoutChartsBridge;
public class Stage7Charts {
    public static void main(String[] args) throws Exception {
        if(args.length>0 && !args[0].startsWith("--")) System.load(args[0]);
        boolean numeric=Arrays.asList(args).contains("numeric");
        boolean reference=Arrays.asList(args).contains("--reference");
        for(int n:new int[]{0,1,2,9,29,30,140,209,210,211,350,421}) {
            for(int kind=0;kind<5;kind++) {
                JSONObject json=new JSONObject(); json.columns=new JSONArray();
                JSONArray[] cols=json.columns.cols=new JSONArray[4];
                for(int k=0;k<4;k++) {
                    JSONArray c=cols[k]=new JSONArray(); c.key=k==0?"x":"y"+k;
                    c.values=new long[n];
                    for(int i=0;i<n;i++) c.values[i]=k==0?
                        (kind==1?0:kind==2?Long.MAX_VALUE-1+i:kind==3&&i>1?i-1:i):
                        (k==3?(i==0?1:0):kind==4?Long.MAX_VALUE-i:i%11-3+k);
                }
                if(numeric) {
                    if(n==0) {System.out.println("empty"); continue;}
                    long[] x=cols[0].values; long[][] lines=new long[3][n];
                    for(int l=0;l<3;l++) lines[l]=cols[l+1].values;
                    float[] xp=new float[n];
                    if(n==1) xp[0]=1; else if(n>1) for(int i=0;i<n;i++) xp[i]=(float)(x[i]-x[0])/(float)(x[n-1]-x[0]);
                    long[] sum=new long[n]; for(int i=0;i<n;i++) for(int l=0;l<3;l++) sum[i]+=lines[l][i];
                    int step=Math.max(1,Math.round(n/140f)), maxSize=n/step, size=0;
                    long[][] sy=new long[3][maxSize]; long[] max=new long[3];
                    for(int i=0;i<n;i++) {
                        for(int l=0;l<3;l++) if(lines[l][i]>max[l]) max[l]=lines[l][i];
                        if(i%step==0) {for(int l=0;l<3;l++){sy[l][size]=max[l];max[l]=0;} size++;if(size>=maxSize)break;}
                    }
                    if(reference) {
                        System.out.println(Arrays.toString(xp)+Arrays.toString(sum)+Arrays.deepToString(sy)+size);
                    } else {
                        RustLayoutChartsBridge.ChartNumericResult r=RustLayoutChartsBridge.measureChartNumeric(x,lines);
                        System.out.println(Arrays.toString(r.xPercentage)+Arrays.toString(r.ySum)+Arrays.deepToString(r.simplifiedY)+r.simplifiedSize);
                    }
                    continue;
                }
                for(int t=0;t<5;t++) try {
                    ChartData d=t==0?new ChartData(json):t==1?new DoubleLinearChartData(json):
                        t==2?new StackBarChartData(json):new StackLinearChartData(json,t==4);
                    System.out.println(Arrays.toString(d.xPercentage)+Arrays.toString(d.daysLookup)+
                        d.oneDayPercentage+" "+d.minValue+" "+d.maxValue+" "+d.lines.size());
                    for(ChartData.Line l:d.lines) if(l.segmentTree!=null)
                        System.out.println(l.segmentTree.rMinQ(0,n-1)+" "+l.segmentTree.rMaxQ(0,n-1));
                    if(d instanceof DoubleLinearChartData a) System.out.println(Arrays.toString(a.linesK));
                    if(d instanceof StackBarChartData a) System.out.println(Arrays.toString(a.ySum));
                    if(d instanceof StackLinearChartData a) {
                        System.out.println(Arrays.toString(a.ySum)+a.simplifiedSize+Arrays.deepToString(a.simplifiedY));
                        StackLinearChartData zoom=new StackLinearChartData(a,a.x[0]);
                        System.out.println(Arrays.toString(zoom.xPercentage)+Arrays.deepToString(zoom.simplifiedY));
                    }
                } catch(RuntimeException ex) {System.out.println(ex.getClass());}
            }
        }
        System.err.println("measure calls="+ChartData.calls);
    }
}'''


def snapshot(original, args):
    with TemporaryDirectory() as folder:
        dest = Path(folder)
        for path, body in STUBS.items():
            pkg, name = path.rsplit('.', 1)
            if name != 'JSONException':
                body = '{' + body + '}'
            (dest / (name+'.java')).write_text(f'package {pkg}; public class {name} {body}')
        files = [DATA + cls + '.java' for cls in ('ChartData','DoubleLinearChartData','StackLinearChartData','StackBarChartData')]
        files.append('org/telegram/messenger/SegmentTree.java')
        files.extend(['me/s0nd3r/rustgram/core/RustLayoutChartsBridge.java','org/telegram/utils/pip/MosaicLayout.java'])
        for path in files:
            owned_stage7 = path.startswith('me/s0nd3r/rustgram/core/') or path.endswith('MosaicLayout.java')
            src = (ROOT/BASE/path).read_text() if (not original or owned_stage7) else check_output(
                ['git', 'show', 'd9340160:' + BASE + path], cwd=ROOT, text=True)
            if path == DATA+'ChartData.java':
                src = src.replace('protected void measure() {','static int calls; protected void measure() { calls++;')
            (dest / Path(path).name).write_text(src)
        (dest / 'Stage7Charts.java').write_text(HARNESS)
        run(['javac','-d',folder,*dest.glob('*.java')],check=True)
        command = ['java','-Xcheck:jni','-Duser.timezone=UTC']
        if args and not args[0].startswith('--'):
            command.append('-Djava.library.path=' + str(Path(args[0]).parent))
        command += ['-cp',folder,'org.telegram.ui.Charts.data.Stage7Charts',*args]
        return check_output(command)


reference = snapshot(True, [])
if snapshot(False, []) != reference:
    raise AssertionError('Chart snapshot mismatch')
numeric_reference = snapshot(True, ['--reference', 'numeric'])
with TemporaryDirectory() as temp:
    deps = ROOT / 'rustgram-core/target/debug/deps'
    jni = max(deps.glob('libjni-*.rlib'), key=lambda p: p.stat().st_mtime)
    library = Path(temp) / 'librustgram_core.so'
    run(['rustc', '--edition=2021', '--crate-type=cdylib', '-O', '-L', f'dependency={deps}',
         '--extern', f'jni={jni}', ROOT / 'rustgram-core/src/layout_charts_stage.rs', '-o', library], check=True)
    loaded = snapshot(False, [str(library)])
    if loaded != reference:
        raise AssertionError('Chart JNI results differ from d9340160 Java constructors')
    numeric = snapshot(False, [str(library), 'numeric'])
    if numeric != numeric_reference:
        raise AssertionError('Chart numeric JNI arrays differ from Java formula snapshots')
print('300 chart snapshots match base Java, optimized Java fallback, and actual chart JNI endpoint')
print('60 batched x normalization and simplifiedY snapshots match Java formulas via JNI')
