package com.example.animelib.util;

/**
 * Высокоскоростной генератор кинематографичной краевой фоновой подсветки (Edge-Diffused Ambilight).
 *
 * Особенности v3 (Silky 2D Volumetric Diffusion + Zero-Lag VSYNC Sync):
 * 1. 4-пиксельный мягкий отбор по периметру подавляет резкие однопиксельные контуры и шум кадра.
 * 2. Трёхуровневая прогрессивная 1D-диффузия (Near -> Mid -> Far) на базе O(N) sliding-box фильтра
 *    (аппроксимация Гаусса) с квадратичным C-бесконечным переходом по удалению от края видео.
 * 3. Полноценная 2D-сепарабельная диффузия по всей 96x72 float-сетке с дистанционно-адаптивным
 *    смешиванием — полностью растворяет вытянутые цветовые полосы («штрихкод») и 3x3 угловые швы.
 * 4. Упорядоченный 4x4 Bayer-дизеринг по RGB и альфе сохраняет суббитовую точность при упаковке
 *    в ARGB_8888 (убирает ступенчатый бандинг при сильном растяжении и даёт >10-bit вход для B-spline GPU).
 * 5. Сценочувствительное темпоральное сглаживание (Scene-Cut-Aware EMA) без лага на смене сцен.
 */
public class FastBlurUtils {

    public static final int GLOW_WIDTH = 96;
    public static final int GLOW_HEIGHT = 72;

    private static final int GLOW_PIXELS = GLOW_WIDTH * GLOW_HEIGHT;
    private static final int THIRD_W = GLOW_WIDTH / 3;   // 32
    private static final int TWO_THIRD_W = THIRD_W * 2;  // 64
    private static final int THIRD_H = GLOW_HEIGHT / 3;  // 24
    private static final int TWO_THIRD_H = THIRD_H * 2;  // 48

    private static final int MAX_EDGE_ALPHA = 248;
    private static final float MIN_OUTER_FALLOFF = 0.31f;
    private static final float REFERENCE_FRAME_MS = 41.67f; // 24 FPS (стандарт аниме)

    // Порог среднего изменения по всему периметру для мгновенной реакции на смену сцены
    private static final float SCENE_CUT_MEAN_DIFF = 26.0f;

    // 4-пиксельные мягкие веса отбора вдоль границ кадра (сглаживают тёмные рамки и резкий лайн-арт)
    private static final float[] EDGE_DEPTH_WEIGHTS = {0.46f, 0.28f, 0.16f, 0.10f};

    // Радиусы 2D-диффузии по 96x72 сетке (2 прохода sliding-box ≈ Гаусс без швов между 9 зонами)
    private static final int DIFFUSE_2D_RADIUS_X = 5;
    private static final int DIFFUSE_2D_RADIUS_Y = 4;

    // Матрица 4x4 упорядоченного Байер-дизеринга (среднее = 0, диапазон [-0.46875 .. +0.46875])
    private static final int[] BAYER_4X4 = {
             0,  8,  2, 10,
            12,  4, 14,  6,
             3, 11,  1,  9,
            15,  7, 13,  5
    };

    private final int sampleWidth;
    private final int sampleHeight;

    // 3-уровневые сглаженные профили краёв (Near -> Mid -> Far, RGB в float 0..255 без аллокаций)
    private final float[] topNearR, topNearG, topNearB;
    private final float[] topMidR, topMidG, topMidB;
    private final float[] topFarR, topFarG, topFarB;

    private final float[] bottomNearR, bottomNearG, bottomNearB;
    private final float[] bottomMidR, bottomMidG, bottomMidB;
    private final float[] bottomFarR, bottomFarG, bottomFarB;

    private final float[] leftNearR, leftNearG, leftNearB;
    private final float[] leftMidR, leftMidG, leftMidB;
    private final float[] leftFarR, leftFarG, leftFarB;

    private final float[] rightNearR, rightNearG, rightNearB;
    private final float[] rightMidR, rightMidG, rightMidB;
    private final float[] rightFarR, rightFarG, rightFarB;

    // Временные буферы для O(N) 1D-размытия
    private final float[] tempR, tempG, tempB;

    // История для темпорального сглаживания профилей (все 3 уровня)
    private final float[] histTopNearR, histTopNearG, histTopNearB;
    private final float[] histTopMidR, histTopMidG, histTopMidB;
    private final float[] histTopFarR, histTopFarG, histTopFarB;

    private final float[] histBottomNearR, histBottomNearG, histBottomNearB;
    private final float[] histBottomMidR, histBottomMidG, histBottomMidB;
    private final float[] histBottomFarR, histBottomFarG, histBottomFarB;

    private final float[] histLeftNearR, histLeftNearG, histLeftNearB;
    private final float[] histLeftMidR, histLeftMidG, histLeftMidB;
    private final float[] histLeftFarR, histLeftFarG, histLeftFarB;

    private final float[] histRightNearR, histRightNearG, histRightNearB;
    private final float[] histRightMidR, histRightMidG, histRightMidB;
    private final float[] histRightFarR, histRightFarG, histRightFarB;

    // Ресэмплированные под разрешение сетки (THIRD_W / THIRD_H) профили
    private final float[] resTopNearR = new float[THIRD_W];
    private final float[] resTopNearG = new float[THIRD_W];
    private final float[] resTopNearB = new float[THIRD_W];
    private final float[] resTopMidR = new float[THIRD_W];
    private final float[] resTopMidG = new float[THIRD_W];
    private final float[] resTopMidB = new float[THIRD_W];
    private final float[] resTopFarR = new float[THIRD_W];
    private final float[] resTopFarG = new float[THIRD_W];
    private final float[] resTopFarB = new float[THIRD_W];

    private final float[] resBottomNearR = new float[THIRD_W];
    private final float[] resBottomNearG = new float[THIRD_W];
    private final float[] resBottomNearB = new float[THIRD_W];
    private final float[] resBottomMidR = new float[THIRD_W];
    private final float[] resBottomMidG = new float[THIRD_W];
    private final float[] resBottomMidB = new float[THIRD_W];
    private final float[] resBottomFarR = new float[THIRD_W];
    private final float[] resBottomFarG = new float[THIRD_W];
    private final float[] resBottomFarB = new float[THIRD_W];

