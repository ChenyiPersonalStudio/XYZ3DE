package cn.cyps.xyz3d.ui;

import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * MP4 导出：MediaCodec H.264 编码 + MediaMuxer 封装（同步模式，调用方自己起线程逐帧喂）。
 *
 * 用法：new Mp4Exporter(file, w, h, fps) → 每帧 encodeFrame(rgba顶行优先) → finish() → close()。
 *
 * 设备差异兜底（无真机环境，只能按能力查询把能退的路都留好）：
 *   - 宽高向下取偶（H.264 编码器基本都要求偶数），fps 夹到 1..60，码率约 w*h*5 上限 12Mbps；
 *   - 输入颜色格式按设备能力选：优先 YUV420Flexible（用 getInputImage 按 planes 写，stride / pixelStride
 *     全按设备给的来）→ 退 SemiPlanar（NV12）→ 退 Planar（I420）；都不支持抛可读异常；
 *   - 写 Flexible 的 Image 时逐平面处理 rowStride / pixelStride（半平面 pixelStride=2、带对齐行宽都能写）；
 *   - configure 失败时把编码器要求的宽高对齐倍数写进异常，方便判断是不是尺寸不合法；
 *   - 排空阶段有超时上限，编码器不发 EOS 也不会死循环；
 *   - 任何一步失败抛带中文原因的 Exception，close() 可重复调用且不抛。
 *
 * 已知未验证风险：极少数设备把 COLOR_FormatYUV420SemiPlanar 实际当 NV21（V/U 反序），走该兜底时颜色可能偏；
 * 现代设备一般命中 YUV420Flexible，不走这条。
 */
public final class Mp4Exporter {

    private static final String MIME = "video/avc";
    private static final int MAX_BITRATE = 12_000_000;
    private static final int MIN_BITRATE = 100_000;
    /** dequeue 的超时（微秒）：10ms */
    private static final long DEQUEUE_TIMEOUT_US = 10_000L;
    /** 排空阶段最多容忍多少次 10ms 空轮询（约 10 秒），防止编码器不发 EOS 时死循环 */
    private static final int DRAIN_MAX_EMPTY_POLLS = 1000;

    private final File outFile;
    private final int width;
    private final int height;
    private final int fps;
    private final int bitrate;

    private MediaCodec codec;
    private MediaMuxer muxer;
    private int trackIndex = -1;
    private boolean muxerStarted;
    private int colorFormat = -1;
    private boolean flexible;
    private int frameIndex;
    private int sampleCount;
    private boolean finished;
    private boolean closed;

    /**
     * 创建 H.264 编码器 + MediaMuxer。
     * 宽高向下取偶；fps 夹到 1..60；bitrate 约 w*h*5（上限 12Mbps）。失败抛可读 Exception。
     */
    public Mp4Exporter(File outFile, int width, int height, int fps) throws Exception {
        if (outFile == null) throw new IllegalArgumentException("导出文件不能为空");
        int w = VideoMath.evenFloor(width);
        int h = VideoMath.evenFloor(height);
        if (w < 16 || h < 16) {
            throw new IllegalArgumentException("视频尺寸太小：" + width + "x" + height
                    + "（取偶后 " + w + "x" + h + "，至少 16x16）");
        }
        this.outFile = outFile;
        this.width = w;
        this.height = h;
        this.fps = fps < 1 ? 1 : (fps > 60 ? 60 : fps);
        int b = w * h * 5;
        if (b > MAX_BITRATE) b = MAX_BITRATE;
        if (b < MIN_BITRATE) b = MIN_BITRATE;
        this.bitrate = b;
        try {
            setup();
        } catch (Exception e) {
            close();
            throw e;
        } catch (Throwable t) {
            close();
            throw new Exception("初始化 MP4 导出失败：" + describe(t), t);
        }
    }

    /** 取偶后的实际编码宽度：调用方要按这个尺寸渲染离屏帧（不是原始传入值） */
    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int fps() {
        return fps;
    }

