#include <jni.h>
#include <signal.h>
#include <fcntl.h>
#include <unistd.h>
#include <string.h>
#include <stdint.h>
#include <ucontext.h>
#include <pthread.h>
#include <sys/prctl.h>
#include <sys/syscall.h>

/*
 * 极简原生崩溃记录器。
 *
 * 为什么需要它：这台机器上容器启动后整个进程会无声消失 —— 没有 Java 堆栈、
 * 不走 onDestroy、日志停在任意一行。Java 层永远看不到这种情况，
 * 唯一能区分"被 SIGSEGV 打死"和"被系统 SIGKILL 掉"的办法就是在进程里装信号处理器：
 *   - 处理器写了东西  -> 原生崩溃，附带 signal / si_code / 出错地址 / PC
 *   - 处理器什么都没写 -> 进程是被杀掉的（OOM/系统清理），不是崩的
 *
 * 只做记录然后用默认动作重新抛出，不尝试恢复执行。
 */

static int gCrashFd = -1;

static void writeStr(int fd, const char* text) {
    if (fd >= 0 && text != NULL) write(fd, text, strlen(text));
}

static void writeHex(int fd, unsigned long value) {
    char digits[20];
    int count = 0;
    if (value == 0) {
        writeStr(fd, "0x0");
        return;
    }
    while (value > 0 && count < 16) {
        int nibble = (int)(value & 0xF);
        digits[count++] = (char)(nibble < 10 ? ('0' + nibble) : ('a' + nibble - 10));
        value >>= 4;
    }
    char out[18];
    out[0] = '0';
    out[1] = 'x';
    for (int i = 0; i < count; i++) out[2 + i] = digits[count - 1 - i];
    write(gCrashFd, out, 2 + count);
}

static void crashHandler(int signo, siginfo_t* info, void* context) {
    int fd = gCrashFd;
    writeStr(fd, "\n===== native crash =====\nthread=");
    // 注意：bionic 只有 pthread_setname_np，没有 pthread_getname_np（那是 glibc 的）。
    // 取线程名只能走 prctl(PR_GET_NAME)，它在 Android 上一直可用，且是异步信号安全的。
    char threadName[32];
    memset(threadName, 0, sizeof(threadName));
    threadName[0] = '\0';
    if (prctl(PR_GET_NAME, (unsigned long)threadName, 0, 0, 0) == 0) {
        threadName[sizeof(threadName) - 1] = '\0';
        writeStr(fd, threadName);
    }
    writeStr(fd, " tid=");
    writeHex(fd, (unsigned long)syscall(SYS_gettid));
    writeStr(fd, "\nsignal=");
    writeHex(fd, (unsigned long)signo);
    writeStr(fd, " code=");
    writeHex(fd, (unsigned long)(info != NULL ? info->si_code : 0));
    writeStr(fd, " addr=");
    writeHex(fd, (unsigned long)(info != NULL ? (unsigned long)(uintptr_t)info->si_addr : 0));

    if (context != NULL) {
#if defined(__aarch64__)
        ucontext_t* uc = (ucontext_t*)context;
        writeStr(fd, "\npc=");
        writeHex(fd, (unsigned long)uc->uc_mcontext.pc);
        writeStr(fd, " lr=");
        writeHex(fd, (unsigned long)uc->uc_mcontext.regs[30]);
        writeStr(fd, " sp=");
        writeHex(fd, (unsigned long)uc->uc_mcontext.sp);
#elif defined(__arm__)
        ucontext_t* uc = (ucontext_t*)context;
        writeStr(fd, "\npc=");
        writeHex(fd, (unsigned long)uc->uc_mcontext.arm_pc);
        writeStr(fd, " lr=");
        writeHex(fd, (unsigned long)uc->uc_mcontext.arm_lr);
        writeStr(fd, " sp=");
        writeHex(fd, (unsigned long)uc->uc_mcontext.arm_sp);
#endif
    }
    writeStr(fd, "\n");

    // 把内存映射也写下来：pc 落在哪个 .so、偏移多少，一眼就能看出来
    // （libc 的 abort / libart 的 JniAbort / libwinlator 自己的代码，处理方式完全不同）。
    writeStr(fd, "----- maps -----\n");
    int mapsFd = open("/proc/self/maps", O_RDONLY);
    if (mapsFd >= 0) {
        char chunk[1024];
        ssize_t n;
        int total = 0;
        while ((n = read(mapsFd, chunk, sizeof(chunk))) > 0 && total < 262144) {
            write(fd, chunk, (size_t)n);
            total += (int)n;
        }
        close(mapsFd);
    }
    writeStr(fd, "----- maps end -----\n");

    signal(signo, SIG_DFL);
    raise(signo);
    _exit(128 + signo);
}

JNIEXPORT jboolean JNICALL
Java_com_winlator_core_NativeCrashReporter_install(JNIEnv* env, jclass cls, jstring path) {
    if (path == NULL) return JNI_FALSE;
    const char* cpath = (*env)->GetStringUTFChars(env, path, NULL);
    if (cpath == NULL) return JNI_FALSE;

    int fd = open(cpath, O_WRONLY | O_CREAT | O_APPEND, 0644);
    (*env)->ReleaseStringUTFChars(env, path, cpath);
    if (fd < 0) return JNI_FALSE;
    gCrashFd = fd;

    struct sigaction action;
    memset(&action, 0, sizeof(action));
    action.sa_sigaction = crashHandler;
    action.sa_flags = SA_SIGINFO;
    sigemptyset(&action.sa_mask);
    sigaction(SIGSEGV, &action, NULL);
    sigaction(SIGBUS, &action, NULL);
    sigaction(SIGABRT, &action, NULL);
    sigaction(SIGILL, &action, NULL);
    sigaction(SIGFPE, &action, NULL);

    writeStr(fd, "\n[installed] pid=");
    writeHex(fd, (unsigned long)getpid());
    writeStr(fd, "\n");
    return JNI_TRUE;
}
