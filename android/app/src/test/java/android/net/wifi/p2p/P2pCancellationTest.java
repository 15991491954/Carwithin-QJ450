package android.net.wifi.p2p;

import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import com.example.carwithin.P2pController;
import com.example.carwithin.Target;
import org.junit.Test;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Exercise production cancellation callbacks without starting the Android Wi-Fi service. */
public class P2pCancellationTest {
    private final Target dashboard = new Target("qj5inch-test", "02:00:00:00:00:01");

    @Test public void retryingTheSameDashboardKeepsTheEarlierRequestOwnership() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.callbacks = new ArrayList<>();
        P2pController controller = controller(manager);
        set(controller, "connecting", false);
        set(controller, "target", null);
        set(controller, "requestedConnection", false);
        set(controller, "releaseTarget", dashboard);
        // Stop at the system query boundary to inspect the new attempt before callbacks arrive.
        manager.queryFailure = new IllegalStateException("controlled query boundary");
        assertThrows(IllegalStateException.class, () -> controller.connect(dashboard, true));
        controller.disconnect();
        assertEquals("retry discarded the prior request ownership", 1, manager.callbacks.size());
        manager.callbacks.get(0).onGroupInfoAvailable(group(dashboard.mac()));
        assertEquals(1, manager.removals);
    }

    @Test public void cancellingSearchThenDisconnectingStillReleasesOurGroup() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.callbacks = new ArrayList<>();
        P2pController controller = controller(manager);
        Method cancel = P2pController.class.getDeclaredMethod("cancelSearch");
        cancel.setAccessible(true);
        cancel.invoke(controller);
        controller.disconnect();
        assertEquals("disconnect lost the cancelled request", 1, manager.callbacks.size());
        manager.callbacks.get(0).onGroupInfoAvailable(group(dashboard.mac()));
        assertEquals(1, manager.removals);
    }

    @Test public void repeatedDisconnectKeepsOwnershipUntilCurrentCallback() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.callbacks = new ArrayList<>();
        P2pController controller = controller(manager);
        controller.disconnect();
        controller.disconnect();
        assertEquals(2, manager.callbacks.size());
        WifiP2pGroup group = group(dashboard.mac());
        manager.callbacks.get(0).onGroupInfoAvailable(group);
        assertEquals("stale callback removed a group", 0, manager.removals);
        manager.callbacks.get(1).onGroupInfoAvailable(group);
        assertEquals(1, manager.removals);
    }

    @Test public void cancelledRequestCannotReleaseAnotherDashboard() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.callbacks = new ArrayList<>();
        P2pController controller = controller(manager);
        controller.disconnect();
        manager.callbacks.get(0).onGroupInfoAvailable(group("02:00:00:00:00:02"));
        assertEquals(0, manager.removals);
    }

    @Test public void reusingAnExistingGroupDoesNotClaimOwnership() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.callbacks = new ArrayList<>();
        P2pController controller = controller(manager);
        set(controller, "requestedConnection", false);
        controller.disconnect();
        assertTrue(manager.callbacks.isEmpty());
    }

    @Test public void newerConnectionInvalidatesAnEarlierDisconnectCallback() throws Exception {
        RecordingManager manager = allocate(RecordingManager.class);
        manager.callbacks = new ArrayList<>();
        P2pController controller = controller(manager);
        controller.disconnect();
        set(controller, "generation", 2);
        set(controller, "target", dashboard);
        manager.callbacks.get(0).onGroupInfoAvailable(group(dashboard.mac()));
        assertEquals(0, manager.removals);
    }

    private P2pController controller(RecordingManager manager) throws Exception {
        P2pController controller = allocate(P2pController.class);
        set(controller, "manager", manager);
        set(controller, "context", allocate(PermittedContext.class));
        set(controller, "channel", allocate(WifiP2pManager.Channel.class));
        set(controller, "target", dashboard);
        set(controller, "requestedConnection", true);
        set(controller, "connecting", true);
        set(controller, "listener", new P2pController.Listener() {
            public void log(String message) {}
            public void peers(List<WifiP2pDevice> peers) {}
            public void route(P2pController.Route route) {}
            public void connectionStatus(String message, boolean connecting) {}
            public boolean protectOtherGroups() { return true; }
        });
        return controller;
    }

    private WifiP2pGroup group(String address) throws Exception {
        FakeGroup group = allocate(FakeGroup.class);
        group.owner = allocate(WifiP2pDevice.class);
        group.owner.deviceName = dashboard.name();
        group.owner.deviceAddress = address;
        return group;
    }

    private static void set(Object value, String name, Object fieldValue) throws Exception {
        Field field = value.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(value, fieldValue);
    }

    // Android's JVM stubs throw from constructors. Supply only the collaborators used by these paths.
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

    static class FakeGroup extends WifiP2pGroup {
        WifiP2pDevice owner;
        @Override public WifiP2pDevice getOwner() { return owner; }
        @Override public boolean isGroupOwner() { return false; }
        @Override public String getNetworkName() { return "qj5inch-test"; }
    }

    static class RecordingManager extends WifiP2pManager {
        List<GroupInfoListener> callbacks;
        int removals;
        RuntimeException queryFailure;
        @Override public void requestGroupInfo(Channel channel, GroupInfoListener listener) {
            if (queryFailure != null) {
                RuntimeException failure = queryFailure;
                queryFailure = null;
                throw failure;
            }
            callbacks.add(listener);
        }
        @Override public void cancelConnect(Channel channel, ActionListener listener) {}
        @Override public void removeGroup(Channel channel, ActionListener listener) { removals++; }
    }
}
