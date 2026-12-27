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
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Components.Bulletin;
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
    private View.OnLayoutChangeListener headerScrimLayoutListener;

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    protected boolean useFadeDrawableForActionBar() {
        return false;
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
        if (v != null) {
            ThemeBind.backgroundColor(v, Theme.key_windowBackgroundGray);
        }
        if (listView != null) {
            if (listView.adapter != null) {
                listView.adapter.setApplyBackground(false);
            }
            listView.setSections();
            listView.setSectionsDrawBackground(true);
            listView.setSectionsDrawingMode(RecyclerListView.SectionsDrawingMode.FULL_BACKGROUND);
        }
        Bulletin.addDelegate(this, new Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                return AndroidUtilities.navigationBarHeight;
            }
        });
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
            if (topHeaderScrim != null && topHeaderScrim.getParent() instanceof FrameLayout) {
                ((FrameLayout) topHeaderScrim.getParent()).removeView(topHeaderScrim);
            }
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
            if (headerScrimLayoutListener != null) {
                simpleActionBar.removeOnLayoutChangeListener(headerScrimLayoutListener);
            }
            headerScrimLayoutListener = (v, l, t, r, b, ol, ot, or, ob) -> {
                if (topHeaderScrim == null) return;
                final int want = b + AndroidUtilities.dp(18);
                if (want > AndroidUtilities.dp(40)) {
                    topHeaderScrim.post(() -> {
                        if (topHeaderScrim == null) return;
                        android.view.ViewGroup.LayoutParams p = topHeaderScrim.getLayoutParams();
                        if (p != null && p.height != want) {
                            p.height = want;
                            topHeaderScrim.setLayoutParams(p);
                        }
                    });
                }
            };
            simpleActionBar.addOnLayoutChangeListener(headerScrimLayoutListener);
        }
    }

    /** Re-tints the header scrim after theme / day-night changes. */
    protected void updateHeaderScrimAppearance() {
        if (topHeaderScrim == null) return;
        int bg = Theme.getColor(Theme.key_windowBackgroundGray);
        int solid = Color.argb(248, Color.red(bg), Color.green(bg), Color.blue(bg));
        int mid = Color.argb(228, Color.red(bg), Color.green(bg), Color.blue(bg));
        int transparent = Color.argb(0, Color.red(bg), Color.green(bg), Color.blue(bg));
        topHeaderScrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{solid, solid, mid, transparent}));
    }

    protected void safeUpdateList(boolean animated) {
        if (!isFinished && listView != null && listView.adapter != null && getParentActivity() != null) {
            listView.adapter.update(animated);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        updateHeaderScrimAppearance();
    }

    @Override
    public java.util.ArrayList<org.telegram.ui.ActionBar.ThemeDescription> getThemeDescriptions() {
        java.util.ArrayList<org.telegram.ui.ActionBar.ThemeDescription> list = super.getThemeDescriptions();
        if (list == null) list = new java.util.ArrayList<>();
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::updateHeaderScrimAppearance, Theme.key_windowBackgroundGray));
        return list;
    }

    @Override
    public void onFragmentDestroy() {
        Bulletin.removeDelegate(this);
        if (simpleActionBar != null && headerScrimLayoutListener != null) {
            simpleActionBar.removeOnLayoutChangeListener(headerScrimLayoutListener);
        }
        headerScrimLayoutListener = null;
        topHeaderScrim = null;
        super.onFragmentDestroy();
    }
}
