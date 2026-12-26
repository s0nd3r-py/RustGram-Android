#!/usr/bin/env python3
"""Exercise exact wallpaper raster ownership and interrupted theme previews on the host."""
from pathlib import Path
import subprocess
import tempfile

ui = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/org/telegram/ui'
background = (ui / 'Components/BackgroundGradientDrawable.java').read_text()
cell = (ui / 'Cells/ThemePreviewMessagesCell.java').read_text()


def block(source, signature):
    start = source.index(signature)
    end = source.index('{', start) + 1
    depth = 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[start:end]


program = '''
import java.util.*;
class ThemeBackgrounds {
 static class ArrayMap<K,V> extends LinkedHashMap<K,V> {
  int indexOfKey(K key) { return new ArrayList<>(keySet()).indexOf(key); }
  K keyAt(int i) { return new ArrayList<>(keySet()).get(i); }
  V valueAt(int i) { return get(keyAt(i)); }
  V removeAt(int i) { return remove(keyAt(i)); }
 }
 static class Utilities {
  static final Utilities globalQueue = new Utilities();
  final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
  void postRunnable(Runnable task, long delay) { tasks.add(task); }
  void cancelRunnables(Runnable[] runnables) { for (Runnable r : runnables) tasks.remove(r); }
 }
 static class AndroidUtilities {
  static final ArrayDeque<Runnable> callbacks = new ArrayDeque<>();
  static void runOnUIThread(Runnable task) { callbacks.add(task); }
 }
 static class View {
  int invalidations;
  void invalidate() { invalidations++; }
  boolean attached;
  boolean isAttachedToWindow() { return attached; }
  protected void onAttachedToWindow() { attached = true; }
  protected void onDetachedFromWindow() { attached = false; }
 }
 static class Drawable {
  View owner;
  void setCallback(View owner) { this.owner = owner; }
  View getCallback() { return owner; }
  void draw(Canvas canvas) {}
 }
 static class ChatBackgroundDrawable extends Drawable {
  int views;
  void onAttachedToWindow(View view) { views++; }
  void onDetachedFromWindow(View view) { if (views > 0) views--; }
 }
 static class Bitmap {
  static int live;
  Bitmap() { live++; }
  void recycle() { live--; }
 }
 static class Canvas {
  int draws;
  void drawBitmap(Bitmap bitmap, Object unused, Rect bounds, Object paint) { draws++; }
 }
 static class Rect {
  int w = 120, h = 70;
  int width() { return w; }
  int height() { return h; }
 }
 @SIZE@
 static class BackgroundGradientDrawable extends Drawable {
  final Rect bounds = new Rect();
  Rect getBounds() { return bounds; }
  int getOrientation() { return 0; }
  int[] colors;
  Object bitmapPaint;
  Bitmap createDitheredGradientBitmap(int orientation, int[] colors, int w, int h) { return new Bitmap(); }
  @FIELDS@
  boolean disposed;
  static final float DEFAULT_COMPRESS_RATIO = 1f;
  @GRADIENT@
 }
 static class Cell extends View {
  Drawable overrideDrawable, backgroundDrawable, oldBackgroundDrawable;
  BackgroundGradientDrawable.Disposable backgroundGradientDisposable, oldBackgroundGradientDisposable;
  boolean customAnimation, compactAnimation;
  static class Transition { void set(int value, boolean force) {} }
  final Transition overrideDrawableUpdate = new Transition();
  @CELL@
 }
 static class WidgetPreview extends View {
  Drawable backgroundDrawable, oldBackgroundDrawable;
  BackgroundGradientDrawable.Disposable backgroundGradientDisposable, oldBackgroundGradientDisposable;
  @WIDGET@
 }
 public static void main(String[] args) {
  var bg = new BackgroundGradientDrawable();
  var canvas = new Canvas();
  var a = new Cell();
  var b = new Cell();
  var queue = Utilities.globalQueue.tasks;
  var callbacks = AndroidUtilities.callbacks;
  assert bg.drawExactBoundsSize(canvas, a, 0) == null && queue.isEmpty();
  var a1 = bg.drawExactBoundsSize(canvas, a, 1);
  var b1 = bg.drawExactBoundsSize(canvas, b, 1);
  assert a1 != null && b1 != null && a1 != b1 && queue.size() == 1;
  assert a1 == bg.drawExactBoundsSize(canvas, a, 1);
  queue.remove().run();
  callbacks.remove().run();
  assert a.invalidations == 1 && b.invalidations == 1;
  a1.dispose();
  assert b1 == bg.drawExactBoundsSize(canvas, b, 1) && canvas.draws == 1 && Bitmap.live == 1;
  bg.bounds.w++;
  var b2 = bg.drawExactBoundsSize(canvas, b, 1);
  b1.dispose();
  assert b2 != b1 && queue.size() == 1 && Bitmap.live == 0;
  queue.remove().run();
  b2.dispose();
  callbacks.remove().run();
  assert Bitmap.live == 0 && b.invalidations == 1 && bg.previews.isEmpty();

  var chat = new ChatBackgroundDrawable();
  a.setOverrideBackground(chat);
  assert chat.views == 0 && chat.owner == null;
  a.onAttachedToWindow();
  a.setOverrideBackground(chat);
  assert chat.views == 1 && chat.owner == a;
  a.setOverrideBackground(bg);
  assert chat.views == 0 && chat.owner == null && bg.owner == a;
  a.replacePreviewBackground(bg, false);
  a.backgroundGradientDisposable = bg.drawExactBoundsSize(canvas, a, 1);
  var next = new BackgroundGradientDrawable();
  a.replacePreviewBackground(next, true);
  assert a.backgroundGradientDisposable == null && a.oldBackgroundGradientDisposable != null;
  a.backgroundGradientDisposable = next.drawExactBoundsSize(canvas, a, 1);
  assert queue.size() == 2;
  a.replacePreviewBackground(chat, true);
  assert bg.previews.isEmpty() && queue.size() == 1;
  bg.setCallback(b);
  a.onDetachedFromWindow();
  assert bg.owner == b && next.previews.isEmpty() && queue.isEmpty();
  assert a.oldBackgroundDrawable == null && a.backgroundDrawable == null;
  a.onAttachedToWindow();
  assert bg.owner == a;
  a.onDetachedFromWindow();
  assert bg.owner == null;
  var last = bg.drawExactBoundsSize(canvas, b, 1);
  bg.dispose();
  last.dispose();
  assert bg.previews.isEmpty() && bg.exactTasks.isEmpty() && queue.isEmpty();

  var widget = new WidgetPreview();
  var previousWallpaper = new BackgroundGradientDrawable();
  var currentWallpaper = new BackgroundGradientDrawable();
  widget.replacePreviewBackground(previousWallpaper, false);
  widget.drawPreviewGradient(canvas, previousWallpaper, false);
  widget.replacePreviewBackground(currentWallpaper, true);
  widget.drawPreviewGradient(canvas, previousWallpaper, true);
  widget.drawPreviewGradient(canvas, currentWallpaper, false);
  assert widget.oldBackgroundGradientDisposable != null;
  assert previousWallpaper.previews.get(widget) == widget.oldBackgroundGradientDisposable;
  assert widget.backgroundGradientDisposable != null;
  assert currentWallpaper.previews.get(widget) == widget.backgroundGradientDisposable;
  assert queue.size() == 2;
  widget.replacePreviewBackground(chat, true);
  assert previousWallpaper.previews.isEmpty() && queue.size() == 1;
  assert currentWallpaper.previews.get(widget) == widget.oldBackgroundGradientDisposable;
  assert widget.backgroundGradientDisposable == null;
  widget.onDetachedFromWindow();
  assert currentWallpaper.previews.isEmpty() && queue.isEmpty();
  assert widget.backgroundDrawable == null && widget.oldBackgroundDrawable == null;
 }
}
'''
program = program.replace('@SIZE@', 'static ' + block((ui / 'Components/IntSize.java').read_text(), 'public class IntSize'))
program = program.replace('@FIELDS@', background[background.index('private final ArrayMap<'):background.index('private final Paint bitmapPaint')])
program = program.replace('@GRADIENT@', '\n'.join(block(background, signature) for signature in (
    'public interface Disposable', 'public interface Listener', 'public static class ListenerAdapter',
    'private final class PreviewHandle', 'public Disposable drawExactBoundsSize(Canvas canvas, View ownerView)',
    'public Disposable drawExactBoundsSize(Canvas canvas, View ownerView, float',
    'private Disposable startDitheringInternal(', 'public void dispose() {\n        if (!disposed)')))
program = program.replace('@CELL@', '\n'.join(block(cell, signature) for signature in (
    'public void setOverrideBackground(', 'private void attachOverride(', 'private void detachOverride(',
    'protected void onAttachedToWindow()', 'protected void onDetachedFromWindow()',
    'private void discardOldBackground(', 'private void replacePreviewBackground(')))
widget = block((ui / 'EditWidgetActivity.java').read_text(), 'public class WidgetPreviewCell')
program = program.replace('@WIDGET@', '\n'.join(block(widget, signature) for signature in (
    'private void discardOldBackground(', 'private void replacePreviewBackground(',
    'private void drawPreviewGradient(', 'protected void onDetachedFromWindow()')))
with tempfile.TemporaryDirectory() as folder:
    src = Path(folder) / 'ThemeBackgrounds.java'
    src.write_text(program)
    subprocess.run(['javac', '-d', folder, str(src)], check=True)
    subprocess.run(['java', '-ea', '-cp', folder, 'ThemeBackgrounds'], check=True)
print('Theme background lifecycle checks passed')