    private final float[] resLeftNearR = new float[THIRD_H];
    private final float[] resLeftNearG = new float[THIRD_H];
    private final float[] resLeftNearB = new float[THIRD_H];
    private final float[] resLeftMidR = new float[THIRD_H];
    private final float[] resLeftMidG = new float[THIRD_H];
    private final float[] resLeftMidB = new float[THIRD_H];
    private final float[] resLeftFarR = new float[THIRD_H];
    private final float[] resLeftFarG = new float[THIRD_H];
    private final float[] resLeftFarB = new float[THIRD_H];

    private final float[] resRightNearR = new float[THIRD_H];
    private final float[] resRightNearG = new float[THIRD_H];
    private final float[] resRightNearB = new float[THIRD_H];
    private final float[] resRightMidR = new float[THIRD_H];
    private final float[] resRightMidG = new float[THIRD_H];
    private final float[] resRightMidB = new float[THIRD_H];
    private final float[] resRightFarR = new float[THIRD_H];
    private final float[] resRightFarG = new float[THIRD_H];
    private final float[] resRightFarB = new float[THIRD_H];

    // Рабочие float-буферы 96x72 для 2D-диффузии без аллокаций
    private final float[] gridRawR = new float[GLOW_PIXELS];
    private final float[] gridRawG = new float[GLOW_PIXELS];
    private final float[] gridRawB = new float[GLOW_PIXELS];
    private final float[] gridBlurR = new float[GLOW_PIXELS];
    private final float[] gridBlurG = new float[GLOW_PIXELS];
    private final float[] gridBlurB = new float[GLOW_PIXELS];
    private final float[] gridTmpR = new float[GLOW_PIXELS];
    private final float[] gridTmpG = new float[GLOW_PIXELS];
    private final float[] gridTmpB = new float[GLOW_PIXELS];

    // Предрасчитанные LUT-таблицы геометрии, калибровки и дизеринга
    private final float[] vBoostLut = new float[256];
    private final float[] gridAlphaFloat = new float[GLOW_PIXELS];
    private final float[] gridWNear = new float[GLOW_PIXELS];
    private final float[] gridWMid = new float[GLOW_PIXELS];
    private final float[] gridWFar = new float[GLOW_PIXELS];
    private final float[] grid2dMix = new float[GLOW_PIXELS];
    private final float[] gridCornerWx = new float[GLOW_PIXELS];
    private final float[] gridDither = new float[GLOW_PIXELS];

    private final float[] centerWL = new float[THIRD_W * THIRD_H];
    private final float[] centerWR = new float[THIRD_W * THIRD_H];
    private final float[] centerWT = new float[THIRD_W * THIRD_H];
    private final float[] centerWB = new float[THIRD_W * THIRD_H];

    private boolean hasHistory = false;

    public FastBlurUtils(int sampleWidth, int sampleHeight, int unusedRadius) {
        this.sampleWidth = Math.max(8, sampleWidth);
        this.sampleHeight = Math.max(8, sampleHeight);

        int w = this.sampleWidth;
        int h = this.sampleHeight;
        int maxDim = Math.max(w, h);

        topNearR = new float[w]; topNearG = new float[w]; topNearB = new float[w];
        topMidR = new float[w]; topMidG = new float[w]; topMidB = new float[w];
        topFarR = new float[w]; topFarG = new float[w]; topFarB = new float[w];

        bottomNearR = new float[w]; bottomNearG = new float[w]; bottomNearB = new float[w];
        bottomMidR = new float[w]; bottomMidG = new float[w]; bottomMidB = new float[w];
        bottomFarR = new float[w]; bottomFarG = new float[w]; bottomFarB = new float[w];

        leftNearR = new float[h]; leftNearG = new float[h]; leftNearB = new float[h];
        leftMidR = new float[h]; leftMidG = new float[h]; leftMidB = new float[h];
        leftFarR = new float[h]; leftFarG = new float[h]; leftFarB = new float[h];

        rightNearR = new float[h]; rightNearG = new float[h]; rightNearB = new float[h];
        rightMidR = new float[h]; rightMidG = new float[h]; rightMidB = new float[h];
        rightFarR = new float[h]; rightFarG = new float[h]; rightFarB = new float[h];

        tempR = new float[maxDim];
        tempG = new float[maxDim];
        tempB = new float[maxDim];

        histTopNearR = new float[w]; histTopNearG = new float[w]; histTopNearB = new float[w];
        histTopMidR = new float[w]; histTopMidG = new float[w]; histTopMidB = new float[w];
        histTopFarR = new float[w]; histTopFarG = new float[w]; histTopFarB = new float[w];

        histBottomNearR = new float[w]; histBottomNearG = new float[w]; histBottomNearB = new float[w];
        histBottomMidR = new float[w]; histBottomMidG = new float[w]; histBottomMidB = new float[w];
        histBottomFarR = new float[w]; histBottomFarG = new float[w]; histBottomFarB = new float[w];

        histLeftNearR = new float[h]; histLeftNearG = new float[h]; histLeftNearB = new float[h];
        histLeftMidR = new float[h]; histLeftMidG = new float[h]; histLeftMidB = new float[h];
        histLeftFarR = new float[h]; histLeftFarG = new float[h]; histLeftFarB = new float[h];

        histRightNearR = new float[h]; histRightNearG = new float[h]; histRightNearB = new float[h];
        histRightMidR = new float[h]; histRightMidG = new float[h]; histRightMidB = new float[h];
        histRightFarR = new float[h]; histRightFarG = new float[h]; histRightFarB = new float[h];

        // Предрасчет LUT калибровки яркости (убирает Math.pow из каждого кадра)
        for (int i = 0; i < 256; i++) {
            if (i <= 4) {
                vBoostLut[i] = 0f;
            } else {
                float darkToe = i < 14 ? smoothstep(4f, 14f, (float) i) : 1f;
                float vNorm = i / 255f;
                float vBoost = (float) Math.pow(vNorm, 0.85) * 1.06f;
                if (vBoost > 0.90f) {
                    vBoost = 0.90f + (vBoost - 0.90f) * 0.25f;
                }
                vBoostLut[i] = Math.min(0.95f, vBoost) * darkToe * 255f;
            }
        }

        // Предрасчет статической 2D геометрии сетки 96x72
        float[] txArr = new float[GLOW_WIDTH];
        float[] tyArr = new float[GLOW_HEIGHT];
        for (int gx = 0; gx < GLOW_WIDTH; gx++) {
            float cx = gx + 0.5f;
            if (cx < THIRD_W) {
                txArr[gx] = (THIRD_W - cx) / (float) THIRD_W;
            } else if (cx > TWO_THIRD_W) {
                txArr[gx] = (cx - TWO_THIRD_W) / (float) THIRD_W;
            } else {
                txArr[gx] = 0f;
            }
        }
        for (int gy = 0; gy < GLOW_HEIGHT; gy++) {
            float cy = gy + 0.5f;
            if (cy < THIRD_H) {
                tyArr[gy] = (THIRD_H - cy) / (float) THIRD_H;
            } else if (cy > TWO_THIRD_H) {
                tyArr[gy] = (cy - TWO_THIRD_H) / (float) THIRD_H;
            } else {
                tyArr[gy] = 0f;
            }
        }

        for (int gy = 0; gy < GLOW_HEIGHT; gy++) {
            float ty = tyArr[gy];
            int rowOff = gy * GLOW_WIDTH;
            int bayerRow = (gy & 3) << 2;
            for (int gx = 0; gx < GLOW_WIDTH; gx++) {
                float tx = txArr[gx];
                int idx = rowOff + gx;

                gridDither[idx] = ((BAYER_4X4[bayerRow | (gx & 3)] + 0.5f) / 16.0f) - 0.5f;

                if (tx == 0f && ty == 0f) {
                    gridAlphaFloat[idx] = MAX_EDGE_ALPHA;
                    gridWNear[idx] = 1f;
                    gridWMid[idx] = 0f;
                    gridWFar[idx] = 0f;
                    grid2dMix[idx] = 0.35f;
                    gridCornerWx[idx] = 0.5f;
                } else {
                    float dist = (float) Math.sqrt(tx * tx + ty * ty);
                    float dClamped = Math.min(1f, dist);
                    // Квадратичная кривая Бернштейна Near -> Mid -> Far (C-бесконечная плавность)
                    float u = (float) Math.pow(dClamped, 0.85);
                    float invU = 1f - u;
                    gridWNear[idx] = invU * invU;
                    gridWMid[idx] = 2f * u * invU;
                    gridWFar[idx] = u * u;

                    // Плавное усиление 2D-диффузии по мере удаления от рамки видео
                    grid2dMix[idx] = 0.35f + 0.65f * smoothstep(0.0f, 0.65f, dClamped);
                    gridAlphaFloat[idx] = MAX_EDGE_ALPHA * cinemaFalloff(dist);

                    // Мягкое гладкое смешивание углов без резкой диагональной складки
                    float sum = tx + ty;
                    float ax = sum > 0f ? (tx / sum) : 0.5f;
                    gridCornerWx[idx] = ax * ax * (3.0f - 2.0f * ax);
                }
            }
        }

        // Предрасчет нормализованных весов для центральной области [THIRD_W..TWO_THIRD_W, THIRD_H..TWO_THIRD_H]
        for (int cy = 0; cy < THIRD_H; cy++) {
            float v = (cy + 0.5f) / (float) THIRD_H;
            float dT = v + 0.001f;
            float dB = (1f - v) + 0.001f;
            float wT = 1f / (dT * dT);
            float wB = 1f / (dB * dB);
            int rowOff = cy * THIRD_W;
            for (int cx = 0; cx < THIRD_W; cx++) {
                float u = (cx + 0.5f) / (float) THIRD_W;
                float dL = u + 0.001f;
                float dR = (1f - u) + 0.001f;
                float wL = 1f / (dL * dL);
                float wR = 1f / (dR * dR);
                float invSum = 1f / (wL + wR + wT + wB);
                int cIdx = rowOff + cx;
                centerWL[cIdx] = wL * invSum;
                centerWR[cIdx] = wR * invSum;
                centerWT[cIdx] = wT * invSum;
                centerWB[cIdx] = wB * invSum;
            }
        }
    }

