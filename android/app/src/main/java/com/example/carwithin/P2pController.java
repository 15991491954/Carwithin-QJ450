package com.example.carwithin;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.*;
import android.net.wifi.WpsInfo;
import android.net.wifi.p2p.*;
import android.os.*;
import java.net.*;
import java.util.*;

/** All manager callbacks and state live on the main thread. Never expose a route before owner validation. */
@SuppressLint("MissingPermission")
public final class P2pController {
    public record Route(Target target, String iface, Inet4Address local, Inet4Address remote, Network network) {}
    public interface Listener {
        void log(String message);
        void peers(List<WifiP2pDevice> peers);
        void route(Route route);
        void connectionStatus(String message, boolean connecting);
        default void connectionFailed() {}
        default boolean protectOtherGroups() { return false; }
        default boolean advanceOnPeerEvent() { return false; }
    }
    private final Context context;
    private final Listener listener;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final WifiP2pManager manager;
    private WifiP2pManager.Channel channel;
    private Target target;
    private Route route;
    private long routeEstablishedAt, routeVerifiedAt;
    private int generation, verification;
    private boolean closed, connecting, awaitingGroup;
    private boolean requestedConnection;
    private long searchDeadline;
    /** A cancelled request may already have formed a group before its callback arrives. */
    private Target releaseTarget;
    private final BroadcastReceiver receiver=new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a=i.getAction();
            if(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION.equals(a)) {
                boolean enabled=i.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE,-1)==WifiP2pManager.WIFI_P2P_STATE_ENABLED;
                listener.log(enabled?"P2P 可用":"P2P 未启用，请检查 Wi-Fi 和系统定位开关");
                if(!enabled)fail("请开启 Wi-Fi 后重试");
            } else if(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION.equals(a))refreshPeers();
            else if(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(a)) {
                NetworkInfo info=i.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO);
                if(info!=null) listener.log("P2P 连接广播：state="+info.getState()+", detailedState="+info.getDetailedState()+", connected="+info.isConnected());
                if(info!=null && !info.isConnected()) {
                    if(route!=null)fail("P2P 链路已断开（系统状态："+info.getDetailedState()+"）");
                }
                else verify(generation);
            }
        }
    };
    public P2pController(Context context,Listener listener) {
        this.context=context;this.listener=listener;
        manager=(WifiP2pManager)context.getSystemService(Context.WIFI_P2P_SERVICE);
        if(manager!=null)channel=manager.initialize(context,Looper.getMainLooper(),()->{
            channel=null;fail("P2P 系统通道已关闭，请重新打开 App");
        });
        IntentFilter f=new IntentFilter();
        f.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
        f.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);
        f.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
        if(Build.VERSION.SDK_INT>=33)context.registerReceiver(receiver,f,Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(receiver,f);
    }
    boolean ready() {
        if(closed||manager==null||channel==null){listener.log("此设备的 P2P 服务不可用");return false;}
        String permission=Build.VERSION.SDK_INT>=33?Manifest.permission.NEARBY_WIFI_DEVICES:Manifest.permission.ACCESS_FINE_LOCATION;
        if(context.checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED){listener.log("请先授予附近 Wi-Fi / 定位权限");return false;}
        return true;
    }
    public void scan() {
        if(connecting || !ready())return;
        if(route==null)listener.connectionStatus("正在扫描 P2P 设备…",false);
        manager.discoverPeers(channel,new WifiP2pManager.ActionListener() {
            @Override public void onSuccess(){refreshPeers();}
            @Override public void onFailure(int reason){
                String message="P2P 扫描失败（"+reason+"），请检查 Wi-Fi 和定位开关";
                listener.log(message);
                if(!connecting && route==null)listener.connectionStatus(message,false);
            }
        });
    }

    private void refreshPeers() {
        int gen=generation;
        if(ready())manager.requestPeers(channel,list->{
            if(!current(gen))return;
            listener.peers(new ArrayList<>(list.getDeviceList()));
            if(listener.advanceOnPeerEvent() && connecting && searchDeadline>0 &&
                    SystemClock.elapsedRealtime()<searchDeadline) {
                for(WifiP2pDevice peer:list.getDeviceList()) {
                    if(target!=null && target.matches(peer.deviceName,peer.deviceAddress)) {
                        listener.log("P2P 发现事件已找到目标，立即发起连接");
                        startConnect(gen,peer.deviceAddress);
                        return;
                    }
                }
            }
            if(!connecting && route==null)listener.connectionStatus(
                    list.getDeviceList().isEmpty()?"正在查找设备，请确认仪表已开启投屏":"请选择要连接的仪表",false);
        });
    }

    public void connect(Target wanted, boolean automatic) {
        if(!ready() || connecting)return;
        if(route!=null && route.target().equals(wanted))return;
        int gen=++generation;
        requestedConnection=false;
        searchDeadline=0;
        target=wanted;
        invalidate();
        connecting=true;
        awaitingGroup=false;
        updateStatus(automatic?"正在尝试重连上次的仪表…":"正在查找所选仪表…");
        manager.requestGroupInfo(channel,group->{
            if(!current(gen))return;
            if(group==null) {
                findTarget(gen, SystemClock.elapsedRealtime()+10000, true);
            } else if(matchesGroup(group)) {
                awaitingGroup=true;
                verify(gen);
            } else if(listener.protectOtherGroups()) {
                fail("已有其他 P2P 连接，请先在系统中断开后再连接仪表");
            } else if(automatic) {
                fail("已有其他 P2P 连接，请手动扫描并选择仪表");
            } else {
                manager.removeGroup(channel,action("清理旧组",()->findTarget(
                        gen, SystemClock.elapsedRealtime()+10000, true),gen));
            }
        });
        main.postDelayed(()->{
            if(!current(gen) || !connecting)return;
            boolean cancel=requestedConnection || !listener.protectOtherGroups();
            fail("P2P 连接超时，请检查仪表投屏模式后重试");
            if(cancel && ready())manager.cancelConnect(channel,null);
        },30000);
    }

    private void findTarget(int gen, long deadline, boolean startDiscovery) {
        if(!current(gen)||!connecting||requestedConnection||awaitingGroup)return;
        searchDeadline=deadline;
        manager.requestPeers(channel,list->{
            if(!current(gen)||!connecting||requestedConnection||awaitingGroup)return;
            for(WifiP2pDevice peer:list.getDeviceList()) {
                if(target.matches(peer.deviceName,peer.deviceAddress)) {
                    startConnect(gen,peer.deviceAddress);
                    return;
                }
            }
            if(SystemClock.elapsedRealtime()>=deadline) {
                fail("未找到所选仪表，请开启仪表投屏后重试");
                return;
            }
            if(startDiscovery)manager.discoverPeers(channel,new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() {}
                @Override public void onFailure(int reason) {
                    if(!current(gen)||!connecting)return;
                    if(requestedConnection||awaitingGroup||route!=null) {
                        listener.log("忽略连接请求发起后的 P2P 扫描失败（"+reason+"）");
                        return;
                    }
                    fail("扫描仪表失败（"+reason+"），请检查 Wi-Fi 和仪表状态");
                }
            });
            main.postDelayed(()->findTarget(gen,deadline,false),800);
        });
    }

    private void startConnect(int gen, String address) {
        if(!current(gen)||!connecting||requestedConnection||awaitingGroup)return;
        searchDeadline=0;
        WifiP2pConfig config=new WifiP2pConfig();
        config.deviceAddress=address;
        config.wps.setup=WpsInfo.PBC;
        config.groupOwnerIntent=0;
        updateStatus("正在连接 "+target.name()+"，请留意系统提示");
        requestedConnection=true;
        manager.connect(channel,config,action("连接请求",()->{
            awaitingGroup=true;
            verify(gen);
        },gen));
    }

    private boolean matchesGroup(WifiP2pGroup group) {
        WifiP2pDevice owner=group.getOwner();
        return !group.isGroupOwner() && owner!=null &&
                target.matchesOwner(owner.deviceName,group.getNetworkName(),owner.deviceAddress);
    }

    private void updateStatus(String message) {
        listener.connectionStatus(message,connecting);
        listener.log(message);
    }

    private void fail(String message) {
        boolean failedSearch = connecting;
        if(requestedConnection)releaseTarget=target;
        requestedConnection=false;
        searchDeadline=0;
        generation++;
        target=null;
        connecting=false;
        awaitingGroup=false;
        invalidate();
        updateStatus(message);
        if(failedSearch)listener.connectionFailed();
    }

    private boolean current(int gen){return !closed&&generation==gen;}

    public String cachedRouteDiagnostics(Route expected) {
        long now = SystemClock.elapsedRealtime();
        return "缓存route相同=" + (route == expected) + "，建立距今=" + routeAge(now, routeEstablishedAt) +
            "，上次核对距今=" + routeAge(now, routeVerifiedAt);
    }

    private static String routeAge(long now, long at) { return at > 0 ? Math.max(0, now - at) + "ms" : "未知"; }

    /** Main-thread diagnostic only. It must never invoke verify/fail or change the group. */
    public void inspectRoute(Route expected, java.util.function.BooleanSupplier active, java.util.function.Consumer<String> result) {
        if (closed || route != expected || !active.getAsBoolean()) return;
        new RouteInspection(expected, active, result).start();
    }

    private final class RouteInspection {
        final Route expected;
        final int gen = generation;
        final long began = SystemClock.elapsedRealtime();
        final java.util.function.BooleanSupplier active;
        final java.util.function.Consumer<String> result;
        final Runnable timeout = () -> finish(true);
        WifiP2pInfo info;
        WifiP2pGroup group;
        boolean infoReturned, groupReturned, done;
        long infoAt, groupAt;
        String errors = "";

        RouteInspection(Route expected, java.util.function.BooleanSupplier active, java.util.function.Consumer<String> result) {
            this.expected = expected; this.active = active; this.result = result;
        }
        void start() {
            main.postDelayed(timeout, 1500);
            if (manager == null || channel == null) { errors = "系统通道不可用"; finish(true); return; }
            try {
                manager.requestConnectionInfo(channel, value -> {
                    if (done) return;
                    info = value; infoReturned = true; infoAt = SystemClock.elapsedRealtime();
                    if (groupReturned) finish(false);
                });
            } catch (RuntimeException error) { errors += " info查询=" + error; }
            try {
                manager.requestGroupInfo(channel, value -> {
                    if (done) return;
                    group = value; groupReturned = true; groupAt = SystemClock.elapsedRealtime();
                    if (infoReturned) finish(false);
                });
            } catch (RuntimeException error) { errors += " group查询=" + error; }
        }
        void finish(boolean timedOut) {
            if (done) return;
            done = true;
            main.removeCallbacks(timeout);
            if (!current(gen) || route != expected || !active.getAsBoolean()) return;
            String iface = "未知", address = "未知";
            try {
                NetworkInterface networkInterface = NetworkInterface.getByName(expected.iface());
                iface = Boolean.toString(networkInterface != null);
                address = Boolean.toString(networkInterface != null && Collections.list(networkInterface.getInetAddresses()).contains(expected.local()));
            } catch (Exception error) { errors += " 接口查询=" + error; }
            WifiP2pDevice owner = group == null ? null : group.getOwner();
            Boolean targetMatches = groupReturned && group != null && expected.target() != null && owner != null
                ? expected.target().matchesOwner(owner.deviceName, group.getNetworkName(), owner.deviceAddress) : null;
            long now = SystemClock.elapsedRealtime();
            result.accept("P2P只读快照，查询elapsed=" + began + ".." + now + "ms，耗时=" + (now-began) +
                "ms，等待到期=" + timedOut + "，info回调elapsed=" + (infoReturned ? infoAt : "未返回") +
                "，group回调elapsed=" + (groupReturned ? groupAt : "未返回") +
                "，groupFormed=" + (info == null ? "未知" : info.groupFormed) +
                "，本机组主=" + (info == null ? "未知" : info.isGroupOwner) +
                "，owner地址匹配=" + (info == null ? "未知" : expected.remote().equals(info.groupOwnerAddress)) +
                "，group存在=" + (groupReturned ? group != null : "未知") +
                "，目标匹配=" + (targetMatches == null ? "未知" : targetMatches) +
                "，组接口=" + (group == null ? "未知" : group.getInterface()) +
                "，缓存接口=" + expected.iface() + "，接口存在=" + iface + "，本地IP存在=" + address +
                "，Network=" + (expected.network() == null ? "无（允许本地地址绑定）" : "有") +
                "，" + cachedRouteDiagnostics(expected) + (errors.isEmpty() ? "" : "，查询异常=" + errors));
        }
    }
    private void verify(int gen) {
        if(!awaitingGroup || target==null || !ready())return;
        int check=++verification;
        manager.requestConnectionInfo(channel,info->{
            if(!current(gen)||verification!=check)return;
            if(!info.groupFormed) {
                if(route!=null)fail("P2P 链路已断开");
                else retryVerification(gen,check);
                return;
            }
            manager.requestGroupInfo(channel,group->{
                if(!current(gen)||verification!=check)return;
                if(group==null) {
                    retryVerification(gen,check);
                    return;
                }
                if(info.isGroupOwner||!matchesGroup(group)) {
                    fail("P2P 组主身份与所选仪表不符，连接未通过核对");
                    return;
                }
                try {
                    if(!(info.groupOwnerAddress instanceof Inet4Address))throw new IllegalStateException("未获得仪表 IPv4");
                    String iface=group.getInterface();NetworkInterface ni=NetworkInterface.getByName(iface);
                    if(ni==null)throw new IllegalStateException("P2P 接口尚未就绪");
                    Inet4Address local=null;
                    for(InetAddress ip:Collections.list(ni.getInetAddresses()))if(ip instanceof Inet4Address&&!ip.isLoopbackAddress())local=(Inet4Address)ip;
                    if(local==null) {retryVerification(gen,check);return;}
                    ConnectivityManager cm=(ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
                    Network network=null;
                    for(Network n:cm.getAllNetworks()) {
                        LinkProperties lp=cm.getLinkProperties(n);
                        if(lp!=null && iface.equals(lp.getInterfaceName()))network=n;
                    }
                    Route next=new Route(target,iface,local,(Inet4Address)info.groupOwnerAddress,network);
                    connecting=false;
                    routeVerifiedAt=SystemClock.elapsedRealtime();
                    if(route!=null && route.equals(next))return;
                    if(route!=null)invalidate();route=next;
                    routeEstablishedAt=routeVerifiedAt=SystemClock.elapsedRealtime();
                    String band=Build.VERSION.SDK_INT>=29?"，P2P 频率 "+group.getFrequency()+" MHz":"";
                    listener.log("身份已核对："+target.mac()+"，"+iface+" "+local.getHostAddress()+" → "+next.remote().getHostAddress()+band);
                    listener.route(next);
                } catch(Exception e){
                    if(connecting)retryVerification(gen,check);
                    else fail("P2P 路由不可用："+e.getMessage());
                }
            });
        });
    }
    private void retryVerification(int gen, int check) {
        if(connecting)main.postDelayed(()->{if(current(gen)&&verification==check)verify(gen);},500);
    }
    private WifiP2pManager.ActionListener action(String name,Runnable success,int gen) {
        return new WifiP2pManager.ActionListener() {
            @Override public void onSuccess(){if(current(gen))success.run();}
            @Override public void onFailure(int reason){if(current(gen))fail(name+"失败（"+reason+"），请检查 Wi-Fi 和仪表状态");}
        };
    }
    private void invalidate(){verification++;route=null;routeEstablishedAt=routeVerifiedAt=0;listener.route(null);}
    void cancelSearch() {
        if(!connecting)return;
        boolean cancel=requestedConnection;
        connecting=false;
        fail("已取消 P2P 重连");
        if(cancel && ready())manager.cancelConnect(channel,null);
    }
    static boolean canReleaseGroup(Target requested, boolean phoneOwnsGroup, String name, String network, String address) {
        return requested != null && !phoneOwnsGroup && requested.matchesOwner(name,network,address);
    }
    public void disconnect() {
        boolean protect=listener.protectOtherGroups();
        Target previous=requestedConnection ? target : releaseTarget;
        boolean pending=connecting;
        fail("已断开 P2P");
        int gen=generation;
        if((protect && previous==null) || !ready())return;
        if(!protect || pending)manager.cancelConnect(channel,null);
        manager.requestGroupInfo(channel,group->{
            if(!current(gen) || target!=null)return;
            releaseTarget=null;
            if(group==null)return;
            WifiP2pDevice owner=group.getOwner();
            if(!protect || (owner!=null && canReleaseGroup(previous,group.isGroupOwner(),
                    owner.deviceName,group.getNetworkName(),owner.deviceAddress))) {
                manager.removeGroup(channel,null);
            }
        });
    }
    public void close() {
        generation++;closed=true;main.removeCallbacksAndMessages(null);invalidate();context.unregisterReceiver(receiver);
        if(channel!=null) {if(Build.VERSION.SDK_INT>=27)channel.close();channel=null;}
    }
}
