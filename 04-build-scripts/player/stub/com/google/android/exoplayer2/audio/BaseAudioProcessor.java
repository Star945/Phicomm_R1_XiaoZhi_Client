package com.google.android.exoplayer2.audio;

import java.nio.ByteBuffer;

/** 编译期 stub（运行时使用 smali_exo 里的 ExoPlayer 2.18.0 原类，不打进 dex）。 */
public abstract class BaseAudioProcessor implements AudioProcessor {
    protected AudioFormat inputAudioFormat = AudioFormat.NOT_SET;
    protected AudioFormat outputAudioFormat = AudioFormat.NOT_SET;

    @Override
    public final AudioFormat configure(AudioFormat inputAudioFormat) throws UnhandledAudioFormatException {
        return inputAudioFormat;
    }

    @Override
    public boolean isActive() {
        return false;
    }

    @Override
    public final void queueEndOfStream() {}

    @Override
    public ByteBuffer getOutput() {
        return EMPTY_BUFFER;
    }

    @Override
    public boolean isEnded() {
        return false;
    }

    @Override
    public final void flush() {}

    @Override
    public final void reset() {}

    protected final ByteBuffer replaceOutputBuffer(int count) {
        return EMPTY_BUFFER;
    }

    protected final boolean hasPendingOutput() {
        return false;
    }

    protected AudioFormat onConfigure(AudioFormat inputAudioFormat) throws UnhandledAudioFormatException {
        return AudioFormat.NOT_SET;
    }

    protected void onQueueEndOfStream() {}
    protected void onFlush() {}
    protected void onReset() {}
}