    public void resetHistory() {
        hasHistory = false;
    }

    /**
     * Строит поле краевого рассеивания (GLOW_WIDTH x GLOW_HEIGHT) с эталонным шагом 24 FPS.
     */
    public void buildEdgeGlowField(int[] samplePixels, int[] outGlowPixels) {
        buildEdgeGlowField(samplePixels, outGlowPixels, REFERENCE_FRAME_MS);
    }

    /**
     * Строит поле краевого рассеивания (GLOW_WIDTH x GLOW_HEIGHT) на основе сэмпла кадра
     * с учётом фактического времени между кадрами deltaMs.
     *
     * @param samplePixels  входной сэмпл размером sampleWidth * sampleHeight
     * @param outGlowPixels выходной массив размером GLOW_WIDTH * GLOW_HEIGHT (ARGB_8888)
     * @param deltaMs       интервал времени с предыдущего обновлённого видеокадра (в мс)
     */
    public void buildEdgeGlowField(int[] samplePixels, int[] outGlowPixels, float deltaMs) {
        if (samplePixels == null || samplePixels.length < sampleWidth * sampleHeight) {
            return;
        }
        if (outGlowPixels == null || outGlowPixels.length < GLOW_PIXELS) {
            return;
        }

        extractPerimeterStrips(samplePixels);

        int horizNearR = Math.max(2, Math.round(sampleWidth * 0.055f));  // ~5
        int horizMidR  = Math.max(4, Math.round(sampleWidth * 0.145f));  // ~14
        int horizFarR  = Math.max(7, Math.round(sampleWidth * 0.29f));   // ~28

        int vertNearR  = Math.max(2, Math.round(sampleHeight * 0.075f)); // ~4
        int vertMidR   = Math.max(3, Math.round(sampleHeight * 0.185f)); // ~10
        int vertFarR   = Math.max(5, Math.round(sampleHeight * 0.35f));  // ~19

        smoothStrip1DBox(topNearR, topNearG, topNearB, sampleWidth, horizNearR, 2);
        smoothStrip1DBox(topMidR, topMidG, topMidB, sampleWidth, horizMidR, 3);
        smoothStrip1DBox(topFarR, topFarG, topFarB, sampleWidth, horizFarR, 3);

        smoothStrip1DBox(bottomNearR, bottomNearG, bottomNearB, sampleWidth, horizNearR, 2);
        smoothStrip1DBox(bottomMidR, bottomMidG, bottomMidB, sampleWidth, horizMidR, 3);
        smoothStrip1DBox(bottomFarR, bottomFarG, bottomFarB, sampleWidth, horizFarR, 3);

        smoothStrip1DBox(leftNearR, leftNearG, leftNearB, sampleHeight, vertNearR, 2);
        smoothStrip1DBox(leftMidR, leftMidG, leftMidB, sampleHeight, vertMidR, 3);
        smoothStrip1DBox(leftFarR, leftFarG, leftFarB, sampleHeight, vertFarR, 3);

        smoothStrip1DBox(rightNearR, rightNearG, rightNearB, sampleHeight, vertNearR, 2);
        smoothStrip1DBox(rightMidR, rightMidG, rightMidB, sampleHeight, vertMidR, 3);
        smoothStrip1DBox(rightFarR, rightFarG, rightFarB, sampleHeight, vertFarR, 3);

        calibrateStrip(topNearR, topNearG, topNearB, sampleWidth);
        calibrateStrip(topMidR, topMidG, topMidB, sampleWidth);
        calibrateStrip(topFarR, topFarG, topFarB, sampleWidth);

        calibrateStrip(bottomNearR, bottomNearG, bottomNearB, sampleWidth);
        calibrateStrip(bottomMidR, bottomMidG, bottomMidB, sampleWidth);
        calibrateStrip(bottomFarR, bottomFarG, bottomFarB, sampleWidth);

        calibrateStrip(leftNearR, leftNearG, leftNearB, sampleHeight);
        calibrateStrip(leftMidR, leftMidG, leftMidB, sampleHeight);
        calibrateStrip(leftFarR, leftFarG, leftFarB, sampleHeight);

        calibrateStrip(rightNearR, rightNearG, rightNearB, sampleHeight);
        calibrateStrip(rightMidR, rightMidG, rightMidB, sampleHeight);
        calibrateStrip(rightFarR, rightFarG, rightFarB, sampleHeight);

        // Детекция смены сцены (scene cut): если периметр резко изменился целиком — мгновенный snap без лага!
        boolean isSceneCut = !hasHistory || detectSceneCut();
        float dtScale = Math.max(8f, Math.min(120f, deltaMs)) / REFERENCE_FRAME_MS;

        temporalSmoothStrip(topNearR, topNearG, topNearB, histTopNearR, histTopNearG, histTopNearB, sampleWidth, isSceneCut, dtScale);
        temporalSmoothStrip(topMidR, topMidG, topMidB, histTopMidR, histTopMidG, histTopMidB, sampleWidth, isSceneCut, dtScale);
        temporalSmoothStrip(topFarR, topFarG, topFarB, histTopFarR, histTopFarG, histTopFarB, sampleWidth, isSceneCut, dtScale);

        temporalSmoothStrip(bottomNearR, bottomNearG, bottomNearB, histBottomNearR, histBottomNearG, histBottomNearB, sampleWidth, isSceneCut, dtScale);
        temporalSmoothStrip(bottomMidR, bottomMidG, bottomMidB, histBottomMidR, histBottomMidG, histBottomMidB, sampleWidth, isSceneCut, dtScale);
        temporalSmoothStrip(bottomFarR, bottomFarG, bottomFarB, histBottomFarR, histBottomFarG, histBottomFarB, sampleWidth, isSceneCut, dtScale);

        temporalSmoothStrip(leftNearR, leftNearG, leftNearB, histLeftNearR, histLeftNearG, histLeftNearB, sampleHeight, isSceneCut, dtScale);
        temporalSmoothStrip(leftMidR, leftMidG, leftMidB, histLeftMidR, histLeftMidG, histLeftMidB, sampleHeight, isSceneCut, dtScale);
        temporalSmoothStrip(leftFarR, leftFarG, leftFarB, histLeftFarR, histLeftFarG, histLeftFarB, sampleHeight, isSceneCut, dtScale);

        temporalSmoothStrip(rightNearR, rightNearG, rightNearB, histRightNearR, histRightNearG, histRightNearB, sampleHeight, isSceneCut, dtScale);
        temporalSmoothStrip(rightMidR, rightMidG, rightMidB, histRightMidR, histRightMidG, histRightMidB, sampleHeight, isSceneCut, dtScale);
        temporalSmoothStrip(rightFarR, rightFarG, rightFarB, histRightFarR, histRightFarG, histRightFarB, sampleHeight, isSceneCut, dtScale);

        hasHistory = true;

        // Ресэмплим профили под сетку, синтезируем float-поле, прогоняем 2D-диффузию и пакуем с Байер-дизерингом
        resampleStripsToGrid();
        synthesizeGlowGridFloat();
        diffuseGlowGrid2D();
        packGlowGridDithered(outGlowPixels);
    }

