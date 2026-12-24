package com.tokay.gkdrulebuilder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 极简本地回环 HTTP 订阅服务（仅绑定 127.0.0.1，避免暴露到局域网）。
 */
public class LocalSubServer {
    private static final int PREFERRED_PORT = 18421;
    private ServerSocket serverSocket;
    private Thread serverThread;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile String payload = "{}";
    private volatile int port = -1;

    public synchronized String start(String initialPayload) throws IOException {
        this.payload = initialPayload != null ? initialPayload : "{}";
        if (running.get() && serverSocket != null && !serverSocket.isClosed()) {
            return getUrl();
        }
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        try {
            serverSocket = new ServerSocket(PREFERRED_PORT, 8, loopback);
        } catch (IOException ignored) {
            serverSocket = new ServerSocket(0, 8, loopback);
        }
        port = serverSocket.getLocalPort();
        running.set(true);

        serverThread = new Thread(this::acceptLoop, "gkd-local-sub-server");
        serverThread.setDaemon(true);
        serverThread.start();
        return getUrl();
    }

    public void updatePayload(String newPayload) {
        if (newPayload != null) {
            this.payload = newPayload;
        }
    }

    public String getUrl() {
        return "http://127.0.0.1:" + port + "/gkd.json5";
    }

    public synchronized void stop() {
        running.set(false);
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        port = -1;
    }

    private void acceptLoop() {
        while (running.get() && serverSocket != null && !serverSocket.isClosed()) {
            try {
                final Socket client = serverSocket.accept();
                handleClient(client);
            } catch (IOException e) {
                if (!running.get()) break;
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket;
             BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
             OutputStream out = s.getOutputStream()) {
            String requestLine = reader.readLine();
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                // 跳过请求头
            }
            boolean isOptions = requestLine != null && requestLine.startsWith("OPTIONS ");
            byte[] body = isOptions ? new byte[0] : payload.getBytes(StandardCharsets.UTF_8);
            String status = isOptions ? "204 No Content" : "200 OK";
            String headers = "HTTP/1.1 " + status + "\r\n"
                    + "Content-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Access-Control-Allow-Origin: *\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(headers.getBytes(StandardCharsets.US_ASCII));
            if (body.length > 0) out.write(body);
            out.flush();
        } catch (IOException ignored) {
        }
    }
}
