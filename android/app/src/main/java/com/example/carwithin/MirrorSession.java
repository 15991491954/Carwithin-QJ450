package com.example.carwithin;

import android.graphics.*;
import android.media.*;
import android.os.*;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.locks.LockSupport;

public final class MirrorSession {
    public interface Listener {
        void log(String message);
        void stats(String message);
        void finished();
        default void finished(String reason) { finished(); }
        default void negotiatedSize(int width, int height) {}
        default void startupStage(String stage) {}
        /** First non-empty frame fully written and flushed to the instrument socket. */
        default void firstFrameSent() {}
        /** First four wake probes all timed out while connecting. No connection state is changed. */
        default void probeConnectTimeouts(java.util.function.BooleanSupplier stillWaiting) {}
        /** Final startup path and runtime fallback, delivered synchronously on the encoder thread. */
        default void decodePath(boolean gpu) {}

        /** 步骤与结果分开写，界面显示成「步骤：结果」。 */
        default void step(String step, String result) { log("▸ " + step + "：" + result); }
        default void ok(String step, String result) { log("✔ " + step + "：" + result); }
        default void warn(String step, String result) { log("⚠ " + step + "：" + result); }
        /** 失败时打印异常类型、消息、原因链与关键栈帧，而不是只给 getMessage()。 */
        default void fail(String step, Throwable error) { log("✖ " + step + "：" + Errors.text(error)); }
        default void fail(String step, String detail) { log("✖ " + step + "：" + detail); }
        default void transportLost(String reason) { finished(reason); }
        /**
         * 每秒一次的性能统计（实时性能面板用）。只复用已有的 1 秒统计窗口，不在逐帧路径上调用。
         * latencyMs &lt; 0 表示本窗口没有可测的新画面；targetFps 是编码器目标帧率（新画面帧率的上限）。
         */
        default void perf(double freshFps, double encodeFps, double instrumentFps, long latencyMs, int targetFps) {}
    }
    private static final class KcpLinkLost extends IOException {
        KcpLinkLost() { super("九号七寸 KCP 确认超时"); }
    }
    private static boolean isUdpTransportLoss(Exception error) {
        if (error instanceof SocketException || error instanceof KcpLinkLost) return true;
        for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof ErrnoException failure) {
                return failure.errno == OsConstants.ECONNREFUSED || failure.errno == OsConstants.EPIPE ||
                    failure.errno == OsConstants.ENETDOWN || failure.errno == OsConstants.ENETUNREACH ||
                    failure.errno == OsConstants.EHOSTUNREACH;
            }
        }
        return false;
    }
    public interface FrameSource {
        boolean draw(Canvas canvas, Paint paint, int frame);
        default long freshFrames() { return -1; }
        default long captureStartedNs() { return 0; }
        default long readyNs() { return 0; }
        default boolean freshFrame() { return true; }
        default boolean hasFreshFrame() { return true; }
        default void submitted() {}
        default long maxReadyGapNs() { return 0; }
        /** Diagnostics: how the source picture is placed in the encoder canvas (empty = unknown). */
        default String layout() { return ""; }
        default boolean observeFrames(Runnable listener) { return false; }
        default void close() {}
        /** 赛450 显卡转码来源；null（默认）= 只走 draw() 位图路径，其他来源不受影响。 */
        default Gpu gpu() { return null; }

        /** 编码线程调用。画面经解码器 → SurfaceTexture 直接进入显卡，不经过 draw()。 */
        interface Gpu {
            /** 把显卡解码 Surface 交给 CarLife 会话；返回时解码器已改用该 Surface（或尚无会话）。 */
            void attach(android.view.Surface surface);
            /** 撤回 Surface；返回时解码器已不再使用它。 */
            void detach(android.view.Surface surface);
            /** 仪表解码器在显卡 Surface 上的失败说明，读出后清空。null 表示没有失败。 */
            default String takeDecoderFailure() { return null; }
            /** {来源宽, 来源高, 显示区域 左, 上, 右, 下}（已按画布限定）；来源尺寸未知时为 null。 */
            int[] layout(int canvasWidth, int canvasHeight);
            /** 电池卡片版本，变化时编码线程调用 card() 重新上传纹理。 */
            long cardVersion();
            /** 画布尺寸、透明背景的电池卡片（复用同一张 Bitmap）；不显示时为 null。 */
            Bitmap card(int canvasWidth, int canvasHeight);
            StreamProfile profile();
        }
    }
    private final android.content.Context context;
    private final P2pController.Route route;
    private final Listener listener;
    private final File capture;
    private final boolean repeatKey;
    private final StreamProfile profile;
    private final FrameSource source;
    private final ThinkerRideBle thinkerRideBle;
    private volatile boolean stopped;
    private volatile Thread jpegSender;
    private volatile DatagramSocket video,control;
    private volatile TailingConnection tailing;
    private volatile YunmoConnection yunmo;
    private volatile Zxmoto820rConnection zxmoto;
    private volatile Kove450RRConnection kove450RR;
    private volatile ThinkerRideConnection thinkerRide;
    private volatile ShouquConnection shouqu;

    public MirrorSession(android.content.Context context,P2pController.Route route,File capture,boolean repeatKey,StreamProfile profile,FrameSource source,Listener listener) {
        this(context, route, capture, repeatKey, profile, source, listener, null);
    }

    MirrorSession(android.content.Context context, P2pController.Route route, File capture, boolean repeatKey,
                  StreamProfile profile, FrameSource source, Listener listener, ThinkerRideBle thinkerRideBle) {
        this.context=context.getApplicationContext();this.route=route;this.capture=capture;this.repeatKey=repeatKey;this.profile=profile;this.listener=listener;
        this.thinkerRideBle = thinkerRideBle;
        this.source=source!=null?source:(canvas,paint,frame)->{
            canvas.save();canvas.scale(canvas.getWidth()/848f,canvas.getHeight()/480f);TestPattern.draw(canvas,paint,frame,profile.fps());canvas.restore();return true;
        };
    }
    public void stop() {
        stopped=true;
        LockSupport.unpark(jpegSender);
        ShouquConnection shouquSession=shouqu;
        if(shouquSession!=null)shouquSession.close();
        Kove450RRConnection koveSession = kove450RR;
        if (koveSession != null) koveSession.close();
        Zxmoto820rConnection zxSession=zxmoto;
        if(zxSession!=null)zxSession.close();
        ThinkerRideConnection thinkerSession = thinkerRide;
        if (thinkerSession != null) thinkerSession.close();
        YunmoConnection yunmoSession = yunmo;
        if (yunmoSession != null) yunmoSession.close();
        TailingConnection connection=tailing;
        if(connection!=null) {
            if(profile.isZeeho() || profile.easyConn())connection.cancelVideoRead();
            else connection.close();
        }

    }
    private DatagramSocket socket(int port) throws Exception {
        DatagramSocket s=new DatagramSocket(null);
        try {
            if(route.network()!=null)route.network().bindSocket(s);
            s.bind(new InetSocketAddress(route.local(),port));
            s.connect(route.remote(),port);s.setSoTimeout(1);s.setSendBufferSize(256*1024);
            return s;
        } catch(Exception e){s.close();throw e;}
    }
    public void run() {
        if (stopped) return;
        if (profile.transport()==StreamProfile.Transport.YUNMO_TCP && route!=null) { runYunmo(); return; }
        if(profile.transport()==StreamProfile.Transport.TAILING_TCP && route!=null){runTailing();return;}
        if(profile.transport()==StreamProfile.Transport.SHOUQU_JPEG_TCP && route!=null){runShouqu();return;}
        if(profile.codec()==StreamProfile.Codec.JPEG){runJpeg();return;}
        boolean zeeho=(profile.isZeeho() || profile.easyConn()) && route!=null;
        TailingConnection pxc=zeeho?new TailingConnection(context,route,profile,listener):null;
        boolean koveHard = profile.transport()==StreamProfile.Transport.KOVE_800X_EY_TCP;
        Kove450RRConnection kove = (koveHard || profile.transport()==StreamProfile.Transport.KOVE_450RR_TCP) && route!=null
            ? new Kove450RRConnection(koveHard) : null;
        boolean usesThinkerRide = profile.transport() == StreamProfile.Transport.THINKERRIDE_TCP;
        ThinkerRideConnection thinker = usesThinkerRide && route != null && thinkerRideBle != null
            ? new ThinkerRideConnection(route.local(), route.remote(), profile, thinkerRideBle::start, thinkerRideBle::close) : null;
        ShouquConnection sq = profile.transport()==StreamProfile.Transport.SHOUQU_SQ_TCP && route!=null
            ? new ShouquConnection(context,route,profile) : null;
        shouqu=sq;
        Zxmoto820rConnection zx = profile.transport()==StreamProfile.Transport.ZXMOTO_820R_TCP && route!=null
            ? new Zxmoto820rConnection(profile) : null;
        zxmoto=zx;
        boolean tcp = zeeho || kove != null || thinker != null || sq != null || zx != null;
        kove450RR = kove;
        thinkerRide = thinker;
        tailing=pxc;
        MediaCodec codec=null;GpuEncoderSurface gpu=null;Bitmap bitmap=null;FileOutputStream saved=null;
        FrameSource.Gpu gpuFrames=null;GpuDecodeTarget gpuTarget=null;
        long[] packets={0},bytes={0};int frames=0,replies=0,counter=0;long lastReply=0;
        String transportFailure = null;
        try {
            if(stopped)return;
            boolean self=route==null;
            boolean qianjiang=profile.qianjiang();
            int width=profile.width(),height=profile.height(),fps=profile.fps(),bitrate=profile.bitrate();
            if (usesThinkerRide) {
                if (thinker == null) throw new IOException("请先连接仪表 Wi-Fi 并选择仪表蓝牙");
                listener.stats("请在仪表上确认蓝牙配对，并长按向上键（UP）开启投屏…");
                thinker.start();
                listener.stats("ThinkerRide 已连接 " + width + "×" + height + "，等待画面");
            } else if(sq!=null) {
                listener.stats("正在协商首驱 SQ H.264…");
                height=sq.start();
                listener.stats("首驱 SQ 已协商 "+width+"×"+height+"，等待画面");
            } else if(kove!=null) {
                listener.stats(koveHard?"正在协商凯越 800X 硬汉，请在仪表按 ESC":"正在协商凯越 450RR 曼岛Ⅱ H.264…");
                kove.start(route);
                listener.stats("凯越仪表已协商 "+width+"×"+height+"，等待画面");
            } else if(zx!=null) {
                listener.stats("正在协商张雪 820R EYLink…");
                Zxmoto820rConnection.Geometry geometry=zx.start(route);
                width=geometry.width();height=geometry.height();fps=geometry.fps();bitrate=geometry.bitrate();
                listener.stats("张雪 820R 已协商 "+width+"×"+height+"，等待画面");
            } else if(pxc!=null) {
                pxc.start();
                width=pxc.mediaWidth();height=pxc.mediaHeight();
                if (qianjiang) listener.negotiatedSize(width, height);
                // 钱江：码率与官方一致，取仪表 0x10 下发的值（0 时已在连接层回落 3 Mbps）。
                if(qianjiang && pxc.mediaBitrate()>0) bitrate=pxc.mediaBitrate();
                listener.stats((profile.easyConn()?"EasyConn":"极核")+" 仪表已协商 "+width+"×"+height+"，"+bitrate/1000+"kbps，等待画面");
            }
            else if(!self) {
                video=socket(5012);control=socket(5013);
                listener.log("UDP 已绑定 "+route.local().getHostAddress()+":5012/5013 → "+route.remote().getHostAddress()+
                    (route.network()==null?"（P2P 本地地址绑定）":"（P2P Network 绑定）"));
            }
            if(capture!=null)saved=new FileOutputStream(capture);
            MediaFormat format=MediaFormat.createVideoFormat("video/avc",width,height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE,bitrate);format.setInteger(MediaFormat.KEY_FRAME_RATE,fps);
            // 钱江对齐官方：GOP 3 秒；其余机型保持 1 秒。
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,qianjiang?QianjiangEncoder.I_FRAME_INTERVAL_SECONDS:1);
            format.setInteger(MediaFormat.KEY_PRIORITY,0);
            format.setInteger(MediaFormat.KEY_LATENCY,1); // Encoder hint; actual support is device dependent.
            if(Build.VERSION.SDK_INT>=29)format.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
            // 钱江对齐官方：不显式设置 profile/level，由编码器给出默认值（实测 High / Level 3.0）。
            boolean explicitProfile=!qianjiang || QianjiangEncoder.SETS_EXPLICIT_PROFILE;
            if(explicitProfile) {
                format.setInteger(MediaFormat.KEY_PROFILE, kove==null
                    ? MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline : MediaCodecInfo.CodecProfileLevel.AVCProfileMain);
                int level=StreamProfile.avcLevel(width,height,fps);
                format.setInteger(MediaFormat.KEY_LEVEL,level==30?MediaCodecInfo.CodecProfileLevel.AVCLevel3:level==31?MediaCodecInfo.CodecProfileLevel.AVCLevel31:MediaCodecInfo.CodecProfileLevel.AVCLevel4);
            }
            String name=new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
            try {
                if(name==null)throw new IllegalStateException("没有Surface H.264编码器");
                codec=MediaCodec.createByCodecName(name);codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
                gpu=new GpuEncoderSurface(codec.createInputSurface(),width,height);codec.start();
                listener.log("输入路径：OpenGL → 编码器Surface（省去CPU RGB→YUV，来源仍为Bitmap）");
            } catch(Exception e) {
                if(gpu!=null){gpu.close();gpu=null;}
                if(codec!=null){codec.release();codec=null;}
                listener.log("Surface初始化不可用，回退原YUV输入："+e.getMessage());
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                name=new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
                if(name==null)throw new IllegalStateException("手机没有支持此配置的 H.264 编码器");
                codec=MediaCodec.createByCodecName(name);codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);codec.start();
            }
            if(Build.VERSION.SDK_INT>=29)listener.log("编码器能力：硬件加速="+codec.getCodecInfo().isHardwareAccelerated()+"，纯软件="+codec.getCodecInfo().isSoftwareOnly());
            if (qianjiang) listener.startupStage("编码器已就绪，等待首个画面发送");
            listener.log("编码器 "+name+"，"+width+"×"+height+(qianjiang?"（Profile 由编码器默认）/ ":kove==null?" Baseline / ":" Main / ")+fps+"fps / "+bitrate/1000+"kbps；"+
                (qianjiang?"i-frame "+QianjiangEncoder.I_FRAME_INTERVAL_SECONDS+" 秒":"约每0.5秒请求关键帧"));
            bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            int[] rgb=gpu==null?new int[width*height]:null;
            byte[] yRow=gpu==null?new byte[width]:null;
            // 赛450 显卡转码：只有来源提供显卡接口、且编码器 Surface 可用时启用；任一步失败都退回原位图路径。
            if(source.gpu()!=null) {
                if(gpu==null) listener.log("显卡转码不可用（编码器 Surface 不可用），本次投屏改用兼容方式");
                else {
                    gpuFrames=source.gpu();
                    try {
                        gpuTarget=new GpuDecodeTarget(gpu);
                        gpuFrames.attach(gpuTarget.surface());
                        if (qianjiang) listener.startupStage("显卡解码 Surface 已绑定，等待首个画面发送");
                        listener.log("转码方式=显卡（仪表解码器 → SurfaceTexture → OpenGL → 编码器）");
                    } catch(RuntimeException e) {
                        if(gpuTarget!=null){
                            try{gpuFrames.detach(gpuTarget.surface());}catch(RuntimeException ignored){}
                            try{gpuTarget.close();}catch(RuntimeException ignored){}
                        }
                        gpu.resetState();
                        gpuTarget=null;gpuFrames=null;
                        listener.log("显卡转码不可用（初始化："+e.getMessage()+"），本次投屏改用兼容方式");
                    }
                }
            }
            listener.decodePath(gpuTarget != null);
            boolean gpuFresh=false;long gpuCardVersion=Long.MIN_VALUE,sourceOffset=0;
            if (qianjiang) pxc.outputMode(gpuTarget==null?"兼容":"显卡");
            int[] gpuLastLayout=null;String gpuLayoutText="";RuntimeException gpuFailure=null;
            NinebotProtocol protocol=new NinebotProtocol();MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            Kcp kcp=null;
            if(profile.transport()==StreamProfile.Transport.KCP && control!=null) {
                byte[] initial=NinebotProtocol.heartbeat(0);
                control.send(new DatagramPacket(initial,initial.length));
                byte[] reset=NinebotProtocol.bye();
                control.send(new DatagramPacket(reset,reset.length));
                long deadline=SystemClock.elapsedRealtime()+3000;
                Long conversation=null;
                while(!stopped && SystemClock.elapsedRealtime()<deadline) {
                    DatagramPacket response=new DatagramPacket(new byte[2048],2048);
                    try{control.receive(response);}catch(SocketTimeoutException e){continue;}
                    byte[] reply=Arrays.copyOf(response.getData(),response.getLength());
                    if(reply.length==24 && NinebotProtocol.heartbeatReply(reply)==0) {
                        conversation=NinebotProtocol.kcpConversation(reply);
                        break;
                    }
                }
                if(conversation==null)throw new IOException("七寸未完成KCP会话协商，请检查仪表投屏模式");
                kcp=new Kcp(conversation,(pkt,len)->{
                    if(stopped)throw new InterruptedIOException("已停止");
                    if(video!=null)video.send(new DatagramPacket(pkt,len));
                    packets[0]++;bytes[0]+=len;
                });
                kcp.setNodelay(1,10,2,true);
                kcp.setMtu(1400);kcp.setWndSize(10240,10240);
                listener.log("七寸KCP协商完成：conv="+conversation+"，MTU1400，窗口10240");
            }
            final Kcp kcpRef=kcp;
            byte[] csd=new byte[0];ByteArrayOutputStream partial=new ByteArrayOutputStream();
            long partialPts=-1;boolean partialKey=false;int submitted=0;
            long began=SystemClock.elapsedRealtime(),nextFrame=began,nextBeat=began+1000,nextSync=thinker==null?began+500:began,nextStats=began+1000,firstPts=-1,lastSubmittedAt=-1;
            // 钱江对齐官方：不主动请求同步帧，关键帧只由 i-frame-interval 决定。
            boolean periodicSync=!qianjiang || QianjiangEncoder.REQUESTS_PERIODIC_SYNC;
            Map<Integer,Long> probes=new LinkedHashMap<>();
            long lastStatsAt=began,lastSourceFrames=0,lastEncodedFrames=0,sourceFrames=0,lastInstrumentFrames=0;
            // 实时性能面板：本秒内带 CarLife 到达时刻的新画面，CarLife到达→位图就绪 的累计耗时。
            long perfLatencyNs=0,perfLatencyCount=0;
            long nextVideoReport=began+5000,lastVideoReportAt=began,lastVideoSource=0,lastVideoFrames=0;
            record Pending(long captured,long ready,long drawStarted,long queued,boolean fresh,long carlife) {}
            // 诊断（每 5 秒一行）：新画面从 CarLife 到达到交给仪表发送队列的各段耗时。
            LatencyStats latSource=new LatencyStats(),latWaitDraw=new LatencyStats(),latCodec=new LatencyStats(),latPhone=new LatencyStats();
            String lastLayout="";
            Map<Long,Pending> inFlight=new HashMap<>();
            long conversionNs=0,conversionCount=0,codecNs=0,codecCount=0;
            long sourceNs=0,busNs=0,phoneNs=0,phoneMaxNs=0,freshCount=0,sendNs=0,sendMaxNs=0,sendCount=0;
            long inputMaxNs=0,lastOutputNs=0,outputGapMaxNs=0;int keyCount=0,maxFrameBytes=0;
            while(!stopped && (!self || SystemClock.elapsedRealtime()-began<3000)) {
                long now=SystemClock.elapsedRealtime();
                if(kove!=null) kove.tick(now);
                if(zx!=null) zx.checkHealth();
                if(thinker!=null) thinker.checkHealth();
                if(sq!=null) sq.checkHealth();
                if(TailingConnection.shouldCheckEncoderHealth(qianjiang,pxc!=null)) pxc.checkHealth();
                // 显卡转码：每轮都取出已到达的解码帧（只留最新一帧），避免解码器输出缓冲被占满。
                if(gpuTarget!=null) {
                    // 仪表解码器（CarLife 接收线程）在显卡 Surface 上失败时经 bridge 登记，这里读到后走同一退回流程。
                    String decoderFailure=gpuFailure==null?gpuFrames.takeDecoderFailure():null;
                    if(decoderFailure!=null) gpuFailure=new IllegalStateException("仪表解码器："+decoderFailure);
                    if(gpuFailure==null) try{if(gpuTarget.latch())gpuFresh=true;}catch(RuntimeException e){gpuFailure=e;}
                }
                if(gpuFailure==null && (kcpRef==null || kcpRef.waitSnd()<256) && inFlight.size()<2 &&
                    FramePacing.shouldSubmit(now,nextFrame,lastSubmittedAt,gpuTarget!=null?gpuFresh:source.hasFreshFrame(),fps)) {
                    if(periodicSync && now>=nextSync) {Bundle b=new Bundle();b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);codec.setParameters(b);nextSync=now+500;}
                    long drawStartedNs=SystemClock.elapsedRealtimeNanos();
                    long pts=(now-began)*1000;
                    int input;
                    if(gpuTarget!=null) {
                        int[] in=gpuTarget.hasPicture()?gpuFrames.layout(width,height):null;
                        input=in!=null?0:-1;
                        if(in!=null) try {
                            long version=gpuFrames.cardVersion();
                            if(version!=gpuCardVersion){gpuTarget.setCard(gpuFrames.card(width,height));gpuCardVersion=version;}
                            float[] area=GpuFrameGeometry.pictureArea(gpuFrames.profile(),in[0],in[1],width,height,in[2],in[3],in[4],in[5]);
                            gpuTarget.draw(GpuFrameGeometry.ndc(area,width,height),GpuFrameGeometry.scissor(width,height,in[2],in[3],in[4],in[5]),pts);
                            if(!Arrays.equals(in,gpuLastLayout)) {
                                gpuLastLayout=in;
                                gpuLayoutText="转码=显卡，来源 "+in[0]+"×"+in[1]+" → 编码画布 "+width+"×"+height+"，有效画面 "+Math.round(area[2]-area[0])+"×"+Math.round(area[3]-area[1])+
                                    "，黑边 左"+(int)area[0]+"/右"+(width-(int)area[2])+"/上"+(int)area[1]+"/下"+(height-(int)area[3]);
                            }
                        } catch(RuntimeException e){gpuFailure=e;input=-1;}
                    } else input=source.draw(canvas,paint,submitted)?(gpu!=null?0:codec.dequeueInputBuffer(0)):-1;
                    if(input>=0) {
                        if(gpuTarget!=null){/* 已由 GpuDecodeTarget.draw() 绘制并交换到编码器 */}
                        else if(gpu!=null)gpu.submit(bitmap,pts,source.freshFrame());
                        else {
                            bitmap.getPixels(rgb,0,width,0,0,width,height);
                            Image image=codec.getInputImage(input);
                            if(image==null)throw new IllegalStateException("编码器未提供 YUV 输入图像，需适配此手机输入格式");
                            try{writeYuv(image,rgb,width,height,yRow);}finally{image.close();}
                            codec.queueInputBuffer(input,0,width*height*3/2,pts,0);
                        }
                        long queuedNs=SystemClock.elapsedRealtimeNanos();
                        conversionNs+=queuedNs-drawStartedNs;conversionCount++;
                        inputMaxNs=Math.max(inputMaxNs,queuedNs-drawStartedNs);
                        long captured,ready;boolean freshPicture;
                        if(gpuTarget!=null) {
                            // SurfaceTexture 时间戳 = 解码器 pts×1000 = CarLife 到达时刻（elapsedRealtime ns）；异常值按未知处理。
                            captured=gpuTarget.timestampNs();
                            if(captured<=0 || captured>drawStartedNs || drawStartedNs-captured>10_000_000_000L)captured=0;
                            ready=gpuTarget.latchedAtNs();freshPicture=gpuFresh;
                        } else {captured=source.captureStartedNs();ready=source.readyNs();freshPicture=source.freshFrame();}
                        inFlight.put(pts,new Pending(captured>0?captured:drawStartedNs,ready>0?ready:drawStartedNs,drawStartedNs,queuedNs,freshPicture,captured));submitted++;
                        if(gpuTarget!=null){gpuTarget.frames.submitted(gpuFresh);gpuFresh=false;}else source.submitted();
                        lastSubmittedAt=now;
                        nextFrame=FramePacing.nextDeadline(now,nextFrame,fps);
                    }
                }
                if(gpuFailure!=null) {
                    // 运行中出错：撤回 Surface（CarLife 会话改回位图解码器）、释放显卡资源，之后走原位图路径继续投屏。
                    listener.log("显卡转码不可用（运行中："+exceptionChain(gpuFailure)+"），本次投屏改用兼容方式；此前已编码 "+frames+" 帧，显卡送入编码新画面 "+gpuTarget.frames.totalSubmitted()+" 次");
                    try{gpuFrames.detach(gpuTarget.surface());}catch(RuntimeException ignored){}
                    try{gpuTarget.close();}catch(RuntimeException ignored){}
                    gpu.resetState();
                    long sourceCount=source.freshFrames();
                    sourceOffset=sourceCount<0?0:Math.max(0,sourceFrames-sourceCount);
                    gpuTarget=null;gpuFrames=null;gpuFresh=false;gpuFailure=null;
                    listener.decodePath(false);
                    if (qianjiang) pxc.outputMode("兼容（显卡回退）");
                }
                int output;
                while((output=codec.dequeueOutputBuffer(info,0))!=MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if(output==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat actual=codec.getOutputFormat();csd=new byte[0];
                        for(String k:new String[]{"csd-0","csd-1"})if(actual.containsKey(k))csd=Avc.join(csd,Avc.annexB(Avc.bytes(actual.getByteBuffer(k))));
                        listener.log("实际输出 "+actual);continue;
                    }
                    if(output<0)continue;
                    byte[] data;
                    try {
                        ByteBuffer b=codec.getOutputBuffer(output);
                        if(b==null||info.size==0)continue;
                        b.position(info.offset);b.limit(info.offset+info.size);data=Avc.bytes(b);
                    } finally {codec.releaseOutputBuffer(output,false);}
                    if((info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0){csd=Avc.annexB(data);continue;}
                    boolean key=(info.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0;
                    if(partial.size()>0 && partialPts!=info.presentationTimeUs)throw new IllegalStateException("编码器分片 PTS 不一致");
                    partialPts=info.presentationTimeUs;partialKey|=key;partial.write(data,0,data.length);
                    if((info.flags&MediaCodec.BUFFER_FLAG_PARTIAL_FRAME)!=0)continue;
                    Pending pending=inFlight.remove(info.presentationTimeUs);
                    if(pending!=null){codecNs+=SystemClock.elapsedRealtimeNanos()-pending.queued();codecCount++;}
                    data=Avc.annexB(partial.toByteArray());partial.reset();key=partialKey||Avc.hasNal(data,5);partialKey=false;
                    if(key && (!Avc.hasNal(data,7)||!Avc.hasNal(data,8)))data=Avc.join(csd,data);
                    if(key && (!Avc.hasNal(data,7)||!Avc.hasNal(data,8)))throw new IllegalStateException("关键帧缺少 SPS/PPS");
                    if ((thinker != null || zx != null) && firstPts < 0 && !key) continue;
                    if(firstPts<0)firstPts=info.presentationTimeUs;
                    long timestamp=Math.max(0,(info.presentationTimeUs-firstPts)/1000);
                    if(saved!=null)saved.write(data);
                    long sendStartedNs=SystemClock.elapsedRealtimeNanos();
                    if(kove!=null) {
                        kove.send(data,timestamp);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else if (zx != null) {
                        zx.send(data,timestamp,now);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else if (thinker != null) {
                        thinker.send(data);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else if(sq!=null) {
                        sq.sendVideo(data);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else if(pxc!=null) {
                        // 只有“新画面”带上 CarLife 到达时刻，用于测量到仪表取走为止的手机端总延迟。
                        pxc.sendAvc(data,Avc.hasNal(data,5),pending!=null && pending.fresh()?pending.carlife():0);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else protocol.sendFrame(data,timestamp,key,repeatKey,p->{
                        if(stopped)throw new InterruptedIOException("已停止");
                        if(kcpRef!=null){kcpRef.send(p);kcpRef.update(SystemClock.elapsedRealtime());}
                        else{if(video!=null)video.send(new DatagramPacket(p,p.length));packets[0]++;bytes[0]+=p.length;}
                    });frames++;
                    long sentNs=SystemClock.elapsedRealtimeNanos(),sendElapsed=sentNs-sendStartedNs;
                    if(lastOutputNs>0)outputGapMaxNs=Math.max(outputGapMaxNs,sentNs-lastOutputNs);
                    lastOutputNs=sentNs;maxFrameBytes=Math.max(maxFrameBytes,data.length);if(key)keyCount++;
                    sendNs+=sendElapsed;sendMaxNs=Math.max(sendMaxNs,sendElapsed);sendCount++;
                    if(pending!=null && pending.fresh()) {
                        if(pending.carlife()>0) {
                            perfLatencyNs+=Math.max(0,pending.ready()-pending.carlife());perfLatencyCount++;
                            latSource.add((pending.ready()-pending.carlife())/1_000_000);
                            latPhone.add((sentNs-pending.carlife())/1_000_000);
                        }
                        latWaitDraw.add((pending.drawStarted()-pending.ready())/1_000_000);
                        latCodec.add((sentNs-pending.queued())/1_000_000);
                        sourceNs+=Math.max(0,pending.ready()-pending.captured());
                        busNs+=Math.max(0,pending.drawStarted()-pending.ready());
                        long age=Math.max(0,sentNs-pending.captured());phoneNs+=age;phoneMaxNs=Math.max(phoneMaxNs,age);freshCount++;
                    }
                }
                now=SystemClock.elapsedRealtime();
                // 拉帧队列积压溢出后只请求一次恢复关键帧（正常情况下仍只由 i-frame-interval 产生关键帧）。
                if(pxc!=null && pxc.takeKeyFrameRequest()) {
                    Bundle b=new Bundle();b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);codec.setParameters(b);
                    listener.log("EasyConn 拉帧队列：积压达到 "+EasyConnFrameMailbox.MAX_PENDING_FRAMES+" 帧已整组丢弃，已请求编码器立即出关键帧");
                }
                if(pxc!=null && now>=nextVideoReport) {
                    long span=Math.max(1,now-lastVideoReportAt);
                    listener.log(String.format(Locale.US,"EasyConn 视频状态：来源 %.1f FPS，编码 %.1f FPS（目标 %d），%s",
                        (sourceFrames-lastVideoSource)*1000.0/span,(frames-lastVideoFrames)*1000.0/span,profile.fps(),pxc.videoDiagnostics()));
                    listener.log("EasyConn 延迟分解（近5秒新画面）：CarLife到达→位图就绪 "+latSource.drain()+"；位图→开始送编码 "+latWaitDraw.drain()
                        +"；编码+入队 "+latCodec.drain()+"；CarLife到达→进入发送队列 "+latPhone.drain()+"；"+pxc.pullDiagnostics());
                    String layout=gpuTarget!=null?gpuLayoutText:source.layout();
                    if(!layout.isEmpty() && !layout.equals(lastLayout)){lastLayout=layout;listener.log("EasyConn 画面布局："+layout);}
                    if(gpuTarget!=null) {
                        long latched=gpuTarget.frames.drainLatched(),sentToEncoder=gpuTarget.frames.drainSubmitted(),replaced=gpuTarget.frames.drainReplaced();
                        listener.log("显卡转码（近5秒）：取到新画面 "+latched+" 次，送入编码 "+sentToEncoder+" 次，实际被后续新画面替代 "+replaced+
                            " 帧，取帧时跳过解码输出 "+gpuTarget.frames.drainDropped()+" 帧；取帧 "+gpuTarget.latchTime.drain()+"；绘制+交换 "+gpuTarget.drawTime.drain());
                    }
                    lastVideoReportAt=now;lastVideoSource=sourceFrames;lastVideoFrames=frames;nextVideoReport=now+5000;
                }
                // 显卡模式按实际送入编码的新画面计数，与 CPU 路径 VideoPreview.updates 口径一致。
                long fresh=gpuTarget!=null?gpuTarget.frames.totalSubmitted():source.freshFrames();
                sourceFrames=Math.max(sourceFrames,fresh<0?submitted:fresh+(gpuTarget!=null?0:sourceOffset));
                if(kcpRef!=null && video!=null) {
                    for(int n=0;n<16;n++) {
                        DatagramPacket ack=new DatagramPacket(new byte[2048],2048);
                        try{video.receive(ack);}catch(SocketTimeoutException e){break;}
                        kcpRef.input(Arrays.copyOf(ack.getData(),ack.getLength()));
                    }
                    kcpRef.update(now);
                    if(kcpRef.getState()<0)throw new KcpLinkLost();
                }
                if(control!=null) {
                    if(now>=nextBeat) {
                        byte[] beat=NinebotProtocol.heartbeat(++counter);control.send(new DatagramPacket(beat,beat.length));
                        probes.put(counter,now);while(probes.size()>8)probes.remove(probes.keySet().iterator().next());nextBeat=now+1000;
                    }
                    for(int n=0;n<8;n++) {
                        DatagramPacket response=new DatagramPacket(new byte[2048],2048);
                        try{control.receive(response);}catch(SocketTimeoutException e){break;}
                        byte[] p=Arrays.copyOf(response.getData(),response.getLength());int c=NinebotProtocol.heartbeatReply(p);
                        Long sent=probes.remove(c);
                        if(sent!=null){replies++;lastReply=now;listener.log("RTCP #"+c+" 回应，往返 "+(SystemClock.elapsedRealtime()-sent)+"ms");}
                        else listener.log("RTCP RX "+p.length+"B "+NinebotProtocol.hex(p,48));
                    }
                }
                if(now>=nextStats) {
                    long elapsed=Math.max(1,now-lastStatsAt);
                    String rates=String.format(Locale.US,"来源 %.1f FPS · 编码 %.1f FPS",(sourceFrames-lastSourceFrames)*1000.0/elapsed,(frames-lastEncodedFrames)*1000.0/elapsed);
                    listener.stats((self?"本机自检":"发送中")+" · "+rates+"\n累计编码 "+frames+" 帧 · "+(tcp?"TCP":"RTP")+" "+packets[0]+" 包 / "+bytes[0]/1024+" KiB\n"+
                        (self?"未发送网络数据":zeeho?InstrumentStatsText.easyConn(qianjiang,packets[0],qianjiang&&pxc!=null?pxc.instrumentFramesSent():0):sq!=null?"已提交 "+packets[0]+" 帧供仪表拉取":kove!=null||thinker!=null||zx!=null?"已发送 "+packets[0]+" 帧":"仪表 RTCP 回应 "+replies+" 次"+(lastReply==0?"；尚无回应":"；距上次 "+(now-lastReply)/1000+" 秒")));
                    listener.log("FPS："+rates+"，目标 "+fps+" FPS");
                    // 钱江拉帧模式下 sendAvc 只入队、立即返回，packets 是入队数，实际写给仪表的帧数要从连接读取；
                    // 其他 TCP 路径（含极核、其他 EasyConn）sendAvc 写完才返回，packets 即实际发送帧数；RTP 按编码帧计。
                    long instrumentFrames=pxc!=null&&qianjiang?pxc.instrumentFramesSent():tcp?packets[0]:frames;
                    listener.perf((sourceFrames-lastSourceFrames)*1000.0/elapsed,(frames-lastEncodedFrames)*1000.0/elapsed,
                        (instrumentFrames-lastInstrumentFrames)*1000.0/elapsed,perfLatencyCount>0?perfLatencyNs/1_000_000/perfLatencyCount:-1,fps);
                    lastInstrumentFrames=instrumentFrames;perfLatencyNs=0;perfLatencyCount=0;
                    if(kcpRef!=null)listener.log("KCP待确认/排队："+kcpRef.waitSnd()+"段");
                    listener.log(String.format(Locale.US,"手机耗时：画面合成+输入准备 %.1f ms/帧，编码提交至输出 %.1f ms/帧，编码在途 %d 帧（非端到端延迟）",
                        conversionNs/1e6/Math.max(1,conversionCount),codecNs/1e6/Math.max(1,codecCount),inFlight.size()));
                    if(freshCount>0)listener.log(String.format(Locale.US,"新来源帧：采集转换 %.1f ms，等候编码 %.1f ms，处理开始至发送返回 %.1f / 最大 %.1f ms（%d帧；不含仪表显示/空口排队）",
                        sourceNs/1e6/freshCount,busNs/1e6/freshCount,phoneNs/1e6/freshCount,phoneMaxNs/1e6,freshCount));
                    listener.log(String.format(Locale.US,"封包/发送：平均 %.1f / 最大 %.1f ms/帧",sendNs/1e6/Math.max(1,sendCount),sendMaxNs/1e6));
                    listener.log(String.format(Locale.US,"节奏：来源最大间隔 %.1f ms，输出最大间隔 %.1f ms，输入最长 %.1f ms，最大压缩帧 %.1f KiB，关键帧 %d（静止补帧间隔会变长）",
                        source.maxReadyGapNs()/1e6,outputGapMaxNs/1e6,inputMaxNs/1e6,maxFrameBytes/1024.0,keyCount));
                    inputMaxNs=0;outputGapMaxNs=0;keyCount=0;maxFrameBytes=0;
                    sourceNs=0;busNs=0;phoneNs=0;phoneMaxNs=0;freshCount=0;sendNs=0;sendMaxNs=0;sendCount=0;
                    conversionNs=0;conversionCount=0;codecNs=0;codecCount=0;
                    lastStatsAt=now;lastSourceFrames=sourceFrames;lastEncodedFrames=frames;
                    nextStats=now+1000;
                }
                LockSupport.parkNanos(1000000);
            }
            listener.log((self?"SELF_TEST_OK":"发送结束")+"：来源更新 "+sourceFrames+" 帧，编码 "+frames+" 帧，封包 "+packets[0]+" 个"+(tcp?"（TCP）":"，RTCP 回应 "+replies+" 次")+
                (capture==null?"":"，本机视频="+capture.getName()));
        } catch(Exception e) {
            if (!stopped) {
                listener.log("会话失败："+exceptionChain(e));
                if (route != null && !tcp && isUdpTransportLoss(e)) {
                    transportFailure = "九号仪表传输中断：" + e.getMessage();
                }
            }
        }
        finally {
            // 先撤回显卡解码 Surface（CarLife 会话同步改回位图解码器），再在本线程释放显卡资源。
            if(gpuTarget!=null) {
                try{gpuFrames.detach(gpuTarget.surface());}catch(RuntimeException ignored){}
                try{gpuTarget.close();}catch(RuntimeException ignored){}
                gpuTarget=null;
            }
            if(sq!=null){sq.close();shouqu=null;}
            if(kove!=null){kove.close();kove450RR=null;}
            if(zx!=null){zx.close();zxmoto=null;}
            if (thinker != null) {
                thinker.close();
                thinkerRide = null;
            }
            if(pxc!=null){
                listener.log("EasyConn 会话结束统计："+(stopped?"本端停止":"会话自行结束")+"；"+pxc.videoDiagnostics());
                pxc.finishMedia();pxc.close();tailing=null;
            }
            if(control!=null) {try {byte[] b=NinebotProtocol.bye();control.send(new DatagramPacket(b,b.length));}catch(Exception ignored){} control.close();control=null;}
            if(video!=null){video.close();video=null;}
            if(codec!=null){try{codec.stop();}catch(Exception ignored){}codec.release();}
            if(gpu!=null)gpu.close();
            if(bitmap!=null)bitmap.recycle();if(saved!=null)try{saved.close();}catch(IOException ignored){}
            source.close();
            if (thinker != null) thinkerRideBle.awaitClosed();
            if (transportFailure != null && !stopped) listener.transportLost(transportFailure);
            else listener.finished();
        }
    }
    private static String exceptionChain(Throwable error) {
        StringBuilder message=new StringBuilder();
        java.util.IdentityHashMap<Throwable,Boolean> seen=new java.util.IdentityHashMap<>();
        for(Throwable current=error;current!=null && !seen.containsKey(current);current=current.getCause()) {
            seen.put(current,Boolean.TRUE);
            if(message.length()>0) message.append(" ← cause: ");
            message.append(current.getClass().getSimpleName());
            if(current.getMessage()!=null && !current.getMessage().isBlank()) message.append(" / ").append(current.getMessage());
        }
        return message.toString();
    }

    private static boolean isTransientJpegSocketError(Exception error) {
        if (error instanceof PortUnreachableException || error instanceof NoRouteToHostException) return true;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ErrnoException errno) {
                return errno.errno == OsConstants.ECONNREFUSED || errno.errno == OsConstants.EHOSTUNREACH
                    || errno.errno == OsConstants.ENETUNREACH || errno.errno == OsConstants.ENETDOWN
                    || errno.errno == OsConstants.EADDRNOTAVAIL || errno.errno == OsConstants.ENOBUFS
                    || errno.errno == OsConstants.EAGAIN;
            }
        }
        return false;
    }

    private boolean openJpegSockets() throws Exception {
        boolean waitingForRoute = false;
        while (!stopped) {
            try {
                video = socket(NinebotProtocol.VIDEO_PORT);
                control = socket(NinebotProtocol.CONTROL_PORT);
                return true;
            } catch (Exception error) {
                if (video != null) {
                    video.close();
                    video = null;
                }
                if (!isTransientJpegSocketError(error)) throw error;
                if (!waitingForRoute) {
                    String message = "九号 4.3 寸：仪表网络尚未就绪，正在重试";
                    listener.stats(message);
                    listener.log(message + "（" + error.getMessage() + "）");
                    waitingForRoute = true;
                }
                SystemClock.sleep(250);
            }
        }
        return false;
    }

    private void runJpeg() {
        Bitmap bitmap=null;FileOutputStream saved=null;
        NinebotJpegProtocol protocol=new NinebotJpegProtocol(new java.security.SecureRandom().nextInt());
        long timestampBase=new java.security.SecureRandom().nextInt()&0xffffffffL,lastTimestamp=timestampBase;
        long[] packetCount={0},byteCount={0};int frames=0,replies=0,counter=0;
        boolean self=route==null;
        NinebotJpegHeartbeat heartbeat = new NinebotJpegHeartbeat();
        String finishedReason = null;
        jpegSender = Thread.currentThread();
        boolean liveFrames = source.observeFrames(() -> LockSupport.unpark(jpegSender));
        try {
            if (!self && !openJpegSockets()) return;
            if(capture!=null)saved=new FileOutputStream(capture);
            bitmap=Bitmap.createBitmap(profile.width(),profile.height(),Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream encoded=new ByteArrayOutputStream(32768);
            long began=SystemClock.elapsedRealtime(),nextFrame=began,nextBeat=began,nextStats=began+1000;
            long lastFrame = -1;
            byte[] cachedJpeg = null;
            long priorFrames=0,priorAt=began;
            listener.log("JPEG/RTP："+profile.width()+"×"+profile.height()+" / "+profile.fps()+"FPS / 质量"+profile.jpegQuality()+"；1400字节分片，不使用H.264关键帧重复");
            if (!self) {
                listener.log("UDP "+route.local().getHostAddress()+":5012/5013 → "+route.remote().getHostAddress()+"（已验证P2P路由）");
                listener.stats("等待九号 4.3 寸仪表回应…");
            }
            while(!stopped && (!self || SystemClock.elapsedRealtime()-began<3000)) {
                long now=SystemClock.elapsedRealtime();
                if (!self) {
                    if (now >= nextBeat) {
                        int id = counter++;
                        byte[] probe = NinebotJpegProtocol.heartbeat(id);
                        try {
                            control.send(new DatagramPacket(probe, probe.length));
                            heartbeat.sent(id, SystemClock.elapsedRealtime());
                        } catch (IOException error) {
                            if (!isTransientJpegSocketError(error)) throw error;
                        }
                        nextBeat = now + 1_000;
                    }
                    for (int n = 0; n < 8 && !stopped; n++) {
                        DatagramPacket response = new DatagramPacket(new byte[2048], 2048);
                        try {
                            control.receive(response);
                        } catch (SocketTimeoutException timeout) {
                            break;
                        } catch (IOException error) {
                            if (!isTransientJpegSocketError(error)) throw error;
                            break;
                        }
                        byte[] packet = Arrays.copyOf(response.getData(), response.getLength());
                        int id = NinebotProtocol.heartbeatReply(packet);
                        long delay = heartbeat.receive(id, SystemClock.elapsedRealtime());
                        if (delay >= 0) {
                            replies++;
                            if (replies == 1) listener.log("九号 4.3 寸收到有效 RTCP 回应 #" + id + "，往返 " + delay + "ms");
                        }
                    }
                    now = SystemClock.elapsedRealtime();
                    NinebotJpegHeartbeat.State state = heartbeat.state(now);
                    if (state == NinebotJpegHeartbeat.State.LOST) {
                        finishedReason = "九号 4.3 寸仪表已停止回应，投屏已结束";
                        listener.log(finishedReason);
                        break;
                    }
                    if (state == NinebotJpegHeartbeat.State.WAITING) {
                        if (now >= nextStats) {
                            listener.stats("等待九号 4.3 寸仪表回应，请检查仪表是否已进入投屏模式");
                            nextStats = now + 1_000;
                        }
                        LockSupport.parkNanos(5_000_000);
                        continue;
                    }
                }
                if(now>=nextFrame && (!liveFrames || source.hasFreshFrame() || lastFrame >= 0 && now-lastFrame>=500)) {
                    if(source.draw(canvas,paint,frames)) {
                        if (cachedJpeg == null || !liveFrames || source.freshFrame()) {
                            encoded.reset();
                            if (!bitmap.compress(Bitmap.CompressFormat.JPEG,profile.jpegQuality(),encoded)) throw new IOException("JPEG编码失败");
                            cachedJpeg = encoded.toByteArray();
                        }
                        if (!self && heartbeat.state(SystemClock.elapsedRealtime()) != NinebotJpegHeartbeat.State.READY) continue;
                        byte[] data=cachedJpeg;lastTimestamp=(timestampBase+now-began)&0xffffffffL;
                        lastFrame = now;
                        if(saved!=null)saved.write(data);
                        try {
                            protocol.sendFrame(data,lastTimestamp,p->{
                                if(stopped)throw new InterruptedIOException("已停止");
                                if(video!=null)video.send(new DatagramPacket(p,p.length));packetCount[0]++;byteCount[0]+=p.length;
                            });
                            frames++;
                        } catch (IOException error) {
                            if (!isTransientJpegSocketError(error)) throw error;
                        }
                        source.submitted();
                    }
                    nextFrame=liveFrames ? now + (1000 + profile.fps() - 1) / profile.fps()
                        : FramePacing.nextDeadline(SystemClock.elapsedRealtime(),nextFrame,profile.fps());
                }
                now=SystemClock.elapsedRealtime();
                if(now>=nextStats) {
                    long fresh=source.freshFrames();
                    String status = self ? "本机自检" : frames == 0 ? "仪表已回应，等待发送画面" : "手机已发送画面，仪表显示状态未知";
                    listener.stats(status+String.format(Locale.US," · %.1f FPS",(frames-priorFrames)*1000.0/Math.max(1,now-priorAt))+"\nJPEG "+frames+"帧 · RTP "+packetCount[0]+"包 / "+byteCount[0]/1024+"KiB · RTCP回应 "+replies+"次");
                    listener.log("JPEG统计：来源 "+(fresh<0?frames:fresh)+" 帧，编码 "+frames+" 帧，发送 "+packetCount[0]+" 包，回应 "+replies+" 次");
                    priorFrames=frames;priorAt=now;nextStats=now+1000;
                }
                long delay = liveFrames && !source.hasFreshFrame()
                    ? 20 : Math.max(1, Math.min(20, nextFrame - SystemClock.elapsedRealtime()));
                LockSupport.parkNanos(delay * 1_000_000);
            }
            listener.log((self?"JPEG_SELF_TEST_OK":"JPEG发送结束")+"：编码 "+frames+" 帧，RTP "+packetCount[0]+" 包，RTCP回应 "+replies+" 次"+(capture==null?"":"，本机文件="+capture.getName()));
        }catch(Exception e){
            if (!stopped) {
                finishedReason = "JPEG会话失败："+e.getClass().getSimpleName()+" / "+e.getMessage();
                listener.log(finishedReason);
            }
        }
        finally {
            source.observeFrames(null);
            jpegSender = null;
            if (control != null) {
                if (heartbeat.state(SystemClock.elapsedRealtime()) == NinebotJpegHeartbeat.State.READY) {
                    try {
                        byte[] goodbye = protocol.bye(lastTimestamp, System.currentTimeMillis());
                        control.send(new DatagramPacket(goodbye, goodbye.length));
                    } catch (IOException ignored) {}
                }
                control.close();
                control = null;
            }
            if(video!=null){video.close();video=null;}if(bitmap!=null)bitmap.recycle();
            if(saved!=null)try{saved.close();}catch(IOException ignored){}source.close();listener.finished(finishedReason);
        }
    }
    private void runYunmo() {
        Bitmap bitmap = null;
        String reason = null;
        try (YunmoConnection connection = new YunmoConnection()) {
            yunmo = connection;
            if (stopped) return;
            listener.stats("正在协商 Yunmo 仪表…");
            connection.start(route, profile.width(), profile.height());
            listener.stats("Yunmo 仪表已协商 "+profile.width()+"×"+profile.height()+"，等待画面");
            bitmap = Bitmap.createBitmap(profile.width(), profile.height(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
            int count = 0;
            long next = SystemClock.elapsedRealtime();
            while (!stopped) {
                long now = SystemClock.elapsedRealtime();
                if (now < next) {
                    LockSupport.parkNanos((next-now)*1_000_000);
                    continue;
                }
                if (source.draw(canvas,paint,count)) {
                    jpeg.reset();
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, profile.jpegQuality(), jpeg)) throw new IOException("JPEG 编码失败");
                    connection.send(jpeg.toByteArray());
                    source.submitted();
                    if (++count == 1) listener.stats("Yunmo 仪表已开始发送 JPEG");
                }
                next = FramePacing.nextDeadline(SystemClock.elapsedRealtime(), next, profile.fps());
            }
        } catch (Exception failure) {
            if (!stopped) {
                reason = "Yunmo 投屏失败：" + failure.getMessage();
                listener.log(reason);
            }
        } finally {
            yunmo = null;
            if (bitmap != null) bitmap.recycle();
            source.close();
            listener.finished(reason);
        }
    }

    private void runShouqu() {
        Bitmap bitmap=null;
        String reason=null;
        try(ShouquConnection connection=new ShouquConnection(context,route,profile)) {
            shouqu=connection;
            if(stopped)return;
            listener.stats("正在协商首驱仪表…");
            int height=connection.start();
            listener.stats("首驱仪表已协商 "+profile.width()+"×"+height+"，等待画面");
            bitmap=Bitmap.createBitmap(profile.width(),height,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);
            Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream jpeg=new ByteArrayOutputStream();
            int frames=0;
            long next=SystemClock.elapsedRealtime();
            while(!stopped) {
                connection.checkHealth();
                long now=SystemClock.elapsedRealtime();
                if(now>=next) {
                    if(source.hasFreshFrame() && source.draw(canvas,paint,frames)) {
                        for(int quality:new int[]{profile.jpegQuality(),50,35,20}) {
                            jpeg.reset();
                            if(bitmap.compress(Bitmap.CompressFormat.JPEG,quality,jpeg) &&
                                jpeg.size()<=ShouquConnection.MAX_JPEG_BYTES) {
                                connection.offer(jpeg.toByteArray());
                                if(++frames==1)listener.stats("首驱 JPEG 已就绪，等待仪表逐帧拉取");
                                break;
                            }
                        }
                        source.submitted();
                    }
                    next=FramePacing.nextDeadline(SystemClock.elapsedRealtime(),next,profile.fps());
                }
                LockSupport.parkNanos(Math.max(1,Math.min(25,next-now))*1_000_000);
            }
        } catch(Exception failure) {
            if(!stopped) {
                reason="首驱投屏失败："+failure.getMessage();
                listener.log(reason);
            }
        } finally {
            shouqu=null;
            if(bitmap!=null)bitmap.recycle();
            source.close();
            listener.finished(reason);
        }
    }

    private void runTailing() {
        Bitmap bitmap=null;TailingConnection connection=new TailingConnection(context,route,profile,listener);tailing=connection;
        try {
            if(stopped)return;
            connection.start();if(stopped)return;
            bitmap=Bitmap.createBitmap(profile.width(),profile.height(),Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream encoded=new ByteArrayOutputStream(32768);
            int frames=0,previous=0;long now=SystemClock.elapsedRealtime(),next=now,at=now,nextLog=now+5000;
            while(!stopped) {
                now=SystemClock.elapsedRealtime();
                if(now>=next) {
                    if(source.draw(canvas,paint,frames)) {
                        encoded.reset();if(!bitmap.compress(Bitmap.CompressFormat.JPEG,profile.jpegQuality(),encoded))throw new IOException("JPEG编码失败");
                        connection.send(encoded.toByteArray());frames++;source.submitted();
                    }
                    next=FramePacing.nextDeadline(SystemClock.elapsedRealtime(),next,profile.fps());
                }
                if(now-at>=1000) {
                    listener.stats(String.format(Locale.US,"台铃会话已就绪 · %.1f FPS\nJPEG %d 帧 · 仪表反馈 %d 次",(frames-previous)*1000.0/(now-at),frames,frames));
                    previous=frames;at=now;
                }
                if(now>=nextLog){listener.log("台铃JPEG累计发送 "+frames+" 帧，仪表有效反馈 "+frames+" 次");nextLog=now+5000;}
                LockSupport.parkNanos(1000000);
            }
        }catch(Exception e){if(!stopped)listener.log("台铃投屏失败："+e.getClass().getSimpleName()+" / "+e.getMessage());}
        finally{connection.close();tailing=null;if(bitmap!=null)bitmap.recycle();source.close();listener.finished();}
    }
    private static void writeYuv(Image image,int[] rgb,int width,int height,byte[] yRow) {
        Image.Plane[] planes=image.getPlanes();
        if(planes.length!=3)throw new IllegalStateException("不是三平面 YUV420 图像");
        ByteBuffer y=planes[0].getBuffer(),u=planes[1].getBuffer(),v=planes[2].getBuffer();
        int y0=y.position(),u0=u.position(),v0=v.position();
        int ys=planes[0].getRowStride(),yp=planes[0].getPixelStride();
        int us=planes[1].getRowStride(),up=planes[1].getPixelStride();
        int vs=planes[2].getRowStride(),vp=planes[2].getPixelStride();
        for(int row=0;row<height;row++) {
          for(int col=0;col<width;col++) {
            int color=rgb[row*width+col],r=(color>>16)&255,g=(color>>8)&255,b=color&255;
            byte luma=(byte)clamp(((66*r+129*g+25*b+128)>>8)+16);
            if(yp==1)yRow[col]=luma;else y.put(y0+row*ys+col*yp,luma);
            if((row&1)==0 && (col&1)==0) {
                int ar=0,ag=0,ab=0;
                for(int dy=0;dy<2;dy++)for(int dx=0;dx<2;dx++){int p=rgb[(row+dy)*width+col+dx];ar+=(p>>16)&255;ag+=(p>>8)&255;ab+=p&255;}
                ar/=4;ag/=4;ab/=4;
                u.put(u0+(row/2)*us+(col/2)*up,(byte)clamp(((-38*ar-74*ag+112*ab+128)>>8)+128));
                v.put(v0+(row/2)*vs+(col/2)*vp,(byte)clamp(((112*ar-94*ag-18*ab+128)>>8)+128));
            }
          }
          if(yp==1){y.position(y0+row*ys);y.put(yRow,0,width);}
        }
    }
    private static int clamp(int n){return Math.max(0,Math.min(255,n));}
}
