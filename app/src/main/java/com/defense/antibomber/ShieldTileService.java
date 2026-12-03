package com.defense.antibomber;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.defense.antibomber.diagnostics.DiagnosticsErrorLog;

import org.fossify.messages.R;

public class ShieldTileService extends TileService {
    private static final String LOG_TAG = "ShieldTileService";

    public static void requestSync(Context context) {
        if (context == null) return;
        try {
            Context appContext = context.getApplicationContext();
            if (appContext == null) appContext = context;
            TileService.requestListeningState(appContext, new ComponentName(appContext, ShieldTileService.class));
        } catch (RuntimeException e) {
            DiagnosticsErrorLog.record(LOG_TAG, e);
        }
    }

    private final SharedPreferences.OnSharedPreferenceChangeListener shieldChanged = (prefs, key) -> {
        if (FilterLog.KEY_SHIELD_ENABLED.equals(key)) refreshTile();
    };

    @Override
    public void onStartListening() {
        super.onStartListening();
        settings().registerOnSharedPreferenceChangeListener(shieldChanged);
        refreshTile();
    }

    @Override
    public void onStopListening() {
        settings().unregisterOnSharedPreferenceChangeListener(shieldChanged);
        super.onStopListening();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (isLocked()) unlockAndRun(this::toggleShield);
        else toggleShield();
    }

    private SharedPreferences settings() {
        return getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE);
    }

    private void toggleShield() {
        if (SmsAppRole.isHeld(this)) {
            SharedPreferences prefs = settings();
            boolean enabled = prefs.getBoolean(FilterLog.KEY_SHIELD_ENABLED, false);
            prefs.edit().putBoolean(FilterLog.KEY_SHIELD_ENABLED, !enabled).apply();
        }
        refreshTile();
    }

    private void refreshTile() {
        Tile tile = getQsTile();
        if (tile == null) return;

        boolean available = SmsAppRole.isHeld(this);
        boolean enabled = settings().getBoolean(FilterLog.KEY_SHIELD_ENABLED, false);
        tile.setState(!available ? Tile.STATE_UNAVAILABLE : enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        if (Build.VERSION.SDK_INT >= 29) {
            int subtitle = !available ? R.string.ab_tile_role_required
                    : enabled ? R.string.ab_shield_active : R.string.ab_shield_inactive;
            tile.setSubtitle(getString(subtitle));
        }
        tile.updateTile();
    }
}
