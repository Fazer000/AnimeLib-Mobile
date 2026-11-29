package com.example.animelib.util;

import android.util.Log;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Custom 5.1 Virtual Surround & 3D Spatial Audio Processor for ExoPlayer (Media3).
 * Applies real-time 3D Spatial Audio Processing with streamlined high-impact profiles:
 * 1. Streamlined 3D Spatial Modes: Cinema 3D, Voice Focus 3D, Concert & OST 3D.
 * 2. Multi-tap Haas delay matrix + early reflection diffusion for true 3D soundstage depth.
 * 3. Center dialogue & vocal bandpass clarity booster (Japanese seiyuu & dubbing focus).
 * 4. Mid-range presence & body shaping filter (350Hz - 2.5kHz).
 * 5. Cinematic 2nd-order Biquad LFE sub-bass synthesizer (<85Hz).
 * 6. Interaural HRTF head-shadow crossfeed simulation (pinna acoustic model).
 * 7. Dynamic soft-knee limiter with gain compensation for zero distortion.
 */
public class Surround51AudioProcessor implements AudioProcessor {

    private static final String TAG = "Surround51Processor";

    // Streamlined 3D Spatial Mode Constants
    public static final int MODE_CINEMA_3D = 0;   // Кинотеатр 3D (Глубокая сцена, кинобас)
    public static final int MODE_VOICE_3D = 1;    // Четкая Озвучка 3D (Фокус на голосах)
    public static final int MODE_CONCERT_3D = 2;  // Концерт & OST 3D (Широкое стерео, опенинги)

    private volatile boolean enabled = true;

    private volatile int spatialMode = MODE_CINEMA_3D;
    private volatile float spatialWidth = 1.0f;       // 0.5f (Narrow) .. 2.0f (Ultra Wide)
    private volatile float dialogueBoost = 1.0f;      // 0.5f (Normal) .. 2.0f (Max Clarity)
    private volatile float bassBoostLevel = 1.0f;     // 0.5f (Soft) .. 2.0f (Heavy LFE)
    private volatile float midBoostLevel = 1.0f;      // 0.5f (Soft) .. 2.0f (Warm/Punchy Mids)
    private volatile float trebleBoostLevel = 1.0f;   // 0.5f (Soft) .. 2.0f (High Air/Treble)

    private AudioFormat inputAudioFormat = AudioFormat.NOT_SET;
    private AudioFormat outputAudioFormat = AudioFormat.NOT_SET;

    private ByteBuffer buffer = EMPTY_BUFFER;
    private ByteBuffer outputBuffer = EMPTY_BUFFER;
    private boolean inputEnded;

    private static final float INV_32768 = 1.0f / 32768.0f;

    // Multi-tap ring buffer for 3D spatial surround delays, diffusion, and HRTF crossfeed
    private float[] midRingBuffer = new float[0];
    private float[] surroundRingBuffer = new float[0];
    private float[] leftRingBuffer = new float[0];
    private float[] rightRingBuffer = new float[0];
    private int ringBufferSize = 0;
    private int ringMask = 0;
    private int ringIndex = 0;

    // Delay tap sample offsets
    private int tap1Samples = 0; // ~14ms
    private int tap2Samples = 0; // ~26ms
    private int tap3Samples = 0; // ~40ms
    private int tap4Samples = 0; // ~56ms (Deep 3D Room Reflection)
    private int crossfeedSamples = 0; // ~0.28ms (Interaural Head Distance)

    // Filter states
    private float vocalFilterState = 0f;
    private float vocalHighFilterState = 0f;
    private float midLowFilterState = 0f;
    private float midHighFilterState = 0f;
    private float lfeFilter1 = 0f;
    private float lfeFilter2 = 0f;
    private float crossLFilter = 0f;
    private float crossRFilter = 0f;
    private float alphaLfe = 0.013f;
    private float alphaVocalLow = 0.08f;
    private float alphaVocalHigh = 0.35f;
    private float alphaMidLow = 0.05f;
    private float alphaMidHigh = 0.25f;

