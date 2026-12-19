package com.example.carwithin;

import android.os.Build;
import android.util.Base64;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Cipher;

/** PXC Android TCP session for the supported Tailing and Zeeho displays. */
final class TailingConnection implements AutoCloseable {
    private final P2pController.Route route;
    private final MirrorSession.Listener listener;
    private final StreamProfile profile;
    private final List<Closeable> resources=new CopyOnWriteArrayList<>();
    private final ExecutorService threads=Executors.newCachedThreadPool();
    private final CountDownLatch identified=new CountDownLatch(1),videoArrived=new CountDownLatch(1),mediaStarted=new CountDownLatch(1);
    private String phoneId;
    private boolean videoPrefixSent;
    private int easyConnFramesSent;
    private volatile Socket reverseControl;
    private boolean switchFrontPending;
    private String pendingSerialResult;
    private boolean logged10040;
    private boolean loggedHeartbeat;
    private boolean loggedP2cHeartbeatAck;
    private boolean loggedMediaHeartbeat;
    private boolean zeeho(){return profile.isZeeho();}
    private boolean qj550Es(){return profile.qj550Es();}
    private int videoPort(){return profile.zontes150D()?10710:10920;}
    private int mediaPort(){return profile.zontes150D()?10711:10921;}
    private volatile int mediaWidth,mediaHeight;
    /** 钱江：0x10 下发的编码码率（0 时按官方回落 3 Mbps）。其他机型不覆盖预设。 */
    private volatile int mediaBitrate;
    private int controlLogs;
    private final EasyConnCommandLog qjCommandLog = new EasyConnCommandLog();
    private volatile int supportFunction;
    /** 仪表 0x10010 声明的 supportSyncCorrectTime；官方 SDK 仅在为 true 时在 0x10451 中附带 dateTime。 */
    private volatile boolean supportSyncCorrectTime;
    private volatile boolean mirrorStartSent;
    private final EasyConnFrameMailbox frameMailbox=new EasyConnFrameMailbox();
    private final EasyConnVideoPumpGate videoPumpGate=new EasyConnVideoPumpGate();
    /** 由拉帧线程（或推模式的编码线程）单线程递增；volatile 让编码线程每秒读取时可见。 */
    private volatile int avcLogs;
    private int idleReplies;
    /** Pull-side diagnostics windows (drained every 5 s by MirrorSession). */
    private final LatencyStats pullInterval=new LatencyStats(),queueWait=new LatencyStats(),frameWrite=new LatencyStats(),endToPhone=new LatencyStats();
    private final LatencyStats pullReadTime=new LatencyStats(),pullProcessTime=new LatencyStats();
    private volatile long pullReadStartedAt,pullReadCompletedAt,pullFlushCompletedAt;
    /** One 5 s window: 0x72 interval, queue wait, socket write time and CarLife arrival → handed to the instrument socket. */
    String pullDiagnostics(){
        return "仪表拉帧间隔 "+pullInterval.drain()+"；队列等待 "+queueWait.drain()+"；套接字写入 "+frameWrite.drain()
            +"；CarLife到达→本机套接字 flush 完成（手机端）"+endToPhone.drain()
            +"；10920读前/读后/flush elapsed="+pullReadStartedAt+"/"+pullReadCompletedAt+"/"+pullFlushCompletedAt+"ms"
            +"，完整请求读取（含等数据/调度）"+pullReadTime.drain()+"，请求处理至flush（含调度）"+pullProcessTime.drain();
    }
    /** elapsedRealtime of the last 0x72 pull request (diagnostics). */
    private volatile long lastPullAt;
    private volatile long lastFrameSentAt;
    private volatile String outputMode="准备中";
    void outputMode(String mode) { outputMode=mode; }
    private String age(long now, long at) { return at==0?"无":Math.max(0,now-at)+"ms"; }
    /** True once after the frame queue overflowed; MirrorSession then asks the encoder for an IDR. */
    boolean takeKeyFrameRequest(){return frameMailbox.takeKeyFrameRequest();}
    /**
     * 钱江：已写入仪表 10920 的帧数（拉模式由拉帧线程写、推模式在 sendAvc 中写，二者互斥）。
     * 实时性能面板每秒从编码线程读取一次；其他机型不使用这个计数。
     */
    long instrumentFramesSent(){return avcLogs;}
    /** Frame-queue and pull statistics for the diagnostic log. */
    String videoDiagnostics(){
        long last=lastPullAt;
        return frameMailbox.summary()+"；已发帧 "+avcLogs+"，回零 "+idleReplies+"，距上次拉帧 "
            +(last==0?"无":(android.os.SystemClock.elapsedRealtime()-last)+" ms");
    }
    private volatile boolean reverseKeepalive;
    private volatile boolean pushMode;
    private volatile boolean videoCancelled;
    private volatile boolean cancelled;
    private int appStatusSends;
    /** 仪表 0x104a0 请求的 OTA FTP 服务；官方日志显示不启动它会在约 10.5 秒后断开整条 P2P 链路。 */
    private volatile OtaFtpServer otaFtp;
    int mediaWidth(){return mediaWidth;}
    int mediaHeight(){return mediaHeight;}
    /** 钱江为仪表协商码率；其他 EasyConn 机型返回 0，表示沿用预设。 */
    int mediaBitrate(){return mediaBitrate;}
    private String brand(){return profile.easyConn()?"EasyConn":zeeho()?"极核":"台铃";}
    private volatile boolean closed;
    private volatile Socket video;
    private volatile IOException failure;
    private final Object sessionStateLock = new Object();
    private volatile boolean callbackAccepted;
    private volatile boolean wakeAccepted;
    private IOException lastProbeFailure;
    private final android.content.Context context;
    private KeyPair keys;
    private volatile String instrumentIdentity;
    private volatile byte[] signedIdentity;
    TailingConnection(android.content.Context context,P2pController.Route route,StreamProfile profile,MirrorSession.Listener listener){this.context=context;this.route=route;this.profile=profile;this.listener=listener;}
    private <T extends Closeable> T track(T c)throws IOException {
        resources.add(c);if(closed){c.close();throw new IOException(brand()+"会话已停止");}return c;
    }
    void start()throws Exception {
        loadIdentity();
        // All listeners must exist before announcing the phone to the instrument.
        for(int port:new int[]{10922,mediaPort(),videoPort()}) {
            ServerSocket server=track(new ServerSocket());server.setReuseAddress(true);
            try{server.bind(new InetSocketAddress(route.local(),port));}
            catch(BindException e){throw new IOException(brand()+" TCP "+port+"被占用，请退出官方App投屏后重试",e);}
            threads.execute(()->accept(server,port));
        }
        listener.stats(brand()+" Wi-Fi 已连接 · 正在协商投屏会话");
        if (profile.qianjiang()) listener.startupStage("正在唤醒仪表服务 TCP 10930");
        listener.step("EasyConn 监听端口", "本地 "+route.local()+" 的 10922/10921/10920 已就绪，仪表地址 "+route.remote());
        int probes = 0;
        int connectTimeouts = 0;
        for (int attempt=1; ; attempt++) {
            try {
                if (profile.qianjiang() && (closed || cancelled || callbackAccepted)) break;
                probes = attempt;
                probeWake(attempt, Long.MAX_VALUE);
                break;
            } catch (IOException error) {
                lastProbeFailure = error;
                listener.fail("EasyConn 探测 10930", "第"+attempt+"次连接失败："+Errors.text(error));
                if (profile.hondaWake() && identified.getCount()==0) break;
                if (profile.qianjiang()) {
                    if (error instanceof WakeConnectTimeout) connectTimeouts++;
                    if (attempt == 4 && connectTimeouts == 4 && canProbe()) listener.probeConnectTimeouts(this::probeDiagnosticsActive);
                    if (error instanceof ProtocolException) break;
                    if(shouldRetryEasyConnProbe(true,attempt,shouldAbortSessionWait(closed,cancelled))) continue;
                    if (!closed && !cancelled) listener.warn("EasyConn 等待仪表回连", "首轮探测结束，保留监听并每2秒重试，等待期限60秒");
                    break;
                }
                if (!profile.easyConn() || attempt==4 || closed) throw error;
                Thread.sleep(1200);
            }
        }
        QjProbeRetry retry = new QjProbeRetry(System.nanoTime()/1_000_000);
        long deadline=profile.qianjiang()?retry.deadline*1_000_000:System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        while(!shouldAbortSessionWait(closed,cancelled) && failure==null && (identified.getCount()!=0||videoArrived.getCount()!=0||mediaStarted.getCount()!=0||(profile.usesNewZeehoMedia() && reverseControl==null))) {
            if (wakeAccepted || callbackAccepted || lastProbeFailure instanceof ProtocolException) retry.progress();
            if(System.nanoTime()>=deadline) {
                String stage = "身份="+(identified.getCount()==0?"已收到":"未收到")+"，画面通道="+(videoArrived.getCount()==0?"已建立":"未建立")+"，媒体启动="+(mediaStarted.getCount()==0?"已请求":"未请求");
                listener.fail("EasyConn 会话等待超时", stage);
                SocketTimeoutException timeout = new SocketTimeoutException(profile.qianjiang()?brand()+"会话未就绪，"+stage+
                    (!wakeAccepted && !callbackAccepted ? "；TCP 10930 最后探测："+lastProbeFailure : ""):
                    brand()+"会话未就绪，请退出官方投屏后重试；必要时重新连接仪表");
                if (profile.qianjiang() && !wakeAccepted && lastProbeFailure != null) timeout.initCause(lastProbeFailure);
                throw timeout;
            }
            if (profile.qianjiang() && retry.shouldProbe(System.nanoTime()/1_000_000)) {
                try {
                    if (canProbe()) {
                        listener.stats("Wi-Fi 已连接 · 仪表服务暂未就绪，正在重试");
                        probeWake(++probes, deadline);
                    }
                } catch (IOException error) {
                    lastProbeFailure = error;
                    listener.warn("EasyConn 重探 TCP 10930", Errors.text(error));
                } finally { retry.attempted(System.nanoTime()/1_000_000); }
            }
            Thread.sleep(50);
        }
        IOException startupProblem=startupProblem(failure,cancelled,closed,brand(),profile.qianjiang());
        if(startupProblem!=null) throw startupProblem;
        listener.ok(brand()+"投屏会话", "已就绪：TCP"+videoPort()+"，等待仪表逐帧请求");
        if (profile.qianjiang()) listener.startupStage("仪表通道已就绪，等待画面编码");
    }

