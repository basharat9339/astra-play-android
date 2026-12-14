package com.basharat.astraplay;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import java.util.Locale;

/**
 * Netflix-style progress line for the movie player.
 * Slim when idle; when the remote is on it, it thickens, shows a glowing knob,
 * and Left / Right move a preview point with a time bubble. The video jumps once you stop pressing.
 * Developed by Basharat Ahmad Hassan.
 */
public class SeekLine extends View {
    public interface Listener {
        /** user finished choosing a new position */
        void onSeek(long ms);
        /** user is choosing (scrubbing) */
        void onScrub();
    }

    private static final int ACCENT = 0xFF8B5CF6, ACCENT_2 = 0xFF22D3EE;

    private long duration, position, buffered;
    private long scrub = -1;
    private float f;              // 0 = idle, 1 = focused
    private float knobPulse;      // small bounce on each step
    private ValueAnimator focusAnim, pulseAnim;
    private Listener listener;

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint buf = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint played = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ghost = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubble = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubbleText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Runnable commit = this::commitScrub;

    public SeekLine(Context c) {
        super(c);
        setFocusable(true);
        setClickable(true);
        track.setColor(0x47FFFFFF);
        buf.setColor(0x6BFFFFFF);
        knob.setColor(Color.WHITE);
        glow.setColor(0x558B5CF6);
        ghost.setColor(0xCCFFFFFF);
        bubble.setColor(0xF0FFFFFF);
        bubbleText.setColor(0xFF0B0B12);
        bubbleText.setTypeface(Typeface.DEFAULT_BOLD);
        bubbleText.setTextSize(sp(13));
        bubbleText.setTextAlign(Paint.Align.CENTER);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    private float dp(float v) { return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }
    private float sp(float v) { return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics()); }

    public void setListener(Listener l) { listener = l; }

    public void setProgress(long pos, long dur) {
        position = Math.max(0, pos);
        duration = Math.max(0, dur);
        if (scrub < 0) invalidate();
    }

    public void setBuffered(long ms) { buffered = ms; }

    public boolean isScrubbing() { return scrub >= 0; }

    public long scrubTime() { return scrub >= 0 ? scrub : position; }

    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(MeasureSpec.getSize(w), (int) dp(58));
    }

    @Override
    protected void onFocusChanged(boolean gain, int dir, android.graphics.Rect prev) {
        super.onFocusChanged(gain, dir, prev);
        if (focusAnim != null) focusAnim.cancel();
        focusAnim = ValueAnimator.ofFloat(f, gain ? 1f : 0f);
        focusAnim.setDuration(220);
        focusAnim.setInterpolator(new DecelerateInterpolator(2f));
        focusAnim.addUpdateListener(a -> { f = (float) a.getAnimatedValue(); invalidate(); });
        focusAnim.start();
        if (!gain && scrub >= 0) commitScrub();
    }

    /** Remote: one step back / forward. Holding the button makes the steps bigger. */
    public void step(int dir, int repeat) {
        if (duration <= 0) return;
        long stepMs = repeat < 4 ? 10_000 : repeat < 12 ? 30_000 : repeat < 24 ? 60_000 : 120_000;
        long base = scrub >= 0 ? scrub : position;
        scrub = Math.max(0, Math.min(duration - 1000, base + dir * stepMs));
        pulse();
        removeCallbacks(commit);
        postDelayed(commit, 750);
        if (listener != null) listener.onScrub();
        invalidate();
    }

    public void commitScrub() {
        removeCallbacks(commit);
        if (scrub < 0) return;
        long target = scrub;
        position = target;
        scrub = -1;
        invalidate();
        if (listener != null) listener.onSeek(target);
    }

    private void pulse() {
        if (pulseAnim != null) pulseAnim.cancel();
        pulseAnim = ValueAnimator.ofFloat(1f, 0f);
        pulseAnim.setDuration(260);
        pulseAnim.addUpdateListener(a -> { knobPulse = (float) a.getAnimatedValue(); invalidate(); });
        pulseAnim.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (duration <= 0) return false;
        float left = getPaddingLeft() + dp(10), right = getWidth() - getPaddingRight() - dp(10);
        float x = Math.max(left, Math.min(right, e.getX()));
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                scrub = (long) ((x - left) / (right - left) * duration);
                if (listener != null) listener.onScrub();
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                commitScrub();
                return true;
            case MotionEvent.ACTION_CANCEL:
                scrub = -1;
                invalidate();
                return true;
        }
        return super.onTouchEvent(e);
    }

    static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec) : String.format(Locale.US, "%d:%02d", m, sec);
    }

    @Override
    protected void onDraw(Canvas c) {
        float left = getPaddingLeft() + dp(10), right = getWidth() - getPaddingRight() - dp(10);
        float w = Math.max(1, right - left);
        float cy = getHeight() - dp(16);
        float th = dp(3) + dp(3) * f;          // 3dp idle → 6dp focused
        float rad = th / 2f;

        // track
        r.set(left, cy - rad, right, cy + rad);
        c.drawRoundRect(r, rad, rad, track);

        if (duration <= 0) return;
        float px = left + w * Math.min(1f, position / (float) duration);
        float bx = left + w * Math.min(1f, Math.max(position, buffered) / (float) duration);
        float sx = scrub >= 0 ? left + w * Math.min(1f, scrub / (float) duration) : px;

        // buffered (lighter)
        if (bx > px) { r.set(px - rad, cy - rad, bx, cy + rad); c.drawRoundRect(r, rad, rad, buf); }

        // played part, gradient
        float end = scrub >= 0 ? Math.min(px, sx) : px;
        if (end > left) {
            played.setShader(new LinearGradient(left, 0, Math.max(left + 1, end), 0, ACCENT, ACCENT_2, Shader.TileMode.CLAMP));
            r.set(left, cy - rad, end, cy + rad);
            c.drawRoundRect(r, rad, rad, played);
        }
        // while choosing: the stretch between the current point and the new point
        if (scrub >= 0 && Math.abs(sx - px) > 1) {
            r.set(Math.min(px, sx), cy - rad, Math.max(px, sx), cy + rad);
            c.drawRoundRect(r, rad, rad, ghost);
        }

        // knob with glow (only when focused / scrubbing)
        float k = Math.max(f, scrub >= 0 ? 1f : 0f);
        if (k > 0.01f) {
            float kr = dp(8) * k + dp(2.5f) * knobPulse;
            glow.setAlpha((int) (110 * k));
            c.drawCircle(sx, cy, kr + dp(7) * k, glow);
            c.drawCircle(sx, cy, kr, knob);
        }

        // time bubble above the new point
        if (scrub >= 0) {
            String t = fmt(scrub);
            float tw = bubbleText.measureText(t) + dp(18);
            float bh = dp(24);
            float bxl = Math.max(0, Math.min(getWidth() - tw, sx - tw / 2f));
            float top = cy - dp(14) - bh - dp(4);
            r.set(bxl, top, bxl + tw, top + bh);
            c.drawRoundRect(r, dp(7), dp(7), bubble);
            Paint.FontMetrics fm = bubbleText.getFontMetrics();
            c.drawText(t, bxl + tw / 2f, top + bh / 2f - (fm.ascent + fm.descent) / 2f, bubbleText);
        }
    }
}