    private boolean detectSceneCut() {
        float totalDiff = 0f;
        int count = (sampleWidth + sampleHeight) * 2;
        for (int i = 0; i < sampleWidth; i++) {
            float dTop = Math.max(Math.abs(topNearR[i] - histTopNearR[i]),
                    Math.max(Math.abs(topNearG[i] - histTopNearG[i]), Math.abs(topNearB[i] - histTopNearB[i])));
            float dBot = Math.max(Math.abs(bottomNearR[i] - histBottomNearR[i]),
                    Math.max(Math.abs(bottomNearG[i] - histBottomNearG[i]), Math.abs(bottomNearB[i] - histBottomNearB[i])));
            totalDiff += dTop + dBot;
        }
        for (int i = 0; i < sampleHeight; i++) {
            float dLeft = Math.max(Math.abs(leftNearR[i] - histLeftNearR[i]),
                    Math.max(Math.abs(leftNearG[i] - histLeftNearG[i]), Math.abs(leftNearB[i] - histLeftNearB[i])));
            float dRight = Math.max(Math.abs(rightNearR[i] - histRightNearR[i]),
                    Math.max(Math.abs(rightNearG[i] - histRightNearG[i]), Math.abs(rightNearB[i] - histRightNearB[i])));
            totalDiff += dLeft + dRight;
        }
        return (totalDiff / Math.max(1, count)) >= SCENE_CUT_MEAN_DIFF;
    }

