package org.fcitx.fcitx5.android.yurun

import android.content.res.AssetManager

/**
 * JNI bridge to libhccr_jni.so (NCNN INT8 MobileNetV2 trained on CASIA HWDB1.1).
 */
internal object YuRunHccrNative {

    @Volatile
    private var libLoaded = false

    @Volatile
    private var libFailed = false

    fun ensureLibraryLoaded(): Boolean {
        if (libLoaded) return true
        if (libFailed) return false
        synchronized(this) {
            if (libLoaded) return true
            if (libFailed) return false
            return try {
                System.loadLibrary("hccr_jni")
                libLoaded = true
                true
            } catch (_: Throwable) {
                libFailed = true
                false
            }
        }
    }

    @JvmStatic
    external fun nativeInit(assets: AssetManager, param: String, bin: String): Long

    @JvmStatic
    external fun nativePredict(
        handle: Long,
        input: FloatArray,
        outIndices: IntArray,
        outProbabilities: FloatArray,
        requested: Int
    ): Int

    @JvmStatic
    external fun nativeRelease(handle: Long)

    @JvmStatic
    external fun nativePreprocess(
        gray: ByteArray,
        width: Int,
        height: Int,
        output: FloatArray
    ): Boolean
}
