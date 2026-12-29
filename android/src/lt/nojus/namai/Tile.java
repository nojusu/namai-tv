package lt.nojus.namai;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.widget.FrameLayout;

/** A focusable card that grows and gets a ring when the remote reaches it. */
class Tile extends FrameLayout {
    private final GradientDrawable fill;
    private final GradientDrawable ring;
    private int color = Ui.CARD;
    private boolean glass;
    private boolean marked;

    Tile(Context c, float radiusDp) {
        super(c);
        float radius = Ui.dp(c, radiusDp);
        fill = Ui.round(color, radius);
        ring = Ui.round(0, radius);
        setBackground(fill);
        Ui.clip(this, radius);
        setFocusable(true);
        setClickable(true);
        setSoundEffectsEnabled(true);
        setForeground(ring);
        if (android.os.Build.VERSION.SDK_INT >= 26) disableDefaultHighlight();
    }

    private void disableDefaultHighlight() {
        try {
            android.view.View.class.getMethod("setDefaultFocusHighlightEnabled", boolean.class).invoke(this, false);
        } catch (ReflectiveOperationException ignored) {
            // Only cosmetic.
        }
    }

    void setColor(int value) {
        color = value;
        fill.setColor(shade(isFocused()));
    }

    /** See-through, for tiles over a picture. */
    void setGlass(int value) {
        glass = true;
        setColor(value);
    }

    /** Belongs to what the remote is on, without being it. */
    void setMarked(boolean value) {
        marked = value;
        fill.setColor(shade(isFocused()));
        outline(isFocused());
    }

    private void outline(boolean focused) {
        ring.setStroke(focused || marked ? Ui.dp(getContext(), focused ? 2.5f : 1.75f) : 0, Ui.accent);
    }

    private int shade(boolean focused) {
        // Over a picture the tile gets darker and colored, never lighter: the text is light, and so can the sky be.
        if (glass && focused) return 0xF2000000 | Ui.container & 0xFFFFFF;
        if (glass && marked) return 0xE0000000 | Ui.mix(Ui.BG, Ui.container, .5f) & 0xFFFFFF;
        return focused ? Ui.mix(color, 0xFFFFFFFF, .10f) : color;
    }

    @Override
    protected void onFocusChanged(boolean focused, int direction, Rect previous) {
        super.onFocusChanged(focused, direction, previous);
        fill.setColor(shade(focused));
        outline(focused);
        animate().scaleX(focused ? 1.07f : 1f).scaleY(focused ? 1.07f : 1f)
                .translationZ(focused && !glass ? Ui.dp(getContext(), 8) : 0)
                .alpha(1f).translationY(0f)
                .setStartDelay(0).setDuration(focused ? 200 : 160).setInterpolator(Ui.EASE).start();
    }

    /** Confirms a press before Home Assistant answers. */
    void pulse() {
        animate().scaleX(.97f).scaleY(.97f).setStartDelay(0).setDuration(90).withEndAction(new Runnable() {
            @Override
            public void run() {
                float s = isFocused() ? 1.07f : 1f;
                animate().scaleX(s).scaleY(s).setDuration(260).setInterpolator(Ui.EASE).start();
            }
        }).start();
    }
}
