#include <stdbool.h>
#include <jni.h>
#include <sys/epoll.h>
#include <sys/poll.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/eventfd.h>
#include <sys/un.h>
#include <unistd.h>
#include <string.h>
#include <malloc.h>
#include <jni.h>
#include <android/log.h>
#include <pthread.h>

#include "winlator.h"
#include "jni_utils.h"

#define MAX_EVENTS 10

typedef struct JMethods {
    JavaVM* jvm;
    JNIEnv* env;
    jobject obj;
    jmethodID handleConnectionShutdown;
    jmethodID handleConnectionRejected;
    jmethodID handleNewConnection;
    jmethodID handleExistingConnection;
    jmethodID killAllConnections;
} JMethods;

typedef struct XConnectorEpoll {
    pthread_t epollThread;
    volatile bool running;
    int epollFd;
    int serverFd;
    int shutdownFd;
    bool multithreadedClients;
    JMethods jmethods;
    /** 并发连接上限（0 = 不限制），只用于 multithreadedClients。 */
    int maxConnections;
    int activeConnections;
    pthread_mutex_t clientsMutex;
    pthread_cond_t clientsCond;
} XConnectorEpoll;

typedef struct ConnectedClient {
    pthread_t pollThread;
    int fd;
    int shutdownFd;
    volatile bool running;
    void* tag;
    JMethods jmethods;
    XConnectorEpoll* connector;
} ConnectedClient;

static int createServerSocket(const char* sockPath) {
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) return -1;

    struct sockaddr_un serverAddr = {0};
    serverAddr.sun_family = AF_LOCAL;

    int addrLength = sizeof(sa_family_t) + strlen(sockPath);
    strncpy(serverAddr.sun_path, sockPath, sizeof(serverAddr.sun_path) - 1);

    unlink(serverAddr.sun_path);
    if (bind(fd, (struct sockaddr*) &serverAddr, addrLength) < 0) goto error;
    if (listen(fd, MAX_EVENTS) < 0) goto error;

    return fd;

error:
    CLOSEFD(fd);
    return -1;
}

static void loadJMethods(JMethods* jmethods) {
    JNIEnv* env;
    (*jmethods->jvm)->AttachCurrentThread(jmethods->jvm, &env, NULL);
    jmethods->env = env;

    jclass cls = (*env)->GetObjectClass(env, jmethods->obj);
    jmethods->handleConnectionShutdown = (*env)->GetMethodID(env, cls, "handleConnectionShutdown", "(Ljava/lang/Object;)V");
    jmethods->handleConnectionRejected = (*env)->GetMethodID(env, cls, "handleConnectionRejected", "(III)V");
    jmethods->handleNewConnection = (*env)->GetMethodID(env, cls, "handleNewConnection", "(JI)Ljava/lang/Object;");
    jmethods->handleExistingConnection = (*env)->GetMethodID(env, cls, "handleExistingConnection", "(Ljava/lang/Object;)V");
    jmethods->killAllConnections = (*env)->GetMethodID(env, cls, "killAllConnections", "()V");
}

static bool addFdToEpoll(int epollFd, int fd, void* ptr) {
    struct epoll_event event = {0};
    if (ptr) {
        event.data.ptr = ptr;
    }
    else event.data.fd = fd;
    event.events = EPOLLIN;
    if (epoll_ctl(epollFd, EPOLL_CTL_ADD, fd, &event) < 0) return false;
    return true;
}

static void removeFdFromEpoll(int epollFd, int fd) {
    epoll_ctl(epollFd, EPOLL_CTL_DEL, fd, NULL);
}

static int waitForSocketRead(jint clientFd, jint shutdownFd) {
    struct pollfd pfds[2] = {0};
    pfds[0].fd = clientFd;
    pfds[0].events = POLLIN;

    pfds[1].fd = shutdownFd;
    pfds[1].events = POLLIN;

    int res = poll(pfds, 2, -1);
    if (res < 0) return -1;
    if (pfds[1].revents & (POLLIN | POLLERR | POLLHUP | POLLNVAL)) return -1;
    if (pfds[0].revents & POLLIN) return 1;
    // 对端关闭/错误时，原来这里返回 0 而 pollThread 的循环条件把 0 当成“继续”，
    // 于是每个关闭的 ALSA 客户端都会留下一个忙等线程。返回 0 让调用方结束循环。
    if (pfds[0].revents & (POLLHUP | POLLERR | POLLNVAL)) return 0;
    return 0;
}

