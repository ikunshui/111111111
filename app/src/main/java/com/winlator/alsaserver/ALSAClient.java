package com.winlator.alsaserver;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

import com.winlator.contentdialog.AudioDriverConfigDialog;
import com.winlator.core.KeyValueSet;
import com.winlator.deviceprofile.DeviceProfileFileLogger;
import com.winlator.math.Mathf;
import com.winlator.sysvshm.SysVSharedMemory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class ALSAClient {
    public static final boolean USE_SHARED_MEMORY = true;
    public static final byte BUFFER_OFFSET = 4;
    /**
     * AudioTrack 构建会跨 JNI 进入 AudioFlinger。某些机型在音频服务卡住时 build() 不返回；
     * 这里用固定大小的后台线程 + Future 超时，失败/超时一律退化为“静音但指针继续走”的 null sink，
     * 让游戏的 ALSA WRITE/POINTER 协议继续推进，而不是把客户端线程永远挂住。
     */
    private static final long AUDIO_TRACK_CREATE_TIMEOUT_MS = 1500;
    /** 写 AudioTrack 也不能无限阻塞：AudioFlinger 卡住时，最多等 500ms 就降级成 null sink。 */
    private static final long AUDIO_WRITE_TIMEOUT_MS = 500;
    /**
     * 连续 2 次创建失败/超时后暂停尝试 15 秒。否则 AudioFlinger 卡死时，
     * 每个新客户端都再挂一个等待线程，风暴只会越滚越大。
     */
    private static final int AUDIO_TRACK_CREATE_COOLDOWN_SECONDS = 15;
    private static final AtomicInteger AUDIO_TRACK_CREATE_FAILURES = new AtomicInteger();
    private static final AtomicLong AUDIO_TRACK_CREATE_COOLDOWN_UNTIL_NANOS = new AtomicLong();

    public enum DataType {
        U8(1), S16LE(2), S16BE(2), FLOATLE(4), FLOATBE(4);
        public final byte byteCount;

        DataType(int byteCount) {
            this.byteCount = (byte)byteCount;
        }
    }
    private DataType dataType = DataType.U8;
    private AudioTrack audioTrack = null;
    private byte channels = 2;
    private int sampleRate = 0;
    private int position;
    private int bufferSize;
    private byte frameBytes;
    private short previousUnderrunCount = 0;
    private int bufferCapacity;
    private ByteBuffer sharedBuffer;
    private ByteBuffer auxBuffer;
    protected final Options options;
    private final boolean slotAcquired;
    private boolean slotReleased;
    /** false = 可以写 AudioTrack；true = 已降级成 null sink。 */
    private volatile boolean degraded = true;
    private static short framesPerBuffer = 256;

    public static class Options {
        public short latencyMillis = AudioDriverConfigDialog.DEFAULT_LATENCY_MILLIS;
        public byte performanceMode = AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
        public float volume = AudioDriverConfigDialog.DEFAULT_VOLUME;

        public static Options fromKeyValueSet(KeyValueSet config) {
            if (config == null || config.isEmpty()) return new Options();
            Options options = new Options();
            switch (config.get("performanceMode")) {
                case "0" :
                    options.performanceMode = AudioTrack.PERFORMANCE_MODE_NONE;
                    break;
                case "1" :
                    options.performanceMode = AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
                    break;
                case "2" :
                    options.performanceMode = AudioTrack.PERFORMANCE_MODE_POWER_SAVING;
                    break;
            }

            options.volume = config.getFloat("volume", AudioDriverConfigDialog.DEFAULT_VOLUME);
            options.latencyMillis = (short)config.getInt("latencyMillis", AudioDriverConfigDialog.DEFAULT_LATENCY_MILLIS);
            return options;
        }
    }

    public ALSAClient(Options options) {
        this(options, true);
    }

    public ALSAClient(Options options, boolean slotAcquired) {
        this.options = options;
        this.slotAcquired = slotAcquired;
    }

    public boolean hasSlot() {
        return slotAcquired;
    }

    /**
     * 连接关闭时只归还一次并发名额。即使原生层/请求层重复调用 release，也只会扣一次。
     */
    public synchronized boolean takeSlot() {
        if (!slotAcquired || slotReleased) return false;
        slotReleased = true;
        return true;
    }

    public void release() {
        if (sharedBuffer != null) {
            SysVSharedMemory.unmapSHMSegment(sharedBuffer, sharedBuffer.capacity());
            sharedBuffer = null;
        }

        releaseAudioTrack();
    }

    private void releaseAudioTrack() {
        AudioTrack track = audioTrack;
        audioTrack = null;
        degraded = true;
        if (track != null) {
            try {
                Thread releaseThread = new Thread(
                    () -> releaseTrackQuietly(track), "alsa-audio-release");
                releaseThread.setDaemon(true);
                releaseThread.start();
            }
            catch (Throwable ignored) {
                releaseTrackQuietly(track);
            }
        }
    }

    private static void releaseTrackQuietly(AudioTrack track) {
        if (track == null) return;
        try {
            track.pause();
        }
        catch (Throwable ignored) {
        }
        try {
            track.flush();
        }
        catch (Throwable ignored) {
        }
        try {
            track.release();
        }
        catch (Throwable ignored) {
        }
    }

    private void degrade(String reason) {
        if (!degraded) {
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.SESSION,
                "alsa audio degraded: " + reason);
        }
        releaseAudioTrack();
    }

    public static int getPCMEncoding(DataType dataType) {
        switch (dataType) {
            case U8:
                return AudioFormat.ENCODING_PCM_8BIT;
            case S16LE:
            case S16BE:
                return AudioFormat.ENCODING_PCM_16BIT;
            case FLOATLE:
            case FLOATBE:
                return AudioFormat.ENCODING_PCM_FLOAT;
            default:
                return AudioFormat.ENCODING_DEFAULT;
        }
    }

    public static int getChannelConfig(int channels) {
        return channels <= 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
    }

    public void prepare() {
        position = 0;
        previousUnderrunCount = 0;
        frameBytes = (byte)(channels * dataType.byteCount);
        release();

        if (!isValidBufferSize()) return;

        AudioFormat format = new AudioFormat.Builder()
            .setEncoding(getPCMEncoding(dataType))
            .setSampleRate(sampleRate)
            .setChannelMask(getChannelConfig(channels))
            .build();

        DeviceProfileFileLogger.step("alsa prepare: rate=" + sampleRate
            + " ch=" + channels + " perf=" + options.performanceMode
            + " bufBytes=" + getBufferSizeInBytes());
        AudioTrack track = createAudioTrack(format);
        if (track == null) return;

        audioTrack = track;
        degraded = false;
        try {
            bufferCapacity = track.getBufferCapacityInFrames();
            if (options.volume != 1.0f) track.setVolume(options.volume);
            track.play();
            DeviceProfileFileLogger.step("alsa AudioTrack created");
        }
        catch (Throwable e) {
            degrade("AudioTrack post-create failed: " + e);
        }
    }

    private AudioTrack createAudioTrack(final AudioFormat format) {
        long nowNanos = System.nanoTime();
        if (nowNanos < AUDIO_TRACK_CREATE_COOLDOWN_UNTIL_NANOS.get()) {
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.SESSION,
                "alsa AudioTrack create suspended by cooldown; degraded to null sink");
            return null;
        }

        final int bufferBytes = getBufferSizeInBytes();
        final AtomicBoolean abandoned = new AtomicBoolean(false);
        FutureTask<AudioTrack> task = new FutureTask<>(() -> {
            AudioTrack track = new AudioTrack.Builder()
                .setPerformanceMode(options.performanceMode)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .build();
            if (abandoned.get()) {
                releaseTrackQuietly(track);
                return null;
            }
            return track;
        });
        Thread worker = new Thread(task, "alsa-audio-track");
        worker.setDaemon(true);
        try {
            worker.start();
            AudioTrack track = task.get(AUDIO_TRACK_CREATE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (track == null) {
                noteTrackCreateFailure();
                DeviceProfileFileLogger.warn(DeviceProfileFileLogger.SESSION,
                    "alsa AudioTrack unavailable; degraded to null sink");
            }
            else {
                AUDIO_TRACK_CREATE_FAILURES.set(0);
                AUDIO_TRACK_CREATE_COOLDOWN_UNTIL_NANOS.set(0);
            }
            return track;
        }
        catch (TimeoutException e) {
            abandoned.set(true);
            task.cancel(true);
            noteTrackCreateFailure();
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.SESSION,
                "alsa AudioTrack create timeout=" + AUDIO_TRACK_CREATE_TIMEOUT_MS
                    + "ms; degraded to null sink");
            return null;
        }
        catch (InterruptedException e) {
            abandoned.set(true);
            task.cancel(true);
            noteTrackCreateFailure();
            Thread.currentThread().interrupt();
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.SESSION,
                "alsa AudioTrack create interrupted; degraded to null sink");
            return null;
        }
        catch (ExecutionException e) {
            abandoned.set(true);
            task.cancel(true);
            noteTrackCreateFailure();
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.SESSION,
                "alsa AudioTrack build failed: " + e.getCause() + "; degraded to null sink");
            return null;
        }
        catch (Throwable e) {
            abandoned.set(true);
            task.cancel(true);
            noteTrackCreateFailure();
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.SESSION,
                "alsa AudioTrack create failed: " + e + "; degraded to null sink");
            return null;
        }
    }

    private static void noteTrackCreateFailure() {
        if (AUDIO_TRACK_CREATE_FAILURES.incrementAndGet() >= 2) {
            AUDIO_TRACK_CREATE_COOLDOWN_UNTIL_NANOS.set(System.nanoTime()
                + TimeUnit.SECONDS.toNanos(AUDIO_TRACK_CREATE_COOLDOWN_SECONDS));
            AUDIO_TRACK_CREATE_FAILURES.set(0);
        }
    }

    public void start() {
        if (audioTrack != null && audioTrack.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
            audioTrack.play();
        }
    }

    public void stop() {
        if (audioTrack != null) {
            audioTrack.stop();
            audioTrack.flush();
        }
    }

    public void pause() {
        if (audioTrack != null) audioTrack.pause();
    }

    public void drain() {
        if (audioTrack != null) audioTrack.flush();
    }

    public void writeDataToTrack(ByteBuffer data) {
        if (dataType == DataType.S16LE || dataType == DataType.FLOATLE) {
            data.order(ByteOrder.LITTLE_ENDIAN);
        }
        else if (dataType == DataType.S16BE || dataType == DataType.FLOATBE) {
            data.order(ByteOrder.BIG_ENDIAN);
        }

        data.position(0);
        if (audioTrack == null || degraded) {
            // 关键降级：没有 AudioTrack 也当作“已经播完”，否则 ALSA 的 pointer 停在原地，
            // 游戏线程会一直等音频环形缓冲区，表面现象就是整个游戏卡死。
            position += data.remaining();
            data.rewind();
            return;
        }

        try {
            long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(AUDIO_WRITE_TIMEOUT_MS);
            while (data.hasRemaining()) {
                int bytesWritten = audioTrack.write(data, data.remaining(), AudioTrack.WRITE_NON_BLOCKING);
                if (bytesWritten < 0) {
                    degrade("AudioTrack.write returned " + bytesWritten);
                    data.position(data.limit());
                    break;
                }
                if (bytesWritten == 0) {
                    if (System.nanoTime() >= deadlineNanos) {
                        degrade("AudioTrack.write timeout=" + AUDIO_WRITE_TIMEOUT_MS + "ms");
                        data.position(data.limit());
                        break;
                    }
                    try {
                        Thread.sleep(1);
                    }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        degrade("AudioTrack.write interrupted");
                        data.position(data.limit());
                        break;
                    }
                    continue;
                }
                increaseBufferSizeIfUnderrunOccurs();
            }
        }
        catch (Throwable e) {
            degrade("AudioTrack.write failed: " + e);
            data.position(data.limit());
        }

        position += data.position();
        data.rewind();
    }

    private void increaseBufferSizeIfUnderrunOccurs() {
        int underrunCount = audioTrack.getUnderrunCount();
        if (underrunCount > previousUnderrunCount && bufferSize < bufferCapacity) {
            previousUnderrunCount = (short)underrunCount;
            bufferSize += framesPerBuffer;
            audioTrack.setBufferSizeInFrames(bufferSize);
        }
    }

    public int pointer() {
        // 降级成 null sink 后 AudioTrack 为空，但 pointer 仍必须按已消费字节推进；
        // 返回 0 会让 guest 永远等音频环形缓冲区，等于把游戏卡死。
        return frameBytes > 0 ? position / frameBytes : 0;
    }

    public void setDataType(DataType dataType) {
        this.dataType = dataType;
    }

    public void setChannels(int channels) {
        this.channels = (byte)channels;
    }

    public void setSampleRate(int sampleRate) {
        this.sampleRate = sampleRate;
    }

    public void setBufferSize(int bufferSize) {
        this.bufferSize = bufferSize;
    }

    public ByteBuffer getSharedBuffer() {
        return sharedBuffer;
    }

    public void setSharedBuffer(ByteBuffer sharedBuffer) {
        if (sharedBuffer != null) {
            auxBuffer = ByteBuffer.allocateDirect(getBufferSizeInBytes()).order(ByteOrder.LITTLE_ENDIAN);
            this.sharedBuffer = sharedBuffer.order(ByteOrder.LITTLE_ENDIAN);
        }
        else {
            auxBuffer = null;
            this.sharedBuffer = null;
        }
    }

    public ByteBuffer getAuxBuffer() {
        return auxBuffer;
    }

    public DataType getDataType() {
        return dataType;
    }

    public byte getChannels() {
        return channels;
    }

    public int getSampleRate() {
        return sampleRate;
    }

    public int getBufferSize() {
        return bufferSize;
    }

    public int getBufferSizeInBytes() {
        return bufferSize * frameBytes;
    }

    public static int bufferSizeToLatencyMillis(int bufferSizeInBytes, int channels, DataType dataType, int sampleRate) {
        byte frameBytes = (byte)(channels * dataType.byteCount);
        float bufferSize = (float)bufferSizeInBytes / frameBytes;
        return (int)((bufferSize / sampleRate) * 1000);
    }

    public static int latencyMillisToBufferSize(int latencyMillis, int channels, DataType dataType, int sampleRate) {
        byte frameBytes = (byte)(channels * dataType.byteCount);
        int bufferSize = (int)Mathf.roundTo((latencyMillis * sampleRate) / 1000.0f, framesPerBuffer, false);
        return bufferSize * frameBytes;
    }

    private boolean isValidBufferSize() {
        return frameBytes > 0 && ((bufferSize % frameBytes) == 0) && bufferSize > 0;
    }

    public static void assignFramesPerBuffer(Context context) {
        try {
            AudioManager am = (AudioManager)context.getSystemService(Context.AUDIO_SERVICE);
            String framesPerBufferStr = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER);
            framesPerBuffer = Short.parseShort(framesPerBufferStr);
            if (framesPerBuffer == 0) framesPerBuffer = 256;
        }
        catch (Exception e) {
            framesPerBuffer = 256;
        }
    }
}