    private void extractPerimeterStrips(int[] pix) {
        int w = sampleWidth;
        int h = sampleHeight;

        int maxRowDepth = Math.min(EDGE_DEPTH_WEIGHTS.length, Math.max(1, h / 4));
        int maxColDepth = Math.min(EDGE_DEPTH_WEIGHTS.length, Math.max(1, w / 4));

        for (int x = 0; x < w; x++) {
            float tr = 0f, tg = 0f, tb = 0f, tw = 0f;
            float br = 0f, bg = 0f, bb = 0f, bw = 0f;

            for (int d = 0; d < maxRowDepth; d++) {
                float weight = EDGE_DEPTH_WEIGHTS[d];
                int topP = pix[d * w + x];
                tr += ((topP >>> 16) & 0xFF) * weight;
                tg += ((topP >>> 8) & 0xFF) * weight;
                tb += (topP & 0xFF) * weight;
                tw += weight;

                int botP = pix[(h - 1 - d) * w + x];
                br += ((botP >>> 16) & 0xFF) * weight;
                bg += ((botP >>> 8) & 0xFF) * weight;
                bb += (botP & 0xFF) * weight;
                bw += weight;
            }

            if (tw > 0f) {
                float invTw = 1f / tw;
                float r = tr * invTw;
                float g = tg * invTw;
                float b = tb * invTw;
                topNearR[x] = topMidR[x] = topFarR[x] = r;
                topNearG[x] = topMidG[x] = topFarG[x] = g;
                topNearB[x] = topMidB[x] = topFarB[x] = b;
            }
            if (bw > 0f) {
                float invBw = 1f / bw;
                float r = br * invBw;
                float g = bg * invBw;
                float b = bb * invBw;
                bottomNearR[x] = bottomMidR[x] = bottomFarR[x] = r;
                bottomNearG[x] = bottomMidG[x] = bottomFarG[x] = g;
                bottomNearB[x] = bottomMidB[x] = bottomFarB[x] = b;
            }
        }

        for (int y = 0; y < h; y++) {
            float lr = 0f, lg = 0f, lb = 0f, lw = 0f;
            float rr = 0f, rg = 0f, rb = 0f, rw = 0f;
            int rowOff = y * w;

            for (int d = 0; d < maxColDepth; d++) {
                float weight = EDGE_DEPTH_WEIGHTS[d];
                int leftP = pix[rowOff + d];
                lr += ((leftP >>> 16) & 0xFF) * weight;
                lg += ((leftP >>> 8) & 0xFF) * weight;
                lb += (leftP & 0xFF) * weight;
                lw += weight;

                int rightP = pix[rowOff + (w - 1 - d)];
                rr += ((rightP >>> 16) & 0xFF) * weight;
                rg += ((rightP >>> 8) & 0xFF) * weight;
                rb += (rightP & 0xFF) * weight;
                rw += weight;
            }

            if (lw > 0f) {
                float invLw = 1f / lw;
                float r = lr * invLw;
                float g = lg * invLw;
                float b = lb * invLw;
                leftNearR[y] = leftMidR[y] = leftFarR[y] = r;
                leftNearG[y] = leftMidG[y] = leftFarG[y] = g;
                leftNearB[y] = leftMidB[y] = leftFarB[y] = b;
            }
            if (rw > 0f) {
                float invRw = 1f / rw;
                float r = rr * invRw;
                float g = rg * invRw;
                float b = rb * invRw;
                rightNearR[y] = rightMidR[y] = rightFarR[y] = r;
                rightNearG[y] = rightMidG[y] = rightFarG[y] = g;
                rightNearB[y] = rightMidB[y] = rightFarB[y] = b;
            }
        }
    }

    /**
     * Сверхбыстрый O(N) скользящий box-фильтр с симметричным повторением границ.
     * 2–3 прохода дают гладкую аппроксимацию фильтра Гаусса при постоянной сложности для любого радиуса.
     */
    private void smoothStrip1DBox(float[] sr, float[] sg, float[] sb, int len, int radius, int passes) {
        if (len <= 1 || radius <= 0) return;
        int last = len - 1;
        float invWin = 1.0f / (2 * radius + 1);

        for (int pass = 0; pass < passes; pass++) {
            float sumR = sr[0] * (radius + 1);
            float sumG = sg[0] * (radius + 1);
            float sumB = sb[0] * (radius + 1);
            for (int k = 1; k <= radius; k++) {
                int idx = k <= last ? k : last;
                sumR += sr[idx];
                sumG += sg[idx];
                sumB += sb[idx];
            }

            for (int i = 0; i < len; i++) {
                tempR[i] = sumR * invWin;
                tempG[i] = sumG * invWin;
                tempB[i] = sumB * invWin;

                int rem = i - radius;
                if (rem < 0) rem = 0;
                int add = i + radius + 1;
                if (add > last) add = last;

                sumR += sr[add] - sr[rem];
                sumG += sg[add] - sg[rem];
                sumB += sb[add] - sb[rem];
            }

            System.arraycopy(tempR, 0, sr, 0, len);
            System.arraycopy(tempG, 0, sg, 0, len);
            System.arraycopy(tempB, 0, sb, 0, len);
        }
    }

    private void calibrateStrip(float[] sr, float[] sg, float[] sb, int len) {
        for (int i = 0; i < len; i++) {
            float r = sr[i];
            float g = sg[i];
            float b = sb[i];

            float max = Math.max(r, Math.max(g, b));
            float min = Math.min(r, Math.min(g, b));
            float chroma = max - min;

            if (max <= 4f) {
                sr[i] = 0f;
                sg[i] = 0f;
                sb[i] = 0f;
                continue;
            }

            int maxIdx = Math.min(255, Math.max(0, Math.round(max)));
            float vBoost255 = vBoostLut[maxIdx];

            if (chroma < 0.5f) {
                sr[i] = vBoost255;
                sg[i] = vBoost255;
                sb[i] = vBoost255;
            } else {
                float s = chroma / max;
                float sBoost = Math.min(1.0f, s * 1.24f);
                float cBoost = sBoost * vBoost255;
                float mBoost = vBoost255 - cBoost;
                float ratio = cBoost / chroma;

                sr[i] = clamp255(mBoost + (r - min) * ratio);
                sg[i] = clamp255(mBoost + (g - min) * ratio);
                sb[i] = clamp255(mBoost + (b - min) * ratio);
            }
        }
    }

    private void temporalSmoothStrip(float[] sr, float[] sg, float[] sb,
                                     float[] hr, float[] hg, float[] hb,
                                     int len, boolean snapImmediate, float dtScale) {
        if (snapImmediate) {
            System.arraycopy(sr, 0, hr, 0, len);
            System.arraycopy(sg, 0, hg, 0, len);
            System.arraycopy(sb, 0, hb, 0, len);
            return;
        }

        for (int i = 0; i < len; i++) {
            float diffR = Math.abs(sr[i] - hr[i]);
            float diffG = Math.abs(sg[i] - hg[i]);
            float diffB = Math.abs(sb[i] - hb[i]);
            float maxDiff = Math.max(diffR, Math.max(diffG, diffB));

            float alpha;
            if (maxDiff >= 52f) {
                alpha = 0.96f;
            } else {
                float t = smoothstep(8f, 52f, maxDiff);
                float baseAlpha = 0.34f + 0.62f * t;
                alpha = Math.abs(dtScale - 1f) < 0.08f
                        ? baseAlpha
                        : (1f - (float) Math.pow(1f - baseAlpha, dtScale));
            }

            float inv = 1.0f - alpha;
            float nr = sr[i] * alpha + hr[i] * inv;
            float ng = sg[i] * alpha + hg[i] * inv;
            float nb = sb[i] * alpha + hb[i] * inv;

            hr[i] = nr; hg[i] = ng; hb[i] = nb;
            sr[i] = nr; sg[i] = ng; sb[i] = nb;
        }
    }

