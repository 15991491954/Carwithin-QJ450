package android.net.wifi.p2p;

import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import com.example.carwithin.P2pController;
import com.example.carwithin.Target;
import java.lang.reflect.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class P2pDiscoveryTest {
    @Test public void inspectionTimeoutIsUnknownAndLateCallbacksCannotPublishTwice() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.infos = new ArrayList<>(); manager.groups = new ArrayList<>();
        P2pController controller = controller(manager, true);
        set(controller, "main", new Handler(Looper.getMainLooper()));
        P2pController.Route route = cachedRoute(controller);
        List<String> results = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.concurrent.CountDownLatch delivered = new java.util.concurrent.CountDownLatch(1);
        inspect(controller, route, () -> true, text -> { results.add(text); delivered.countDown(); });
        assertTrue(delivered.await(3, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(1, results.size());
        assertTrue(results.get(0).contains("group存在=未知"));
        assertTrue(results.get(0).contains("info回调elapsed=未返回"));
        manager.groups.get(0).onGroupInfoAvailable(null);
        manager.infos.get(0).onConnectionInfoAvailable(new WifiP2pInfo());
        assertEquals(1, results.size());
        assertSame(route, get(controller, "route"));
        assertEquals(0, manager.mutations);
    }

    @Test public void stoppedOutputNewRouteAndNewGenerationDropOldInspection() throws Exception {
        for (int scenario = 0; scenario < 3; scenario++) {
            RecordingManager manager = allocate(RecordingManager.class);
            manager.infos = new ArrayList<>(); manager.groups = new ArrayList<>();
            P2pController controller = controller(manager, true);
            set(controller, "main", new Handler(Looper.getMainLooper()));
            P2pController.Route route = cachedRoute(controller);
            java.util.concurrent.atomic.AtomicBoolean active = new java.util.concurrent.atomic.AtomicBoolean(true);
            List<String> results = new ArrayList<>();
            inspect(controller, route, active::get, results::add);
            if (scenario == 0) active.set(false);
            if (scenario == 1) cachedRoute(controller);
            if (scenario == 2) set(controller, "generation", 1);
            manager.groups.get(0).onGroupInfoAvailable(null);
            manager.infos.get(0).onConnectionInfoAvailable(new WifiP2pInfo());
            assertEquals(0, results.size());
            assertEquals(0, manager.mutations);
        }
    }

    private static P2pController.Route cachedRoute(P2pController controller) throws Exception {
        java.net.Inet4Address ip = (java.net.Inet4Address)java.net.InetAddress.getByName("127.0.0.1");
        P2pController.Route route = new P2pController.Route((Target)get(controller, "target"), "lo", ip, ip, null);
        set(controller, "route", route);
        return route;
    }

    @Test public void routeInspectionIsReadOnlyAndDistinguishesNullGroupFromNoCallback() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.infos = new ArrayList<>();
        manager.groups = new ArrayList<>();
        P2pController controller = controller(manager, true);
        set(controller, "main", new Handler(Looper.getMainLooper()));
        java.net.Inet4Address ip = (java.net.Inet4Address)java.net.InetAddress.getByName("127.0.0.1");
        P2pController.Route route = new P2pController.Route((Target)get(controller, "target"), "lo", ip, ip, null);
        set(controller, "route", route);
        List<String> results = new ArrayList<>();
        inspect(controller, route, () -> true, results::add);
        WifiP2pInfo info = new WifiP2pInfo();
        info.groupFormed = true; info.groupOwnerAddress = ip;
        manager.infos.get(0).onConnectionInfoAvailable(info);
        assertEquals(0, results.size());
        manager.groups.get(0).onGroupInfoAvailable(null);
        assertEquals(1, results.size());
        assertTrue(results.get(0), results.get(0).contains("group存在=false"));
        assertTrue(results.get(0), results.get(0).contains("Network=无（允许本地地址绑定）"));
        assertSame(route, get(controller, "route"));
        assertTrue((Boolean)get(controller, "connecting"));
        assertEquals(0, get(controller, "generation"));
        assertEquals(0, manager.mutations);
    }

    private static void inspect(P2pController controller, P2pController.Route route,
            java.util.function.BooleanSupplier active, java.util.function.Consumer<String> result) throws Exception {
        Method method = Arrays.stream(P2pController.class.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals("inspectRoute")).findFirst().orElse(null);
        assertNotNull("missing read-only route inspection entry point", method);
        method.setAccessible(true);
        method.invoke(controller, route, active, result);
    }

    @Test public void peerEventAdvancesCurrentSearchOnlyOnce() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.queries = new ArrayList<>();
        P2pController controller = controller(manager, true);
        invoke(controller, "findTarget", new Class[]{int.class,long.class,boolean.class}, 0, Long.MAX_VALUE, false);
        invoke(controller, "refreshPeers", new Class[]{});
        manager.queries.get(1).onPeersAvailable(peers());
        assertEquals("peer event still waits for polling", 1, manager.connects);
        // The previous poll returns while the manager's connect callback is still outstanding.
        manager.queries.get(0).onPeersAvailable(peers());
        invoke(controller, "refreshPeers", new Class[]{});
        manager.queries.get(2).onPeersAvailable(peers());
        assertEquals(1, manager.connects);
    }

    @Test public void staleEventAndOtherModelsCannotAdvanceSearch() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.queries = new ArrayList<>();
        P2pController controller = controller(manager, true);
        invoke(controller, "findTarget", new Class[]{int.class,long.class,boolean.class}, 0, Long.MAX_VALUE, false);
        invoke(controller, "refreshPeers", new Class[]{});
        set(controller, "generation", 1);
        manager.queries.get(1).onPeersAvailable(peers());
        assertEquals(0, manager.connects);
        controller = controller(manager, false);
        invoke(controller, "findTarget", new Class[]{int.class,long.class,boolean.class}, 0, Long.MAX_VALUE, false);
        invoke(controller, "refreshPeers", new Class[]{});
        manager.queries.get(3).onPeersAvailable(peers());
        assertEquals(0, manager.connects);
    }

    @Test public void discoveryFailureAfterPeerEventDoesNotFailAcceptedConnection() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.queries = new ArrayList<>();
        manager.discoveries = new ArrayList<>();
        P2pController controller = controller(manager, true);
        Handler handler = new Handler(Looper.getMainLooper());
        set(controller, "main", handler);
        invoke(controller, "findTarget", new Class[]{int.class,long.class,boolean.class},
                0, Long.MAX_VALUE, true);
        invoke(controller, "refreshPeers", new Class[]{});

        try {
            manager.queries.get(0).onPeersAvailable(emptyPeers());
            assertEquals(1, manager.discoveries.size());
            manager.queries.get(1).onPeersAvailable(peers());
            assertEquals(1, manager.connects);

            manager.discoveries.get(0).onFailure(2);

            assertTrue("late scan failure ended the accepted connection", (Boolean)get(controller, "connecting"));
            assertTrue("accepted P2P request was cleared", (Boolean)get(controller, "requestedConnection"));
            assertNotNull("selected instrument was cleared", get(controller, "target"));
        } finally {
            handler.removeCallbacksAndMessages(null);
        }
    }

    @Test public void discoveryFailureBeforeConnectionStillEndsSearch() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.queries = new ArrayList<>();
        manager.discoveries = new ArrayList<>();
        P2pController controller = controller(manager, true);
        Handler handler = new Handler(Looper.getMainLooper());
        set(controller, "main", handler);
        invoke(controller, "findTarget", new Class[]{int.class,long.class,boolean.class},
                0, Long.MAX_VALUE, true);

        try {
            manager.queries.get(0).onPeersAvailable(emptyPeers());
            assertEquals(1, manager.discoveries.size());

            manager.discoveries.get(0).onFailure(2);

            assertFalse("scan failure left the search active", (Boolean)get(controller, "connecting"));
            assertNull("scan failure kept an invalid target", get(controller, "target"));
        } finally {
            handler.removeCallbacksAndMessages(null);
        }
    }

    private P2pController controller(RecordingManager manager, boolean qj) throws Exception {
        P2pController controller = allocate(P2pController.class);
        set(controller, "manager", manager);
        set(controller, "context", allocate(PermittedContext.class));
        set(controller, "channel", allocate(WifiP2pManager.Channel.class));
        set(controller, "target", new Target("qj5inch-test", "02:00:00:00:00:01"));
        set(controller, "connecting", true);
        set(controller, "listener", new P2pController.Listener() {
            public void log(String message) {}
            public void peers(List<WifiP2pDevice> peers) {}
            public void route(P2pController.Route route) {}
            public void connectionStatus(String message, boolean connecting) {}
            public boolean protectOtherGroups() { return qj; }
            public boolean advanceOnPeerEvent() { return qj; }
        });
        return controller;
    }
    private WifiP2pDeviceList peers() throws Exception {
        PeerList list = allocate(PeerList.class);
        WifiP2pDevice peer = allocate(WifiP2pDevice.class);
        peer.deviceName = "qj5inch-test";
        peer.deviceAddress = "02:00:00:00:00:01";
        list.peers = List.of(peer);
        return list;
    }
    private WifiP2pDeviceList emptyPeers() throws Exception {
        PeerList list = allocate(PeerList.class);
        list.peers = List.of();
        return list;
    }
    private static void invoke(Object target, String name, Class[] types, Object... args) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        method.invoke(target, args);
    }
    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target,value);
    }
    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
    private static <T> T allocate(Class<T> type) throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field field = unsafe.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return type.cast(unsafe.getMethod("allocateInstance", Class.class).invoke(field.get(null), type));
    }
    static class PermittedContext extends ContextWrapper {
        PermittedContext() { super(null); }
        @Override public int checkSelfPermission(String permission) { return PackageManager.PERMISSION_GRANTED; }
    }
    static class PeerList extends WifiP2pDeviceList {
        Collection<WifiP2pDevice> peers;
        @Override public Collection<WifiP2pDevice> getDeviceList() { return peers; }
    }
    static class RecordingManager extends WifiP2pManager {
        List<ConnectionInfoListener> infos;
        List<GroupInfoListener> groups;
        int mutations;
        @Override public void requestConnectionInfo(Channel channel, ConnectionInfoListener listener) { infos.add(listener); }
        @Override public void requestGroupInfo(Channel channel, GroupInfoListener listener) { groups.add(listener); }
        @Override public void cancelConnect(Channel channel, ActionListener listener) { mutations++; }
        @Override public void removeGroup(Channel channel, ActionListener listener) { mutations++; }
        List<PeerListListener> queries;
        List<ActionListener> discoveries;
        int connects;
        @Override public void requestPeers(Channel channel, PeerListListener listener) { queries.add(listener); }
        @Override public void discoverPeers(Channel channel, ActionListener listener) { discoveries.add(listener); }
        @Override public void connect(Channel channel, WifiP2pConfig config, ActionListener listener) { connects++; }
    }
}