static void requestShutdown(int fd) {
    const uint64_t shutdownValue = 1;
    write(fd, &shutdownValue, sizeof(uint64_t));
}

static void XConnectorEpoll_destroy(JNIEnv* env, XConnectorEpoll* connector) {
    if (connector->serverFd > 0) {
        removeFdFromEpoll(connector->epollFd, connector->serverFd);
        CLOSEFD(connector->serverFd);
    }

    if (connector->shutdownFd > 0) {
        removeFdFromEpoll(connector->epollFd, connector->shutdownFd);
        CLOSEFD(connector->shutdownFd);
    }

    // 多线程客户端（ALSA）的 poll 线程自己 detach，destroy 必须等它们全部退出后再释放
    // 全局引用，否则线程里的 JNI 回调会打到已释放的对象。
    if (connector->multithreadedClients) {
        pthread_mutex_lock(&connector->clientsMutex);
        while (connector->activeConnections > 0) {
            pthread_cond_wait(&connector->clientsCond, &connector->clientsMutex);
        }
        pthread_mutex_unlock(&connector->clientsMutex);
    }

    if (connector->jmethods.obj) {
        (*env)->DeleteGlobalRef(env, connector->jmethods.obj);
        connector->jmethods.obj = NULL;
    }

    CLOSEFD(connector->epollFd);
    pthread_cond_destroy(&connector->clientsCond);
    pthread_mutex_destroy(&connector->clientsMutex);
    free(connector);
}

static XConnectorEpoll* XConnectorEpoll_allocate(JNIEnv* env, jobject obj, const char* sockPath) {
    XConnectorEpoll* connector = calloc(1, sizeof(XConnectorEpoll));
    if (!connector) return NULL;
    pthread_mutex_init(&connector->clientsMutex, NULL);
    pthread_cond_init(&connector->clientsCond, NULL);

    connector->epollFd = epoll_create(MAX_EVENTS);
    if (connector->epollFd < 0) goto error;

    connector->serverFd = createServerSocket(sockPath);
    if (connector->serverFd < 0) goto error;

    connector->shutdownFd = eventfd(0, EFD_NONBLOCK);
    if (connector->shutdownFd < 0) goto error;

    if (!addFdToEpoll(connector->epollFd, connector->serverFd, &connector->serverFd)) goto error;
    if (!addFdToEpoll(connector->epollFd, connector->shutdownFd, &connector->shutdownFd)) goto error;

    (*env)->GetJavaVM(env, &connector->jmethods.jvm);
    connector->jmethods.obj = (*env)->NewGlobalRef(env, obj);
    return connector;

error:
    XConnectorEpoll_destroy(env, connector);
    return NULL;
}

static void XConnectorEpoll_killConnection(XConnectorEpoll* connector, ConnectedClient* client) {
    JMethods* jmethods = &connector->jmethods;
    if (connector->multithreadedClients) {
        // poll 线程自己负责关闭 fd、回调 Java、归还名额并 detach。
        // 这里只负责叫醒它；不能 close，也不能 join（线程已 detach）。
        if (client->running) {
            client->running = false;
            if (client->shutdownFd >= 0) requestShutdown(client->shutdownFd);
        }
        return;
    }

    client->running = false;
    removeFdFromEpoll(connector->epollFd, client->fd);

    CLOSEFD(client->fd);

    if (client->tag) {
        (*jmethods->env)->CallVoidMethod(jmethods->env, jmethods->obj, jmethods->handleConnectionShutdown, client->tag);
        client->tag = NULL;
    }
}