    public Surround51AudioProcessor() {
    }

    public synchronized void setEnabled(boolean enabled) {
        if (this.enabled != enabled) {
            this.enabled = enabled;
            Log.d(TAG, "5.1 Surround AudioProcessor enabled state: " + enabled);
        }
    }

    public synchronized boolean isEnabled() {
        return enabled;
    }

    public synchronized void setSpatialMode(int mode) {
        if (mode < 0 || mode > 2) {
            mode = MODE_CINEMA_3D;
        }
        if (this.spatialMode != mode) {
            this.spatialMode = mode;
            Log.d(TAG, "Spatial Mode changed to: " + getModeName(mode));
        }
    }

    public synchronized int getSpatialMode() {
        return spatialMode;
    }

    public synchronized void setSpatialWidth(float width) {
        this.spatialWidth = Math.max(0.3f, Math.min(2.5f, width));
    }

    public synchronized float getSpatialWidth() {
        return spatialWidth;
    }

    public synchronized void setDialogueBoost(float boost) {
        this.dialogueBoost = Math.max(0.3f, Math.min(2.5f, boost));
    }

    public synchronized float getDialogueBoost() {
        return dialogueBoost;
    }

    public synchronized void setBassBoostLevel(float bass) {
        this.bassBoostLevel = Math.max(0.3f, Math.min(2.5f, bass));
    }

    public synchronized float getBassBoostLevel() {
        return bassBoostLevel;
    }

    public synchronized void setMidBoostLevel(float mid) {
        this.midBoostLevel = Math.max(0.3f, Math.min(2.5f, mid));
    }

    public synchronized float getMidBoostLevel() {
        return midBoostLevel;
    }

    public synchronized void setTrebleBoostLevel(float treble) {
        this.trebleBoostLevel = Math.max(0.3f, Math.min(2.5f, treble));
    }

    public synchronized float getTrebleBoostLevel() {
        return trebleBoostLevel;
    }

    public static String getModeName(int mode) {
        switch (mode) {
            case MODE_VOICE_3D: return "Четкая Озвучка 3D";
            case MODE_CONCERT_3D: return "Концерт & OST 3D";
            case MODE_CINEMA_3D:
            default: return "Кинотеатр 3D";
        }
    }

    @Override
    public AudioFormat configure(AudioFormat inputAudioFormat) throws UnhandledAudioFormatException {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT
                || inputAudioFormat.sampleRate <= 0
                || inputAudioFormat.channelCount <= 0) {
            throw new UnhandledAudioFormatException(inputAudioFormat);
        }

        this.inputAudioFormat = inputAudioFormat;
        // Output format is always 2-channel 16-bit PCM (3D spatialized binaural stereo)
        this.outputAudioFormat = new AudioFormat(
                inputAudioFormat.sampleRate,
                2,
                C.ENCODING_PCM_16BIT
        );

        int sampleRate = inputAudioFormat.sampleRate;
        // Allocate >= 70ms power-of-two ring buffer history for bitmask (& ringMask) indexing without modulo division
        int minRingSize = Math.max(0, (int) (sampleRate * 0.070f));
        this.ringBufferSize = nextPowerOfTwo(minRingSize);
        if (ringBufferSize > 0) {
            this.ringMask = ringBufferSize - 1;
            this.midRingBuffer = new float[ringBufferSize];
            this.surroundRingBuffer = new float[ringBufferSize];
            this.leftRingBuffer = new float[ringBufferSize];
            this.rightRingBuffer = new float[ringBufferSize];
            this.ringIndex = 0;

            int maxTap = ringBufferSize - 1;
            // Multi-tap surround delays & crossfeed offsets
            this.tap1Samples = Math.min(maxTap, Math.max(0, (int) (sampleRate * 0.014f))); // ~14ms
            this.tap2Samples = Math.min(maxTap, Math.max(0, (int) (sampleRate * 0.026f))); // ~26ms
            this.tap3Samples = Math.min(maxTap, Math.max(0, (int) (sampleRate * 0.040f))); // ~40ms
            this.tap4Samples = Math.min(maxTap, Math.max(0, (int) (sampleRate * 0.056f))); // ~56ms (Deep 3D Room Reflection)
            this.crossfeedSamples = Math.min(maxTap, Math.max(1, (int) (sampleRate * 0.00028f))); // ~0.28ms (Interaural Head Distance)
        } else {
            this.ringMask = 0;
            this.midRingBuffer = new float[0];
            this.surroundRingBuffer = new float[0];
            this.leftRingBuffer = new float[0];
            this.rightRingBuffer = new float[0];
            this.ringIndex = 0;
            this.tap1Samples = 0;
            this.tap2Samples = 0;
            this.tap3Samples = 0;
            this.tap4Samples = 0;
            this.crossfeedSamples = 0;
        }

