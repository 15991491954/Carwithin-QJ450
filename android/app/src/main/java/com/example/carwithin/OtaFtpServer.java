package com.example.carwithin;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 仪表 OTA 日志上传用的最小 FTP 服务。
 *
 * 依据官方日志 2026-12-10 22:06：仪表在收到 0x104a0（ECP_C2P_START_OTA_FTP_SERVICE）后，
 * 会等手机回复 0x20280（isOk/dataPort/ctrlPort/errCode），随后用 USER/PASS/PASV/TYPE I/STOR
 * 把 OTA 日志写入手机。缺少这个服务时，仪表会在约 10.5 秒后主动断开整个 P2P 投屏链路。
 *
 * 这里只实现实测用到的最小命令集，其余命令返回 502；服务仅接受指定对端地址。
 */
final class OtaFtpServer implements Closeable {
    interface Listener {
        void log(String message);
    }

    private final File root;
    private final String bindAddress;
    private final int controlPort;
    private final int passivePort;
    private final String allowedPeer;
    private final Listener listener;
    private final int controlIdleMs;
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final List<Thread> threads = new CopyOnWriteArrayList<>();
    private volatile ServerSocket control;
    private volatile boolean closed;

    OtaFtpServer(File root, String bindAddress, int controlPort, int passivePort, String allowedPeer, Listener listener) {
        this(root,bindAddress,controlPort,passivePort,allowedPeer,listener,300_000);
    }

    OtaFtpServer(File root, String bindAddress, int controlPort, int passivePort, String allowedPeer, Listener listener, int controlIdleMs) {
        this.root = root;
        this.bindAddress = bindAddress;
        this.controlPort = controlPort;
        this.passivePort = passivePort;
        this.allowedPeer = allowedPeer;
        this.listener = listener;
        this.controlIdleMs = controlIdleMs;
    }

    int controlPort() {
        ServerSocket server = control;
        return server == null ? -1 : server.getLocalPort();
    }