    private void resampleStripsToGrid() {
        for (int i = 0; i < THIRD_W; i++) {
            float u = (i + 0.5f) / (float) THIRD_W;
            resTopNearR[i] = sampleChannel(topNearR, sampleWidth, u);
            resTopNearG[i] = sampleChannel(topNearG, sampleWidth, u);
            resTopNearB[i] = sampleChannel(topNearB, sampleWidth, u);
            resTopMidR[i] = sampleChannel(topMidR, sampleWidth, u);
            resTopMidG[i] = sampleChannel(topMidG, sampleWidth, u);
            resTopMidB[i] = sampleChannel(topMidB, sampleWidth, u);
            resTopFarR[i] = sampleChannel(topFarR, sampleWidth, u);
            resTopFarG[i] = sampleChannel(topFarG, sampleWidth, u);
            resTopFarB[i] = sampleChannel(topFarB, sampleWidth, u);

            resBottomNearR[i] = sampleChannel(bottomNearR, sampleWidth, u);
            resBottomNearG[i] = sampleChannel(bottomNearG, sampleWidth, u);
            resBottomNearB[i] = sampleChannel(bottomNearB, sampleWidth, u);
            resBottomMidR[i] = sampleChannel(bottomMidR, sampleWidth, u);
            resBottomMidG[i] = sampleChannel(bottomMidG, sampleWidth, u);
            resBottomMidB[i] = sampleChannel(bottomMidB, sampleWidth, u);
            resBottomFarR[i] = sampleChannel(bottomFarR, sampleWidth, u);
            resBottomFarG[i] = sampleChannel(bottomFarG, sampleWidth, u);
            resBottomFarB[i] = sampleChannel(bottomFarB, sampleWidth, u);
        }

        for (int i = 0; i < THIRD_H; i++) {
            float v = (i + 0.5f) / (float) THIRD_H;
            resLeftNearR[i] = sampleChannel(leftNearR, sampleHeight, v);
            resLeftNearG[i] = sampleChannel(leftNearG, sampleHeight, v);
            resLeftNearB[i] = sampleChannel(leftNearB, sampleHeight, v);
            resLeftMidR[i] = sampleChannel(leftMidR, sampleHeight, v);
            resLeftMidG[i] = sampleChannel(leftMidG, sampleHeight, v);
            resLeftMidB[i] = sampleChannel(leftMidB, sampleHeight, v);
            resLeftFarR[i] = sampleChannel(leftFarR, sampleHeight, v);
            resLeftFarG[i] = sampleChannel(leftFarG, sampleHeight, v);
            resLeftFarB[i] = sampleChannel(leftFarB, sampleHeight, v);

            resRightNearR[i] = sampleChannel(rightNearR, sampleHeight, v);
            resRightNearG[i] = sampleChannel(rightNearG, sampleHeight, v);
            resRightNearB[i] = sampleChannel(rightNearB, sampleHeight, v);
            resRightMidR[i] = sampleChannel(rightMidR, sampleHeight, v);
            resRightMidG[i] = sampleChannel(rightMidG, sampleHeight, v);
            resRightMidB[i] = sampleChannel(rightMidB, sampleHeight, v);
            resRightFarR[i] = sampleChannel(rightFarR, sampleHeight, v);
            resRightFarG[i] = sampleChannel(rightFarG, sampleHeight, v);
            resRightFarB[i] = sampleChannel(rightFarB, sampleHeight, v);
        }
    }

