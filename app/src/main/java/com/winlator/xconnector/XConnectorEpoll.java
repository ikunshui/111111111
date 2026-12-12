package com.winlator.xconnector;

import androidx.annotation.Keep;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dalvik.annotation.optimization.CriticalNative;

public class XConnectorEpoll {
    private final ConnectionHandler connectionHandler;
    private final RequestHandler requestHandler;
    private final ArrayList<ConnectedClient> connectedClients = new ArrayList<>();
    private boolean canReceiveAncillaryMessages = false;
    private boolean multithreadedClients = false;
    private int initialInputBufferCapacity = 64;
    private int initialOutputBufferCapacity = 64;
    private long nativePtr;

    static {
        System.loadLibrary("winlator");
    }

    public XConnectorEpoll(UnixSocketConfig socketConfig, ConnectionHandler connectionHandler, RequestHandler requestHandler) {
        this.connectionHandler = connectionHandler;
        this.requestHandler = requestHandler;

        nativePtr = nativeAllocate(socketConfig.path);
        if (nativePtr == 0) throw new RuntimeException("Failed to allocate XConnectorEpoll.");
    }

    public void start() {
        if (nativePtr != 0) startEpollThread(nativePtr, multithreadedClients);
    }

    public void destroy() {
        if (nativePtr != 0) {
            stopEpollThread(nativePtr);
            destroy(nativePtr);
            nativePtr = 0;
        }
    }

    @Keep
    private void handleConnectionShutdown(Object tag) {
        if (!(tag instanceof ConnectedClient)) return;
        ConnectedClient client = (ConnectedClient)tag;
        try {
            connectionHandler.handleConnectionShutdown(client);
        }
        catch (Throwable t) {
            // 同上：异常留在 JNI 边界上会被 ART 直接 abort 掉整个进程。
            report("handleConnectionShutdown fd=" + client.fd, t);
        }
        finally {
            try {
                client.destroy();
            }
            catch (Throwable t) {
                report("client.destroy fd=" + client.fd, t);
            }
            synchronized (connectedClients) {
                connectedClients.remove(client);
            }
        }
    }

    @Keep
    private Object handleNewConnection(long clientPtr, int fd) {
        try {
            ConnectedClient client = connectionHandler.newConnectedClient(clientPtr, fd);
            client.createInputStream(initialInputBufferCapacity);
            client.createOutputStream(initialOutputBufferCapacity);
            connectionHandler.handleNewConnection(client);

            synchronized (connectedClients) {
                connectedClients.add(client);
            }
            return client;
        }
        catch (Throwable t) {
            // 这里抛出的异常会以"挂起异常"的形式回到 native epoll 线程，
            // 下一次 JNI 调用时 ART 会直接 abort 整个进程（日志里什么都没有）。
            report("handleNewConnection fd=" + fd, t);
            return null;
        }
    }

    /**
     * 把 native 回调里的任何异常都吃掉并落盘。
     * JNI 边界上残留的 pending exception 会让 ART 在下一次 JNI 调用时直接杀进程，
     * 表现就是"容器开几秒整个 App 消失"，连一行 Java 堆栈都留不下。
     */
    private static void report(String where, Throwable t) {
        try {
            com.winlator.deviceprofile.DeviceProfileFileLogger.error(
                com.winlator.deviceprofile.DeviceProfileFileLogger.SESSION, "xconn| " + where, t);
        }
        catch (Throwable ignored) {
        }
    }

