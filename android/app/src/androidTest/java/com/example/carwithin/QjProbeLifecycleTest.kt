package com.example.carwithin

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class QjProbeLifecycleTest {
    private val local = InetAddress.getByName("127.0.0.1") as Inet4Address

    @Test fun cancellingDuringWakeReadEndsStartupAndReleasesProbeSocket() {
        val connection = connection()
        val executor = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(10930, 1, local).use { wake ->
                wake.soTimeout = 4000
                val running = executor.submit { runCatching { connection.start() } }
                wake.accept().use { peer ->
                    peer.soTimeout = 2000
                    assertEquals(0x70000010, TailingProtocol.read(peer.getInputStream()).command())
                    connection.cancelVideoRead()
                    running.get(2, TimeUnit.SECONDS)
                    assertEquals("cancelled wake socket remained open", -1, peer.getInputStream().read())
                }
            }
        } finally { connection.close(); executor.shutdownNow(); assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS)) }
    }

    @Test fun explicitWakeRefusalKeepsListenersWithoutSupplementalWake() {
        val connection = connection()
        val executor = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(10930, 1, local).use { wake ->
                wake.soTimeout = 4000
                val running = executor.submit { runCatching { connection.start() } }
                wake.accept().use { peer ->
                    TailingProtocol.read(peer.getInputStream())
                    peer.getOutputStream().write(TailingProtocol.message(0x70000011, "{\"status\":false}"))
                }
                wake.soTimeout = 2600
                try { wake.accept().use { fail("explicit refusal scheduled another wake") } }
                catch (_: SocketTimeoutException) { }
                Socket(local, 10922).use { control ->
                    control.soTimeout = 2000
                    control.getOutputStream().write(TailingProtocol.message(0x10010, "{\"HUID\":\"local-test\"}"))
                    assertEquals(0x10011, TailingProtocol.read(control.getInputStream(), true).command())
                    connection.cancelVideoRead()
                    running.get(2, TimeUnit.SECONDS)
                }
            }
        } finally { connection.close(); executor.shutdownNow(); assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS)) }
    }

    private fun connection() = TailingConnection(InstrumentationRegistry.getInstrumentation().targetContext,
        P2pController.Route(null, "lo", local, local, null), InstrumentModel.QJ_SAISAI450_5.profile,
        object : MirrorSession.Listener {
            override fun log(message: String) = Unit
            override fun stats(message: String) = Unit
            override fun finished() = Unit
        })

    @Test fun passiveCallbackStopsSupplementalWake() {
        val refused = CountDownLatch(4)
        val connection = TailingConnection(InstrumentationRegistry.getInstrumentation().targetContext,
            P2pController.Route(null, "lo", local, local, null), InstrumentModel.QJ_SAISAI450_5.profile,
            object : MirrorSession.Listener {
                override fun log(message: String) {
                    if (message.contains("探测 10930") && message.contains("连接失败")) refused.countDown()
                }
                override fun stats(message: String) = Unit
                override fun finished() = Unit
            })
        val executor = Executors.newSingleThreadExecutor()
        try {
            val running = executor.submit { runCatching { connection.start() } }
            assertTrue(refused.await(6, TimeUnit.SECONDS))
            Socket(local, 10922).use { control ->
                control.soTimeout = 2000
                control.getOutputStream().write(TailingProtocol.message(0x10010, "{\"HUID\":\"local-test\"}"))
                assertEquals(0x10011, TailingProtocol.read(control.getInputStream(), true).command())
                ServerSocket(10930, 1, local).use { wake ->
                    wake.soTimeout = 2600
                    try { wake.accept().use { fail("unexpected wake after valid callback") } }
                    catch (_: SocketTimeoutException) { }
                }
                connection.cancelVideoRead()
                running.get(2, TimeUnit.SECONDS)
            }
        } finally {
            connection.close()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
        }
    }

    @Test fun completeWakeResponseHasOneReadBudget() {
        val executor = Executors.newSingleThreadExecutor()
        ServerSocket(0, 1, local).use { server ->
            val writer = executor.submit {
                server.accept().use { peer ->
                    runCatching {
                        repeat(20) {
                            peer.getOutputStream().write(byteArrayOf(0))
                            Thread.sleep(80)
                        }
                    }
                }
            }
            try {
                Socket(local, server.localPort).use { client ->
                    val began = System.nanoTime()
                    val input = TailingConnection.ProbeInput(client, began + 300_000_000)
                    try { TailingProtocol.exact(input, 16); fail("drip-fed header escaped deadline") }
                    catch (_: SocketTimeoutException) { }
                    assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) < 1200)
                }
                writer.get(3, TimeUnit.SECONDS)
            } finally {
                executor.shutdownNow()
                assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
            }
        }
    }
}