static void* pollThread(void* param) {
    ConnectedClient* client = param;
    loadJMethods(&client->jmethods);
    JMethods* jmethods = &client->jmethods;
    client->tag = (*jmethods->env)->CallObjectMethod(jmethods->env, jmethods->obj, jmethods->handleNewConnection, (jlong)client, client->fd);
    if (!client->tag) client->running = false;
    if (client->connector && !client->connector->running) client->running = false;

    int res = 1;
    while (client->running && res > 0) {
        res = waitForSocketRead(client->fd, client->shutdownFd);
        if (res == 1) (*jmethods->env)->CallVoidMethod(jmethods->env, jmethods->obj, jmethods->handleExistingConnection, client->tag);
    }

    // 这里是每个多线程客户端唯一的清理点：Java 回调、fd、线程和并发名额都在此收尾。
    if (client->tag) {
        (*jmethods->env)->CallVoidMethod(jmethods->env, jmethods->obj, jmethods->handleConnectionShutdown, client->tag);
        client->tag = NULL;
    }
    CLOSEFD(client->fd);
    CLOSEFD(client->shutdownFd);
    (*jmethods->jvm)->DetachCurrentThread(jmethods->jvm);

    if (client->connector) {
        pthread_mutex_lock(&client->connector->clientsMutex);
        if (client->connector->activeConnections > 0) client->connector->activeConnections--;
        pthread_cond_broadcast(&client->connector->clientsCond);
        pthread_mutex_unlock(&client->connector->clientsMutex);
    }
    return NULL;
}

static void notifyConnectionRejected(XConnectorEpoll* connector, int fd, int active, int max) {
    JMethods* jmethods = &connector->jmethods;
    if (!jmethods->env || !jmethods->obj || !jmethods->handleConnectionRejected) return;
    (*jmethods->env)->CallVoidMethod(jmethods->env, jmethods->obj,
        jmethods->handleConnectionRejected, fd, active, max);
    // JNI 回调里留下 pending exception 会让 ART 在下一次 JNI 调用时直接杀进程。
    if ((*jmethods->env)->ExceptionCheck(jmethods->env)) {
        (*jmethods->env)->ExceptionClear(jmethods->env);
    }
}

static void XConnectorEpoll_handleNewConnection(XConnectorEpoll* connector, int clientFd) {
    JMethods* jmethods = &connector->jmethods;

    if (connector->multithreadedClients) {
        pthread_mutex_lock(&connector->clientsMutex);
        int active = connector->activeConnections;
        int max = connector->maxConnections;
        bool accepted = max <= 0 || active < max;
        if (accepted) connector->activeConnections++;
        pthread_mutex_unlock(&connector->clientsMutex);

        if (!accepted) {
            notifyConnectionRejected(connector, clientFd, active, max);
            CLOSEFD(clientFd);
            return;
        }
    }

    ConnectedClient* client = calloc(1, sizeof(ConnectedClient));
    if (!client) {
        if (connector->multithreadedClients) {
            pthread_mutex_lock(&connector->clientsMutex);
            if (connector->activeConnections > 0) connector->activeConnections--;
            pthread_cond_broadcast(&connector->clientsCond);
            pthread_mutex_unlock(&connector->clientsMutex);
        }
        CLOSEFD(clientFd);
        return;
    }
    client->fd = clientFd;
    client->running = true;

    if (connector->multithreadedClients) {
        client->connector = connector;
        client->jmethods.jvm = connector->jmethods.jvm;
        client->jmethods.obj = connector->jmethods.obj;
        client->shutdownFd = eventfd(0, EFD_NONBLOCK);
        int created = pthread_create(&client->pollThread, NULL, pollThread, client);
        if (created != 0) {
            CLOSEFD(client->fd);
            CLOSEFD(client->shutdownFd);
            pthread_mutex_lock(&connector->clientsMutex);
            if (connector->activeConnections > 0) connector->activeConnections--;
            pthread_cond_broadcast(&connector->clientsCond);
            pthread_mutex_unlock(&connector->clientsMutex);
            free(client);
            return;
        }
        // 连接数量大，全部 joinable 会累积线程栈；这里让线程结束后自回收，
        // destroy 通过 activeConnections 等待所有客户端线程完成。
        pthread_detach(client->pollThread);
    }
    else {
        addFdToEpoll(connector->epollFd, clientFd, client);
        client->tag = (*jmethods->env)->CallObjectMethod(jmethods->env, jmethods->obj, jmethods->handleNewConnection, (jlong)client, clientFd);
    }
}

