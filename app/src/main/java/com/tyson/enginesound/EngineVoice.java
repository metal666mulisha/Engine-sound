package com.tyson.enginesound;

/** Something that can turn rpm + load into engine audio. */
public interface EngineVoice {
    void setTarget(double rpm, double load);
    void setVolume(double v);
    void render(float[] out, int n);
    default void triggerPop(double strength) { }
}