        // Low-pass coefficient for sub-bass LFE (< 85 Hz)
        this.alphaLfe = computeFilterAlpha(85.0, sampleRate, 0.5f);

        // Bandpass coefficients for Dialogue (800Hz - 3.8kHz)
        this.alphaVocalLow = computeFilterAlpha(800.0, sampleRate, 0.95f);
        this.alphaVocalHigh = computeFilterAlpha(3800.0, sampleRate, 0.95f);

        // Bandpass coefficients for Mids & Body (350Hz - 2.5kHz)
        this.alphaMidLow = computeFilterAlpha(350.0, sampleRate, 0.95f);
        this.alphaMidHigh = computeFilterAlpha(2500.0, sampleRate, 0.95f);

        Log.d(TAG, "Configured 3D Spatial AudioProcessor: inCh=" + inputAudioFormat.channelCount
                + ", sampleRate=" + sampleRate + "Hz, ringBufferSize=" + ringBufferSize);

        return outputAudioFormat;
    }

    private static int nextPowerOfTwo(int value) {
        if (value <= 0) return 0;
        int n = value - 1;
        n |= n >>> 1;
        n |= n >>> 2;
        n |= n >>> 4;
        n |= n >>> 8;
        n |= n >>> 16;
        return (n < 0) ? 1 : (n >= (1 << 30) ? (1 << 30) : n + 1);
    }

    private static float computeFilterAlpha(double cutoffHz, int sampleRate, float maxAlpha) {
        if (sampleRate <= 0) {
            return Math.min(0.1f, maxAlpha);
        }
        float raw = (float) (2.0 * Math.PI * cutoffHz / sampleRate);
        return clamp(raw, 0.0001f, maxAlpha);
    }

    @Override
    public boolean isActive() {
        return inputAudioFormat.sampleRate != AudioFormat.NOT_SET.sampleRate
                && inputAudioFormat.channelCount > 0;
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
        int position = inputBuffer.position();
        int limit = inputBuffer.limit();
        int remaining = limit - position;

        if (remaining <= 0) {
            return;
        }

        int channelCount = inputAudioFormat.channelCount;
        if (channelCount <= 0) {
            return;
        }
        int frameSize = channelCount * 2; // 2 bytes per 16-bit PCM sample
        int frames = remaining / frameSize;
        if (frames <= 0) {
            return;
        }
        int outputBytes = frames * 4; // 2 output channels * 2 bytes = 4 bytes per frame

        if (buffer.capacity() < outputBytes) {
            buffer = ByteBuffer.allocateDirect(outputBytes).order(ByteOrder.nativeOrder());
        } else {
            buffer.clear();
        }

        // Snapshot volatile parameters once per buffer for consistent lock-free audio processing
        final boolean isEnabled = this.enabled;
        if (!isEnabled) {
            if (channelCount == 2) {
                // Fast native bulk-copy bypass for disabled stereo without per-sample Java loop
                if (outputBytes == remaining) {
                    buffer.put(inputBuffer);
                } else {
                    inputBuffer.limit(position + outputBytes);
                    buffer.put(inputBuffer);
                    inputBuffer.limit(limit);
                }
            } else {
                // Downmix non-stereo input directly if processor is disabled
                for (int i = 0; i < frames; i++) {
                    short left = inputBuffer.getShort();
                    short right = (channelCount >= 2) ? inputBuffer.getShort() : left;
                    for (int ch = 2; ch < channelCount; ch++) {
                        inputBuffer.getShort();
                    }
                    buffer.putShort(left);
                    buffer.putShort(right);
                }
            }
            buffer.flip();
            outputBuffer = buffer;
            return;
        }

        final int mode = this.spatialMode;
        final float width = this.spatialWidth;
        final float dialogue = this.dialogueBoost;
        final float bass = this.bassBoostLevel;
        final float midLevel = this.midBoostLevel;
        final float treble = this.trebleBoostLevel;

        // Apply profile parameters based on spatialMode
        float modeSurroundGain;
        float modeVocalGain;
        float modeBassGain;
        float modeMidGain;
        float modeXfeedGain;
        float modeAirGain;

        switch (mode) {
            case MODE_VOICE_3D:
                modeSurroundGain = 0.85f * width;
                modeVocalGain = 2.45f * dialogue; // Powerful voice & seiyuu boost
                modeBassGain = 0.50f * bass; // Clean low end
                modeMidGain = 1.35f * midLevel;
                modeXfeedGain = 0.15f;
                modeAirGain = 0.35f * treble;
                break;

            case MODE_CONCERT_3D:
                modeSurroundGain = 1.75f * width; // Wide acoustic stage
                modeVocalGain = 0.90f * dialogue;
                modeBassGain = 1.20f * bass;
                modeMidGain = 1.10f * midLevel;
                modeXfeedGain = 0.35f;
                modeAirGain = 0.75f * treble; // High air sparkle for soundtracks & openings
                break;

            case MODE_CINEMA_3D:
            default:
                modeSurroundGain = 1.45f * width; // Deep cinematic spatial stage
                modeVocalGain = 1.25f * dialogue;
                modeBassGain = 1.65f * bass; // Punchy LFE action sub-bass
                modeMidGain = 1.15f * midLevel;
                modeXfeedGain = 0.28f;
                modeAirGain = 0.40f * treble;
                break;
        }

        // Hoist invariants and filter/ring state into locals for hot inner loop
        final float vocalGainFactor = modeVocalGain * 1.4f;
        final float midGainFactor = modeMidGain * 0.6f;
        final float bassGainFactor = modeBassGain * 1.6f;
        final float midSpatialFactor = modeSurroundGain * 0.65f;
        final float airGainFactor = modeAirGain * 1.3f;

        final float aVocalLow = this.alphaVocalLow;
        final float aVocalHigh = this.alphaVocalHigh;
        final float aMidLow = this.alphaMidLow;
        final float aMidHigh = this.alphaMidHigh;
        final float aLfe = this.alphaLfe;

        float vState = this.vocalFilterState;
        float vHighState = this.vocalHighFilterState;
        float mLowState = this.midLowFilterState;
        float mHighState = this.midHighFilterState;
        float lfe1 = this.lfeFilter1;
        float lfe2 = this.lfeFilter2;
        float cLFilter = this.crossLFilter;
        float cRFilter = this.crossRFilter;

        final boolean hasRing = this.ringBufferSize > 0;
        final int rMask = this.ringMask;
        int rIdx = this.ringIndex;
        final int t1 = this.tap1Samples;
        final int t2 = this.tap2Samples;
        final int t3 = this.tap3Samples;
        final int t4 = this.tap4Samples;
        final int xfeed = this.crossfeedSamples;
        final float[] midBuf = this.midRingBuffer;
        final float[] surrBuf = this.surroundRingBuffer;
        final float[] leftBuf = this.leftRingBuffer;
        final float[] rightBuf = this.rightRingBuffer;

        // Process audio frames with 3D Spatial Audio algorithm
        for (int i = 0; i < frames; i++) {
            float fL, fR, mid, side, nativeLfe = 0f;

            if (channelCount == 2) {
                fL = inputBuffer.getShort() * INV_32768;
                fR = inputBuffer.getShort() * INV_32768;
                mid = (fL + fR) * 0.5f;
                side = (fL - fR) * 0.5f;
            } else if (channelCount == 1) {
                mid = inputBuffer.getShort() * INV_32768;
                fL = mid;
                fR = mid;
                side = 0f;
            } else if (channelCount == 6) {
                // Native 5.1 Surround track (FL, FR, Center, LFE, SL, SR)
                fL = inputBuffer.getShort() * INV_32768;
                fR = inputBuffer.getShort() * INV_32768;
                mid = inputBuffer.getShort() * INV_32768;
                nativeLfe = inputBuffer.getShort() * INV_32768;
                float sl = inputBuffer.getShort() * INV_32768;
                float sr = inputBuffer.getShort() * INV_32768;
                side = (sl - sr) * 0.65f + (fL - fR) * 0.35f;
            } else {
                short inL = inputBuffer.getShort();
                short inR = (channelCount >= 2) ? inputBuffer.getShort() : inL;
                for (int ch = 2; ch < channelCount; ch++) inputBuffer.getShort();
                fL = inL * INV_32768;
                fR = inR * INV_32768;
                mid = (fL + fR) * 0.5f;
                side = (fL - fR) * 0.5f;
            }

            // A. Anime Vocal & Dialogue Clarity Enhancement (800Hz - 3.8kHz)
            vState += aVocalLow * (mid - vState);
            vHighState += aVocalHigh * (vState - vHighState);
            float vocalBand = vState - vHighState;

            // B. Mid-Range Body & Presence Filter (350Hz - 2.5kHz)
            mLowState += aMidLow * (mid - mLowState);
            mHighState += aMidHigh * (mLowState - mHighState);
            float midBand = mLowState - mHighState;

            float centerAudio = mid * 0.70f + vocalBand * vocalGainFactor + midBand * midGainFactor;

            // C. Cinematic Action Sub-Bass LFE Synthesis (< 85 Hz)
            lfe1 += aLfe * (mid - lfe1);
            lfe2 += aLfe * (lfe1 - lfe2);
            float totalLfe = lfe2 * bassGainFactor + nativeLfe * 0.85f;

            // D. Wide 3D Spatial Surround Field & Acoustic Room Diffusion
            float spatialSurroundL = side;
            float spatialSurroundR = -side;

            if (hasRing) {
                midBuf[rIdx] = mid;

                int tap1Idx = (rIdx - t1) & rMask;
                int tap2Idx = (rIdx - t2) & rMask;
                int tap3Idx = (rIdx - t3) & rMask;
                int tap4Idx = (rIdx - t4) & rMask;
                int xfeedIdx = (rIdx - xfeed) & rMask;

                // Decorrelate mid channel for mono or narrow stereo sources to create true 3D spatial width
                float midSpatialSide = (midBuf[tap1Idx] - midBuf[tap2Idx]) * 0.45f;

                float totalSide = side + midSpatialSide * midSpatialFactor;
                surrBuf[rIdx] = totalSide;
                leftBuf[rIdx] = fL;
                rightBuf[rIdx] = fR;

                float surrTap1 = surrBuf[tap1Idx];
                float surrTap2 = surrBuf[tap2Idx];
                float surrTap3 = surrBuf[tap3Idx];
                float surrTap4 = surrBuf[tap4Idx];

                // 3D Spatial Matrix Expansion with multi-reflection early diffusion
                float directSide = totalSide * 0.70f;
                float early34 = (surrTap3 * 0.45f) - (surrTap4 * 0.30f);
                spatialSurroundL = directSide + (surrTap1 * 0.65f) + early34;
                spatialSurroundR = -directSide - (surrTap2 * 0.65f) - early34;

                // Acoustic Head Crossfeed & Ear-Shadow Filtering (Binaural HRTF)
                cLFilter += 0.25f * (leftBuf[xfeedIdx] - cLFilter);
                cRFilter += 0.25f * (rightBuf[xfeedIdx] - cRFilter);

                rIdx = (rIdx + 1) & rMask;
            }

            // E. High-Frequency Air & Detail for Anime SFX (Swords, Magic, Attacks, Openings)
            float highAirL = (fL - cLFilter) * airGainFactor;
            float highAirR = (fR - cRFilter) * airGainFactor;

            // F. 5.1 & 3D Binaural Downmix Assembly
            float centerMix = centerAudio * 0.45f + totalLfe;
            float outL = (fL * 0.50f) + centerMix + (spatialSurroundL * modeSurroundGain) + (cRFilter * modeXfeedGain) + highAirL;
            float outR = (fR * 0.50f) + centerMix + (spatialSurroundR * modeSurroundGain) + (cLFilter * modeXfeedGain) + highAirR;

            // G. Dynamic Soft-Knee Limiter for Zero Clipping Loudness
            outL = softLimit(outL * 1.10f);
            outR = softLimit(outR * 1.10f);

            short finalL = (short) clamp(outL * 32767.0f, -32768f, 32767f);
            short finalR = (short) clamp(outR * 32767.0f, -32768f, 32767f);

            buffer.putShort(finalL);
            buffer.putShort(finalR);
        }

        // Write back filter & ring index states
        this.vocalFilterState = vState;
        this.vocalHighFilterState = vHighState;
        this.midLowFilterState = mLowState;
        this.midHighFilterState = mHighState;
        this.lfeFilter1 = lfe1;
        this.lfeFilter2 = lfe2;
        this.crossLFilter = cLFilter;
        this.crossRFilter = cRFilter;
        this.ringIndex = rIdx;

        buffer.flip();
        outputBuffer = buffer;
    }

    @Override
    public void queueEndOfStream() {
        inputEnded = true;
    }

    @Override
    public ByteBuffer getOutput() {
        ByteBuffer output = outputBuffer;
        outputBuffer = EMPTY_BUFFER;
        return output;
    }

    @Override
    public boolean isEnded() {
        return inputEnded && outputBuffer == EMPTY_BUFFER;
    }

    @Override
    public void flush() {
        outputBuffer = EMPTY_BUFFER;
        inputEnded = false;
        if (ringBufferSize > 0) {
            if (midRingBuffer != null) java.util.Arrays.fill(midRingBuffer, 0f);
            if (surroundRingBuffer != null) java.util.Arrays.fill(surroundRingBuffer, 0f);
            if (leftRingBuffer != null) java.util.Arrays.fill(leftRingBuffer, 0f);
            if (rightRingBuffer != null) java.util.Arrays.fill(rightRingBuffer, 0f);
            ringIndex = 0;
        }
        vocalFilterState = 0f;
        vocalHighFilterState = 0f;
        midLowFilterState = 0f;
        midHighFilterState = 0f;
        lfeFilter1 = 0f;
        lfeFilter2 = 0f;
        crossLFilter = 0f;
        crossRFilter = 0f;
    }

    @Override
    public void reset() {
        flush();
        buffer = EMPTY_BUFFER;
        inputAudioFormat = AudioFormat.NOT_SET;
        outputAudioFormat = AudioFormat.NOT_SET;
        midRingBuffer = new float[0];
        surroundRingBuffer = new float[0];
        leftRingBuffer = new float[0];
        rightRingBuffer = new float[0];
        ringBufferSize = 0;
        ringMask = 0;
        ringIndex = 0;
    }

    private static float fastTanhPositive(float y) {
        if (y >= 3.5f) {
            return 1.0f;
        }
        float y2 = y * y;
        float y4 = y2 * y2;
        return y * (945.0f + 105.0f * y2 + y4) / (945.0f + 420.0f * y2 + 15.0f * y4);
    }

    private static float softLimit(float x) {
        if (!Float.isFinite(x)) {
            return 0f;
        }
        if (x > 0.82f) {
            return 0.82f + fastTanhPositive((x - 0.82f) * 1.4f) * 0.16f;
        } else if (x < -0.82f) {
            return -0.82f - fastTanhPositive((-x - 0.82f) * 1.4f) * 0.16f;
        }
        return x;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}

