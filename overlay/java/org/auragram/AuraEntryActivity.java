package org.auragram;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.database.Cursor;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lightweight trampoline Activity for:
 *  1. Android "Share to Aura AI" (ACTION_SEND text, URL, image, PDF, or file from any app).
 *  2. Home Screen App Shortcuts (auragram://shortcut/{ai|vault|browser|terminal}).
 */
public class AuraEntryActivity extends Activity {

    private static final String PREFS = "auragram_entry_handoff";
    private static final String KEY_TYPE = "pending_type";
    private static final String KEY_SHORTCUT = "shortcut_target";
    private static final String KEY_TEXT = "share_text";
    private static final String KEY_FILE = "share_file";
    private static final String KEY_MIME = "share_mime";
    private static final String KEY_NAME = "share_name";
    private static final String KEY_ERROR = "share_error";
    private static final String KEY_TS = "pending_ts";

    private static final long MAX_IMAGE_BYTES = 8L * 1024L * 1024L;
    private static final long MAX_FILE_BYTES = 4_500_000L;
    private static final long MAX_HANDOFF_AGE_MS = 60_000L;
    private final AtomicBoolean handoffDone = new AtomicBoolean(false);
    private final AtomicInteger copyGen = new AtomicInteger(0);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handoffDone.set(false);
        handleIntent(intent);
    }

    private void finishTrampoline() {
        if (handoffDone.compareAndSet(false, true)) {
            finish();
            overridePendingTransition(0, 0);
        }
    }

    private void launchMainAndFinish(Context app) {
        if (handoffDone.get() || isFinishing()) {
            finishTrampoline();
            return;
        }
        Intent launch = new Intent(app, LaunchActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(launch);
        } catch (Throwable ignore) {
        }
        finishTrampoline();
    }

    private void handleIntent(Intent intent) {
        final int myGen = copyGen.incrementAndGet();
        if (intent == null) {
            finishTrampoline();
            return;
        }
        String action = intent.getAction();
        Context app = getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences(PREFS, MODE_PRIVATE);
        String prevFile = prefs.getString(KEY_FILE, "");
        if (!TextUtils.isEmpty(prevFile)) {
            deleteCachedSharedFileQuietly(app, prevFile);
        }
        prefs.edit().clear().apply();
        SharedPreferences.Editor ed = prefs.edit().clear();
        boolean hasPayload = false;

        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            Uri uri = intent.getData();
            if ("auragram".equalsIgnoreCase(uri.getScheme()) && "shortcut".equalsIgnoreCase(uri.getHost())) {
                String seg = uri.getLastPathSegment();
                if (!TextUtils.isEmpty(seg)) {
                    ed.putString(KEY_TYPE, "shortcut")
                            .putString(KEY_SHORTCUT, seg.trim().toLowerCase(Locale.US))
                            .putLong(KEY_TS, System.currentTimeMillis());
                    hasPayload = true;
                }
            }
        } else if (Intent.ACTION_SEND.equals(action)) {
            String mime = intent.getType() != null ? intent.getType().trim().toLowerCase(Locale.US) : "";
            String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
            CharSequence sharedCs = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            StringBuilder textSb = new StringBuilder();
            if (!TextUtils.isEmpty(subject)) {
                textSb.append(subject.trim());
            }
            if (!TextUtils.isEmpty(sharedCs)) {
                String raw = sharedCs.toString().trim();
                if (!TextUtils.isEmpty(raw) && !raw.equals(subject)) {
                    if (textSb.length() > 0) textSb.append("\n\n");
                    textSb.append(raw);
                }
            }
            String text = textSb.toString();
            if (text.length() > 16_000) {
                text = text.substring(0, 16_000);
            }

            Uri streamUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (streamUri == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
                ClipData.Item item = intent.getClipData().getItemAt(0);
                if (item != null) {
                    streamUri = item.getUri();
                    if (TextUtils.isEmpty(text) && item.getText() != null) {
                        text = item.getText().toString().trim();
                        if (text.length() > 16_000) text = text.substring(0, 16_000);
                    }
                }
            }
            final String finalText = text;
            final Uri finalStreamUri = streamUri;
            final String finalMime = mime;
            if (finalStreamUri != null) {
                // Keep trampoline alive off the UI thread so FLAG_GRANT_READ_URI_PERMISSION stays valid with zero ANR risk
                Thread copyT = new Thread(() -> {
                    String savedPath = "";
                    String savedMime = finalMime;
                    String savedName = "";
                    String shareError = "";
                    String[] errorOut = new String[1];
                    String[] meta = copySharedStreamToCache(app, finalStreamUri, finalMime, errorOut);
                    if (meta != null) {
                        savedPath = meta[0];
                        savedMime = meta[1];
                        savedName = meta[2];
                    } else if (!TextUtils.isEmpty(errorOut[0])) {
                        shareError = errorOut[0];
                    }
                    if (myGen != copyGen.get() || handoffDone.get() || isFinishing()) {
                        if (!TextUtils.isEmpty(savedPath)) deleteCachedSharedFileQuietly(app, savedPath);
                        return;
                    }
                    final String finalSavedPath = savedPath;
                    final String finalSavedMime = savedMime;
                    final String finalSavedName = savedName;
                    final String finalShareError = shareError;
                    final boolean okPayload = !TextUtils.isEmpty(finalText) || !TextUtils.isEmpty(finalSavedPath) || !TextUtils.isEmpty(finalShareError);
                    runOnUiThread(() -> {
                        if (myGen != copyGen.get() || handoffDone.get() || isFinishing()) {
                            if (!TextUtils.isEmpty(finalSavedPath)) deleteCachedSharedFileQuietly(app, finalSavedPath);
                            return;
                        }
                        if (okPayload) {
                            app.getSharedPreferences(PREFS, MODE_PRIVATE).edit().clear()
                                    .putString(KEY_TYPE, "share")
                                    .putString(KEY_TEXT, finalText)
                                    .putString(KEY_FILE, finalSavedPath)
                                    .putString(KEY_MIME, finalSavedMime)
                                    .putString(KEY_NAME, finalSavedName)
                                    .putString(KEY_ERROR, finalShareError)
                                    .putLong(KEY_TS, System.currentTimeMillis())
                                    .commit();
                            launchMainAndFinish(app);
                        } else {
                            app.getSharedPreferences(PREFS, MODE_PRIVATE).edit().clear().apply();
                            finishTrampoline();
                        }
                    });
                }, "AuraShareCopy");
                copyT.setDaemon(true);
                copyT.start();
                return;
            }
            if (!TextUtils.isEmpty(finalText)) {
                ed.putString(KEY_TYPE, "share")
                        .putString(KEY_TEXT, finalText)
                        .putString(KEY_FILE, "")
                        .putString(KEY_MIME, finalMime)
                        .putString(KEY_NAME, "")
                        .putString(KEY_ERROR, "")
                        .putLong(KEY_TS, System.currentTimeMillis());
                hasPayload = true;
            }
        }

        if (!hasPayload) {
            finishTrampoline();
            return;
        }
        ed.commit();
        launchMainAndFinish(app);
    }

    private static void deleteCachedSharedFileQuietly(Context app, String path) {
        try {
            File pf = new File(path);
            File cacheDir = app.getCacheDir().getCanonicalFile();
            if (pf.exists() && pf.getName().startsWith("aura_shared_")
                    && pf.getCanonicalPath().startsWith(cacheDir.getPath() + File.separator)) {
                pf.delete();
            }
        } catch (Throwable ignore) {
        }
    }

    private static String[] copySharedStreamToCache(Context app, Uri uri, String fallbackMime, String[] errorOut) {
        if (uri == null || !"content".equalsIgnoreCase(uri.getScheme())) {
            if (errorOut != null && errorOut.length > 0) errorOut[0] = "Unsupported shared file URI";
            return null;
        }
        try {
            ContentResolver cr = app.getContentResolver();
            String mime = cr.getType(uri);
            if (TextUtils.isEmpty(mime)) mime = fallbackMime != null ? fallbackMime : "application/octet-stream";
            String name = queryDisplayName(cr, uri);
            if (TextUtils.isEmpty(name)) {
                name = "shared_" + System.currentTimeMillis() + guessExt(mime);
            }
            String safeName = name.replaceAll("[^A-Za-z0-9._-]", "_");
            boolean isImage = mime.toLowerCase(Locale.US).startsWith("image/");
            long cap = isImage ? MAX_IMAGE_BYTES : MAX_FILE_BYTES;
            File out = new File(app.getCacheDir(), "aura_shared_" + System.currentTimeMillis() + "_" + safeName);
            long total = 0L;
            boolean completed = false;
            try (InputStream is = cr.openInputStream(uri)) {
                if (is == null) {
                    if (errorOut != null && errorOut.length > 0) errorOut[0] = "Could not read shared file";
                    return null;
                }
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        total += n;
                        if (total > cap) {
                            if (errorOut != null && errorOut.length > 0) {
                                errorOut[0] = isImage ? "Shared image exceeds 8 MB limit" : "Shared file exceeds 4.5 MB limit";
                            }
                            return null;
                        }
                        fos.write(buf, 0, n);
                    }
                    fos.flush();
                    completed = true;
                }
            } finally {
                if (!completed) {
                    try { if (out.exists()) out.delete(); } catch (Throwable ignore) {}
                }
            }
            if (total <= 0L) {
                try { out.delete(); } catch (Throwable ignore) {}
                if (errorOut != null && errorOut.length > 0) errorOut[0] = "Could not read shared file";
                return null;
            }
            return new String[]{out.getAbsolutePath(), mime, name};
        } catch (Throwable ignore) {
            if (errorOut != null && errorOut.length > 0) errorOut[0] = "Could not read shared file";
            return null;
        }
    }

    private static String queryDisplayName(ContentResolver cr, Uri uri) {
        try (Cursor c = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (!TextUtils.isEmpty(n)) return n.trim();
            }
        } catch (Throwable ignore) {
        }
        return "";
    }

    private static String guessExt(String mime) {
        if (TextUtils.isEmpty(mime)) return ".bin";
        String m = mime.toLowerCase(Locale.US);
        if (m.contains("jpeg") || m.contains("jpg")) return ".jpg";
        if (m.contains("png")) return ".png";
        if (m.contains("webp")) return ".webp";
        if (m.contains("gif")) return ".gif";
        if (m.contains("pdf")) return ".pdf";
        if (m.contains("plain")) return ".txt";
        if (m.contains("json")) return ".json";
        return ".bin";
    }

    public static void publishAppShortcuts(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return;
        try {
            Context app = ctx.getApplicationContext();
            ShortcutManager sm = app.getSystemService(ShortcutManager.class);
            if (sm == null) return;
            ShortcutInfo sAi = buildShortcut(app, "aura_ai", "Aura AI", "Open Aura AI assistant", R.drawable.aura_ic_ai, "ai");
            ShortcutInfo sVault = buildShortcut(app, "aura_vault", "Account Vault", "Switch Telegram accounts", R.drawable.aura_ic_vault, "vault");
            ShortcutInfo sBrowser = buildShortcut(app, "aura_browser", "Cloud Browser", "Open Aura Cloud Browser", R.drawable.aura_ic_globe, "browser");
            ShortcutInfo sTerm = buildShortcut(app, "aura_terminal", "Live Terminal", "Open local & cloud shell", R.drawable.aura_ic_terminal, "terminal");
            sm.setDynamicShortcuts(Arrays.asList(sAi, sVault, sBrowser, sTerm));
        } catch (Throwable ignore) {
        }
    }

    private static ShortcutInfo buildShortcut(Context app, String id, String shortLabel, String longLabel, int iconRes, String target) {
        Intent i = new Intent(app, AuraEntryActivity.class);
        i.setAction(Intent.ACTION_VIEW);
        i.setData(Uri.parse("auragram://shortcut/" + target));
        return new ShortcutInfo.Builder(app, id)
                .setShortLabel(shortLabel)
                .setLongLabel(longLabel)
                .setIcon(Icon.createWithResource(app, iconRes))
                .setIntent(i)
                .build();
    }

    public static void consumePendingAction(LaunchActivity act) {
        if (act == null || act.isFinishing()) return;
        Context app = act.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences(PREFS, MODE_PRIVATE);
        String type = prefs.getString(KEY_TYPE, "");
        if (TextUtils.isEmpty(type)) return;
        long ts = prefs.getLong(KEY_TS, 0L);
        String shortcut = prefs.getString(KEY_SHORTCUT, "");
        String text = prefs.getString(KEY_TEXT, "");
        String filePath = prefs.getString(KEY_FILE, "");
        String fileMime = prefs.getString(KEY_MIME, "");
        String fileName = prefs.getString(KEY_NAME, "");
        String shareError = prefs.getString(KEY_ERROR, "");
        prefs.edit().clear().apply();

        if (System.currentTimeMillis() - ts > MAX_HANDOFF_AGE_MS) {
            if (!TextUtils.isEmpty(filePath)) {
                deleteCachedSharedFileQuietly(app, filePath);
            }
            return;
        }

        AndroidUtilities.runOnUIThread(() -> {
            if (act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
            try {
                if ("shortcut".equals(type)) {
                    if ("vault".equals(shortcut)) {
                        act.presentFragment(new AuraAccountVaultActivity());
                    } else if ("browser".equals(shortcut)) {
                        AuraCloudBrowserEngine.openOrReuseBrowserOnMain(act, act, "", true);
                    } else if ("terminal".equals(shortcut)) {
                        act.presentFragment(new AuraTerminalActivity());
                    } else {
                        Bundle b = new Bundle();
                        b.putBoolean("hasMainTabs", false);
                        act.presentFragment(new AuraAiChatFragment(b));
                    }
                } else if ("share".equals(type)) {
                    Bundle b = new Bundle();
                    b.putBoolean("hasMainTabs", false);
                    if (!TextUtils.isEmpty(text)) b.putString("initialPrompt", text);
                    if (!TextUtils.isEmpty(filePath)) {
                        b.putString("sharedFilePath", filePath);
                        b.putString("sharedFileMime", fileMime);
                        b.putString("sharedFileName", fileName);
                    }
                    if (!TextUtils.isEmpty(shareError)) {
                        b.putString("shareError", shareError);
                    }
                    act.presentFragment(new AuraAiChatFragment(b));
                }
            } catch (Throwable ignore) {
            }
        }, 260);
    }
}
