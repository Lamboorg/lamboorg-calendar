package com.lamboorg.calendar.util

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.lamboorg.calendar.R

/** The little "ding" when you tick off a task. Loaded once, plays instantly. */
object Ding {
    private var pool: SoundPool? = null
    private var soundId = 0
    private var loaded = false

    fun preload(context: Context) {
        if (pool != null) return
        val p = SoundPool.Builder()
            .setMaxStreams(2)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .build()
        p.setOnLoadCompleteListener { _, _, status -> loaded = status == 0 }
        soundId = p.load(context.applicationContext, R.raw.ding, 1)
        pool = p
    }

    fun play(context: Context) {
        preload(context)
        if (loaded) pool?.play(soundId, 0.8f, 0.8f, 1, 0, 1f)
    }
}
