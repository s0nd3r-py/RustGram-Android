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

    private static void checkOrbitClearance() {
        for (float radius : new float[]{0, 9, 25, 48}) {
            float previous = 0;
            for (int i = 0; i <= 1200; i++) {
                float center = i * 0.25f;
                float fitted = CGGiftBubble.fitAboveName(center, 212, radius);
                assert Float.isFinite(fitted) && fitted + radius <= 212.001f;
                assert fitted >= previous && fitted - previous <= 0.251f;
                if (center <= 212 - 1.5f * radius) assert fitted == center;
                previous = fitted;
            }
        }
    }

    private static float cubic(float[] p, int i, float t) {
        int n = p.length;
        float a = p[i], d = p[(i + 1) % n];
        float b = a + (d - p[(i + n - 1) % n]) / 6f;
        float c = d - (p[(i + 2) % n] - a) / 6f;
        float s = 1 - t;
        return s * s * s * a + 3 * s * s * t * b + 3 * s * t * t * c + t * t * t * d;
    }

    private static void checkSparkleClearance() {
        for (long id : new long[]{1, 1002, 123456789L}) {
            CGGiftBubble bubble = new CGGiftBubble(id, 0, 1);
            for (int frame = 0; frame < 600; frame++) {
                float time = frame / 30f;
                bubble.updateShape(time);
                for (int i = 0; i < CGGiftBubble.POINT_COUNT; i++) {
                    for (int j = 0; j < 8; j++) {
                        float t = j / 8f;
                        assert Math.hypot(cubic(bubble.shapeX, i, t), cubic(bubble.shapeY, i, t)) > 0.93;
                    }
                }
                for (int i = 0; i < CGGiftBubble.SPARKLE_COUNT; i++) {
                    boolean star = i % 4 == 0;
                    float size = star ? CGGiftBubble.STAR_SIZE : CGGiftBubble.DOT_SIZE;
                    float phase = (id & 1023) * 0.017f + i * 2.399963f;
                    assert CGGiftBubble.sparkleDistance(phase, time, star) + size * CGGiftBubble.HALO_SCALE < 0.93f;
                }
            }
        }
    }

    public static void main(String[] args) {
        checkOrbitClearance();
        checkSparkleClearance();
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
