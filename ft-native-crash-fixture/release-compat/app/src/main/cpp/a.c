#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <sys/mman.h>
#include <sys/types.h>
#include <unistd.h>
extern int fixture_b_dispatch(volatile uint8_t *page);
__attribute__((noinline)) static int fixture_a_dispatch(volatile uint8_t *page) {
    int result = fixture_b_dispatch(page);
    __asm__ volatile("" : "+r"(result));
    return result;
}
__attribute__((noinline)) static void *fixture_a_worker(void *page) {
    pthread_setname_np(pthread_self(), "ft-compat-work");
    int result = fixture_a_dispatch(page);
    return (void *)(intptr_t)result;
}
JNIEXPORT jboolean JNICALL Java_com_ft_fixture_nativecompat_Host_runFault(JNIEnv *env, jclass cls) {
    long size = sysconf(_SC_PAGESIZE);
    if (size <= 0) return JNI_FALSE;
    void *page = mmap(NULL, (size_t)size, PROT_READ, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (page == MAP_FAILED) return JNI_FALSE;
    pthread_t worker;
    if (pthread_create(&worker, NULL, fixture_a_worker, page) != 0) {
        munmap(page, (size_t)size);
        return JNI_FALSE;
    }
    pthread_join(worker, NULL);
    munmap(page, (size_t)size);
    return JNI_FALSE;
}
