package com.example.carwithin;

import android.os.Handler;
import android.os.Looper;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import static org.junit.Assert.*;

public class QjProbeDiagnosticsLockTest {
    @Test public void realInspectionPredicateDoesNotWaitForConnectionMonitor() throws Exception {
        Inet4Address ip = (Inet4Address) InetAddress.getByName("127.0.0.1");
        AtomicReference<BooleanSupplier> inspection = new AtomicReference<>();
        AtomicReference<Exception> startupFailure = new AtomicReference<>();
        CountDownLatch requested = new CountDownLatch(1);
        TailingConnection connection = new TailingConnection(
            InstrumentationRegistry.getInstrumentation().getTargetContext(),
            new P2pController.Route(null, "lo", ip, ip, null),
            StreamProfile.easyConnQianjiang(800, 400, 30, 3500000),
            new MirrorSession.Listener() {
                public void log(String text) {}
                public void stats(String text) {}
                public void finished() {}
                @Override public void probeConnectTimeouts(BooleanSupplier active) {
                    inspection.set(active);
                    requested.countDown();
                }
            });
        ExecutorService worker = Executors.newSingleThreadExecutor();
        List<Socket> queuedPeers = new ArrayList<>();
        try (ServerSocket wake = new ServerSocket(10930, 1, ip)) {
            // Fill the real listen backlog so subsequent SYNs reach the connect timeout.
            boolean backlogFull = false;
            for (int i = 0; i < 16; i++) {
                Socket peer = new Socket();
                try {
                    peer.connect(new InetSocketAddress(ip, 10930), 200);
                    queuedPeers.add(peer);
                } catch (SocketTimeoutException expected) {
                    peer.close();
                    backlogFull = true;
                    break;
                } catch (Exception error) {
                    peer.close();
                    throw error;
                }
            }
            assertTrue("test wake backlog did not fill", backlogFull);
            Future<?> running = worker.submit(() -> {
                try { connection.start(); } catch (Exception error) { startupFailure.set(error); }
            });
            assertTrue("four connect timeouts did not reach the production inspection callback: " + startupFailure.get(),
                requested.await(6, TimeUnit.SECONDS));
            BooleanSupplier active = inspection.get();
            assertNotNull(active);
            checkOnMainWhileLocked(connection, active, true);
            for (String flag : new String[]{"callbackAccepted", "wakeAccepted", "cancelled", "closed"}) {
                Field field = TailingConnection.class.getDeclaredField(flag);
                field.setAccessible(true);
                field.setBoolean(connection, true);
                checkOnMainWhileLocked(connection, active, false);
                field.setBoolean(connection, false);
            }
            connection.cancelVideoRead();
            running.get(3, TimeUnit.SECONDS);
        } finally {
            connection.close();
            for (Socket peer : queuedPeers) peer.close();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS));
        }
    }

    private static void checkOnMainWhileLocked(TailingConnection connection, BooleanSupplier active, boolean expected)
            throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<Boolean> result = new AtomicReference<>();
        boolean completedWhileLocked;
        synchronized (connection) {
            new Handler(Looper.getMainLooper()).post(() -> {
                entered.countDown();
                try { result.set(active.getAsBoolean()); } finally { completed.countDown(); }
            });
            assertTrue("main-thread predicate did not start", entered.await(2, TimeUnit.SECONDS));
            completedWhileLocked = completed.await(500, TimeUnit.MILLISECONDS);
        }
        assertTrue("predicate did not finish after releasing test monitor", completed.await(2, TimeUnit.SECONDS));
        assertTrue("route diagnostic blocked the main thread on the connection monitor", completedWhileLocked);
        assertEquals(expected, result.get());
    }
}