    private synchronized boolean canProbe() {
        return probeDiagnosticsActive();
    }

    /** Called by main-thread diagnostics. These volatile flags require no connection monitor. */
    private boolean probeDiagnosticsActive() {
        return !callbackAccepted && !wakeAccepted && !closed && !cancelled;
    }

    private void probeWake(int attempt, long deadlineNs) throws Exception {
        long began = System.nanoTime();
        Socket socket = null;
        try {
            if (profile.qianjiang() && !canProbe()) return;
            long remainingMs = (deadlineNs-System.nanoTime())/1_000_000;
            if (remainingMs <= 0) throw new SocketTimeoutException("TCP 10930 启动等待期限已到");
            socket = profile.qianjiang() ? outbound(10930,(int)Math.min(500, remainingMs)) : outbound(10930);
            try (Socket s = socket) {
                if (profile.qianjiang() && (closed || cancelled || callbackAccepted)) return;
                String packageName=instrumentPackage(profile);
                listener.step("EasyConn 探测 10930", "第"+attempt+"次连接成功，发送投屏请求（package="+packageName+"）");
                s.getOutputStream().write(TailingProtocol.message(0x70000010,new JSONObject()
                    .put("phoneType",profile.zontes150D()?"iOS":"Android").put("packageName",packageName).toString()));
                InputStream input = profile.qianjiang() ? new ProbeInput(s, Math.min(deadlineNs, System.nanoTime()+500_000_000L)) : s.getInputStream();
                TailingProtocol.Message reply=TailingProtocol.read(input,zeeho() || profile.easyConn());
                boolean accepted;
                try { accepted=reply.command()==0x70000011&&json(reply).optBoolean("status"); }
                catch (org.json.JSONException error) {
                    if (!profile.qianjiang()) throw error;
                    ProtocolException invalid = new ProtocolException("TCP 10930 应答 JSON 格式不符");
                    invalid.initCause(error);
                    throw invalid;
                }
                String hex="0x"+Integer.toHexString(reply.command());
                if(accepted) listener.ok("EasyConn 投屏请求应答", hex+" status=true");
                else listener.fail("EasyConn 投屏请求应答", hex+" status=false，仪表未接受投屏请求");
                if(!accepted) {
                    if (profile.qianjiang()) throw new ProtocolException("TCP 10930 仪表未接受投屏连接请求，命令="+hex);
                    throw new IOException("仪表未接受投屏连接请求");
                }
                wakeAccepted = true;
                listener.log(brand()+" 10930 唤醒成功");
            }
        } finally {
            if (socket != null) resources.remove(socket);
            if (profile.qianjiang()) listener.log("EasyConn TCP 10930 探测结束，第"+attempt+"次，耗时"+
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-began)+"ms，唤醒接受="+wakeAccepted+
                "，回连="+callbackAccepted+"，取消="+(closed||cancelled));
        }
    }

    /** Bound the complete response, including peers sending a partial header one byte at a time. */
    static final class ProbeInput extends FilterInputStream {
        private final Socket socket;
        private final long deadline;
        ProbeInput(Socket socket, long deadline) throws IOException {
            super(socket.getInputStream()); this.socket=socket; this.deadline=deadline;
        }
        @Override public int read(byte[] b,int off,int len) throws IOException {
            long remaining=deadline-System.nanoTime();
            if(remaining<=0) throw new SocketTimeoutException("TCP 10930 完整应答等待超时");
            socket.setSoTimeout((int)Math.max(1, Math.min(500, (remaining+999999)/1000000)));
            return in.read(b,off,len);
        }
    }
    /** 启动等待后的结果。钱江必须优先暴露通道失败，其他 profile 保留原有取消优先级。 */
    static IOException startupProblem(IOException failure,boolean cancelled,boolean closed,String brand,boolean qianjiang) {
        if(qianjiang && failure!=null) return failure;
        if(cancelled) return new IOException(brand+"会话已取消");
        if(failure!=null) return failure;
        return closed?new IOException(brand+"会话已停止"):null;
    }
    /** 会话被停止时立即退出启动等待，避免旧会话继续占用 10920/10921/10922。 */
    static boolean shouldAbortSessionWait(boolean closed,boolean cancelled) { return closed||cancelled; }
    private void loadIdentity()throws Exception {
        synchronized(TailingConnection.class) {
            boolean rsa2048 = profile.usesNewZeehoMedia() || (profile.easyConn() && !profile.easyConnBle());
            String identity = rsa2048 ? "zeeho_identity_2048" : "tailing_identity";
            android.content.SharedPreferences prefs=context.getSharedPreferences(identity, android.content.Context.MODE_PRIVATE);
            String pub=prefs.getString("public",null),priv=prefs.getString("private",null);
            if(pub!=null&&priv!=null) {
                KeyFactory f=KeyFactory.getInstance("RSA");
                keys=new KeyPair(f.generatePublic(new X509EncodedKeySpec(Base64.decode(pub,Base64.NO_WRAP))),f.generatePrivate(new PKCS8EncodedKeySpec(Base64.decode(priv,Base64.NO_WRAP))));
            } else {
                KeyPairGenerator g=KeyPairGenerator.getInstance("RSA");g.initialize(rsa2048?2048:1024);keys=g.generateKeyPair();
            }
            phoneId=prefs.getString("phone_id",null);if(phoneId==null)phoneId=UUID.randomUUID().toString();
            if(!prefs.edit().putString("public",Base64.encodeToString(keys.getPublic().getEncoded(),Base64.NO_WRAP))
                    .putString("private",Base64.encodeToString(keys.getPrivate().getEncoded(),Base64.NO_WRAP)).putString("phone_id",phoneId).commit())
                throw new IOException("无法保存台铃本机身份");
        }
    }
    private Socket outbound(int port)throws IOException { return outbound(port,3000); }
    static final class WakeConnectTimeout extends SocketTimeoutException {
        WakeConnectTimeout(SocketTimeoutException cause) { super("TCP 10930 connect超时；" + cause); initCause(cause); }
    }
    private Socket outbound(int port,int timeoutMs)throws IOException {
        Socket s=track(new Socket());
        try {
            if(route.network()!=null)route.network().bindSocket(s);
            s.bind(new InetSocketAddress(route.local(),0));
            try { s.connect(new InetSocketAddress(route.remote(),port),timeoutMs); }
            catch (SocketTimeoutException error) {
                if (profile.qianjiang() && port == 10930) throw new WakeConnectTimeout(error);
                throw error;
            }
            s.setSoTimeout(timeoutMs);return s;
        } catch(IOException | RuntimeException error) {
            resources.remove(s);try{s.close();}catch(IOException ignored){}throw error;
        }
    }
    static boolean shouldRetryEasyConnProbe(boolean qianjiang,int attempt,boolean isClosed) {
        return qianjiang && !isClosed && attempt<4;
    }
    private void accept(ServerSocket server,int port) {
        try {
            while(!closed) {
                Socket s=track(server.accept());
                if(!route.remote().equals(s.getInetAddress())){listener.warn("EasyConn 拒绝来源", s.getInetAddress()+"（期望 "+route.remote()+"）TCP "+port);s.close();continue;}
                synchronized (this) { callbackAccepted = true; }
                if (profile.qianjiang()) listener.startupStage("仪表 TCP "+port+" 已回连");
                listener.step("EasyConn 仪表回连", "TCP "+port+" 来自 "+s.getInetAddress());
                s.setTcpNoDelay(true);s.setSoTimeout(10000);
                try{s.setKeepAlive(true);}catch(IOException ignored){}
                if(port==videoPort()){
                    if(video!=null){s.close();continue;}
                    video=s;videoArrived.countDown();
                    listener.log(brand()+" "+port+" 视频通道已接入");
                    // 钱江 EasyConn 数据通道由仪表逐帧拉取：独立线程对每个 0x72 立即应答（新帧或 4 字节零）。
                    // 其余 EasyConn 车型沿用原作者在 sendVideo 中同步应答拉帧的实现。
                    if (profile.qianjiang() && videoPumpGate.onVideoConnected())
                        threads.execute(()->easyConnVideoPump(s));
                }
                else {listener.log(brand()+" "+port+" 通道已接入");threads.execute(()->handle(s,port));}
            }
        }catch(Exception e){
            if (!closed && profile.easyConn()) {
                listener.log("EasyConn " + port + " 通道异常：" + e.getClass().getSimpleName() + " / " + e.getMessage());
            }
            fail(e);
        }
    }
    private void handle(Socket s,int port) {
        try {
            if (profile.easyConn()) {
                if (port==mediaPort()) easyConnMedia(s); else easyConnControl(s);
                return;
            }
            if(port==10921) { auxiliary(s);return; }
            PushbackInputStream in=new PushbackInputStream(s.getInputStream());
            while(!closed) {
                if(profile.usesNewZeehoMedia() && reverseControl!=null) {
                    s.setSoTimeout(0);
                    int first=in.read();
                    if(first<0) throw new EOFException("极核控制连接已关闭");
                    s.setSoTimeout(5000);
                    in.unread(first);
                }
                TailingProtocol.Message m=TailingProtocol.read(in,zeeho());int cmd=m.command();String response=null;boolean reply=true;
                switch(cmd) {
                    case 0x10000:case 0x20000:case 0x10740:case 0x10040:case 0x70000000:break;
                    case 0x103b0:
                        if(profile.transport()==StreamProfile.Transport.ZEEHO_SE_PLUS_TCP) {
                            sendControl(s,cmd+1,m.id(),null);reply=false;break;
                        }
                        if(!profile.usesNewZeehoMedia())throw new IOException("未支持的仪表扩展通知");
                        break;
                    case 0x103a0:case 0x10470:case 0x104a0:case 0x10020:
                        if(profile.transport()==StreamProfile.Transport.ZEEHO_SE_PLUS_TCP)
                            sendControl(s,cmd+1,m.id(),null);
                        else if(!profile.usesNewZeehoMedia())throw new IOException("未支持的仪表扩展通知");
                        reply=false;
                        break;
                    case 0x10690:case 0x10780:case 0x103e0:
                        if(!zeeho())throw new IOException("意外的 PXC 能力消息");
                        break;
                    case 0x0:case 0x20591:case 0x70000001:reply=false;break;
                    case 0x10010:
                        JSONObject info=json(m);
                        String name=info.optString("HUName");
                        boolean mirroring=info.optBoolean("supportScreenMirroring");
                        // 仅当当前选中的是 550ES 专用档位（profile.qj550Es 标记）才走独立名称校验；
                        // 不能按热点前缀推断，否则“显示全部”里在其他极核/钱江档手选 qj_moto 热点时会误用本规则。
                        // 其余 zeeho 档位保持极核原厂规则；两类 zeeho 路径都要求 supportScreenMirroring=true。
                        boolean qj550Es = qj550Es();
                        boolean nameOk = zeeho()
                                ? (qj550Es
                                    ? DeviceCatalog.matchesQj550EsHuName(route.target().name(), name)
                                    : DeviceCatalog.matchesZeehoHuName(route.target().name(), name))
                                : "TL-DASH-V2".equals(name);
                        // 日志仅记录必要的名称与能力位，不打印 HUID 或完整原始报文（隐私）。
                        listener.log(brand()+" 0x10010 仪表上报：HUName="+name
                                +"，supportScreenMirroring="+mirroring
                                +(qj550Es?"，赛550ES专用档位":""));
                        // zeeho 路径（含赛 550ES）要求名称匹配且支持投屏；TL-DASH-V2 路径仅校验名称，保持原行为。
                        boolean capabilityOk = !zeeho() || mirroring;
                        if(!nameOk || !capabilityOk)
                            throw new IOException("仪表身份或投屏能力与所选配置不一致");
                        String huid=info.optString("HUID");if(huid.isEmpty())throw new IOException("仪表未提供会话身份");
                        instrumentIdentity=huid;response=phoneInfo(huid);identified.countDown();listener.log(brand()+"能力已核对："+name);break;
                    case 0x10450:
                        long time=System.currentTimeMillis();response=new JSONObject().put("time",time).put("currentTime",time+TimeZone.getDefault().getOffset(time)).put("currentTimeZone",TimeZone.getDefault().getID()).toString();break;
                    case 0x80000010:reply=false;break;
                    case 0x20021:case 0x20031:case 0x204c1:case 0x20051:case 0x205a1:reply=false;break; // Responses, never requests.
                    default:
                        if(!profile.usesNewZeehoMedia())
                            throw new IOException("未支持的 "+brand()+" 协商命令 0x"+Integer.toHexString(cmd));
                        listener.log("极核未处理控制通知 0x"+Integer.toHexString(cmd));
                        reply=false;
                }
                if(reply)sendControl(s,cmd+1,profile.usesNewZeehoMedia()?m.id():0,response);
                if(cmd==0x20000 && zeeho() && reverseControl==null) {
                    if(profile.usesNewZeehoMedia()) {
                        sendControl(s,0x204c0,1,"{\"state\":0,\"msg\":\"\"}");
                        sendControl(s,0x20020,2,display(2));
                        sendControl(s,0x20030,3,display());
                        sendControl(s,0x20050,4,null);
                        sendControl(s,0x205a0,5,"{\"isMaskVisible\":false}");
                    }
                    sendControl(s,0x20590,profile.usesNewZeehoMedia()?6:0,"{\"control\":1}");
                    reverseControl=s;
                    threads.execute(()->zeehoKeepalive(s));
                } else if(cmd==0x20000 && !zeeho()) {
                    sendControl(s,0x20490,"{\"status\":0}");
                    sendControl(s,0x20020,display(2));
                    // Full-frame mirroring uses SAME mode while the host's native navigation UI is backgrounded.
                    sendControl(s,0x20030,display());
                    sendControl(s,0x20050,null);
                    sendControl(s,0x205a0,"{\"isMaskVisible\":false}");
                    // Reverse control receives replies, not the instrument's primary-channel heartbeats.
                    // Keep it active as in the successful capture, even for a static image source.
                    threads.execute(()->{
                        try{while(!closed&&!s.isClosed()){Thread.sleep(2000);sendControl(s,0x20030,display());}}
                        catch(Exception e){fail(e);}
                    });
                }
            }
        }catch(Exception e){
            if(!closed) listener.fail("EasyConn TCP "+port+" 通道异常", "peer="+s.getInetAddress()+", local="+s.getLocalAddress()+", connected="+s.isConnected()+", closed="+s.isClosed()+"；"+exceptionChain(e));
            fail(e);
        }
    }
    /**
     * EasyConn P2C 通道保活：官方实测在整个投屏期间每秒发送一次 0x20020 应用前台状态，
     * 每 2 秒发送一次 0x70000000 心跳。这里按同样的节奏驱动。
     */
    private void easyConnReverseKeepalive(Socket s) {
        int heartbeat=0,tick=0;
        try {
            while(!closed && !s.isClosed()) {
                Thread.sleep(500);
                if(closed || s.isClosed()) break;
                tick++;
                if(tick%2==0) easyConnSendAppStatus();
                if(tick%4==0) {
                    sendControl(s,0x70000000,0,null);
                    heartbeat++;
                    if(heartbeat<=3 || heartbeat%50==0) listener.step("EasyConn 反向心跳", "第"+heartbeat+"次 0x70000000 已发送");
                }
            }
        } catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(IOException e){if(!closed) listener.warn("EasyConn 反向心跳", "发送失败："+exceptionChain(e));}
    }
    /** EasyConn 拉帧数据通道：每个 0x72 请求立即应答，无新帧时回 4 字节零（与官方 SDK 相同）。 */
    private void easyConnVideoPump(Socket s) {
        int requests=0;
        try {
            s.setSoTimeout(0);
            InputStream in=s.getInputStream();
            OutputStream out=s.getOutputStream();
            long lastRequestAt=0;
            while(!closed && !s.isClosed()) {
                pullReadStartedAt=android.os.SystemClock.elapsedRealtime();
                TailingProtocol.Auxiliary request=TailingProtocol.readAuxiliary(in);
                check();
                pullReadCompletedAt=android.os.SystemClock.elapsedRealtime();
                pullReadTime.add(pullReadCompletedAt-pullReadStartedAt);
                requests++;
                long requestAt=android.os.SystemClock.elapsedRealtime();
                lastPullAt=requestAt;
                // 诊断：仪表正常约 30 次/秒拉帧；超过 1 秒没拉说明仪表或手机一侧停顿（锁屏/休眠排查）。
                if(lastRequestAt>0 && requestAt-lastRequestAt>=1000)
                    listener.warn("EasyConn 拉帧处理间隔", (requestAt-lastRequestAt)+" ms 后处理下一请求（第"+requests+"次）；读前/后elapsed="+pullReadStartedAt+"/"+pullReadCompletedAt+"ms；"+frameMailbox.summary());
                if(lastRequestAt>0) pullInterval.add(requestAt-lastRequestAt);
                lastRequestAt=requestAt;
                if(request.command()!=114) {
                    listener.warn("EasyConn 数据通道", "非拉帧命令 0x"+Integer.toHexString(request.command())+" 长度 "+request.payload().length);
                    out.write(TailingProtocol.auxiliary(32513,request.token(),null));
                    out.flush();
                    continue;
                }
                if(requests<=6)
                    listener.step("EasyConn 拉帧请求", "第"+requests+"次，扩展长度 "+request.payload().length+hexPreview(request.payload()));
                EasyConnFrameMailbox.Entry entry=frameMailbox.takeEntry();
                byte[] frame=entry==null?null:entry.data;
                if(entry!=null) queueWait.add((System.nanoTime()-entry.offeredNs)/1_000_000);
                long writeStarted=System.nanoTime();
                if(frame==null) {
                    out.write(new byte[4]);
                    idleReplies++;
                    if(idleReplies==1 || idleReplies%500==0)
                        listener.step("EasyConn 拉帧应答", "暂无新帧，回 0（第"+idleReplies+"次）");
                } else {
                    out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(frame.length).array());
                    out.write(frame);
                }
                out.flush();
                pullFlushCompletedAt=android.os.SystemClock.elapsedRealtime();
                pullProcessTime.add(pullFlushCompletedAt-pullReadCompletedAt);
                if (frame != null) {
                    lastFrameSentAt=android.os.SystemClock.elapsedRealtime();
                    avcLogs++;
                    if (avcLogs == 1) listener.firstFrameSent();
                    if(avcLogs<=3 || avcLogs%200==0)
                        listener.step("EasyConn 画面帧", "第"+avcLogs+"帧，"+frame.length+" 字节"+(Avc.hasNal(frame,5)?"（关键帧）":"")+"；"+frameMailbox.summary()+"；回零 "+idleReplies+" 次");
                }
                if(entry!=null && entry.sourceNs>0)
                    endToPhone.addElapsed(entry.sourceNs,android.os.SystemClock.elapsedRealtimeNanos());
                if(frame!=null) {
                    long writeMs=(System.nanoTime()-writeStarted)/1_000_000;
                    frameWrite.add(writeMs);
                    // Wall time also includes time when this thread was not scheduled.
                    if(writeMs>=200) listener.warn("EasyConn 帧写入缓慢", writeMs+" ms（含线程调度），"+frame.length+" 字节（第"+avcLogs+"帧），flush elapsed="+pullFlushCompletedAt+"ms");
                }
            }
        } catch(Exception e) {
            if(!closed && !videoCancelled) {
                IOException failure=videoPumpFailure(e,videoPort(),requests,avcLogs,idleReplies);
                listener.fail("TCP "+videoPort()+" 视频拉帧通道异常", "请求="+requests+"，已发帧="+avcLogs+"，回零="+idleReplies+"；"+exceptionChain(e));
                fail(failure);
            }
        }
    }
    static IOException videoPumpFailure(Exception cause,int port,int requests,int framesSent,int idleReplies) {
        return new IOException("TCP "+port+" 视频拉帧失败；请求="+requests+"，已发帧="+framesSent+"，回零="+idleReplies+"；"+exceptionChain(cause),cause);
    }
    private void zeehoKeepalive(Socket s) {
        try {
            boolean newMedia=profile.usesNewZeehoMedia();
            int identifier=7;
            while(!closed && !s.isClosed()) {
                Thread.sleep(newMedia?2000:1000);
                if(!closed)sendControl(s,0x70000000,newMedia?identifier++:0,null);
            }
        } catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(IOException e){fail(e);}
    }
    private void cfmotoKeepalive(Socket socket) {
        try {
            int id = 1;
            while (!closed && !socket.isClosed()) {
                Thread.sleep(2000);
                if (!closed && !socket.isClosed()) sendControl(socket,0x70000000,id++,null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            if (!closed && !socket.isClosed()) fail(e);
        }
    }

    private void sendControl(Socket s,int command,String json)throws IOException {
        sendControl(s,command,0,json);
    }
    private void sendControl(Socket s,int command,int identifier,String json)throws IOException {
        synchronized(s){s.getOutputStream().write(TailingProtocol.message(command,identifier,json));s.getOutputStream().flush();}
    }
    private void sendControlBytes(Socket s,int command,int identifier,byte[] payload)throws IOException {
        synchronized(s){s.getOutputStream().write(TailingProtocol.messageBytes(command,identifier,payload));s.getOutputStream().flush();}
    }
    private String display()throws Exception {return display(1);}
    private String display(int mode)throws Exception {
        android.view.WindowManager windows = context.getSystemService(android.view.WindowManager.class);
        android.view.Display display = windows.getDefaultDisplay();
        android.graphics.Point size = new android.graphics.Point();
        display.getRealSize(size);
        int[] phone = {size.x, size.y, display.getRotation()};
        int width=mode==2?Math.min(phone[0],phone[1]):phone[0],height=mode==2?Math.max(phone[0],phone[1]):phone[1];
        return new JSONObject().put("displayRotation",mode==2?0:phone[2]).put("width",width).put("height",height)
                .put("enableAccessibility",false).put("enableAOAHid",false).put("mode",mode).toString();
    }
    private static JSONObject json(TailingProtocol.Message m)throws Exception{return new JSONObject(new String(m.payload(),StandardCharsets.UTF_8));}
    private String phoneInfo(String huid)throws Exception {
        Cipher rsa=Cipher.getInstance("RSA/ECB/PKCS1Padding");rsa.init(Cipher.ENCRYPT_MODE,keys.getPrivate());
        byte[] identity=huid.getBytes(StandardCharsets.UTF_8);if(identity.length>(profile.usesNewZeehoMedia()?245:117))throw new IOException("仪表身份长度异常");
        signedIdentity=rsa.doFinal(identity);
        JSONObject j=new JSONObject().put("pxcVersion","1.0.2").put("phoneUUID",phoneId).put("phoneBrand",Build.BRAND).put("phoneModel",Build.MODEL)
            .put("phoneOsVersion",Integer.toString(Build.VERSION.SDK_INT)).put("phoneOs","Android").put("package",INSTRUMENT_PACKAGE)
            .put("versionCode",BuildConfig.VERSION_CODE).put("token",0).put("pubkey",Base64.encodeToString(keys.getPublic().getEncoded(),Base64.NO_WRAP))
            .put("encryptedHUID",Base64.encodeToString(signedIdentity,Base64.NO_WRAP)).put("bluetoothName","").put("supportH264IFrame",zeeho());
        if(profile.usesNewZeehoMedia())j.put("supportFunction",128).put("mirrorRequestReconnect",true);
        else if(zeeho())j.put("supportFunctionEx",1073741952);else j.put("supportFunction",128);
        return j.toString();
    }
    private void easyConnP2cKeepalive(Socket s) {
        try {
            while (!closed && !s.isClosed()) {
                Thread.sleep(2000);
                if (!closed && !s.isClosed()) sendControl(s, 0x70000000, 0, null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            if (!closed) listener.log("EasyConn P2C 心跳发送失败：" + e.getMessage());
            fail(e);
        }
    }

    static byte[] easyConnTimeSyncReply(byte[] payload) {
        int length = Math.max(45, payload == null ? 0 : payload.length);
        byte[] out = new byte[length];
        if (payload != null && payload.length > 0) {
            System.arraycopy(payload, 0, out, 0, Math.min(payload.length, length));
        }
        if (payload == null || payload.length < 16) {
            ByteBuffer head = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
            head.putInt(-2).putInt(0).putInt(1).putInt(0);
        }
        String stamp = "";
        if (payload != null && payload.length >= 16) {
            int end = Math.min(payload.length, 45);
            stamp = new String(payload, 16, end - 16, StandardCharsets.UTF_8).replace("\0", "").trim();
        }
        int year = 0;
        if (stamp.length() >= 4) {
            try { year = Integer.parseInt(stamp.substring(0, 4)); }
            catch (NumberFormatException ignored) { year = 0; }
        }
        boolean echo = payload != null && payload.length >= 16 && !stamp.isEmpty() && (year < 1969 || year > 1971);
        if (!echo) {
            long now = System.currentTimeMillis();
            java.text.SimpleDateFormat formatter = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
            formatter.setTimeZone(TimeZone.getDefault());
            String text = formatter.format(new Date(now)) + "000000";
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            System.arraycopy(bytes, 0, out, 16, Math.min(29, bytes.length));
        }
        return out;
    }
    /**
     * 发给仪表的手机端包名（10930 探测 packageName、身份应答 package）。
     * 固定为原 applicationId，与实际安装包名解耦：改包名以便与原作者版本并存时，
     * 未单独指定包名的档位仍向仪表发送与以前完全相同的值。
     */
    static final String INSTRUMENT_PACKAGE = "com.xmz28.carwithin";

    static String instrumentPackage(StreamProfile profile) {
        return profile.pxcPackage(INSTRUMENT_PACKAGE);
    }

    /** 哪些 EasyConn 档位回复仪表的时间查询 0x10450（ECP_C2P_QUERY_TIME）。 */
    static boolean answersEasyConnTimeQuery(StreamProfile profile) {
        return profile.hondaWake() || profile.hondaTft() || profile.easyConnBle() || profile.cfmoto800Mtx()
            || profile.zontes150D() || profile.nwt150Pro2025()
            // 钱江 450：官方 SDK 总会回复；不回复时仪表停在 0x10450，不发 0x103e0，约 10.5 s 后断开（2026-12-13 冷启动日志）。
            || profile.qianjiang();
    }

    /** 0x10451 应答载荷：time 为 UTC 毫秒，currentTime 为本地时区毫秒；dateTime 仅在 includeDateTime 时附带。 */
    static String easyConnTimeQueryJson(long now, TimeZone zone, boolean includeDateTime) throws org.json.JSONException {
        JSONObject json=new JSONObject().put("time",now).put("currentTime",now+zone.getOffset(now))
            .put("currentTimeZone",zone.getID());
        if (includeDateTime) {
            java.text.SimpleDateFormat date=new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss:SSS", Locale.ROOT);
            date.setTimeZone(zone);
            json.put("dateTime",date.format(new Date(now)));
        }
        return json.toString();
    }

    /**
     * 非钱江 EasyConn 车型在 sendAvc 中同步等待仪表拉帧请求（0x72）时的读取超时。
     * 与原作者 1.1.3 一致为 5 秒（合并时曾丢失，退回到接入时的 10 秒）。
     * 钱江由独立拉帧线程处理 0x72，不经过这里。
     */
    static int easyConnSyncPullTimeoutMs() {
        return 5000;
    }

    /**
     * 哪些 EasyConn 档位把序列号校验结果 0x201c0（ECP_P2C_CHECK_SN_RESULT）发在 P2C 反向通道上；
     * 其余档位沿用原作者实现，在收到 0x103e0 的 C2P 通道上发。
     */
    static boolean sendsSerialResultOnP2c(StreamProfile profile) {
        // 钱江 450：官方 SDK 在 P2C 发；在 C2P 发时仪表不进入已授权状态（无 0x104a0、不显示画面）。
        return profile.easyConnBle() || profile.qianjiang();
    }

    static boolean isNwtClientInfoAck(StreamProfile profile, int command) {
        return profile.nwt150Pro2025() && command == 0x10040;
    }

    private void easyConnControl(Socket socket) throws Exception {
        socket.setSoTimeout(0);
        listener.step("EasyConn 控制通道", "已建立，等待仪表下发命令");
        boolean keepaliveStarted = false;
        while (!closed) {
            TailingProtocol.Message request=TailingProtocol.read(socket.getInputStream(),true);
            check();
            int command=request.command();
            if (profile.qianjiang()) qjCommandLog.recordControl(command);
            if (controlLogs<80 || controlLogs%100==0)
                listener.step("EasyConn 控制命令", "0x"+Integer.toHexString(command)+" 长度 "+request.payload().length);
            controlLogs++;
            if (isNwtClientInfoAck(profile, command)) {
                sendControl(socket, command + 1, request.id(), null);
                continue;
            }
            boolean startsKeepalive = profile.cfmoto800Mtx() && (command==0x10000 || command==0x20000)
                || (profile.qj600Rs() || profile.travel23()) && (command==0x10430 || command==0x10450);
            if (startsKeepalive && !keepaliveStarted) {
                keepaliveStarted = true;
                threads.execute(() -> cfmotoKeepalive(socket));
            }
            String response=null;
            String otaFtpResult=null;
            switch (command) {
                case 0x10000,0x10690,0x70000000 -> {
                    if (command == 0x70000000) {
                        if (!loggedHeartbeat) {
                            loggedHeartbeat = true;
                            listener.log("EasyConn 收到首条心跳 0x70000000");
                        }
                    } else {
                        listener.log("EasyConn 10922 收到 0x" + Integer.toHexString(command));
                    }
                }
                case 0x70000001 -> {
                    if (!loggedP2cHeartbeatAck) {
                        loggedP2cHeartbeatAck = true;
                        listener.log("EasyConn P2C 收到首条心跳回应 0x70000001");
                    }
                    continue;
                }
                case 0x20000 -> {
                    sendControl(socket,command+1,request.id(),null);
                    if (profile.zontes150D()) {
                        sendControl(socket,0x202d0,4,null);
                        sendControl(socket,0x20020,8,display(2));
                        continue;
                    }
                    if (profile.hondaTft() || profile.easyConnBle()) {
                        boolean sendSwitch;
                        String serialResult;
                        boolean startKeepalive;
                        synchronized (this) {
                            startKeepalive = profile.easyConnBle() && reverseControl == null;
                            reverseControl=socket;
                            sendSwitch=switchFrontPending;
                            switchFrontPending=false;
                            serialResult=pendingSerialResult;
                            pendingSerialResult=null;
                        }
                        listener.log("EasyConn P2C 通道就绪 (0x20000)");
                        if (profile.easyConnBle()) {
                            sendControl(socket,0x20020,display(2));
                            listener.log("EasyConn → 已发 0x20020 显示参数");
                        }
                        if (serialResult != null) {
                            sendControl(socket,0x201c0,serialResult);
                            listener.log("EasyConn → P2C 已补发 0x201c0 授权通过");
                        }
                        if (sendSwitch) {
                            sendControl(socket,0x201d0,null);
                            listener.log("EasyConn → 已补发 0x201d0 SWITCH_FRONT");
                        }
                        if (startKeepalive) {
                            threads.execute(() -> easyConnP2cKeepalive(socket));
                        }
                    } else if (profile.qianjiang()) {
                        // 第二路控制连接（ECP_CONN_TYPE_P2C）：仪表在这里等手机主动下发消息。
                        String serialResult;
                        synchronized (this) {
                            reverseControl=socket;
                            serialResult=pendingSerialResult;
                            pendingSerialResult=null;
                        }
                        if (serialResult != null) {
                            sendControl(socket,0x201c0,serialResult);
                            listener.log("EasyConn → P2C 已补发 0x201c0 授权通过");
                        }
                        boolean controlsMirror=(supportFunction & 0x40000000)!=0;
                        listener.step("EasyConn 反向控制通道", "已建立；仪表支持手机控制投屏="+controlsMirror+"（supportFunction=0x"+Integer.toHexString(supportFunction)+"）");
                        if (!reverseKeepalive) {
                            // EasyConn SDK 的 P2C 线程每 2 秒发一次 0x70000000 心跳并等待 0x70000001；
                            // 仪表依赖该通道的存活信号，缺失时会在数秒后结束整个投屏会话。
                            reverseKeepalive=true;
                            threads.execute(()->easyConnReverseKeepalive(socket));
                        }
                        // 官方 App 在会话期间每秒发一次 0x20020 APPSTATUS_FOREGROUND（mode=2 + 手机分辨率）。
                        easyConnSendAppStatus();
                        // 官方连接批次里还有一条“屏幕已解锁”状态。
                        sendControl(socket,0x20050,null);
                        if (controlsMirror && !mirrorStartSent) {
                            mirrorStartSent=true;
                            sendControl(socket,0x20590,"{\"control\":1}");
                            listener.ok("EasyConn 开始投屏通知", "已发送 0x20590 control=1，等待仪表打开媒体通道");
                        }
                    }
                    continue;
                }
                case 0x10040 -> {
                    // 仪表要求手机下发导航 HUD 信息；EasyConn SDK 只确认收到（0x10041）。
                    if (!acksEasyConnStatus() && !profile.qianjiang()) continue;
                    if (profile.qianjiang()) {
                        listener.step("EasyConn HUD 开关", "仪表请求下发导航 HUD 信息（"+request.payload().length+" 字节），已确认");
                    } else if (!logged10040) {
                        logged10040 = true;
                        listener.log("EasyConn 收到 0x10040");
                    }
                }
                case 0x104a0 -> {
                    // 钱江官方 App：解析 user/pwd/dataPort/ctrlPort，启动 FTP 服务后回 0x20280。
                    if (profile.qianjiang()) otaFtpResult=startOtaFtp(request);
                    else if (!acksEasyConnStatus()) continue;
                    else listener.log("EasyConn 10922 收到 0x104a0");
                }
                case 0x10600 -> {
                    if (profile.cfmoto800Mtx()) {
                        sendControlBytes(socket,command+1,request.id(),easyConnTimeSyncReply(request.payload()));
                        continue;
                    }
                    // 钱江在合并原作者的车型分支前按 EasyConn SDK 通用规则确认这些命令，这里保持不变。
                    if (!profile.qianjiang()) continue;
                    logQianjiangGenericAck(command,request.payload().length);
                }
                case 0x10200 -> {
                    if (profile.qianjiang()) logQianjiangGenericAck(command,request.payload().length);
                    else if (!profile.zontes150D()) continue;
                }
                case 0x107a0 -> {
                    if (profile.qianjiang()) logQianjiangGenericAck(command,request.payload().length);
                    else if (!profile.ufr150Vvl()) continue;
                }
                case 0x103b0 -> {
                    if (!acksEasyConnStatus()) continue;
                    listener.log("EasyConn 10922 收到 0x103b0");
                }
                case 0x10430,0x10630 -> {
                    // 钱江仪表用这两条命令做状态同步，只确认收到（command+1，空载荷）；其余车型沿用原作者条件。
                    if (!profile.qianjiang() && !acksEasyConnStatus() && !(profile.ufr150Vvl() && command == 0x10630)) continue;
                    if (profile.qianjiang()) listener.step("EasyConn 状态同步", "0x"+Integer.toHexString(command)+" 已确认");
                    else listener.log("EasyConn 10922 收到 0x" + Integer.toHexString(command));
                }
                case 0x10450 -> {
                    if (!answersEasyConnTimeQuery(profile)) continue;
                    listener.log("EasyConn 10922 收到时间同步 0x10450");
                    // 其余档位保持原行为（始终带 dateTime）；钱江按官方 SDK，仅在仪表声明 supportSyncCorrectTime 时附带。
                    boolean withDateTime=!profile.qianjiang() || supportSyncCorrectTime;
                    response=easyConnTimeQueryJson(System.currentTimeMillis(),TimeZone.getDefault(),withDateTime);
                    if (profile.qianjiang())
                        listener.step("EasyConn 时间查询", "已回复 0x10451 "+response+"（supportSyncCorrectTime="+supportSyncCorrectTime+"）");
                }
                case 0x10010 -> {
                    JSONObject info=json(request);
                    supportFunction=info.optInt("supportFunction");
                    supportSyncCorrectTime=info.optBoolean("supportSyncCorrectTime");
                    listener.step("EasyConn 仪表参数", "channel="+info.optString("channel")
                        +"，flavor="+info.optString("flavor")
                        +"，supportConnect="+info.optString("supportConnect")
                        +"，transportType="+info.optString("transportType","-")
                        +"，socketTimeoutPeriodWifi="+info.optString("socketTimeoutPeriodWifi","-")
                        +"，productType="+info.optString("productType","-")
                        +"，mirrorMode="+info.optString("mirrorMode","-")
                        +"，screenType="+info.optString("screenType","-"));
                    String identity=info.optString("HUID",info.optString("huid"));
                    int maxIdentityBytes = profile.easyConnBle() ? 117 : 245;
                    if (identity.isEmpty() || identity.getBytes(StandardCharsets.UTF_8).length>maxIdentityBytes)
                        throw new IOException("EasyConn 仪表身份无效");
                    if (instrumentIdentity!=null && !instrumentIdentity.equals(identity))
                        throw new IOException("EasyConn 仪表身份改变");
                    Cipher rsa=Cipher.getInstance("RSA/ECB/PKCS1Padding");
                    rsa.init(Cipher.ENCRYPT_MODE,keys.getPrivate());
                    byte[] signed = rsa.doFinal(identity.getBytes(StandardCharsets.UTF_8));
                    if (profile.zontes150D()) signedIdentity = signed;
                    boolean easyRideLike = profile.hondaTft() || profile.easyConnBle();
                    JSONObject replyObj=new JSONObject().put("pxcVersion","1.0.2").put("phoneUUID",phoneId)
                        .put("phoneBrand",Build.BRAND).put("phoneModel",Build.MODEL).put("phoneOs","Android")
                        .put("phoneOsVersion",Build.VERSION.RELEASE).put("package",instrumentPackage(profile))
                        .put("versionCode",easyRideLike?100:BuildConfig.VERSION_CODE).put("token",0)
                        .put("pubkey",Base64.encodeToString(keys.getPublic().getEncoded(),Base64.NO_WRAP))
                        .put("encryptedHUID",Base64.encodeToString(signed,Base64.NO_WRAP))
                        .put("bluetoothName","CarWithin").put("supportH264IFrame",true)
                        .put("supportFunction",profile.cfmoto800Mtx()?128:(easyRideLike?info.optInt("supportFunction"):0))
                        .put("appVersionFingerPrint",easyRideLike?"1.0.0":"carwithin");
                    if (profile.easyConnBle()) replyObj.put("supportFunctionEx",0);
                    if (profile.cfmoto800Mtx()) replyObj.put("supportSyncCorrectTime",false);
                    response=replyObj.toString();
                    sendControl(socket,command+1,request.id(),response);
                    instrumentIdentity=identity;
                    String caps="supportFunction=0x"+Integer.toHexString(supportFunction)
                        +((supportFunction&0x40000000)!=0?" 含手机控制投屏":" 无手机控制投屏")
                        +((supportFunction&0x00800000)!=0?" 支持60帧":"")
                        +((supportFunction&0x00000001)!=0?" 支持触控输入":"");
                    listener.ok("EasyConn 仪表身份", "HUID "+identity.length()+" 字节，"+caps+"，已回应 RSA-2048 公钥");
                    identified.countDown();
                    if (profile.qianjiang()) listener.startupStage("仪表身份已核对，等待媒体配置");
                    listener.log(profile.qianjiang()?"EasyConn 仪表已识别，身份内容已隐藏":"EasyConn 仪表已识别："+identity);
                    continue;
                }
                case 0x103e0 -> {
                    if (identified.getCount()!=0) throw new IOException("EasyConn 未完成仪表身份交换");
                    if (profile.transport()!=StreamProfile.Transport.NS150LA_TCP) sendControl(socket,command+1,request.id(),null);
                    JSONObject reqJson=json(request);
                    String sn=reqJson.optString("sn");
                    String clientSet=(profile.hondaWake() || profile.easyConnBle()) ? "" : "easy_conn";
                    String statusJson=new JSONObject().put("isOk",true).put("errCode",0).put("errMsg","")
                        .put("id",sn).put("client_set",clientSet).toString();
                    if (sendsSerialResultOnP2c(profile)) {
                        Socket p2c;
                        synchronized (this) {
                            p2c = reverseControl;
                            if (p2c == null) pendingSerialResult = statusJson;
                        }
                        if (p2c != null) {
                            sendControl(p2c,0x201c0,statusJson);
                            listener.log("EasyConn P2C 已发 0x201c0 (sn=" + sn + ")");
                        } else {
                            listener.log("EasyConn 0x103e0 已回，等待 P2C 补发 0x201c0");
                        }
                    } else {
                        sendControl(socket,0x201c0,statusJson);
                        listener.log("EasyConn 10922 已回应 0x103e0 + 0x201c0");
                    }
                    continue;
                }
                default -> {
                    if (!profile.qianjiang() || qjCommandLog.logOtherControl(command,request.payload().length))
                        listener.log("EasyConn 10922 其他命令 0x" + Integer.toHexString(command) + " (" + request.payload().length + "B)");
                    boolean excluded=!easyConnSdkAcksUnregistered(command);
                    if (profile.qianjiang()) {
                        // EasyConn SDK 对未登记命令统一回 command+1（空载荷），这里保持一致。
                        if (excluded) continue;
                        logQianjiangGenericAck(command,request.payload().length);
                    } else if ((!profile.hondaTft() && !profile.easyConnBle() && !profile.cfmoto800Mtx() && !profile.qj600Rs() &&
                        !profile.travel23() && profile.transport()!=StreamProfile.Transport.NS150GX_TCP) || excluded) {
                        continue;
                    }
                }
            }
            sendControl(socket,command+1,request.id(),response);
            if(otaFtpResult!=null) {
                // 官方把 0x20280 放在 P2C 反向通道发送；反向通道未建立时才回退到当前控制连接。
                Socket target=reverseControl;
                sendControl(target!=null?target:socket,0x20280,otaFtpResult);
            }
        }
    }

    /** 按官方流程为 0x104a0 启动 OTA FTP 服务，并返回 0x20280 的 JSON 结果。 */
    private String startOtaFtp(TailingProtocol.Message request) throws IOException {
        int dataPort=11025,ctrlPort=11026;
        String user="";
        try {
            JSONObject json=new JSONObject(new String(request.payload(),StandardCharsets.UTF_8));
            dataPort=json.optInt("dataPort",dataPort);
            ctrlPort=json.optInt("ctrlPort",ctrlPort);
            user=json.optString("userName","");
        } catch(Exception ignored) {
            // 载荷不是 JSON 时仍按默认端口启动，避免因为解析失败让仪表超时。
        }
        synchronized(this) {
            check();
            if(otaFtp!=null) {
                try{otaFtp.close();}catch(Exception ignored){}
                otaFtp=null;
            }
            try {
                OtaFtpServer server=new OtaFtpServer(new File(context.getFilesDir(),"ota"),
                    route.local().getHostAddress(),ctrlPort,dataPort,route.remote().getHostAddress(),
                    message->listener.step("EasyConn OTA FTP",message));
                server.start();
                otaFtp=server;
                listener.step("EasyConn OTA FTP","已启动：control="+server.controlPort()+"，data="+dataPort+"，user="+user);
                return new JSONObject().put("isOk",true).put("dataPort",dataPort)
                    .put("ctrlPort",server.controlPort()).put("errCode",0).toString();
            } catch(Exception error) {
                listener.warn("EasyConn OTA FTP","启动失败："+exceptionChain(error));
            }
        }
        try {
            return new JSONObject().put("isOk",false).put("dataPort",dataPort)
                .put("ctrlPort",ctrlPort).put("errCode",-1).put("errMsg","start failed").toString();
        } catch(Exception ignored) {
            return "{\"isOk\":false,\"errCode\":-1}";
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

    private String hexPreview(byte[] payload) {
        if (payload==null || payload.length==0) return "";
        StringBuilder text=new StringBuilder("，前");
        int count=Math.min(payload.length,6);
        text.append(count).append("字节:");
        for (int i=0;i<count;i++) text.append(' ').append(String.format(Locale.ROOT,"%02x",payload[i]&0xff));
        return text.toString();
    }

    static byte[] easyConnCaptureReply(byte[] payload) throws IOException {
        return easyConnCaptureReply(payload,false);
    }

    static byte[] easyConnCaptureReply(byte[] payload,boolean cfmoto800Mtx) throws IOException {
        if (payload.length<4) throw new IOException("EasyConn 媒体配置过短");
        ByteBuffer data=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int width=Short.toUnsignedInt(data.getShort()), height=Short.toUnsignedInt(data.getShort());
        boolean valid=cfmoto800Mtx
            ? width>=240 && width<=1920 && height>=240 && height<=1920 && (long)width*height<=1920L*1080L
            : width>=240 && width<=1920 && height>=240 && height<=1080;
        if (!valid) throw new IOException("EasyConn 媒体尺寸无效");
        int alignedWidth=cfmoto800Mtx?(width&~15):(width&~1);
        int alignedHeight=cfmoto800Mtx?(height&~15):((height+1)&~1);
        int encoder=payload.length>=12?data.getInt(8):2;
        return ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).putInt(encoder==0?2:encoder)
            .putShort((short)alignedWidth).putShort((short)alignedHeight)
            .put(payload.length>=30?payload[29]:(byte)0).array();
    }

    /**
     * 钱江媒体配置应答：官方 SDK 的 RlyConfigCapture 把宽高按 16 向下对齐；
     * 仪表未声明扩展协议时只回 8 字节。其余 EasyConn 车型继续使用 {@link #easyConnCaptureReply(byte[],boolean)}。
     */
    static byte[] easyConnQianjiangCaptureReply(byte[] payload) throws IOException {
        easyConnCaptureReply(payload,false); // 复用原有的长度与尺寸校验
        ByteBuffer data=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int width=Short.toUnsignedInt(data.getShort(0)), height=Short.toUnsignedInt(data.getShort(2));
        int encoder=payload.length>=12?data.getInt(8):2;
        byte extendProtocol=payload.length>=30?payload[29]:(byte)0;
        ByteBuffer reply=ByteBuffer.allocate(extendProtocol==0?8:9).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(encoder==0?2:encoder)
            .putShort((short)(width&~15)).putShort((short)(height&~15));
        if (extendProtocol!=0) reply.put(extendProtocol);
        return reply.array();
    }

    /**
     * EasyConn SDK 对未登记命令统一回 command+1（空载荷）；回复类（奇数）、0x8/0x6 高位命令
     * 以及 0x40010、0x30020/30/40、0x102b0 除外。钱江沿用这条规则。
     */
    static boolean easyConnSdkAcksUnregistered(int command) {
        int high=command & 0xff000000;
        return (command & 1)==0 && high!=0x80000000 && high!=0x60000000
            && command!=0x40010 && command!=0x30020 && command!=0x30030
            && command!=0x30040 && command!=0x102b0;
    }

    private void logQianjiangGenericAck(int command,int length) {
        listener.step("EasyConn 未登记命令", "0x"+Integer.toHexString(command)+" 长度 "+length+"，已按通用规则确认");
    }

    /** 原作者为这些 EasyConn 车型确认 0x10040 / 0x10430 / 0x103b0 / 0x104a0 / 0x10630 状态命令。 */
    private boolean acksEasyConnStatus() {
        return profile.hondaWake() || profile.hondaTft() || profile.easyConnBle() || profile.cfmoto800Mtx()
            || profile.qj600Rs() || profile.travel23();
    }

    static byte[] easyConnCaptureExtendReply(int supportFunction,boolean hasViewAreaConfig) {
        String reply=hasViewAreaConfig
            ?"{\"viewAreaConfig\":{\"state\":0},\"supportFunction\":"+supportFunction+"}"
            :"{\"supportFunction\":"+supportFunction+"}";
        return reply.getBytes(StandardCharsets.UTF_8);
    }

    /** 官方 App 在会话中下发的应用前台状态（0x20020）载荷，字段与顺序照抄实测日志。 */
    static String easyConnAppStatusJson(int width,int height,int rotation,int mode) {
        return "{\"displayRotation\":"+rotation+",\"width\":"+width+",\"height\":"+height
            +",\"enableAccessibility\":false,\"enableAOAHid\":true,\"mode\":"+mode+"}";
    }
    /** 按官方流程在 P2C 通道上告知仪表“手机处于前台、标准投屏模式”（约每秒一次）。 */
    private void easyConnSendAppStatus() {
        Socket control=reverseControl;
        if(control==null||closed) return;
        try {
            android.view.WindowManager windows=context.getSystemService(android.view.WindowManager.class);
            android.view.Display display=windows.getDefaultDisplay();
            android.graphics.Point size=new android.graphics.Point();
            display.getRealSize(size);
            String status=easyConnAppStatusJson(size.x,size.y,display.getRotation(),2);
            sendControl(control,0x20020,status);
            appStatusSends++;
            if(appStatusSends<=3 || appStatusSends%60==0)
                listener.step("EasyConn 应用状态", "第"+appStatusSends+"次 0x20020 "+status);
        } catch(Exception e) {
            listener.warn("EasyConn 应用状态","发送失败："+exceptionChain(e));
        }
    }

    static byte[] travel23CaptureReply(byte[] payload) throws IOException {
        byte[] reply = Arrays.copyOf(easyConnCaptureReply(payload),8);
        ByteBuffer sizes = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer request = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        sizes.putInt(0,0);
        sizes.putShort(4,(short)(Short.toUnsignedInt(request.getShort(0)) & ~15));
        sizes.putShort(6,(short)(Short.toUnsignedInt(request.getShort(2)) & ~15));
        return reply;
    }

    private void easyConnMedia(Socket socket) throws Exception {
        socket.setSoTimeout(0);
        while (!closed) {
            var request=TailingProtocol.readAuxiliary(socket.getInputStream());
            check();
            if (profile.qianjiang()) qjCommandLog.recordMedia(request.command());
            byte[] response;
            switch (request.command()) {
                case 16 -> {
                    // 仪表下发的 ReqConfigCapture（32 字节 + 可选 HUID）：
                    // 0-1 宽、2-3 高、4-7 wantFps、8-11 wantEncoder、12-15 supportCodec、
                    // 16-17 minQuality、18-19 maxQuality、20-23 bitRate、
                    // 24 capScreenMode、25 touchMode、26 orientation、27 displayId、28 videoType、29 supportExtendProtocol
                    byte[] config=request.payload();
                    ByteBuffer fields=ByteBuffer.wrap(config).order(ByteOrder.LITTLE_ENDIAN);
                    int requestedFps=config.length>=8?fields.getInt(4):0;
                    int requestedEncoder=config.length>=12?fields.getInt(8):0;
                    int requestedCodec=config.length>=16?fields.getInt(12):0;
                    int requestedBitRate=config.length>=24?fields.getInt(20):0;
                    int requestedOrientation=config.length>=27?(config[26]&0xff):0;
                    int requestedMin=config.length>=18?Short.toUnsignedInt(fields.getShort(16)):0;
                    int requestedMax=config.length>=20?Short.toUnsignedInt(fields.getShort(18)):0;
                    int capScreenMode=config.length>=25?(config[24]&0xff):0;
                    int touchMode=config.length>=26?(config[25]&0xff):0;
                    int displayId=config.length>=28?(config[27]&0xff):0;
                    int videoType=config.length>=29?(config[28]&0xff):0;
                    int extendProtocol=config.length>=30?(config[29]&0xff):0;
                    int sourceWidth=config.length>=2?Short.toUnsignedInt(fields.getShort(0)):0;
                    int sourceHeight=config.length>=4?Short.toUnsignedInt(fields.getShort(2)):0;
                    boolean requestedPushMode=requestedFps!=0;
                    response=profile.qianjiang() ? easyConnQianjiangCaptureReply(request.payload())
                        : profile.travel23() ? travel23CaptureReply(request.payload()) : profile.zontes150D()
                        ? zontes150DCaptureReply(request.payload(),signedIdentity)
                        : easyConnCaptureReply(request.payload(),profile.cfmoto800Mtx());
                    if (profile.hondaTft() || profile.transport()==StreamProfile.Transport.NS150LA_TCP || profile.easyConnBle()) {
                        ByteBuffer.wrap(response).order(ByteOrder.LITTLE_ENDIAN).putInt(0,3);
                        if ((!profile.hondaTft() && !profile.easyConnBle()) || response[8]==0) response=Arrays.copyOf(response,8);
                    }
                    ByteBuffer size=ByteBuffer.wrap(response).order(ByteOrder.LITTLE_ENDIAN);
                    int replyEncoder=size.getInt(0);
                    int width=Short.toUnsignedInt(size.getShort(4)), height=Short.toUnsignedInt(size.getShort(6));
                    listener.step("EasyConn 媒体配置", "仪表请求长度 "+config.length+"：请求画布 "+sourceWidth+"×"+sourceHeight
                        +"，应答画布 "+width+"×"+height
                        +"，wantFps="+requestedFps+"（"+(requestedPushMode?"推模式，直接连发":"拉模式，逐帧等 0x72 请求")+"）"
                        +"，wantEncoder="+requestedEncoder+"（"+(requestedEncoder==1?"JPEG":"H.264")+"）"
                        +"，supportCodec="+requestedCodec+(((requestedCodec&2)!=0)?" 支持H.264":"")
                        +"，bitRate="+requestedBitRate+(capScreenMode!=0&&(capScreenMode&8)!=0?"(定码率)":"")
                        +"，quality="+requestedMin+"~"+requestedMax
                        +"，capScreenMode=0x"+Integer.toHexString(capScreenMode)
                        +"，touchMode="+touchMode
                        +"，orientation="+requestedOrientation
                        +"，displayId="+displayId
                        +"，videoType="+videoType
                        +"，extend="+extendProtocol
                        +"，配置应答="+response.length+"字节");
                    synchronized (sessionStateLock) {
                        check();
                        if (mediaWidth!=0) {
                            if (width!=mediaWidth || height!=mediaHeight)
                                throw new IOException("EasyConn 会话内媒体尺寸改变");
                            if (requestedPushMode!=pushMode)
                                throw new IOException("EasyConn TCP 10921 会话内传输模式改变");
                        }
                        // 只在会话仍活动且配置通过一致性检查后提交码率，避免部分应用停止后的请求状态。
                        // 官方 ReqConfigCapture.getBitRate()：直接采用仪表值，0 时回落 3 Mbps。
                        if(profile.qianjiang()) mediaBitrate=QianjiangEncoder.bitrate(requestedBitRate);
                        pushMode=requestedPushMode;
                        mediaHeight=height;
                        mediaWidth=width;
                        if (profile.qianjiang() && videoPumpGate.onMediaConfigured(pushMode)) {
                            Socket videoSocket=video;
                            threads.execute(()->easyConnVideoPump(videoSocket));
                        }
                    }
                    listener.log("EasyConn 媒体协商："+width+"×"+height+" encoder="+replyEncoder+" (resp="+response.length+"B)");
                }
                case 48 -> response=new byte[]{3,0,0,0,1,0,0,0};
                case 64 -> {
                    response=new byte[0];
                    if (!loggedMediaHeartbeat) {
                        loggedMediaHeartbeat = true;
                        listener.log("EasyConn 10921 收到首条媒体心跳 0x40");
                    }
                }
                case 96 -> {
                    if (profile.qianjiang()) {
                        JSONObject extensionJson=new JSONObject(new String(request.payload(),StandardCharsets.UTF_8));
                        response=easyConnCaptureExtendReply(extensionJson.optInt("supportFunction"),extensionJson.optJSONObject("viewAreaConfig")!=null);
                        listener.step("EasyConn 扩展媒体配置",
                            "supportFunction=0x"+Integer.toHexString(extensionJson.optInt("supportFunction"))
                                +"，包含viewAreaConfig="+(extensionJson.optJSONObject("viewAreaConfig")!=null)
                                +"；应答="+new String(response,StandardCharsets.UTF_8));
                    } else {
                        response="{\"state\":0}".getBytes(StandardCharsets.UTF_8);
                    }
                }
                case 112 -> {
                    if (mediaWidth==0) throw new IOException("EasyConn 媒体未配置");
                    listener.step("EasyConn 开始推流", "仪表请求 0x70，画布 "+mediaWidth+"×"+mediaHeight+"，"+(pushMode?"推模式":"拉模式"));
                    response=new byte[0];
                    // 钱江：开始推流时再同步一次前台状态，与官方 App 在投屏界面 onResume 的行为一致。
                    if (profile.qianjiang()) threads.execute(this::easyConnSendAppStatus);
                }
                default -> {
                    listener.warn("EasyConn 媒体通道未处理命令", "0x" + Integer.toHexString(request.command()) + " 长度 " + request.payload().length);
                    continue;
                }
            }
            int token = profile.travel23() && request.command()==16 ? 0 : request.token();
            socket.getOutputStream().write(TailingProtocol.auxiliary(request.command()+1,token,response));
            if (request.command()==16 && (profile.hondaTft() || profile.easyConnBle())) {
                Socket p2c;
                synchronized (this) {
                    p2c = reverseControl;
                    if (p2c == null) switchFrontPending = true;
                }
                if (p2c != null) {
                    sendControl(p2c,0x201d0,null);
                    listener.log("EasyConn → 已发 0x201d0 SWITCH_FRONT");
                }
            }
            if (request.command()==112) {
                mediaStarted.countDown();
                if (profile.qianjiang()) listener.startupStage("媒体启动已回应，等待首帧");
            }
        }
    }

    static byte[] zontes150DCaptureReply(byte[] payload, byte[] signed) throws IOException {
        if (payload.length <= 32 || signed == null) throw new IOException("升仕 150D 媒体身份回显不匹配");
        byte[] echo;
        try {
            // The field may contain NUL padding after the base64 bytes.
            int end = payload.length;
            while (end > 32 && payload[end - 1] == 0) end--;
            echo = java.util.Base64.getDecoder().decode(Arrays.copyOfRange(payload,32,end));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("升仕 150D 媒体身份回显格式无效",invalid);
        }
        if (!MessageDigest.isEqual(echo,signed)) throw new IOException("升仕 150D 媒体身份回显不匹配");
        byte[] reply = Arrays.copyOf(easyConnCaptureReply(payload),8);
        ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN).putInt(2);
        return reply;
    }

    private void auxiliary(Socket s)throws Exception {
        InputStream in=s.getInputStream();OutputStream out=s.getOutputStream();
        boolean configured=false;s.setSoTimeout(0);
        while(!closed) {
            TailingProtocol.Auxiliary request=TailingProtocol.readAuxiliary(in);
            int command=request.command(),token=request.token();byte[] payload=request.payload();
            switch(command) {
                case 16:
                    if(payload.length<32)throw new IOException("台铃媒体配置过短");
                    int dimensions=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt();
                    if(!profile.acceptsMediaSize(dimensions&65535,dimensions>>>16))throw new IOException("仪表媒体参数与配置不符："+(dimensions&65535)+"×"+(dimensions>>>16));
                    if(!identified.await(5,TimeUnit.SECONDS))throw new IOException("媒体配置早于有效仪表身份");
                    byte[] echoed=Base64.decode(Arrays.copyOfRange(payload,32,payload.length),Base64.DEFAULT);
                    if(!Arrays.equals(echoed,signedIdentity))throw new IOException("台铃媒体身份回显不匹配");
                    Cipher rsa=Cipher.getInstance("RSA/ECB/PKCS1Padding");rsa.init(Cipher.DECRYPT_MODE,keys.getPublic());
                    if(!instrumentIdentity.equals(new String(rsa.doFinal(echoed),StandardCharsets.UTF_8)))throw new IOException("台铃媒体身份校验失败");
                    int width=profile.adaptiveZeeho()?(dimensions&65535)&~1:profile.width();
                    int height=profile.adaptiveZeeho()?(dimensions>>>16)&~1:profile.height();
                    if(mediaStarted.getCount()==0 && (width!=mediaWidth || height!=mediaHeight))
                        throw new IOException(brand()+"仪表在启动后更改媒体尺寸");
                    mediaWidth=width;mediaHeight=height;
                    byte[] response=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(zeeho()?2:1).putShort((short)width).putShort((short)height).array();
                    out.write(TailingProtocol.auxiliary(17,token,response));out.flush();configured=true;
                    listener.log("台铃媒体配置已回应："+payload.length+"字节，身份回显核对通过");break;
                case 112:
                    if(!configured)throw new IOException("仪表在媒体配置前请求启动");
                    out.write(TailingProtocol.auxiliary(113,token,null));out.flush();mediaStarted.countDown();
                    listener.log("台铃媒体启动请求0x70已回应0x71");break;
                case 64:
                    out.write(TailingProtocol.auxiliary(65,token,null));out.flush();break;
                case 48:
                    out.write(TailingProtocol.auxiliary(49,token,ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(5002).putInt(1).array()));out.flush();break;
                case 96:
                    // Only the captured single-frame pull mode is implemented; no movie credits.
                    out.write(TailingProtocol.auxiliary(97,token,"{\"supportFunction\":0}".getBytes(StandardCharsets.UTF_8)));out.flush();break;
                case 32:break; // Do not execute screen touch commands.
                default:
                    out.write(TailingProtocol.auxiliary(32514,token,null));out.flush();
                    listener.log("台铃配套通道暂不支持0x"+Integer.toHexString(command));break;
            }
        }
    }
    void send(byte[] jpeg)throws IOException {
        check();Socket s=video;if(s==null)throw new IOException(brand()+"视频通道未连接");
        s.setSoTimeout(5000);
        TailingProtocol.Auxiliary request=TailingProtocol.readAuxiliary(s.getInputStream());
        if(request.command()!=114||request.payload().length!=0)throw new IOException("台铃逐帧请求格式不匹配");
        TailingProtocol.writeJpeg(s.getOutputStream(),jpeg);
    }
    void sendAvc(byte[] annexB,boolean keyFrame)throws IOException { sendAvc(annexB,keyFrame,0L); }
    /** sourceNs: CarLife arrival of the picture (elapsedRealtimeNanos, 0 = unknown); diagnostics only. */
    void sendAvc(byte[] annexB,boolean keyFrame,long sourceNs)throws IOException {
        check();
        Socket s=video;
        if(s==null)throw new IOException(brand()+"视频通道未连接");
        if (profile.easyConn()) {
            if (annexB.length < 5 || annexB.length > 8*1024*1024 || Avc.startLength(annexB,0)==0)
                throw new IOException("H.264 帧格式无效");
            if (Avc.startLength(annexB,0)==3) annexB=Avc.join(new byte[1],annexB);
            if (profile.qianjiang()) {
                if (!pushMode) {
                    // 钱江拉帧模式：只允许 IDR 建立解码起点；待发 IDR 不能被后续增量帧覆盖。
                    long sampledAt=android.os.SystemClock.elapsedRealtime();
                    long pull=lastPullAt, sent=lastFrameSentAt;
                    EasyConnFrameMailbox.Overflow event=frameMailbox.offer(annexB,keyFrame,sourceNs);
                    if (event!=null) {
                        listener.warn("EasyConn 队列溢出快照", "第"+event.sequence+"次，nano="+event.atNs+
                            "，清理前达到"+event.depth+"帧/"+event.bytes+"字节，最老帧"+event.oldestAgeNs/1_000_000+
                            "ms，原待IDR="+event.waitingForKeyFrame+"，入队前采样elapsed="+sampledAt+
                            "ms，距拉帧="+age(sampledAt,pull)+"，距发送完成="+age(sampledAt,sent)+
                            "，模式="+outputMode+"；已清空并等待IDR");
                    }
                    return;
                }
                // 钱江推帧模式（wantFps != 0）：不等请求，直接连续发送。
                try {
                    var out=s.getOutputStream();
                    out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(annexB.length).array());
                    out.write(annexB);
                    out.flush();
                    avcLogs++;
                    lastFrameSentAt=android.os.SystemClock.elapsedRealtime();
                    if (avcLogs == 1) listener.firstFrameSent();
                    if (avcLogs<=3 || avcLogs%200==0)
                        listener.step("EasyConn 画面帧", "推模式第"+avcLogs+"帧，"+annexB.length+" 字节");
                    return;
                } catch(IOException e) {
                    throw new IOException("EasyConn TCP 10920 推送失败；已完成帧数="+avcLogs+"；"+exceptionChain(e),e);
                }
            }
            s.setSoTimeout(easyConnSyncPullTimeoutMs());
            var request=TailingProtocol.readAuxiliary(s.getInputStream());
            if (request.command()!=114 || request.payload().length!=0)
                throw new IOException("EasyConn 拉帧格式无效");
            var out=s.getOutputStream();
            if (profile.zontes150D() && easyConnFramesSent == 0) out.write(new byte[8]);
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(annexB.length).array());
            out.write(annexB);
            out.flush();
            easyConnFramesSent++;
            if (easyConnFramesSent == 1) {
                StringBuilder head = new StringBuilder();
                int n = Math.min(12, annexB.length);
                for (int i = 0; i < n; i++) {
                    if (i > 0) head.append(' ');
                    head.append(String.format(Locale.ROOT, "%02x", annexB[i] & 0xff));
                }
                listener.log("EasyConn 第 1 帧 H.264 已发送（" + annexB.length + " 字节，头=[" + head + "]）");
            } else if (easyConnFramesSent <= 3 || easyConnFramesSent % 60 == 0) {
                listener.log("EasyConn 第 " + easyConnFramesSent + " 帧 H.264 已发送（" + annexB.length + " 字节）");
            }
            if (easyConnFramesSent == 1 && profile.easyConnBle()) {
                Socket p2c = reverseControl;
                if (p2c != null) {
                    try {
                        sendControl(p2c, 0x201d0, null);
                        listener.log("EasyConn → 首帧后已发 0x201d0 SWITCH_FRONT");
                    } catch (IOException ignored) { }
                }
            }
            return;
        }
        s.setSoTimeout(5000);
        if(!TailingProtocol.feedback(TailingProtocol.exact(s.getInputStream(),8)))
            throw new IOException("极核逐帧请求格式不匹配");
        OutputStream out=s.getOutputStream();
        if(!videoPrefixSent){out.write(new byte[8]);videoPrefixSent=true;}
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(annexB.length).array());
        out.write(annexB);
        out.flush();
    }
    void cancelVideoRead() {
        Socket socket=video;
        // Wake a blocked frame request and abort the startup wait so ports are released promptly.
        synchronized (sessionStateLock) {
            videoCancelled=true;
            cancelled=true;
        }
        if (profile.qianjiang()) for (Closeable resource : resources) {
            if (resource instanceof Socket probe && probe.getPort()==10930) try { probe.close(); } catch(IOException ignored) {}
        }
        if(socket!=null)try{socket.shutdownInput();}
        catch(IOException ignored){}
    }
    void finishMedia() {
        Socket control=reverseControl;
        if(!profile.easyConn() && !closed && control!=null)try{sendControl(control,0x20590,"{\"control\":0}");}
        catch(IOException ignored){}
    }
    /** Failure from an EasyConn reader takes precedence over the closed state. */
    static IOException sessionProblem(IOException failure,boolean closed,String brand) {
        if(failure!=null) return failure;
        return closed?new IOException(brand+"会话已停止"):null;
    }
    private void check()throws IOException {
        IOException currentFailure=failure;
        if(currentFailure!=null)throw currentFailure;
        if(cancelled)throw new IOException(brand()+"会话已取消");
        IOException problem=sessionProblem(null,closed,brand());
        if(problem!=null)throw problem;
    }
    static boolean shouldCheckEncoderHealth(boolean qianjiang,boolean hasConnection) {
        return qianjiang && hasConnection;
    }
    /** Called by the QJ450 encoder loop even before the first frame is available. */
    void checkHealth()throws IOException {check();}
    private void fail(Exception e) {
        synchronized (sessionStateLock) {
            if (cancelled || closed || failure != null) return;
            failure = e instanceof IOException ? (IOException)e : new IOException(e);
        }
        close();
    }
    @Override public void close(){
        synchronized (sessionStateLock) {
            cancelled=true;
            closed=true;
        }
        OtaFtpServer ftp;
        synchronized (this) {
            ftp=otaFtp;
            otaFtp=null;
        }
        String summary=profile.qianjiang()?qjCommandLog.closeSummary():null;
        if(summary!=null)listener.log(summary);
        if(ftp!=null)try{ftp.close();}catch(Exception ignored){}
        for(Closeable c:resources)try{c.close();}catch(IOException ignored){}
        threads.shutdownNow();
    }
}