    @Keep
    private void handleExistingConnection(Object tag) {
        // 第一行就落盘：如果连这行都没有，说明崩溃发生在 JNI 派发之前（或者进程被系统杀了）。
        if (tag == null) {
            com.winlator.deviceprofile.DeviceProfileFileLogger.xconn("callback entered with null tag");
        }
        else {
            com.winlator.deviceprofile.DeviceProfileFileLogger.xconn("callback entered");
        }
        // handleNewConnection 建客户端失败时 tag 是 null，这里必须原地退出：
        // 强转会 NPE，而 NPE 在 JNI 回调里同样会 abort 进程。
        if (!(tag instanceof ConnectedClient)) {
            report("handleExistingConnection with bad tag: " + tag, null);
            return;
        }
        ConnectedClient client = (ConnectedClient)tag;
        XInputStream inputStream = client.getInputStream();

        try {
            if (inputStream != null) {
                // 逐段留痕：崩在 native 时，日志会停在"读到了但没处理完"或"处理到一半"。
                com.winlator.deviceprofile.DeviceProfileFileLogger.xconn("read begin fd=" + client.fd
                    + " ancillary=" + canReceiveAncillaryMessages);
                int bytes = inputStream.readMoreData(canReceiveAncillaryMessages);
                com.winlator.deviceprofile.DeviceProfileFileLogger.xconn(
                    "read=" + bytes + " fd=" + client.fd);
                if (bytes > 0) {
                    int activePosition = 0;
                    int handled = 0;
                    while (requestHandler.handleRequest(client)) {
                        handled++;
                        activePosition = inputStream.getActivePosition();
                        if (handled <= 8) {
                            com.winlator.deviceprofile.DeviceProfileFileLogger.xconn(
                                "request#" + handled + " done fd=" + client.fd);
                        }
                    }
                    com.winlator.deviceprofile.DeviceProfileFileLogger.xconn(
                        "drained handled=" + handled + " fd=" + client.fd);
                    inputStream.setActivePosition(activePosition);
                }
                else killConnection(client);
            }
            else requestHandler.handleRequest(client);
        }
        catch (IOException e) {
            killConnection(client);
        }
        catch (Throwable t) {
            // 任何 RuntimeException 从这里逃出去都会变成 native 侧的 pending exception，
            // 下一次 JNI 调用时 ART 直接 abort 进程 —— 必须在这里拦下并记账。
            report("request handler crashed fd=" + client.fd, t);
            try {
                killConnection(client);
            }
            catch (Throwable ignored) {
            }
        }
    }

    @Keep
    private void killAllConnections() {
        while (!connectedClients.isEmpty()) killConnection(connectedClients.remove(0));
    }

    public List<ConnectedClient> getClients() {
        return Collections.unmodifiableList(connectedClients);
    }

    public ConnectedClient getClientWidthFd(int fd) {
        synchronized (connectedClients) {
            for (ConnectedClient client : connectedClients) {
                if (client.fd == fd) return client;
            }
        }
        return null;
    }

    public void killConnection(ConnectedClient client) {
        if (nativePtr != 0) killConnection(nativePtr, client.nativePtr);
    }

    public boolean isCanReceiveAncillaryMessages() {
        return canReceiveAncillaryMessages;
    }

    public void setCanReceiveAncillaryMessages(boolean canReceiveAncillaryMessages) {
        this.canReceiveAncillaryMessages = canReceiveAncillaryMessages;
    }

    public int getInitialInputBufferCapacity() {
        return initialInputBufferCapacity;
    }

    public void setInitialInputBufferCapacity(int initialInputBufferCapacity) {
        this.initialInputBufferCapacity = initialInputBufferCapacity;
    }

    public int getInitialOutputBufferCapacity() {
        return initialOutputBufferCapacity;
    }

    public void setInitialOutputBufferCapacity(int initialOutputBufferCapacity) {
        this.initialOutputBufferCapacity = initialOutputBufferCapacity;
    }

    public boolean isMultithreadedClients() {
        return multithreadedClients;
    }

    public void setMultithreadedClients(boolean multithreadedClients) {
        this.multithreadedClients = multithreadedClients;
    }

    @CriticalNative
    public static native void closeFd(int fd);

    private native long nativeAllocate(String sockPath);

    private static native void destroy(long nativePtr);

    private static native void startEpollThread(long nativePtr, boolean multithreadedClients);

    private static native void stopEpollThread(long nativePtr);

    private static native void killConnection(long connectorPtr, long clientPtr);
}