    void start() throws IOException {
        if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory())
            throw new IOException("无法创建 OTA 目录");
        InetAddress address = bindAddress == null || bindAddress.isEmpty() ? null : InetAddress.getByName(bindAddress);
        ServerSocket server = new ServerSocket();
        try {
            server.setReuseAddress(true);
            server.bind(address == null ? new InetSocketAddress(controlPort) : new InetSocketAddress(address, controlPort));
        } catch (IOException error) {
            try { server.close(); } catch (IOException ignored) {}
            throw error;
        }
        control = server;
        Thread thread = new Thread(this::acceptLoop, "ota-ftp");
        thread.setDaemon(true);
        thread.start();
        threads.add(thread);
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket socket = control.accept();
                String peer = socket.getInetAddress().getHostAddress();
                if (!isAllowedPeer(allowedPeer, peer)) {
                    socket.close();
                    continue;
                }
                sockets.add(socket);
                Thread thread = new Thread(() -> session(socket), "ota-ftp-session");
                thread.setDaemon(true);
                thread.start();
                threads.add(thread);
            } catch (IOException error) {
                if (!closed) listener.log("接受连接失败：" + error.getMessage());
                return;
            }
        }
    }

    private void session(Socket socket) {
        ServerSocket passive = null;
        String stage="控制连接初始化";
        try (Socket client = socket) {
            // 官方 FTP 服务的控制连接空闲上限是 300 秒；这里保持一致，避免会话中途被本端提前关闭。
            client.setSoTimeout(controlIdleMs);
            BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.ISO_8859_1));
            Writer out = new OutputStreamWriter(client.getOutputStream(), StandardCharsets.ISO_8859_1);
            reply(out, "220 CarWithin OTA FTP ready");
            while (true) {
                stage="等待下一条控制命令";
                // readLine may leave LF pending after CR. Keep both LF and the first command character.
                in.mark(2);
                int first=in.read();
                if(first<0) break;
                in.reset();
                stage="读取控制命令";
                String line=in.readLine();
                if(line==null) break;
                int space = line.indexOf(' ');
                String command = (space < 0 ? line : line.substring(0, space)).trim().toUpperCase(Locale.ROOT);
                String argument = space < 0 ? "" : line.substring(space + 1).trim();
                stage="处理控制命令 "+command;
                switch (command) {
                    case "USER" -> reply(out, "331 Password required");
                    case "PASS" -> reply(out, "230 Logged in");
                    case "SYST" -> reply(out, "215 UNIX Type: L8");
                    case "FEAT" -> {
                        out.write("211-Features:\r\n PASV\r\n EPSV\r\n SIZE\r\n MDTM\r\n UTF8\r\n211 End\r\n");
                        out.flush();
                    }
                    case "OPTS" -> reply(out, "200 OK");
                    case "PWD" -> reply(out, "257 \"/\"");
                    case "CWD" -> reply(out, "250 OK");
                    case "TYPE" -> reply(out, "200 Type set");
                    case "NOOP" -> reply(out, "200 OK");
                    case "REST" -> reply(out, "350 Restart position accepted");
                    case "PASV" -> {
                        close(passive);
                        passive = openPassive(client);
                        reply(out, pasvReply(passive));
                    }
                    case "EPSV" -> {
                        close(passive);
                        passive = openPassive(client);
                        reply(out, "229 Entering Extended Passive Mode (|||" + passive.getLocalPort() + "|)");
                    }
                    case "LIST", "NLST" -> {
                        if (passive == null) {
                            reply(out, "425 Use PASV first");
                            break;
                        }
                        reply(out, "150 Opening data connection");
                        Socket data = acceptData(passive);
                        try {
                            String[] names = root.list();
                            StringBuilder listing = new StringBuilder();
                            if (names != null)
                                for (String name : names) listing.append(name).append("\r\n");
                            data.getOutputStream().write(listing.toString().getBytes(StandardCharsets.ISO_8859_1));
                            data.getOutputStream().flush();
                        } finally {
                            sockets.remove(data);
                            close(data);
                            close(passive);
                            passive = null;
                        }
                        reply(out, "226 Transfer complete");
                    }
                    case "STOR", "APPE" -> {
                        passive = store(out, passive, argument, command.equals("APPE"));
                    }
                    case "RETR" -> {
                        passive = retrieve(out, passive, argument);
                    }
                    case "SIZE" -> {
                        File file = file(argument);
                        if (file.isFile()) reply(out, "213 " + file.length());
                        else reply(out, "550 Not found");
                    }
                    case "MDTM" -> {
                        File file = file(argument);
                        if (file.isFile()) reply(out, "213 20000101000000");
                        else reply(out, "550 Not found");
                    }
                    case "DELE" -> {
                        File file = file(argument);
                        if (file.isFile() && file.delete()) reply(out, "250 Deleted");
                        else reply(out, "550 Not found");
                    }
                    case "MKD" -> reply(out, "257 \"/\"");
                    case "RMD" -> reply(out, "250 OK");
                    case "QUIT" -> {
                        reply(out, "221 Bye");
                        return;
                    }
                    default -> reply(out, "502 Command not implemented");
                }
            }
        } catch (IOException error) {
            if (!closed) {
                if(error instanceof SocketTimeoutException && stage.equals("等待下一条控制命令"))
                    listener.log("控制连接空闲到期，已关闭该连接（"+controlIdleMs+"ms）");
                else listener.log("会话异常，阶段="+stage+"，"+error.getClass().getSimpleName()+" / "+error.getMessage());
            }
        } finally {
            close(passive);
            sockets.remove(socket);
        }
    }

    private ServerSocket openPassive(Socket client) throws IOException {
        InetAddress local = client.getLocalAddress();
        if (passivePort > 0) {
            try {
                ServerSocket server = new ServerSocket();
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(local, passivePort));
                return server;
            } catch (IOException ignored) {
                // 固定数据端口被占用时退回临时端口，仪表面向 PASV 应答里报告的端口连接。
            }
        }
        ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(local, 0));
        return server;
    }

    /** 等待仪表的数据连接；设置超时并登记，会话关闭时能立即中断。 */
    static boolean isAllowedPeer(String allowedPeer, String peer) {
        return allowedPeer == null || allowedPeer.equals(peer);
    }

    /** Accept only the instrument's P2P address; unrelated clients cannot race its PASV/EPSV transfer. */
    private Socket acceptData(ServerSocket passive) throws IOException {
        long deadline = System.nanoTime() + 15_000_000_000L;
        while (true) {
            long remainingMs = (deadline - System.nanoTime() + 999_999L) / 1_000_000L;
            if (remainingMs <= 0) throw new java.net.SocketTimeoutException("OTA FTP data peer timeout");
            passive.setSoTimeout((int) Math.min(Integer.MAX_VALUE, remainingMs));
            Socket data = passive.accept();
            String peer = data.getInetAddress().getHostAddress();
            if (!isAllowedPeer(allowedPeer, peer)) {
                close(data);
                continue;
            }
            sockets.add(data);
            return data;
        }
    }

    private ServerSocket store(Writer out, ServerSocket passive, String name, boolean append) throws IOException {
        if (passive == null) {
            reply(out, "425 Use PASV first");
            return null;
        }
        File target = file(name);
        reply(out, "150 Opening binary mode data connection");
        Socket data = acceptData(passive);
        try {
            data.setSoTimeout(30_000);
            try (InputStream input = data.getInputStream();
                 OutputStream output = new FileOutputStream(target, append)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
            }
        } finally {
            sockets.remove(data);
            close(data);
            close(passive);
        }
        reply(out, "226 Transfer complete");
        listener.log("收到 " + target.getName() + "（" + target.length() + " 字节）");
        return null;
    }

    private ServerSocket retrieve(Writer out, ServerSocket passive, String name) throws IOException {
        File source = file(name);
        if (!source.isFile()) {
            reply(out, "550 Not found");
            return passive;
        }
        if (passive == null) {
            reply(out, "425 Use PASV first");
            return null;
        }
        reply(out, "150 Opening binary mode data connection");
        Socket data = acceptData(passive);
        try (InputStream input = new FileInputStream(source)) {
            OutputStream output = data.getOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
            output.flush();
        } finally {
            sockets.remove(data);
            close(data);
            close(passive);
        }
        reply(out, "226 Transfer complete");
        return null;
    }

    private File file(String name) {
        return new File(root, safeFileName(name));
    }

    private static void reply(Writer out, String line) throws IOException {
        out.write(line + "\r\n");
        out.flush();
    }

    static String pasvReply(ServerSocket passive) {
        int port = passive.getLocalPort();
        String address = passive.getInetAddress().getHostAddress();
        return "227 Entering Passive Mode (" + address.replace('.', ',') + "," + (port >> 8) + "," + (port & 0xff) + ")";
    }

    /** 只保留文件名，阻止目录穿越；空白名回退为 unnamed。 */
    static String safeFileName(String raw) {
        if (raw == null) return "unnamed";
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) return "unnamed";
        return name;
    }

    private static void close(Closeable closeable) {
        if (closeable != null) try { closeable.close(); } catch (IOException ignored) {}
    }

    @Override
    public void close() {
        closed = true;
        close(control);
        for (Socket socket : sockets) close(socket);
        sockets.clear();
        threads.clear();
    }
}