    /**
     * 喂一帧 RGBA8888（顶行优先，至少 width()*height()*4 字节）。
     * 内部转 YUV 写进 MediaCodec，并把已出来的编码数据写进 MP4；同步模式。
     */
    public void encodeFrame(byte[] rgba) throws Exception {
        if (closed) throw new Exception("导出器已关闭，不能再写帧");
        if (finished) throw new Exception("导出已收尾，不能再写帧");
        int frameNo = frameIndex + 1;
        int needBytes = width * height * 4;
        if (rgba == null) throw new Exception("第 " + frameNo + " 帧视频数据为空");
        if (rgba.length < needBytes) {
            throw new Exception("第 " + frameNo + " 帧数据长度不对：需要 " + width + "x" + height
                    + " 的 RGBA 共 " + needBytes + " 字节，实际 " + rgba.length
                    + " 字节（渲染尺寸要用编码取偶后的 " + width + "x" + height + "）");
        }
        try {
            int inIndex = dequeueInput();
            if (inIndex < 0) throw new Exception("编码器输入缓冲一直不可用（等了约 1 秒）");
            long ptsUs = (long) frameIndex * 1000000L / (long) fps;
            if (flexible) {
                // queueInputBuffer 的 size 按老经验是"已填数据长度"：不同设备对 Flexible 期望的值不一样
                // （有的只认 0，有的要整块缓冲长度）。这里先按被采纳的社区做法：在拿 Image 之前用
                // getInputBuffer 探一下缓冲长度（getInputImage 之后这个 ByteBuffer 就不能再碰了），
                // 拿不到就退回理论帧长 w*h*3/2。
                int inputSize = -1;
                try {
                    ByteBuffer probe = codec.getInputBuffer(inIndex);
                    if (probe != null) inputSize = probe.remaining();
                } catch (Throwable ignored) {
                    // 探不到就用下面的理论长度兜底
                }
                Image img = codec.getInputImage(inIndex);
                if (img == null) throw new Exception("编码器没有提供可写的输入 Image（colorFormat=Flexible）");
                try {
                    fillImage(img, rgba);
                } finally {
                    img.close();
                }
                if (inputSize <= 0) inputSize = width * height * 3 / 2;
                codec.queueInputBuffer(inIndex, 0, inputSize, ptsUs, 0);
            } else {
                ByteBuffer in = codec.getInputBuffer(inIndex);
                if (in == null) throw new Exception("编码器输入缓冲为空");
                byte[] yuv;
                if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) {
                    yuv = VideoMath.rgbaToNv12(rgba, width, height);
                } else {
                    yuv = VideoMath.rgbaToI420(rgba, width, height);
                }
                if (yuv.length == 0) throw new Exception("RGBA 转 YUV 失败（数据长度不够）");
                in.clear();
                if (in.capacity() < yuv.length) {
                    throw new Exception("编码器输入缓冲太小：需要 " + yuv.length + " 字节，缓冲只有 " + in.capacity() + " 字节");
                }
                in.put(yuv);
                codec.queueInputBuffer(inIndex, 0, yuv.length, ptsUs, 0);
            }
            drain(false);
            frameIndex++;
        } catch (Exception e) {
            throw new Exception("编码第 " + frameNo + " 帧失败：" + describe(e), e);
        } catch (Throwable t) {
            throw new Exception("编码第 " + frameNo + " 帧失败：" + describe(t), t);
        }
    }

    /** 送 EOS、排空编码器输出、等输出格式出来后写进 MP4，最后 muxer.stop() */
    public void finish() throws Exception {
        if (closed) throw new Exception("导出器已关闭，无法收尾");
        if (finished) return;
        if (codec == null) throw new Exception("编码器未初始化，无法收尾");
        try {
            int inIndex = dequeueInput();
            if (inIndex < 0) throw new Exception("编码器输入缓冲一直不可用，无法送结束标记");
            long ptsUs = (long) frameIndex * 1000000L / (long) fps;
            codec.queueInputBuffer(inIndex, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        } catch (Exception e) {
            throw new Exception("发送编码结束标记失败：" + describe(e), e);
        }
        try {
            drain(true);
        } catch (Exception e) {
            throw new Exception("排空编码器输出失败：" + describe(e), e);
        }
        if (!muxerStarted || sampleCount <= 0) {
            throw new Exception("没有编码出任何视频帧，无法生成 MP4（至少要成功写过一帧）");
        }
        try {
            muxer.stop();
        } catch (Exception e) {
            throw new Exception("收尾 MP4 文件失败：" + describe(e), e);
        }
        muxerStarted = false;
        finished = true;
    }

    /** 释放编码器 / 封装器；可重复调用，不抛异常 */
    public void close() {
        closed = true;
        if (codec != null) {
            try {
                codec.stop();
            } catch (Throwable ignored) {
                // 已经 stop / 出错状态都无所谓，release 才是关键
            }
            try {
                codec.release();
            } catch (Throwable ignored) {
                // 释放失败也没有可做的补救
            }
            codec = null;
        }
        if (muxer != null) {
            if (muxerStarted) {
                try {
                    muxer.stop();
                } catch (Throwable ignored) {
                    // 失败收尾时 stop 可能抛，交给 release
                }
                muxerStarted = false;
            }
            try {
                muxer.release();
            } catch (Throwable ignored) {
                // 同上
            }
            muxer = null;
        }
        muxerStarted = false;
    }

    /* ---------------------------------------------------------------- 初始化 */

    private void setup() throws Exception {
        try {
            codec = MediaCodec.createEncoderByType(MIME);
        } catch (Exception e) {
            throw new Exception("创建 H.264 编码器失败（设备可能不支持 video/avc）：" + describe(e), e);
        }
        if (codec == null) throw new Exception("创建 H.264 编码器失败：系统返回空编码器");
        MediaCodecInfo.CodecCapabilities caps = null;
        try {
            caps = codec.getCodecInfo().getCapabilitiesForType(MIME);
        } catch (Exception e) {
            throw new Exception("读取 H.264 编码器能力失败：" + describe(e), e);
        }
        int[] formats = caps != null ? caps.colorFormats : null;
        colorFormat = chooseColorFormat(formats);
        if (colorFormat < 0) {
            throw new Exception("这个设备的 H.264 编码器不支持 YUV420 输入（支持的颜色格式："
                    + formatsToString(formats) + "）");
        }
        flexible = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible;

        MediaFormat format = MediaFormat.createVideoFormat(MIME, width, height);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat);
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        } catch (Exception e) {
            throw new Exception("H.264 编码器不支持 " + width + "x" + height + "@" + fps + "fps："
                    + describe(e) + alignmentHint(caps), e);
        }
        try {
            codec.start();
        } catch (Exception e) {
            throw new Exception("启动 H.264 编码器失败：" + describe(e), e);
        }
        try {
            File parent = outFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        } catch (Exception e) {
            throw new Exception("创建 MP4 文件失败（" + outFile.getAbsolutePath() + "）：" + describe(e), e);
        }
    }

    /** 选输入颜色格式：Flexible > SemiPlanar(NV12) > Planar(I420)；都没有返回 -1 */
    private static int chooseColorFormat(int[] formats) {
        if (formats == null) return -1;
        int[] prefer = new int[] {
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
        };
        for (int i = 0; i < prefer.length; i++) {
            for (int j = 0; j < formats.length; j++) {
                if (formats[j] == prefer[i]) return prefer[i];
            }
        }
        return -1;
    }

    /** 同步模式取一个输入缓冲：最多等约 1 秒（100 次 10ms，编码器偶尔慢一拍也不至于直接失败），拿不到返回 -1 */
    private int dequeueInput() throws Exception {
        for (int i = 0; i < 100; i++) {
            int idx = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US);
            if (idx >= 0) return idx;
        }
        return -1;
    }

    /* ---------------------------------------------------------------- 输入填充 */

    /** 把 RGBA 按视频帧尺寸填进 MediaCodec 给的 Image（Flexible 路径，三个平面各按设备的 stride 写） */
    private void fillImage(Image img, byte[] rgba) throws Exception {
        Image.Plane[] planes = img.getPlanes();
        if (planes == null || planes.length < 3) {
            throw new Exception("编码器输入 Image 的平面数不对（" + (planes == null ? 0 : planes.length) + " 个，期望 3 个）");
        }
        byte[] i420 = VideoMath.rgbaToI420(rgba, width, height);
        if (i420.length == 0) throw new Exception("RGBA 转 I420 失败");
        int ySize = width * height;
        int cw = width / 2;
        int ch = height / 2;
        int cSize = cw * ch;
        try {
            writePlane(planes[0], i420, 0, width, height);
            writePlane(planes[1], i420, ySize, cw, ch);
            writePlane(planes[2], i420, ySize + cSize, cw, ch);
        } catch (Exception e) {
            throw new Exception("写编码器输入 Image 失败：" + describe(e), e);
        }
    }

    /**
     * 把一个连续的行优先平面写进 Image.Plane：
     * pixelStride=1（I420）按行整段写；pixelStride=2（NV12 的 U/V 共用交错缓冲）逐点跳着写。
     */
    private static void writePlane(Image.Plane plane, byte[] src, int srcOffset, int planeW, int planeH) throws Exception {
        if (planeW <= 0 || planeH <= 0) return;
        ByteBuffer buf = plane.getBuffer();
        if (buf == null) throw new Exception("输入 Image 的平面缓冲为空");
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        if (rowStride <= 0) rowStride = planeW;
        if (pixelStride <= 0) pixelStride = 1;
        try {
            for (int y = 0; y < planeH; y++) {
                int srcRow = srcOffset + y * planeW;
                int dstRow = y * rowStride;
                if (pixelStride == 1) {
                    buf.position(dstRow);
                    buf.put(src, srcRow, planeW);
                } else {
                    int p = dstRow;
                    for (int x = 0; x < planeW; x++) {
                        buf.put(p, src[srcRow + x]);
                        p += pixelStride;
                    }
                }
            }
        } catch (IndexOutOfBoundsException e) {
            throw new Exception("输入 Image 缓冲比预期小（平面 " + planeW + "x" + planeH + "，rowStride=" + rowStride
                    + "，pixelStride=" + pixelStride + "，capacity=" + buf.capacity() + "）", e);
        }
    }

    /* ---------------------------------------------------------------- 输出 */

    /**
     * 取编码器输出：格式变化时 addTrack/start，丢弃 SPS/PPS 配置帧，有数据的写进 muxer。
     * endOfStream=false 时拿不到数据就返回（不阻塞）；true 时排到 EOS 标记或超时为止。
     */
    private void drain(boolean endOfStream) throws Exception {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int emptyPolls = 0;
        while (true) {
            int outIndex = codec.dequeueOutputBuffer(info, endOfStream ? DEQUEUE_TIMEOUT_US : 0L);
            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) return; // 普通帧：输出还没好，下一帧再收
                emptyPolls++;
                if (emptyPolls > DRAIN_MAX_EMPTY_POLLS) {
                    throw new Exception("等待编码器收尾超时（约 " + (DRAIN_MAX_EMPTY_POLLS * DEQUEUE_TIMEOUT_US / 1000)
                            + "ms 没等到结束标记）");
                }
                continue;
            }
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxerStarted) throw new Exception("编码器输出格式变了两次，无法继续封装");
                try {
                    MediaFormat outFormat = codec.getOutputFormat();
                    trackIndex = muxer.addTrack(outFormat);
                    muxer.start();
                } catch (Exception e) {
                    throw new Exception("写入 MP4 轨道失败：" + describe(e), e);
                }
                muxerStarted = true;
                continue;
            }
            if (outIndex < 0) {
                // INFO_OUTPUT_BUFFERS_CHANGED 等旧信号：忽略继续取，别漏掉后面排着的输出
                continue;
            }
            ByteBuffer out = codec.getOutputBuffer(outIndex);
            boolean released = false;
            boolean eos = false;
            try {
                if (out == null) throw new Exception("编码器输出缓冲为空（index=" + outIndex + "）");
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    // SPS/PPS 配置帧：addTrack 时输出格式已经交给 muxer，这里丢弃
                    info.size = 0;
                }
                if (info.size > 0) {
                    if (!muxerStarted) throw new Exception("编码器还没给出输出格式就开始出数据了");
                    try {
                        out.position(info.offset);
                        out.limit(info.offset + info.size);
                        muxer.writeSampleData(trackIndex, out, info);
                    } catch (Exception e) {
                        throw new Exception("写入 MP4 样本失败：" + describe(e), e);
                    }
                    sampleCount++;
                }
                eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(outIndex, false);
                released = true;
                if (eos) return;
            } finally {
                if (!released) {
                    try {
                        codec.releaseOutputBuffer(outIndex, false);
                    } catch (Throwable ignored) {
                        // 释放失败就只能算了，别把原始异常盖掉
                    }
                }
            }
        }
    }

    /* ---------------------------------------------------------------- 工具 */

    private static String formatsToString(int[] formats) {
        if (formats == null || formats.length == 0) return "无";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < formats.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append("0x").append(Integer.toHexString(formats[i]));
        }
        return sb.toString();
    }

    /** configure 失败时附带的尺寸对齐提示；拿不到能力信息就返回空串 */
    private static String alignmentHint(MediaCodecInfo.CodecCapabilities caps) {
        try {
            if (caps == null) return "";
            MediaCodecInfo.VideoCapabilities vc = caps.getVideoCapabilities();
            if (vc != null) {
                return "（该编码器要求宽为 " + vc.getWidthAlignment() + " 的倍数、高为 " + vc.getHeightAlignment()
                        + " 的倍数，尺寸还要在支持范围内）";
            }
        } catch (Throwable ignored) {
            // 能力信息拿不到就不加提示
        }
        return "";
    }

    private static String describe(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        return t.getClass().getSimpleName() + (m != null && m.length() > 0 ? "：" + m : "");
    }
}
