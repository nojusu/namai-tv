package lt.nojus.namai;

import android.content.Context;
import android.graphics.Rect;
import android.widget.HorizontalScrollView;

/** A row that keeps some room beside the tile the remote is on, so no tile sticks to the screen's edge. */
final class Strip extends HorizontalScrollView {
    private final int room;

    Strip(Context c, int room) {
        super(c);
        this.room = room;
        setHorizontalScrollBarEnabled(false);
        setFocusable(false);
    }

    @Override
    protected int computeScrollDeltaToGetChildRectOnScreen(Rect tile) {
        return super.computeScrollDeltaToGetChildRectOnScreen(
                new Rect(tile.left - room, tile.top, tile.right + room, tile.bottom));
    }
}