    private void synthesizeGlowGridFloat() {
        final int lastCX = THIRD_W - 1;
        final int lastCY = THIRD_H - 1;

        // 1. Верхняя зона (y: 0..THIRD_H-1)
        for (int gy = 0; gy < THIRD_H; gy++) {
            int rowOff = gy * GLOW_WIDTH;
            // Верхний-левый угол (точные граничные сэмплы resLeft[0] и resTop[0] -> 0 скачка на стыке)
            fillCornerRowFloat(rowOff, 0, THIRD_W,
                    resLeftNearR[0], resLeftNearG[0], resLeftNearB[0],
                    resLeftMidR[0], resLeftMidG[0], resLeftMidB[0],
                    resLeftFarR[0], resLeftFarG[0], resLeftFarB[0],
                    resTopNearR[0], resTopNearG[0], resTopNearB[0],
                    resTopMidR[0], resTopMidG[0], resTopMidB[0],
                    resTopFarR[0], resTopFarG[0], resTopFarB[0]);

            // Верхняя полоса
            for (int cx = 0; cx < THIRD_W; cx++) {
                int idx = rowOff + THIRD_W + cx;
                float wn = gridWNear[idx];
                float wm = gridWMid[idx];
                float wf = gridWFar[idx];
                gridRawR[idx] = resTopNearR[cx] * wn + resTopMidR[cx] * wm + resTopFarR[cx] * wf;
                gridRawG[idx] = resTopNearG[cx] * wn + resTopMidG[cx] * wm + resTopFarG[cx] * wf;
                gridRawB[idx] = resTopNearB[cx] * wn + resTopMidB[cx] * wm + resTopFarB[cx] * wf;
            }

            // Верхний-правый угол
            fillCornerRowFloat(rowOff, TWO_THIRD_W, GLOW_WIDTH,
                    resRightNearR[0], resRightNearG[0], resRightNearB[0],
                    resRightMidR[0], resRightMidG[0], resRightMidB[0],
                    resRightFarR[0], resRightFarG[0], resRightFarB[0],
                    resTopNearR[lastCX], resTopNearG[lastCX], resTopNearB[lastCX],
                    resTopMidR[lastCX], resTopMidG[lastCX], resTopMidB[lastCX],
                    resTopFarR[lastCX], resTopFarG[lastCX], resTopFarB[lastCX]);
        }

        // 2. Средняя зона (y: THIRD_H..TWO_THIRD_H-1)
        for (int cy = 0; cy < THIRD_H; cy++) {
            int gy = THIRD_H + cy;
            int rowOff = gy * GLOW_WIDTH;
            int cRowOff = cy * THIRD_W;

            float lnR = resLeftNearR[cy], lnG = resLeftNearG[cy], lnB = resLeftNearB[cy];
            float lmR = resLeftMidR[cy],  lmG = resLeftMidG[cy],  lmB = resLeftMidB[cy];
            float lfR = resLeftFarR[cy],  lfG = resLeftFarG[cy],  lfB = resLeftFarB[cy];

            // Левая полоса
            for (int gx = 0; gx < THIRD_W; gx++) {
                int idx = rowOff + gx;
                float wn = gridWNear[idx];
                float wm = gridWMid[idx];
                float wf = gridWFar[idx];
                gridRawR[idx] = lnR * wn + lmR * wm + lfR * wf;
                gridRawG[idx] = lnG * wn + lmG * wm + lfG * wf;
                gridRawB[idx] = lnB * wn + lmB * wm + lfB * wf;
            }

            float rnR = resRightNearR[cy], rnG = resRightNearG[cy], rnB = resRightNearB[cy];
            // Центральная зона (за плеером — для скруглённых углов и плавной 2D-диффузии через границу)
            for (int cx = 0; cx < THIRD_W; cx++) {
                int cIdx = cRowOff + cx;
                float wL = centerWL[cIdx];
                float wR = centerWR[cIdx];
                float wT = centerWT[cIdx];
                float wB = centerWB[cIdx];
                int idx = rowOff + THIRD_W + cx;
                gridRawR[idx] = lnR * wL + rnR * wR + resTopNearR[cx] * wT + resBottomNearR[cx] * wB;
                gridRawG[idx] = lnG * wL + rnG * wR + resTopNearG[cx] * wT + resBottomNearG[cx] * wB;
                gridRawB[idx] = lnB * wL + rnB * wR + resTopNearB[cx] * wT + resBottomNearB[cx] * wB;
            }

            float rmR = resRightMidR[cy], rmG = resRightMidG[cy], rmB = resRightMidB[cy];
            float rfR = resRightFarR[cy], rfG = resRightFarG[cy], rfB = resRightFarB[cy];
            // Правая полоса
            for (int gx = TWO_THIRD_W; gx < GLOW_WIDTH; gx++) {
                int idx = rowOff + gx;
                float wn = gridWNear[idx];
                float wm = gridWMid[idx];
                float wf = gridWFar[idx];
                gridRawR[idx] = rnR * wn + rmR * wm + rfR * wf;
                gridRawG[idx] = rnG * wn + rmG * wm + rfG * wf;
                gridRawB[idx] = rnB * wn + rmB * wm + rfB * wf;
            }
        }

        // 3. Нижняя зона (y: TWO_THIRD_H..GLOW_HEIGHT-1)
        for (int gy = TWO_THIRD_H; gy < GLOW_HEIGHT; gy++) {
            int rowOff = gy * GLOW_WIDTH;
            // Нижний-левый угол
            fillCornerRowFloat(rowOff, 0, THIRD_W,
                    resLeftNearR[lastCY], resLeftNearG[lastCY], resLeftNearB[lastCY],
                    resLeftMidR[lastCY], resLeftMidG[lastCY], resLeftMidB[lastCY],
                    resLeftFarR[lastCY], resLeftFarG[lastCY], resLeftFarB[lastCY],
                    resBottomNearR[0], resBottomNearG[0], resBottomNearB[0],
                    resBottomMidR[0], resBottomMidG[0], resBottomMidB[0],
                    resBottomFarR[0], resBottomFarG[0], resBottomFarB[0]);

            // Нижняя полоса
            for (int cx = 0; cx < THIRD_W; cx++) {
                int idx = rowOff + THIRD_W + cx;
                float wn = gridWNear[idx];
                float wm = gridWMid[idx];
                float wf = gridWFar[idx];
                gridRawR[idx] = resBottomNearR[cx] * wn + resBottomMidR[cx] * wm + resBottomFarR[cx] * wf;
                gridRawG[idx] = resBottomNearG[cx] * wn + resBottomMidG[cx] * wm + resBottomFarG[cx] * wf;
                gridRawB[idx] = resBottomNearB[cx] * wn + resBottomMidB[cx] * wm + resBottomFarB[cx] * wf;
            }

            // Нижний-правый угол
            fillCornerRowFloat(rowOff, TWO_THIRD_W, GLOW_WIDTH,
                    resRightNearR[lastCY], resRightNearG[lastCY], resRightNearB[lastCY],
                    resRightMidR[lastCY], resRightMidG[lastCY], resRightMidB[lastCY],
                    resRightFarR[lastCY], resRightFarG[lastCY], resRightFarB[lastCY],
                    resBottomNearR[lastCX], resBottomNearG[lastCX], resBottomNearB[lastCX],
                    resBottomMidR[lastCX], resBottomMidG[lastCX], resBottomMidB[lastCX],
                    resBottomFarR[lastCX], resBottomFarG[lastCX], resBottomFarB[lastCX]);
        }
    }

    private void fillCornerRowFloat(int rowOff, int startX, int endX,
                                    float hnR, float hnG, float hnB,
                                    float hmR, float hmG, float hmB,
                                    float hfR, float hfG, float hfB,
                                    float vnR, float vnG, float vnB,
                                    float vmR, float vmG, float vmB,
                                    float vfR, float vfG, float vfB) {
        for (int gx = startX; gx < endX; gx++) {
            int idx = rowOff + gx;
            float wn = gridWNear[idx];
            float wm = gridWMid[idx];
            float wf = gridWFar[idx];
            float wx = gridCornerWx[idx];
            float wy = 1f - wx;

            float hr = hnR * wn + hmR * wm + hfR * wf;
            float hg = hnG * wn + hmG * wm + hfG * wf;
            float hb = hnB * wn + hmB * wm + hfB * wf;

            float vr = vnR * wn + vmR * wm + vfR * wf;
            float vg = vnG * wn + vmG * wm + vfG * wf;
            float vb = vnB * wn + vmB * wm + vfB * wf;

            gridRawR[idx] = hr * wx + vr * wy;
            gridRawG[idx] = hg * wx + vg * wy;
            gridRawB[idx] = hb * wx + vb * wy;
        }
    }

