package com.adyapan.leaddialer

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import java.util.Date
import java.util.TimeZone
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Lightweight, zero-dependency New Year 2027 Check-In Surprise Celebration.
 *
 * Active window (IST): 1 Jan 2027 – 10 Jan 2027 inclusive.
 * Automatically stops showing from 11 Jan 2027 onwards with no app update needed.
 */
object NewYearCelebrationDialog {

    private data class DailySurprise(val title: String, val message: String)

    private val dailySurprises = listOf(
        DailySurprise("2027 Trailblazer", "New year, new records! Day 1 energy sets the tone for the whole year."),
        DailySurprise("Momentum Maker", "Back at it on Day 2! Consistency turns big goals into easy wins."),
        DailySurprise("Focus Champion", "Every call today brings a fresh opportunity. Keep shining in 2027!"),
        DailySurprise("Rising Star", "You're building an unstoppable streak. Make today count!"),
        DailySurprise("Halfway Hero", "Day 5 of 2027! Great habits built now pay off all year long."),
        DailySurprise("Deal Magnet", "Positive energy wins conversations. Big wins are heading your way!"),
        DailySurprise("Week 1 Warrior", "A full week into 2027! Proud of your dedication and hustle."),
        DailySurprise("Consistency King/Queen", "Champions show up every day — and you just proved it again!"),
        DailySurprise("Rocket Starter", "Almost at the 10-day milestone! Keep that winning smile on."),
        DailySurprise("10-Day Legend", "Final day of the New Year celebration — you crushed the kickoff to 2027!")
    )

    /**
     * Returns true ONLY between 2027-01-01 00:00:00 IST and 2027-01-10 23:59:59 IST.
     */
    fun isActiveWindow(date: Date = Date()): Boolean {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata")).apply { time = date }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) // 0 = January
        val day = cal.get(Calendar.DAY_OF_MONTH)
        return year == 2027 && month == Calendar.JANUARY && day in 1..10
    }

    private fun getDayOfCelebration(date: Date): Int {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata")).apply { time = date }
        return cal.get(Calendar.DAY_OF_MONTH).coerceIn(1, 10)
    }

    fun showIfActive(
        activity: Activity,
        employeeName: String,
        attendanceStatus: String,
        checkInTime: String,
        secureDate: Date
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!isActiveWindow(secureDate)) return

        val dayNum = getDayOfCelebration(secureDate)
        val surprise = dailySurprises[(dayNum - 1).coerceIn(0, dailySurprises.lastIndex)]
        val firstName = employeeName.trim()
            .substringBefore(" ")
            .replaceFirstChar { it.uppercase() }
            .ifBlank { "Champion" }

