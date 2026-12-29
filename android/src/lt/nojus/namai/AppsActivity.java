package lt.nojus.namai;

import android.app.Activity;
import android.os.Bundle;
import android.widget.GridLayout;
import android.widget.ScrollView;

/** Every installed TV app. */
public class AppsActivity extends Activity {
    private static final int COLUMNS = 5;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(Ui.background(this));
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(Ui.dp(this, 42), Ui.dp(this, 36), Ui.dp(this, 42), Ui.dp(this, 36));
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(COLUMNS);
        grid.setClipChildren(false);
        scroll.addView(grid);
        int index = 0;
        for (Apps.App app : Apps.load(this).values()) {
            Tile tile = Apps.tile(this, app);
            GridLayout.LayoutParams p = new GridLayout.LayoutParams();
            p.width = Ui.dp(this, 160);
            p.height = Ui.dp(this, 90);
            int m = Ui.dp(this, 7);
            p.setMargins(m, m, m, m);
            grid.addView(tile, p);
            Ui.rise(tile, index);
            if (index++ == 0) tile.requestFocus();
        }
        setContentView(scroll);
    }

    @Override
    protected void onStop() {
        super.onStop();
        finish();
    }
}
