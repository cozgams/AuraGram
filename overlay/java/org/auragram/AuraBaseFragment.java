package org.auragram;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UniversalFragment;

/**
 * Shared native Telegram 13.4.6 glass base for every AuraGram screen.
 * Guarantees a crisp frosted top-header fade scrim so scrolled section headers never bleed
 * through or collide with the floating action bar title on low-RAM / non-blur devices.
 */
public abstract class AuraBaseFragment extends UniversalFragment {

    private View topHeaderScrim;

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

    @Override
    public View createView(Context context) {
        AuraConfig.load(context);
        setHasOwnBackground(true);
        View v = super.createView(context);
        if (listView != null) {
            listView.setSections();
            listView.setSectionsDrawBackground(true);
        }
        return v;
    }

    @Override
    protected void onViewCreated(View view) {
        super.onViewCreated(view);
        if (view instanceof FrameLayout && simpleActionBar != null) {
            FrameLayout root = (FrameLayout) view;
            int bg = Theme.getColor(Theme.key_windowBackgroundGray);
            int solid = Color.argb(248, Color.red(bg), Color.green(bg), Color.blue(bg));
            int mid = Color.argb(228, Color.red(bg), Color.green(bg), Color.blue(bg));
            int transparent = Color.argb(0, Color.red(bg), Color.green(bg), Color.blue(bg));

            GradientDrawable fade = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{solid, solid, mid, transparent}
            );
            topHeaderScrim = new View(view.getContext());
            topHeaderScrim.setBackground(fade);
            topHeaderScrim.setClickable(false);
            topHeaderScrim.setFocusable(false);

            int heightPx = AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight() + AndroidUtilities.dp(18);
            int headerIdx = root.indexOfChild(simpleActionBar);
            FrameLayout.LayoutParams lp = LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP);
            lp.height = heightPx;
            if (headerIdx >= 0) {
                root.addView(topHeaderScrim, headerIdx, lp);
            } else {
                root.addView(topHeaderScrim, lp);
            }
        }
    }
}
