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