static void* epollThread(void* param) {
    XConnectorEpoll* connector = param;
    JMethods* jmethods = &connector->jmethods;
    loadJMethods(jmethods);
    struct epoll_event events[MAX_EVENTS] = {0};

    while (connector->running) {
        int numFds = epoll_wait(connector->epollFd, events, MAX_EVENTS, -1);
        if (numFds < 0) break;
        for (int i = 0; i < numFds; i++) {
            if (events[i].data.ptr == &connector->serverFd) {
                int clientFd = accept(connector->serverFd, NULL, NULL);
                if (clientFd >= 0) XConnectorEpoll_handleNewConnection(connector, clientFd);
            }
            else if (events[i].data.ptr != &connector->shutdownFd &&
                    (events[i].events & EPOLLIN)) {
                ConnectedClient* client = events[i].data.ptr;
                (*jmethods->env)->CallVoidMethod(jmethods->env, jmethods->obj, jmethods->handleExistingConnection, client->tag);
            }
        }
    }

    (*jmethods->env)->CallVoidMethod(jmethods->env, jmethods->obj, jmethods->killAllConnections);
    (*jmethods->jvm)->DetachCurrentThread(jmethods->jvm);
    return NULL;
}

static void XConnectorEpoll_startEpollThread(XConnectorEpoll* connector, bool multithreadedClients) {
    if (connector->running) return;
    connector->running = true;
    connector->multithreadedClients = multithreadedClients;
    pthread_create(&connector->epollThread, NULL, epollThread, connector);
}

static void XConnectorEpoll_stopEpollThread(XConnectorEpoll* connector) {
    if (!connector->running) return;
    connector->running = false;
    requestShutdown(connector->shutdownFd);

    pthread_join(connector->epollThread, NULL);
    connector->epollThread = 0;
}

static void XConnectorEpoll_setMaxConnections(XConnectorEpoll* connector, int maxConnections) {
    if (!connector) return;
    pthread_mutex_lock(&connector->clientsMutex);
    connector->maxConnections = maxConnections > 0 ? maxConnections : 0;
    pthread_mutex_unlock(&connector->clientsMutex);
}

JNIEXPORT void JNICALL
Java_com_winlator_xconnector_XConnectorEpoll_nativeSetMaxConnections(JNIEnv* env, jobject obj,
                                                                    jlong nativePtr, jint maxConnections) {
    XConnectorEpoll_setMaxConnections((XConnectorEpoll*)nativePtr, maxConnections);
}

JNIEXPORT void JNICALL
Java_com_winlator_xconnector_XConnectorEpoll_closeFd(JNIEnv* env, jclass cls, jint fd) {
    CLOSEFD(fd);
}

JNIEXPORT jlong JNICALL
Java_com_winlator_xconnector_XConnectorEpoll_nativeAllocate(JNIEnv* env, jobject obj,
                                                            jstring sockPath) {
    const char* pathPtr = (*env)->GetStringUTFChars(env, sockPath, 0);
    XConnectorEpoll* connector = XConnectorEpoll_allocate(env, obj, pathPtr);

    (*env)->ReleaseStringUTFChars(env, sockPath, pathPtr);
    return (jlong)connector;
}

JNIEXPORT void JNICALL
Java_com_winlator_xconnector_XConnectorEpoll_destroy(JNIEnv *env, jobject obj, jlong nativePtr) {
    XConnectorEpoll_destroy(env, (XConnectorEpoll*)nativePtr);
}

JNIEXPORT void JNICALL
Java_com_winlator_xconnector_XConnectorEpoll_startEpollThread(JNIEnv *env, jobject obj,
                                                              jlong nativePtr, jboolean multithreadedClients) {
    XConnectorEpoll_startEpollThread((XConnectorEpoll*)nativePtr, multithreadedClients);
}

JNIEXPORT void JNICALL
Java_com_winlator_xconnector_XConnectorEpoll_stopEpollThread(JNIEnv *env, jobject obj,
                                                             jlong nativePtr) {
    XConnectorEpoll_stopEpollThread((XConnectorEpoll*)nativePtr);
}

JNIEXPORT void JNICALL
Java_com_winlator_xconnector_XConnectorEpoll_killConnection(JNIEnv *env, jclass obj,
                                                            jlong connectorPtr, jlong clientPtr) {
    XConnectorEpoll_killConnection((XConnectorEpoll*)connectorPtr, (ConnectedClient*)clientPtr);
}
