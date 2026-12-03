package com.keysbook.app

import android.animation.ObjectAnimator
import android.app.Activity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/** Small shared animation helpers so every screen moves the same way. */
object Ui {

    /** Cards rise and fade in one after another. */
    fun staggerIn(views: List<View>, startDelay: Long = 40, step: Long = 55) {
        views.forEachIndexed { i, v ->
            v.alpha = 0f
            v.translationY = v.resources.displayMetrics.density * 24
            v.scaleX = 0.96f; v.scaleY = 0.96f
            v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setStartDelay(startDelay + i * step).setDuration(360)
                .setInterpolator(DecelerateInterpolator(1.6f)).start()
        }
    }

    /** All direct children of [group], in order. */
    fun children(group: ViewGroup): List<View> = (0 until group.childCount).map { group.getChildAt(it) }

    /** Press-down shrink and springy release on touch. */
    fun pressable(v: View) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90)
                    .setStartDelay(0).setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f)
                    .setDuration(260).setStartDelay(0).setInterpolator(OvershootInterpolator(2.5f)).start()
            }
            false
        }
    }

    /** A gentle pulse, e.g. on a status dot. */
    fun pulse(v: View): ObjectAnimator =
        ObjectAnimator.ofFloat(v, "alpha", 1f, 0.35f).apply {
            duration = 900; repeatCount = ObjectAnimator.INFINITE; repeatMode = ObjectAnimator.REVERSE; start()
        }

    /** Slide transition for opening a screen. */
    fun enter(a: Activity) = a.overridePendingTransition(R.anim.slide_in_right, R.anim.fade_out_left)

    /** Slide transition for closing a screen. */
    fun exit(a: Activity) = a.overridePendingTransition(R.anim.slide_in_left, R.anim.fade_out_right)
}
