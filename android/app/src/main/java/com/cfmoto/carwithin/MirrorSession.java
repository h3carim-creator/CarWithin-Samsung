package com.cfmoto.carwithin;

import android.graphics.*;
import android.media.*;
import android.os.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.locks.LockSupport;

/** 春风 450CLC 专用投屏会话：PXC(10920/10921/10922) 握手 + H.264 逐帧推流。 */
public final class MirrorSession {
    // 定位标定图：App 内置，App 生命周期内复用一份解码位图。
    private static volatile Bitmap calibrationBitmap;
    private static Bitmap calibrationBitmap(android.content.Context ctx) {
        Bitmap b = calibrationBitmap;
        if (b == null || b.isRecycled()) {
            synchronized (MirrorSession.class) {
                b = calibrationBitmap;
                if (b == null || b.isRecycled()) {
                    b = BitmapFactory.decodeResource(ctx.getResources(), R.drawable.calibration);
                    calibrationBitmap = b;
                }
            }
        }
        return b;
    }

    public interface Listener {void log(String message);void stats(String message);void finished();}
    public interface FrameSource {
        boolean draw(Canvas canvas, Paint paint, int frame);
        default long freshFrames() { return -1; }
        default long captureStartedNs() { return 0; }
        default long readyNs() { return 0; }
        default boolean freshFrame() { return true; }
        default boolean hasFreshFrame() { return true; }
        default void submitted() {}
        default long maxReadyGapNs() { return 0; }
        default void close() {}
    }
    private final android.content.Context context;
    private final P2pController.Route route;
    private final Listener listener;
    private final File capture;
    private final StreamProfile profile;
    private final FrameSource source;
    private volatile boolean stopped;
    private volatile TailingConnection tailing;

    // 测试图类型：1=动态彩条测试图；2=定位标定图（静态 PNG）。
    public static final int TEST_NONE = 0, TEST_DYNAMIC = 1, TEST_CALIBRATION = 2;

    public MirrorSession(android.content.Context context, P2pController.Route route, File capture,
                         boolean repeatKey, StreamProfile profile, FrameSource source, int testMode, Listener listener) {
        this.context = context.getApplicationContext();
        this.route = route;
        this.capture = capture;
        this.profile = profile;
        this.listener = listener;
        // 测试图模式（预览为 null）：按 testMode 选动态彩条或定位标定图作为帧源。
        final int mode = testMode;
        this.source = source != null ? source : (canvas, paint, frame) -> {
            if (mode == TEST_DYNAMIC) {
                // 动态彩条测试图：按 848×480 基准绘制后等比铺满编码画布。
                canvas.save();
                canvas.scale(profile.width() / (float) TestPattern.WIDTH,
                        profile.height() / (float) TestPattern.HEIGHT);
                TestPattern.draw(canvas, paint, frame, profile.fps());
                canvas.restore();
                return true;
            }
            // 定位标定图（默认）：静态 PNG，1:1 铺满画布，便于拍照后透视校正定位遮挡。
            Bitmap calib = calibrationBitmap(this.context);
            if (calib == null) return false;
            canvas.save();
            float sw = canvas.getWidth() / (float) calib.getWidth();
            float sh = canvas.getHeight() / (float) calib.getHeight();
            float s = Math.min(sw, sh);
            canvas.translate((canvas.getWidth() - calib.getWidth() * s) / 2f,
                    (canvas.getHeight() - calib.getHeight() * s) / 2f);
            canvas.scale(s, s);
            canvas.drawBitmap(calib, 0f, 0f, paint);
            canvas.restore();
            return true;
        };
    }

    public void stop() {
        stopped = true;
        TailingConnection connection = tailing;
        if (connection != null) connection.close();
    }

