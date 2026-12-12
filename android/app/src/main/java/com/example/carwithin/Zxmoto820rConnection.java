package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// EYLink mirror channel based on App/EylinkOutput.swift.
import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class Zxmoto820rConnection implements AutoCloseable {
    record Geometry(int width, int height, int fps, int bitrate) {}

    private final StreamProfile profile;
    private final Socket socket = new Socket();
    private final CountDownLatch ready = new CountDownLatch(1);
    private volatile Geometry geometry;
    private volatile IOException failure;
    private long nextSizeReport;

    Zxmoto820rConnection(StreamProfile profile) {
        this.profile = profile;
    }

    Geometry start(P2pController.Route route) throws IOException, InterruptedException {
        return start(route, 11111);
    }

    Geometry start(P2pController.Route route, int port) throws IOException, InterruptedException {
        Kove450RRConnection.connect(socket, route, port);
        new Thread(this::readReplies, "ZXMOTO EYLink mirror").start();
        byte[] start = dimensions(4, Math.min(profile.width(), profile.height()),
            Math.max(profile.width(), profile.height()));
        for (int attempt = 0; attempt < 15; attempt++) {
            checkHealth();
            if (ready.getCount() != 0) socket.getOutputStream().write(start);
            if (ready.await(500, TimeUnit.MILLISECONDS)) {
                checkHealth();
                return geometry;
            }
        }
        throw new IOException("张雪 820R 仪表未返回画面参数");
    }

    private void readReplies() {
        try {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            while (!socket.isClosed()) {
                socket.setSoTimeout(0);
                int first = in.readUnsignedByte();
                socket.setSoTimeout(5000);
                int second = in.readUnsignedByte();
                if (first == 0x4f && second == 0x4b) {
                    byte[] body = new byte[11];
                    in.readFully(body);
                    if (geometry == null) {
                        geometry = parseGeometry(body, profile);
                        ready.countDown();
                    }
                } else if (first == 0xaa && second == 0xbb &&
                        in.readUnsignedByte() == 0xcc && in.readUnsignedByte() == 0x0f) {
                    in.readInt();
                    int length = Integer.reverseBytes(in.readInt());
                    if (length < 0 || length > 2048) throw new IOException("EYLink 心跳长度无效");
                    in.readFully(new byte[length]);
                } else {
                    throw new IOException("张雪 820R 仪表回应格式不受支持");
                }
            }
        } catch (IOException error) {
            if (!socket.isClosed()) failure = error;
            close();
        } finally {
            ready.countDown();
        }
    }

    static Geometry parseGeometry(byte[] body, StreamProfile profile) throws IOException {
        if (body.length != 11) throw new IOException("EYLink 画面参数长度无效");
        ByteBuffer input = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN);
        int portraitWidth = Short.toUnsignedInt(input.getShort());
        int portraitHeight = Short.toUnsignedInt(input.getShort());
        int landscapeWidth = Short.toUnsignedInt(input.getShort());
        int landscapeHeight = Short.toUnsignedInt(input.getShort());
        boolean hasLandscape = landscapeWidth > 0 && landscapeHeight > 0;
        int width = hasLandscape ? landscapeWidth : portraitWidth;
        int height = hasLandscape ? landscapeHeight : portraitHeight;
        int fps = Byte.toUnsignedInt(input.get());
        int bitrate = Short.toUnsignedInt(input.getShort()) * 1000;

        width += width % 2;
        height += height % 2;
        if (width < 160 || height < 160 || width > 1920 || height > 1920 ||
                (long) width * height > 1920L * 1080 || fps == 0) {
            throw new IOException("EYLink 画面参数超出支持范围");
        }
        return new Geometry(width, height, Math.min(profile.fps(), fps),
            bitrate == 0 ? profile.bitrate() : Math.max(250_000, Math.min(bitrate, 8_000_000)));
    }

    static byte[] dimensions(int command, int width, int height) {
        return Kove450RRConnection.packet(command, 4).putShort((short) width).putShort((short) height).array();
    }

    void send(byte[] annexB, long timestamp, long now) throws IOException {
        checkHealth();
        if (now >= nextSizeReport) {
            socket.getOutputStream().write(dimensions(6, Math.max(profile.width(), profile.height()),
                Math.min(profile.width(), profile.height())));
            nextSizeReport = now + 2000;
        }
        socket.getOutputStream().write(Kove450RRConnection.hardVideoPacket(annexB, timestamp));
    }

    void checkHealth() throws IOException {
        if (failure != null) throw failure;
        if (socket.isClosed()) throw new IOException("张雪 820R 会话已停止");
    }

    @Override public void close() {
        try { socket.close(); } catch (IOException ignored) { }
        ready.countDown();
    }
}
