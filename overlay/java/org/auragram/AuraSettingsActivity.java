package org.auragram;

import android.content.Context;
import android.view.View;

import org.telegram.messenger.R;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.SettingsActivity;

import java.util.ArrayList;

/**
 * Categorized AuraGram Settings Hub using official Telegram 13.4.6 UniversalFragment
 * with floating glass header, rounded white section cards, and native squircle icons.
 */
public class AuraSettingsActivity extends UniversalFragment {

    private static final int ID_GENERAL = 1;
    private static final int ID_VAULT = 2;
    private static final int ID_CACHE = 3;
    private static final int ID_PRIVACY_PERF = 4;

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
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        return v;
    }

    @Override
    protected CharSequence getTitle() {
        return "AuraGram Settings";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        int totalAccounts = ctx != null ? AuraVaultManager.loadAccounts(ctx).size() : 0;

        items.add(UItem.asHeader("Categories"));
        items.add(SettingsActivity.SettingCell.Factory.of(
                ID_GENERAL,
                IconBackgroundColors.BLUE.top,
                IconBackgroundColors.BLUE.bottom,
                R.drawable.settings_chat,
                "General",
                "Translator, Connection, Profile ID & Chats"
        ));
        items.add(SettingsActivity.SettingCell.Factory.of(
                ID_VAULT,
                IconBackgroundColors.CYAN.top,
                IconBackgroundColors.CYAN.bottom,
                R.drawable.settings_account,
                "Account Vault",
                totalAccounts + " accounts · max " + AuraConfig.maxActiveSlots + " active · Export/Import"
        ));
        items.add(SettingsActivity.SettingCell.Factory.of(
                ID_CACHE,
                IconBackgroundColors.BLUE_DEEP.top,
                IconBackgroundColors.BLUE_DEEP.bottom,
                R.drawable.settings_data,
                "Cache & Auto-Clean",
                "Separate per-account cache · " + (AuraConfig.globalCacheLimitMb > 0 ? AuraConfig.globalCacheLimitMb + " MB guard" : "No limit")
        ));
        items.add(SettingsActivity.SettingCell.Factory.of(
                ID_PRIVACY_PERF,
                IconBackgroundColors.GREEN.top,
                IconBackgroundColors.GREEN.bottom,
                R.drawable.settings_power,
                "Performance & Privacy",
                "4/64 Low-RAM Turbo, Ad-Free, Ghost & Anti-Delete"
        ));
        items.add(UItem.asShadow("AuraGram v13.4.6 · Based on Official Telegram Android\nDesigned for 100+ isolated accounts on 4 GB RAM / 64 GB storage devices."));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        switch (item.id) {
            case ID_GENERAL:
                presentFragment(new AuraGeneralSettingsActivity());
                break;
            case ID_VAULT:
                presentFragment(new AuraAccountVaultActivity());
                break;
            case ID_CACHE:
                presentFragment(new AuraCacheManagerActivity());
                break;
            case ID_PRIVACY_PERF:
                presentFragment(new AuraPrivacyPerfActivity());
                break;
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
