#!/usr/bin/env python3
"""Exercise the production Application facade against Chaquopy's context contract.

The host JVM covers the Application cast and routing, not Android's native linker.
"""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
STUBS = {
    "android/content/Context.java": """
package android.content;
import android.content.pm.ApplicationInfo; import android.content.res.AssetManager;
public abstract class Context {
 public abstract Context getApplicationContext();
 public abstract ApplicationInfo getApplicationInfo();
 public AssetManager getAssets(){return null;}
 public ClassLoader getClassLoader(){return getClass().getClassLoader();}
}
""",
    "android/app/Application.java": """
package android.app;
import android.content.Context; import android.content.pm.ApplicationInfo;
public class Application extends Context {
 protected Context base;
 protected void attachBaseContext(Context value){base=value;}
 public Context getApplicationContext(){return base.getApplicationContext();}
 public ApplicationInfo getApplicationInfo(){return base.getApplicationInfo();}
}
""",
    "android/content/pm/ApplicationInfo.java": """
package android.content.pm;
public class ApplicationInfo {
 public String sourceDir,publicSourceDir,nativeLibraryDir;
 public ApplicationInfo(){}
 public ApplicationInfo(ApplicationInfo other){sourceDir=other.sourceDir; publicSourceDir=other.publicSourceDir; nativeLibraryDir=other.nativeLibraryDir;}
}
""",
    "android/content/res/AssetManager.java": """
package android.content.res;
public class AssetManager {
 public final java.util.List<String> paths=new java.util.ArrayList<>();
 public int addAssetPath(String path){if(path.equals("missing.apk"))return 0; paths.add(path);return paths.size();}
}
""",
    "RuntimeContextTest.java": """
import android.app.Application; import android.content.Context;
import android.content.pm.ApplicationInfo;
import me.s0nd3r.rustgram.botpython.ModuleApplication;
public class RuntimeContextTest {
 public static void main(String[] args) throws Exception {
  ApplicationInfo original=new ApplicationInfo(); original.sourceDir="host.apk"; original.nativeLibraryDir="host/lib";
  Context host=new Application(){public Context getApplicationContext(){return this;} public ApplicationInfo getApplicationInfo(){return original;}};
  ModuleApplication facade=new ModuleApplication(host,"module.apk",new java.io.File("module/lib"));
  // This is the exact cast performed by AndroidPlatform's constructor.
  Application retained=(Application)facade.getApplicationContext();
  if(retained!=facade)throw new AssertionError("host context escaped");
  if(!retained.getAssets().paths.equals(java.util.Arrays.asList("host.apk","module.apk")))throw new AssertionError("module asset priority");
  if(!retained.getApplicationInfo().sourceDir.equals("module.apk"))throw new AssertionError("APK routing");
  if(!retained.getApplicationInfo().nativeLibraryDir.endsWith("module/lib"))throw new AssertionError("native path");
  if(!original.sourceDir.equals("host.apk")||!original.nativeLibraryDir.equals("host/lib"))throw new AssertionError("host info mutated");
  if(retained.getClassLoader()!=ModuleApplication.class.getClassLoader())throw new AssertionError("module loader");
  try{new ModuleApplication(host,"missing.apk",new java.io.File("module/lib"));throw new AssertionError("missing assets accepted");}
  catch(IllegalStateException expected){}
  System.out.println("Python module Application contract passed");
 }
}
""",
}
with tempfile.TemporaryDirectory(prefix="rustgram-bot-context-") as directory:
    tmp = Path(directory)
    sources = []
    for name, text in STUBS.items():
        path = tmp / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        sources.append(str(path))
    sources.append(str(ROOT / "feature_bot_python/src/main/java/me/s0nd3r/rustgram/botpython/ModuleApplication.java"))
    subprocess.run(["javac", "-d", directory, *sources], check=True)
    subprocess.run(["java", "-cp", directory, "RuntimeContextTest"], check=True)
