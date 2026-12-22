package uz.unnarsx.cherrygram.profile;

/** Run the same gestures at different refresh rates using the production integrator. */
public final class ProfileGiftPhysicsTest {
    private static CGGiftBubble simulate(int hz) {
        CGGiftBubble a = new CGGiftBubble(1001, 0, 3);
        CGGiftBubble b = new CGGiftBubble(1002, 1, 3);
        for (int frame = 0; frame <= 6 * hz; frame++) {
            float t = frame / (float) hz;
            float dt = frame == 0 ? 0 : 1f / hz;
            if (frame == hz) a.dragTo(80, -20);
            if (frame == 2 * hz) {
                assert a.dragging && a.depth == 2 && Math.abs(a.x - 80) < 1;
                a.release(3000, -4000, 600);
                assert !a.dragging && Math.abs(Math.hypot(a.vx, a.vy) - 600) < 0.01;
            }
            if (frame == 3 * hz) a.setSlot(1001, 2, 3);
            a.approachSlot(dt, false);
            a.sampleOrbit(t, 0, 96, 75);
            b.sampleOrbit(t, 0, 96, 75);
            a.update(dt, 25, t >= 4);
            b.update(dt, 25, true);
            if (t > 2 && t < 3) a.collideWith(b, 25, 25, 600);
            a.constrain(-180, 180, -140, 140);
            a.resolveDepth();
            a.updateShape(t);
            assert Float.isFinite(a.shapeRotation(t)) && Float.isFinite(a.depth);
            assert a.scale > 0 && Math.abs(a.x) <= 180 && Math.abs(a.y) <= 140;
            for (int j = 0; j < CGGiftBubble.POINT_COUNT; j++) {
                assert Math.abs(Math.hypot(a.shapeX[j], a.shapeY[j]) - 1) < .08;
            }
        }
        return a;
    }

    public static void main(String[] args) {
        CGGiftBubble reference = simulate(120);
        for (int hz : new int[]{60, 90, 144}) {
            CGGiftBubble bubble = simulate(hz);
            assert Math.hypot(bubble.x - reference.x, bubble.y - reference.y) < 0.5;
            bubble.dragTo(100, 50);
            bubble.reset();
            assert !bubble.dragging;
        }
    }
}
