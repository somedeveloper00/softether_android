#include <arpa/inet.h>
#include <errno.h>
#include <jni.h>
#include <poll.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#define JNI(name) Java_org_softether_android_NativeUdp_##name
#define MAX_PAYLOAD 65507

static int fail(JNIEnv *env, int error) {
    (*env)->ThrowNew(env, (*env)->FindClass(env, "java/io/IOException"), strerror(error));
    return -1;
}

JNIEXPORT jint JNICALL JNI(openSocket)(JNIEnv *env, jobject self) {
    (void)self;
    int fd = socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC | SOCK_NONBLOCK, IPPROTO_UDP);
    if (fd < 0) return fail(env, errno);
    return fd;
}

JNIEXPORT void JNICALL JNI(bindSocket)(JNIEnv *env, jobject self, jint fd) {
    (void)self;
    struct sockaddr_in local = {.sin_family = AF_INET};
    if (bind(fd, (struct sockaddr *)&local, sizeof(local)) < 0) fail(env, errno);
}

JNIEXPORT void JNICALL JNI(sendPacket)(JNIEnv *env, jobject self, jint fd, jbyteArray bytes,
                                      jint offset, jint size, jbyteArray ip, jint port) {
    (void)self;
    if (size < 0 || size > MAX_PAYLOAD || offset < 0 ||
        offset > (*env)->GetArrayLength(env, bytes) - size ||
        (*env)->GetArrayLength(env, ip) != 4 || port < 1 || port > 65535) {
        fail(env, EINVAL);
        return;
    }
    struct sockaddr_in dest = {.sin_family = AF_INET, .sin_port = htons(port)};
    (*env)->GetByteArrayRegion(env, ip, 0, 4, (jbyte *)&dest.sin_addr);
    jbyte data[MAX_PAYLOAD];
    (*env)->GetByteArrayRegion(env, bytes, offset, size, data);
    ssize_t sent;
    do {
        sent = sendto(fd, data, size, 0, (struct sockaddr *)&dest, sizeof(dest));
    } while (sent < 0 && errno == EINTR);
    if (sent < 0 && errno != EAGAIN) fail(env, errno);
}

// A timeout returns zero. Otherwise pack the IPv4 address, port and size in one result.
JNIEXPORT jlong JNICALL JNI(receivePacket)(JNIEnv *env, jobject self, jint fd, jbyteArray bytes,
                                          jint timeout) {
    (void)self;
    struct pollfd pending = {.fd = fd, .events = POLLIN};
    int ready = poll(&pending, 1, timeout);
    if (ready == 0 || (ready < 0 && errno == EINTR)) return 0;
    if (ready < 0) return fail(env, errno);
    struct sockaddr_in src = {0};
    socklen_t len = sizeof(src);
    jbyte data[MAX_PAYLOAD];
    int capacity = (*env)->GetArrayLength(env, bytes);
    if (capacity > MAX_PAYLOAD) capacity = MAX_PAYLOAD;
    ssize_t size = recvfrom(fd, data, capacity, 0, (struct sockaddr *)&src, &len);
    if (size < 0) {
        if (errno == EINTR || errno == EAGAIN) return 0;
        return fail(env, errno);
    }
    (*env)->SetByteArrayRegion(env, bytes, 0, size, data);
    return (jlong)(((uint64_t)ntohl(src.sin_addr.s_addr) << 32) |
                   ((uint64_t)ntohs(src.sin_port) << 16) | (uint16_t)size);
}
