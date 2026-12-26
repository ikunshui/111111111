package com.winlator.xconnector;

import androidx.annotation.Keep;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;


public class XConnectorEpoll {
    private final ConnectionHandler connectionHandler;
    private final RequestHandler requestHandler;
    private final ArrayList<ConnectedClient> connectedClients = new ArrayList<>();
    private boolean canReceiveAncillaryMessages = false;
    private boolean multithreadedClients = false;
    private int maxConnections = 0;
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

    /**
     * native 的并发连接上限拒绝了一个新连接。此时还没有创建 Java 客户端对象，
     * 这里只记一行，避免线程/fd 被无限创建。
     */
    @Keep
    private void handleConnectionRejected(int fd, int active, int max) {
        // 这里在 native epoll 线程上，不能做文件日志（open/write/fsync 会堵住 accept）。
        // 常规的 64 并发限制由 Java 客户端线程记录；这里只留一条 logcat 兜底。
        android.util.Log.w("Winlator",
            "connection limit reached fd=" + fd + " active=" + active + "/" + max);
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

    /**
     * X 请求派发。注意：本方法运行在 native 的 epoll 线程上，
     * 每次就绪都会调用，属于高频回调。
     *
     * 【硬规矩】这里绝对不能做任何文件 I/O、也不能抢全局锁：
     * 之前为了排查闪退在这里逐段写文件，结果回调线程被拖进 open/flush/close，
     * 反而成了崩溃的头号嫌疑。现在这里只允许纯内存操作。
     */
    @Keep
    private void handleExistingConnection(Object tag) {
        // handleNewConnection 建客户端失败时 tag 是 null，这里必须原地退出：
        // 强转会 NPE，而 NPE 在 JNI 回调里同样会 abort 进程。
        if (!(tag instanceof ConnectedClient)) {
            if (tag != null) report("handleExistingConnection with bad tag: " + tag, null);
            return;
        }
        ConnectedClient client = (ConnectedClient)tag;
        XInputStream inputStream = client.getInputStream();

        try {
            if (inputStream != null) {
                int bytes = inputStream.readMoreData(canReceiveAncillaryMessages);
                if (bytes > 0) {
                    int activePosition = 0;
                    while (requestHandler.handleRequest(client)) {
                        activePosition = inputStream.getActivePosition();
                    }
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
        // epoll 线程退出时可能在客户端 poll 线程的 handleConnectionShutdown 同时
        // remove 同一个 client。必须先在同一把锁下快照并清空，再在锁外逐个发关闭信号，
        // 否则可能 IndexOutOfBounds，漏掉的客户端会让 native destroy 永远等 activeConnections。
        List<ConnectedClient> snapshot;
        synchronized (connectedClients) {
            snapshot = new ArrayList<>(connectedClients);
            connectedClients.clear();
        }
        for (ConnectedClient client : snapshot) {
            try {
                killConnection(client);
            }
            catch (Throwable t) {
                report("killAllConnections fd=" + client.fd, t);
            }
        }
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

    /**
     * 多线程客户端模式下的并发硬上限（0 = 不限制）。必须在 start() 之前设置。
     * 超过上限的连接在 native accept 之后直接关闭，不再创建 poll 线程。
     */
    public void setMaxConnections(int maxConnections) {
        this.maxConnections = Math.max(0, maxConnections);
        if (nativePtr != 0) nativeSetMaxConnections(nativePtr, this.maxConnections);
    }

    public static native void closeFd(int fd);

    private native long nativeAllocate(String sockPath);

    private static native void destroy(long nativePtr);

    private static native void startEpollThread(long nativePtr, boolean multithreadedClients);

    private static native void stopEpollThread(long nativePtr);

    private static native void killConnection(long connectorPtr, long clientPtr);

    private static native void nativeSetMaxConnections(long nativePtr, int maxConnections);
}
