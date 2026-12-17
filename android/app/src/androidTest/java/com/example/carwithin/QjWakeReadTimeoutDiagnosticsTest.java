package com.example.carwithin;

import androidx.test.platform.app.InstrumentationRegistry;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class QjWakeReadTimeoutDiagnosticsTest {
    @Test public void fourWakeReadTimeoutsDoNotTriggerRouteInspection() throws Exception {
        Inet4Address ip = (Inet4Address)InetAddress.getByName("127.0.0.1");
        AtomicInteger inspections = new AtomicInteger();
        CountDownLatch completed = new CountDownLatch(1);
        TailingConnection connection = new TailingConnection(InstrumentationRegistry.getInstrumentation().getTargetContext(),
            new P2pController.Route(null, "lo", ip, ip, null), StreamProfile.easyConnQianjiang(800,400,30,3500000),
            new MirrorSession.Listener() {
                public void log(String text) { if (text.contains("首轮探测结束")) completed.countDown(); }
                public void stats(String text) {}
                public void finished() {}
                @Override public void probeConnectTimeouts(java.util.function.BooleanSupplier active) { inspections.incrementAndGet(); }
            });
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (ServerSocket server = new ServerSocket(10930, 1, ip)) {
            server.setSoTimeout(4000);
            Future<?> run = worker.submit(() -> { try { connection.start(); } catch (Exception expected) {} });
            for (int i = 0; i < 4; i++) {
                try (Socket peer = server.accept()) {
                    peer.setSoTimeout(2000);
                    assertEquals(0x70000010, TailingProtocol.read(peer.getInputStream()).command());
                    assertEquals(-1, peer.getInputStream().read());
                }
            }
            assertTrue(completed.await(2, TimeUnit.SECONDS));
            assertEquals(0, inspections.get());
            connection.cancelVideoRead();
            run.get(3, TimeUnit.SECONDS);
        } finally { connection.close(); worker.shutdownNow(); assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS)); }
    }
}
