package com.example.whispersrt

interface SegmentListener {
    fun onSegment(t0: Long, t1: Long, text: ByteArray)
}

object WhisperLib {
    init {
        System.loadLibrary("whisper_jni")
    }

    external fun initContext(modelPath: String): Long
    external fun freeContext(ctx: Long)
    external fun transcribe(
        ctx: Long, pcm: ShortArray, lang: String, threads: Int, listener: SegmentListener
    ): Int
    external fun abort()
}
