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
        // Drawn over its neighbours at once. Growing the shadow would redraw it on every frame.
        setTranslationZ(focused && !glass ? Ui.dp(getContext(), 8) : focused ? 1 : 0);
        settle(focused ? 120 : 90);
    }

    /** The answer to a press starts when the button goes down, not after it is let go. */
    @Override
    public void setPressed(boolean pressed) {
        boolean changed = pressed != isPressed();
        super.setPressed(pressed);
        if (changed) settle(pressed ? 90 : 150);
    }

    /** Moves from wherever the tile is now, so quick steps with the remote never jump or queue up. */
    private void settle(int ms) {
        float scale = 1;
        if (isFocused()) {
            // Every tile grows by about the same amount, not by the same percentage.
            int size = Math.max(getWidth(), getHeight());
            scale = size == 0 ? 1.05f : Math.min(1.1f, 1 + Ui.dp(getContext(), 9) / (float) size);
        }
        if (isPressed()) scale *= .96f;
        animate().scaleX(scale).scaleY(scale).alpha(1f).translationY(0f)
                .setStartDelay(0).setDuration(ms).setInterpolator(Ui.EASE).start();
    }
}