        val badgeText = when (attendanceStatus) {
            "Present" -> "🏆 2027 Early Bird Champion"
            "Late" -> "⚡ 2027 Comeback Energy"
            else -> "🌟 2027 Fresh Start"
        }
        val badgeColor = when (attendanceStatus) {
            "Present" -> Color.parseColor("#FFD700")
            "Late" -> Color.parseColor("#FBBF24")
            else -> Color.parseColor("#38BDF8")
        }

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val root = FrameLayout(activity).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#B30B1020"))
        }

        // Full-screen confetti overlay (non-touch-blocking)
        val confettiView = ConfettiView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Center dark-gold festive card
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val padH = dp(activity, 24)
            val padV = dp(activity, 26)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#1E1B4B"), Color.parseColor("#0F172A"))
            ).apply {
                cornerRadius = dp(activity, 26).toFloat()
                setStroke(dp(activity, 2), Color.parseColor("#FACC15"))
            }
            elevation = dp(activity, 14).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply {
                val m = dp(activity, 22)
                setMargins(m, m, m, m)
            }
        }

        // Day X of 10 pill
        val dayPill = TextView(activity).apply {
            text = "✨ NEW YEAR SPECIAL • DAY $dayNum/10"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#0F172A"))
            setPadding(dp(activity, 14), dp(activity, 6), dp(activity, 14), dp(activity, 6))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 50).toFloat()
                setColor(Color.parseColor("#FACC15"))
            }
        }

        val titleTv = TextView(activity).apply {
            text = "Happy New Year 2027,\n$firstName! 🎉"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 16) }
        }

        val subTv = TextView(activity).apply {
            text = "Checked in at $checkInTime • $attendanceStatus"
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 6) }
        }

        // Tap-to-open Gift Box section
        val giftContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(activity, 20), dp(activity, 20), dp(activity, 20), dp(activity, 14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 14) }
        }

        val giftEmoji = TextView(activity).apply {
            text = "🎁"
            textSize = 68f
            gravity = Gravity.CENTER
        }
        val giftHint = TextView(activity).apply {
            text = "Tap the gift box to reveal today's surprise!"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FDE047"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 8) }
        }
        giftContainer.addView(giftEmoji)
        giftContainer.addView(giftHint)

        // Hidden Surprise Reveal container
        val revealContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(activity, 16), dp(activity, 16), dp(activity, 16), dp(activity, 16))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 18).toFloat()
                setColor(Color.parseColor("#1AFFFFFF"))
                setStroke(dp(activity, 1), Color.parseColor("#4DFFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 18) }
        }

        val badgeTv = TextView(activity).apply {
            text = badgeText
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(badgeColor)
            gravity = Gravity.CENTER
        }

        val surpriseTitleTv = TextView(activity).apply {
            text = "“${surprise.title}”"
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 8) }
        }

        val surpriseMsgTv = TextView(activity).apply {
            text = surprise.message
            textSize = 13.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            setLineSpacing(4f, 1.15f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 6) }
        }

        revealContainer.addView(badgeTv)
        revealContainer.addView(surpriseTitleTv)
        revealContainer.addView(surpriseMsgTv)

        val closeBtn = Button(activity).apply {
            text = "Let's Crush 2027! 🚀"
            isAllCaps = false
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#0F172A"))
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 14).toFloat()
                setColor(Color.parseColor("#FACC15"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(activity, 50)
            ).apply { topMargin = dp(activity, 18) }
            setOnClickListener {
                try { dialog.dismiss() } catch (_: Exception) {}
            }
        }

        card.addView(dayPill)
        card.addView(titleTv)
        card.addView(subTv)
        card.addView(giftContainer)
        card.addView(revealContainer)
        card.addView(closeBtn)

        root.addView(card)
        root.addView(confettiView)
        dialog.setContentView(root)

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Gentle wiggle animation on the gift box
        val wiggle = ObjectAnimator.ofFloat(giftEmoji, "rotation", -8f, 8f).apply {
            duration = 280L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
        }

        var revealed = false
        giftContainer.setOnClickListener {
            if (revealed) return@setOnClickListener
            revealed = true
            wiggle.cancel()
            giftEmoji.rotation = 0f
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            confettiView.launchBurst()

            giftContainer.visibility = View.GONE
            revealContainer.visibility = View.VISIBLE
            revealContainer.scaleX = 0.7f
            revealContainer.scaleY = 0.7f
            revealContainer.alpha = 0f
            revealContainer.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(420L)
                .setInterpolator(OvershootInterpolator(1.4f))
                .start()

            closeBtn.visibility = View.VISIBLE
            closeBtn.alpha = 0f
            closeBtn.animate().alpha(1f).setStartDelay(180L).setDuration(260L).start()
        }

        // Card pop-in animation
        card.scaleX = 0.8f
        card.scaleY = 0.8f
        card.alpha = 0f

        dialog.setOnDismissListener {
            wiggle.cancel()
            confettiView.stop()
        }

        try {
            dialog.show()
            AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(card, "scaleX", 0.8f, 1f),
                    ObjectAnimator.ofFloat(card, "scaleY", 0.8f, 1f),
                    ObjectAnimator.ofFloat(card, "alpha", 0f, 1f)
                )
                duration = 380L
                interpolator = OvershootInterpolator(1.2f)
                start()
            }
            wiggle.start()
            confettiView.launchBurst()
        } catch (_: Exception) {
            wiggle.cancel()
            confettiView.stop()
        }
    }

    private fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()

    private class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var size: Float,
        var color: Int,
        var rotation: Float,
        var vRot: Float,
        var alpha: Int = 255
    )

    private class ConfettiView(context: Context) : View(context) {
        private val palette = intArrayOf(
            Color.parseColor("#FF6A00"),
            Color.parseColor("#FACC15"),
            Color.parseColor("#22C55E"),
            Color.parseColor("#3B82F6"),
            Color.parseColor("#EC4899"),
            Color.parseColor("#A855F7"),
            Color.WHITE
        )
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val particles = mutableListOf<Particle>()
        private val handler = Handler(Looper.getMainLooper())
        private var running = false

        private val ticker = object : Runnable {
            override fun run() {
                if (!running) return
                val h = height.toFloat().coerceAtLeast(1f)
                val iter = particles.iterator()
                while (iter.hasNext()) {
                    val p = iter.next()
                    p.x += p.vx
                    p.y += p.vy
                    p.vy += 0.35f // gravity
                    p.vx *= 0.985f // air drag
                    p.rotation += p.vRot
                    if (p.y > h * 0.72f) {
                        p.alpha = (p.alpha - 8).coerceAtLeast(0)
                    }
                    if (p.alpha <= 0 || p.y > h + 60f) {
                        iter.remove()
                    }
                }
                invalidate()
                if (particles.isNotEmpty()) {
                    handler.postDelayed(this, 16L)
                } else {
                    running = false
                }
            }
        }

        fun launchBurst() {
            post {
                val cx = (width / 2f).coerceAtLeast(200f)
                val cy = (height * 0.32f).coerceAtLeast(200f)
                for (i in 0 until 75) {
                    val angle = Random.nextDouble(0.0, Math.PI * 2)
                    val speed = Random.nextDouble(4.0, 18.0).toFloat()
                    particles.add(
                        Particle(
                            x = cx + Random.nextFloat() * 40f - 20f,
                            y = cy + Random.nextFloat() * 30f - 15f,
                            vx = (cos(angle) * speed).toFloat(),
                            vy = (sin(angle) * speed).toFloat() - 8f,
                            size = Random.nextFloat() * 10f + 7f,
                            color = palette[Random.nextInt(palette.size)],
                            rotation = Random.nextFloat() * 360f,
                            vRot = Random.nextFloat() * 12f - 6f
                        )
                    )
                }
                if (!running) {
                    running = true
                    handler.post(ticker)
                }
            }
        }

        fun stop() {
            running = false
            handler.removeCallbacks(ticker)
            particles.clear()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            for (p in particles) {
                paint.color = p.color
                paint.alpha = p.alpha
                canvas.save()
                canvas.translate(p.x, p.y)
                canvas.rotate(p.rotation)
                canvas.drawRect(-p.size / 2f, -p.size / 3.5f, p.size / 2f, p.size / 3.5f, paint)
                canvas.restore()
            }
        }
    }
}
