package com.tyson.enginesound;

/** Something that can turn rpm + load into stereo engine audio. */
public interface EngineVoice {
    void setTarget(double rpm, double load);
    void setVolume(double v);
    /** Renders interleaved stereo float samples (length >= frames * 2). */
    void renderStereo(float[] out, int frames);
    default void triggerPop(double strength) { }
}
