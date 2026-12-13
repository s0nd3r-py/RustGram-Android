#!/usr/bin/env python3
"""CI host replay of the overlay's touch handler. Requires kotlinc and JDK 17.

Hold velocity at zero to isolate distance decisions from Android fling physics.
Record click callbacks and spring destinations without running the animations.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile


root = Path(__file__).resolve().parents[2]
overlay = (root / 'TMessagesProj/src/main/java/me/s0nd3r/rustgram/ui/RustInAppNotificationOverlay.kt').read_text()


def region(start, end):
    return overlay[overlay.index(start):overlay.index(end, overlay.index(start))]

source = r'''
import kotlin.math.abs

class MotionEvent(val actionMasked: Int, val rawX: Float, val rawY: Float) {
    companion object { const val ACTION_DOWN = 0; const val ACTION_UP = 1; const val ACTION_MOVE = 2; const val ACTION_CANCEL = 3 }
}
class VelocityTracker {
    companion object { fun obtain() = VelocityTracker() }
    val xVelocity = 0f
    val yVelocity = 0f
    fun addMovement(event: MotionEvent) {}
    fun computeCurrentVelocity(units: Int) {}
    fun recycle() {}
}
object AndroidUtilities {
    fun dp(value: Float) = value.toInt()
    fun cancelRunOnUIThread(task: Runnable) {}
    fun runOnUIThread(task: Runnable, delay: Long) {}
}
class Spring {
    var target = 0f
    fun cancel() {}
    fun animateToFinalPosition(value: Float) { target = value }
}
class Replay {
    class Banner { var translationX = 0f; var translationY = 0f }
    val bannerContainer = Banner()
    val springX = Spring()
    val springY = Spring()
    val width = 360
    val touchSlop = 8f
    val delegate: Replay? = this
    var clicks = 0
    fun onBannerClicked(account: Int, dialog: Long, topic: Long, message: Int) { clicks++ }
    fun hideImmediate(): Unit = error("Unexpected immediate dismissal")
''' + region('    private var activeAccount', '    private val springY:') + region(
    '    private var velocityTracker:', '    init {') + region(
    '    private fun hideAnimated(', '    override fun onDetachedFromWindow()') + r'''
    fun gesture(dx: Int, dy: Int, move: Int? = null, cancel: Boolean = false, replace: Boolean = false): String {
        isShowing = true
        fun send(action: Int, x: Int, y: Int) = check(handleBannerTouch(MotionEvent(action, 150f + x, 65f + y)))
        send(MotionEvent.ACTION_DOWN, 0, 0)
        if (move != null) send(MotionEvent.ACTION_MOVE, move, 0)
        if (replace) bannerGeneration++
        send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, dx, dy)
        return when {
            clicks == 1 -> "open"
            clicks != 0 -> error("Multiple clicks")
            isShowing -> "stay"
            springX.target > 0 -> "right"
            springX.target < 0 -> "left"
            springY.target < 0 -> "up"
            else -> error("Missing dismissal animation")
        }
    }
}
fun main() {
    check(Replay().gesture(4, 0) == "open")
    check(Replay().gesture(100, 0, move = 4) == "right") { "Swipe ended as a tap" }
    check(Replay().gesture(-100, 0) == "left")
    check(Replay().gesture(0, -32) == "up")
    check(Replay().gesture(16, 0) == "stay")
    check(Replay().gesture(100, 0, move = 50) == "right")
    check(Replay().gesture(0, 0, move = 50) == "stay")
    check(Replay().gesture(100, 0, cancel = true) == "stay")
    check(Replay().gesture(100, 0, replace = true) == "stay")
}
'''

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--kotlinc', default=os.environ.get('KOTLINC', 'kotlinc'))
with tempfile.TemporaryDirectory() as temp:
    kotlin = Path(temp) / 'Replay.kt'
    jar = Path(temp) / 'replay.jar'
    kotlin.write_text(source)
    subprocess.run([parser.parse_args().kotlinc, kotlin, '-include-runtime', '-d', jar], check=True)
    subprocess.run(['java', '-jar', jar], check=True)