    public void run() {
        if (stopped) return;
        TailingConnection pxc = route != null ? new TailingConnection(context, route, profile, listener) : null;
        tailing = pxc;
        MediaCodec codec = null; GpuEncoderSurface gpu = null; Bitmap bitmap = null; FileOutputStream saved = null;
        long[] packets = {0}, bytes = {0}; int frames = 0;
        try {
            if (stopped) return;
            if (pxc != null) pxc.start();
            if (capture != null) saved = new FileOutputStream(capture);
            int width = pxc != null && pxc.negotiatedWidth() > 0 ? pxc.negotiatedWidth() : profile.width();
            int height = pxc != null && pxc.negotiatedHeight() > 0 ? pxc.negotiatedHeight() : profile.height();
            int encodeFps = pxc != null && pxc.negotiatedFps() > 0 ? pxc.negotiatedFps() : profile.fps();
            listener.log("春风协商编码尺寸 " + width + "×" + height + "@" + encodeFps + "fps");
            MediaFormat format = MediaFormat.createVideoFormat("video/avc", width, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            int encodeBitrate = (int) (profile.bitrate() * encodeFps / 25);
            format.setInteger(MediaFormat.KEY_BIT_RATE, encodeBitrate);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, encodeFps);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            format.setInteger(MediaFormat.KEY_PRIORITY, 0);
            format.setInteger(MediaFormat.KEY_LATENCY, 1);
            if (Build.VERSION.SDK_INT >= 29) format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            int level = profile.avcLevel();
            format.setInteger(MediaFormat.KEY_LEVEL, level == 30 ? MediaCodecInfo.CodecProfileLevel.AVCLevel3
                    : level == 31 ? MediaCodecInfo.CodecProfileLevel.AVCLevel31 : MediaCodecInfo.CodecProfileLevel.AVCLevel4);
            String name = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
            try {
                if (name == null) throw new IllegalStateException("没有Surface H.264编码器");
                codec = MediaCodec.createByCodecName(name);
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                gpu = new GpuEncoderSurface(codec.createInputSurface(), width, height);
                codec.start();
                listener.log("输入路径：OpenGL → 编码器Surface（来源为Bitmap）");
            } catch (Exception e) {
                if (gpu != null) { gpu.close(); gpu = null; }
                if (codec != null) { codec.release(); codec = null; }
                listener.log("Surface初始化不可用，回退YUV输入：" + e.getMessage());
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                name = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
                if (name == null) throw new IllegalStateException("手机没有支持此配置的 H.264 编码器");
                codec = MediaCodec.createByCodecName(name);
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                codec.start();
            }
            if (Build.VERSION.SDK_INT >= 29)
                listener.log("编码器能力：硬件加速=" + codec.getCodecInfo().isHardwareAccelerated()
                        + "，纯软件=" + codec.getCodecInfo().isSoftwareOnly());
            listener.log("编码器 " + name + "，" + width + "×" + height + " Baseline / " + encodeFps
                    + "fps / " + encodeBitrate / 1000 + "kbps；约每0.5秒请求关键帧");
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            int[] rgb = gpu == null ? new int[width * height] : null;
            byte[] yRow = gpu == null ? new byte[width] : null;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] csd = new byte[0];
            ByteArrayOutputStream partial = new ByteArrayOutputStream();
            long partialPts = -1; boolean partialKey = false; int submitted = 0;
            long began = SystemClock.elapsedRealtime(), nextFrame = began, nextSync = began + 500, nextStats = began + 1000, lastSubmittedAt = -1;
            long lastStatsAt = began, lastSourceFrames = 0, lastEncodedFrames = 0;
            int keyCount = 0, maxFrameBytes = 0;
            int[] inFlight = {0}; // 编码器在途帧，限制最多 2 帧，避免延迟堆积（与原版一致）
            while (!stopped) {
                long now = SystemClock.elapsedRealtime();
                if (inFlight[0] < 2 && FramePacing.shouldSubmit(now, nextFrame, lastSubmittedAt, source.hasFreshFrame(), profile.fps())) {
                    if (now >= nextSync) {
                        Bundle b = new Bundle(); b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                        codec.setParameters(b); nextSync = now + 500;
                    }
                    int input = source.draw(canvas, paint, submitted) ? (gpu != null ? 0 : codec.dequeueInputBuffer(0)) : -1;
                    if (input >= 0) {
                        long pts = (now - began) * 1000;
                        if (gpu != null) gpu.submit(bitmap, pts, source.freshFrame());
                        else {
                            bitmap.getPixels(rgb, 0, width, 0, 0, width, height);
                            Image image = codec.getInputImage(input);
                            if (image == null) throw new IllegalStateException("编码器未提供 YUV 输入图像");
                            try { writeYuv(image, rgb, width, height, yRow); } finally { image.close(); }
                            codec.queueInputBuffer(input, 0, width * height * 3 / 2, pts, 0);
                        }
                        source.submitted(); lastSubmittedAt = now; submitted++; inFlight[0]++;
                        nextFrame = FramePacing.nextDeadline(now, nextFrame, profile.fps());
                    }
                }
                int output;
                while ((output = codec.dequeueOutputBuffer(info, 0)) != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat actual = codec.getOutputFormat(); csd = new byte[0];
                        for (String k : new String[]{"csd-0", "csd-1"})
                            if (actual.containsKey(k)) csd = Avc.join(csd, Avc.annexB(Avc.bytes(actual.getByteBuffer(k))));
                        listener.log("实际输出 " + actual);
                        continue;
                    }
                    if (output < 0) continue;
                    byte[] data;
                    try {
                        ByteBuffer b = codec.getOutputBuffer(output);
                        if (b == null || info.size == 0) continue;
                        b.position(info.offset); b.limit(info.offset + info.size); data = Avc.bytes(b);
                    } finally { codec.releaseOutputBuffer(output, false); }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) { csd = Avc.annexB(data); continue; }
                    boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    if (partial.size() > 0 && partialPts != info.presentationTimeUs)
                        throw new IllegalStateException("编码器分片 PTS 不一致");
                    partialPts = info.presentationTimeUs; partialKey |= key; partial.write(data, 0, data.length);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0) continue;
                    data = Avc.annexB(partial.toByteArray()); partial.reset(); key = partialKey || Avc.hasNal(data, 5); partialKey = false;
                    if (key && (!Avc.hasNal(data, 7) || !Avc.hasNal(data, 8))) data = Avc.join(csd, data);
                    if (key && (!Avc.hasNal(data, 7) || !Avc.hasNal(data, 8)))
                        throw new IllegalStateException("关键帧缺少 SPS/PPS");
                    if (saved != null) saved.write(data);
                    if (pxc != null) {
                        pxc.sendAvc(data);
                        packets[0]++; bytes[0] += data.length;
                    }
                    frames++;
                    if (inFlight[0] > 0) inFlight[0]--;
                    maxFrameBytes = Math.max(maxFrameBytes, data.length); if (key) keyCount++;
                }
                long fresh = source.freshFrames();
                long sourceFrames = Math.max(lastSourceFrames, fresh < 0 ? submitted : fresh);
                if (now >= nextStats) {
                    long elapsed = Math.max(1, now - lastStatsAt);
                    String rates = String.format(Locale.US, "来源 %.1f FPS · 编码 %.1f FPS",
                            (sourceFrames - lastSourceFrames) * 1000.0 / elapsed,
                            (frames - lastEncodedFrames) * 1000.0 / elapsed);
                    listener.stats("投屏中 · " + rates + "\n累计编码 " + frames + " 帧 · TCP " + packets[0]
                            + " 包 / " + bytes[0] / 1024 + " KiB\n春风仪表逐帧请求中");
                    listener.log("FPS：" + rates + "，目标 " + profile.fps() + " FPS");
                    listener.log(String.format(Locale.US,
                            "节奏：输出最大间隔 %.1f ms，最大压缩帧 %.1f KiB，关键帧 %d",
                            0.0, maxFrameBytes / 1024.0, keyCount));
                    maxFrameBytes = 0; keyCount = 0;
                    lastStatsAt = now; lastSourceFrames = sourceFrames; lastEncodedFrames = frames; nextStats = now + 1000;
                }
                LockSupport.parkNanos(1000000);
            }
            listener.log("发送结束：编码 " + frames + " 帧，封包 " + packets[0] + " 个"
                    + (capture == null ? "" : "，本机视频=" + capture.getName()));
        } catch (Exception e) {
            if (!stopped) listener.log("会话失败：" + e.getClass().getSimpleName() + " / " + e.getMessage());
        } finally {
            if (pxc != null) { pxc.finishMedia(); pxc.close(); tailing = null; }
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) {} codec.release(); }
            if (gpu != null) gpu.close();
            if (bitmap != null) bitmap.recycle();
            if (saved != null) try { saved.close(); } catch (IOException ignored) {}
            source.close();
            listener.finished();
        }
    }


    private static void writeYuv(Image image, int[] rgb, int width, int height, byte[] yRow) {
        Image.Plane[] planes = image.getPlanes();
        if (planes.length != 3) throw new IllegalStateException("不是三平面 YUV420 图像");
        ByteBuffer y = planes[0].getBuffer(), u = planes[1].getBuffer(), v = planes[2].getBuffer();
        int y0 = y.position(), u0 = u.position(), v0 = v.position();
        int ys = planes[0].getRowStride(), yp = planes[0].getPixelStride();
        int us = planes[1].getRowStride(), up = planes[1].getPixelStride();
        int vs = planes[2].getRowStride(), vp = planes[2].getPixelStride();
        for (int row = 0; row < height; row++) {
            for (int col = 0; col < width; col++) {
                int color = rgb[row * width + col], r = (color >> 16) & 255, g = (color >> 8) & 255, b = color & 255;
                byte luma = (byte) clamp(((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
                if (yp == 1) yRow[col] = luma; else y.put(y0 + row * ys + col * yp, luma);
                if ((row & 1) == 0 && (col & 1) == 0) {
                    int ar = 0, ag = 0, ab = 0;
                    for (int dy = 0; dy < 2; dy++) for (int dx = 0; dx < 2; dx++) {
                        int p = rgb[(row + dy) * width + col + dx]; ar += (p >> 16) & 255; ag += (p >> 8) & 255; ab += p & 255;
                    }
                    ar /= 4; ag /= 4; ab /= 4;
                    u.put(u0 + (row / 2) * us + (col / 2) * up, (byte) clamp(((-38 * ar - 74 * ag + 112 * ab + 128) >> 8) + 128));
                    v.put(v0 + (row / 2) * vs + (col / 2) * vp, (byte) clamp(((112 * ar - 94 * ag - 18 * ab + 128) >> 8) + 128));
                }
            }
            if (yp == 1) { y.position(y0 + row * ys); y.put(yRow, 0, width); }
        }
    }
    private static int clamp(int n) { return Math.max(0, Math.min(255, n)); }
}