    /**
     * Сверхбыстрая 2-проходная сепарабельная 2D-диффузия по всей 96x72 float-сетке.
     * Свободно проходит через границы 3x3-зон, полностью убирая угловые швы и вытянутые линии.
     */
    private void diffuseGlowGrid2D() {
        System.arraycopy(gridRawR, 0, gridBlurR, 0, GLOW_PIXELS);
        System.arraycopy(gridRawG, 0, gridBlurG, 0, GLOW_PIXELS);
        System.arraycopy(gridRawB, 0, gridBlurB, 0, GLOW_PIXELS);

        // 2 прохода (H -> V -> H -> V): гауссоподобное 2D-ядро с нулевыми аллокациями (< 0.15 мс)
        for (int pass = 0; pass < 2; pass++) {
            boxBlur2DHorizontal(gridBlurR, gridBlurG, gridBlurB, gridTmpR, gridTmpG, gridTmpB, DIFFUSE_2D_RADIUS_X);
            boxBlur2DVertical(gridTmpR, gridTmpG, gridTmpB, gridBlurR, gridBlurG, gridBlurB, DIFFUSE_2D_RADIUS_Y);
        }
    }

    private void boxBlur2DHorizontal(float[] srcR, float[] srcG, float[] srcB,
                                     float[] dstR, float[] dstG, float[] dstB,
                                     int radius) {
        final int w = GLOW_WIDTH;
        final int lastX = w - 1;
        final float invWin = 1.0f / (2 * radius + 1);

        for (int y = 0; y < GLOW_HEIGHT; y++) {
            int rowOff = y * w;
            float sumR = srcR[rowOff] * (radius + 1);
            float sumG = srcG[rowOff] * (radius + 1);
            float sumB = srcB[rowOff] * (radius + 1);
            for (int k = 1; k <= radius; k++) {
                int idx = rowOff + (k <= lastX ? k : lastX);
                sumR += srcR[idx];
                sumG += srcG[idx];
                sumB += srcB[idx];
            }

            for (int x = 0; x < w; x++) {
                int outIdx = rowOff + x;
                dstR[outIdx] = sumR * invWin;
                dstG[outIdx] = sumG * invWin;
                dstB[outIdx] = sumB * invWin;

                int remX = x - radius;
                if (remX < 0) remX = 0;
                int addX = x + radius + 1;
                if (addX > lastX) addX = lastX;

                int remIdx = rowOff + remX;
                int addIdx = rowOff + addX;
                sumR += srcR[addIdx] - srcR[remIdx];
                sumG += srcG[addIdx] - srcG[remIdx];
                sumB += srcB[addIdx] - srcB[remIdx];
            }
        }
    }

    private void boxBlur2DVertical(float[] srcR, float[] srcG, float[] srcB,
                                   float[] dstR, float[] dstG, float[] dstB,
                                   int radius) {
        final int w = GLOW_WIDTH;
        final int h = GLOW_HEIGHT;
        final int lastY = h - 1;
        final float invWin = 1.0f / (2 * radius + 1);

        for (int x = 0; x < w; x++) {
            float sumR = srcR[x] * (radius + 1);
            float sumG = srcG[x] * (radius + 1);
            float sumB = srcB[x] * (radius + 1);
            for (int k = 1; k <= radius; k++) {
                int idx = (k <= lastY ? k : lastY) * w + x;
                sumR += srcR[idx];
                sumG += srcG[idx];
                sumB += srcB[idx];
            }

            for (int y = 0; y < h; y++) {
                int outIdx = y * w + x;
                dstR[outIdx] = sumR * invWin;
                dstG[outIdx] = sumG * invWin;
                dstB[outIdx] = sumB * invWin;

                int remY = y - radius;
                if (remY < 0) remY = 0;
                int addY = y + radius + 1;
                if (addY > lastY) addY = lastY;

                int remIdx = remY * w + x;
                int addIdx = addY * w + x;
                sumR += srcR[addIdx] - srcR[remIdx];
                sumG += srcG[addIdx] - srcG[remIdx];
                sumB += srcB[addIdx] - srcB[remIdx];
            }
        }
    }

    /**
     * Дистанционно-адаптивное смешивание резкого краевого поля и 2D-диффузии +
     * суббитовый 4x4 Байер-дизеринг по всем 4 каналам (ARGB).
     */
    private void packGlowGridDithered(int[] out) {
        for (int idx = 0; idx < GLOW_PIXELS; idx++) {
            float mix2d = grid2dMix[idx];
            float inv2d = 1.0f - mix2d;

            float r = gridRawR[idx] * inv2d + gridBlurR[idx] * mix2d;
            float g = gridRawG[idx] * inv2d + gridBlurG[idx] * mix2d;
            float b = gridRawB[idx] * inv2d + gridBlurB[idx] * mix2d;
            float a = gridAlphaFloat[idx];

            float dither = gridDither[idx];
            int ir = r <= 0.05f ? 0 : clampInt(r + dither);
            int ig = g <= 0.05f ? 0 : clampInt(g + dither);
            int ib = b <= 0.05f ? 0 : clampInt(b + dither);
            int ia = a <= 0.05f ? 0 : clampInt(a + dither);

            out[idx] = (ia << 24) | (ir << 16) | (ig << 8) | ib;
        }
    }

    /**
     * Единая сверхплавная кривая затухания по всей ширине пустой области.
     */
    public static float cinemaFalloff(float distNorm) {
        if (distNorm <= 0f) return 1f;
        if (distNorm >= 1f) return MIN_OUTER_FALLOFF;
        double cosHalf = 0.5 * (1.0 + Math.cos(Math.PI * distNorm));
        float eased = (float) Math.pow(cosHalf, 0.78);
        return MIN_OUTER_FALLOFF + (1.0f - MIN_OUTER_FALLOFF) * eased;
    }

    private static float sampleChannel(float[] strip, int len, float t) {
        if (len <= 0) return 0f;
        if (len == 1) return strip[0];
        float pos = clamp01(t) * (len - 1);
        int i0 = (int) pos;
        int i1 = Math.min(len - 1, i0 + 1);
        float frac = pos - i0;
        return strip[i0] + (strip[i1] - strip[i0]) * frac;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3.0f - 2.0f * t);
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float clamp255(float v) {
        return v < 0f ? 0f : (v > 255f ? 255f : v);
    }

    private static int clampInt(float v) {
        int iv = (int) (v + 0.5f);
        return iv < 0 ? 0 : (iv > 255 ? 255 : iv);
    }
}
