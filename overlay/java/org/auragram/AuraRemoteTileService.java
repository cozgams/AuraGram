package org.auragram;

import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import androidx.annotation.RequiresApi;

import org.telegram.messenger.R;

/**
 * Android Quick Settings Tile (v20):
 * Lets you toggle AuraGram Remote AI Control (Cloudflare Global MCP + Local MCP) ON/OFF
 * from the Android notification shade with 1 tap from anywhere on your phone.
 */
@RequiresApi(api = Build.VERSION_CODES.N)
public class AuraRemoteTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTileState();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (isLocked()) {
            unlockAndRun(this::toggleAndUpdate);
        } else {
            toggleAndUpdate();
        }
    }

    private void toggleAndUpdate() {
        if (AuraRemoteControl.isRunning()) {
            AuraRemoteControl.stop();
        } else {
            AuraRemoteControl.start(getApplicationContext());
        }
        updateTileState();
    }

    private void updateTileState() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean on = AuraRemoteControl.isRunning();
        tile.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel("Aura Remote AI");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.setSubtitle(on ? "Online (MCP)" : "Off");
        }
        try {
            tile.setIcon(Icon.createWithResource(this, R.drawable.aura_ic_remote));
        } catch (Throwable ignore) {
        }
        tile.updateTile();
    }
}
