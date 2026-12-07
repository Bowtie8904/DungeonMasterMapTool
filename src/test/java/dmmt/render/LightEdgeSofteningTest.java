package dmmt.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LightEdgeSofteningTest {
    private static final int W = 12;
    private static final int H = 6;

    @Test
    void hardShadowEdgeBecomesGradient() {
        LightBuffer buffer = buffer();
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W / 2; x++) {
                set(buffer, x, y, 1f, 255);
            }
        }
        LightingPass.softenLightEdges(buffer, W, H, false);
        for (int y = 0; y < H; y++) {
            int row = y * W;
            assertEquals(1f, buffer.lit[row], 1e-6f);
            assertEquals(0f, buffer.lit[row + W - 1], 1e-6f);
            for (int x = 1; x < W; x++) {
                assertTrue(buffer.lit[row + x] <= buffer.lit[row + x - 1], "brightness falls across the edge");
            }
            float inner = buffer.lit[row + W / 2 - 1];
            float outer = buffer.lit[row + W / 2];
            assertTrue(inner > 0.5f && inner < 1f, "lit side of the edge is softened: " + inner);
            assertTrue(outer > 0f && outer < 0.5f, "dark side of the edge gets some light: " + outer);
        }
    }

    @Test
    void overlappingLightIsClampedBeforeBlurAndKeepsItsColour() {
        LightBuffer buffer = buffer();
        for (int i = 0; i < W * H; i++) {
            buffer.lit[i] = 2f;
            buffer.litR[i] = 2f * 200;
            buffer.litG[i] = 2f * 100;
            buffer.litB[i] = 2f * 50;
        }
        LightingPass.softenLightEdges(buffer, W, H, false);
        for (int i = 0; i < W * H; i++) {
            assertEquals(1f, buffer.lit[i], 1e-5f);
            assertEquals(200f, buffer.litR[i] / buffer.lit[i], 1e-3f);
            assertEquals(100f, buffer.litG[i] / buffer.lit[i], 1e-3f);
            assertEquals(50f, buffer.litB[i] / buffer.lit[i], 1e-3f);
        }
    }

    @Test
    void parallelPassMatchesSequentialPass() {
        LightBuffer sequential = buffer();
        LightBuffer parallel = buffer();
        for (LightBuffer b : new LightBuffer[]{sequential, parallel}) {
            set(b, 3, 2, 1.5f, 255);
            set(b, 8, 4, 0.7f, 120);
        }
        LightingPass.softenLightEdges(sequential, W, H, false);
        LightingPass.softenLightEdges(parallel, W, H, true);
        assertArrayEquals(sequential.lit, parallel.lit);
        assertArrayEquals(sequential.litR, parallel.litR);
    }

    private static LightBuffer buffer() {
        LightBuffer buffer = new LightBuffer();
        buffer.lit = new float[W * H];
        buffer.litR = new float[W * H];
        buffer.litG = new float[W * H];
        buffer.litB = new float[W * H];
        buffer.blurScratch = new float[W * H];
        return buffer;
    }

    private static void set(LightBuffer buffer, int x, int y, float value, int red) {
        int i = y * W + x;
        buffer.lit[i] = value;
        buffer.litR[i] = value * red;
        buffer.litG[i] = value * red;
        buffer.litB[i] = value * red;
    }
}
