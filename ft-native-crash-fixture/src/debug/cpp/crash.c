#include <jni.h>
#include <stdlib.h>

JNIEXPORT void JNICALL
Java_com_ft_fixture_nativecrash_CrashActivity_triggerNativeCrash(JNIEnv *env, jclass activity) {
    abort();
}
