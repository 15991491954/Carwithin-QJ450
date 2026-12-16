package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Socket
import java.nio.file.Files

/** 官方日志里仪表只用 USER/PASS/PASV/TYPE I/STOR 上传 OTA 日志。 */
class OtaFtpServerTest {
    @Test fun idleControlTimeoutClosesOnlyThatClientAndKeepsListening() {
        val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val root = Files.createTempDirectory("ota-idle").toFile()
        val server = OtaFtpServer(root, "127.0.0.1", 0, 0, "127.0.0.1", { logs.add(it) }, 150)
        server.start()
        try {
            Socket("127.0.0.1", server.controlPort()).use { first ->
                first.soTimeout = 2000
                val reader = first.getInputStream().bufferedReader()
                assertTrue(reader.readLine().startsWith("220"))
                assertEquals(-1, reader.read())
            }
            Socket("127.0.0.1", server.controlPort()).use { second ->
                second.soTimeout = 2000
                assertTrue(second.getInputStream().bufferedReader().readLine().startsWith("220"))
            }
            assertTrue(logs.toString(), logs.any { it.contains("控制连接空闲到期") })
            assertTrue(logs.toString(), logs.none { it.contains("会话异常") })
        } finally { server.close() }
    }

    @Test fun timeoutDuringPartialControlCommandRemainsAnError() {
        val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val server = OtaFtpServer(Files.createTempDirectory("ota-partial").toFile(),
            "127.0.0.1", 0, 0, "127.0.0.1", { logs.add(it) }, 150)
        server.start()
        try {
            Socket("127.0.0.1", server.controlPort()).use { client ->
                client.soTimeout = 2000
                val reader = client.getInputStream().bufferedReader()
                reader.readLine()
                client.getOutputStream().write("US".toByteArray())
                assertEquals(-1, reader.read())
            }
            assertTrue(logs.toString(), logs.any { it.contains("会话异常") && it.contains("读取控制命令") })
            assertTrue(logs.toString(), logs.none { it.contains("空闲到期") })
        } finally { server.close() }
    }
    @Test
    fun storesFileOverPassiveConnection() {
        val root = Files.createTempDirectory("ota-ftp").toFile()
        val server = OtaFtpServer(root, "127.0.0.1", 0, 0, "127.0.0.1") {}
        server.start()
        try {
            Socket("127.0.0.1", server.controlPort()).use { control ->
                val input = BufferedReader(InputStreamReader(control.getInputStream(), Charsets.ISO_8859_1))
                val output = control.getOutputStream()

                assertEquals("220", input.readLine().take(3))
                fun command(text: String): String {
                    output.write((text + "\r\n").toByteArray(Charsets.ISO_8859_1))
                    output.flush()
                    return input.readLine()
                }

                assertEquals("331", command("USER carbit_ota_user").take(3))
                assertEquals("230", command("PASS carbit_ota_pwd").take(3))
                assertEquals("200", command("TYPE I").take(3))

                val pasv = command("PASV")
                val ports = Regex("\\(([\\d,]+)\\)").find(pasv)!!.groupValues[1].split(",")
                val dataPort = ports[4].toInt() * 256 + ports[5].toInt()

                Socket("127.0.0.1", dataPort).use { data ->
                    output.write("STOR 5502a329.1000.req\r\n".toByteArray(Charsets.ISO_8859_1))
                    output.flush()
                    assertEquals("150", input.readLine().take(3))
                    data.getOutputStream().write("ota-log".toByteArray())
                    data.getOutputStream().flush()
                }

                assertEquals("226", input.readLine().take(3))
                assertEquals("221", command("QUIT").take(3))
            }
            val stored = File(root, "5502a329.1000.req")
            assertTrue(stored.isFile)
            assertEquals("ota-log", stored.readText())
        } finally {
            server.close()
        }
    }

    @Test
    fun stripsDirectoryTraversalFromStoredName() {
        assertEquals("a.bin", OtaFtpServer.safeFileName("../../a.bin"))
        assertEquals("a.bin", OtaFtpServer.safeFileName("dir\\sub\\a.bin"))
        assertEquals("unnamed", OtaFtpServer.safeFileName(".."))
    }
}
