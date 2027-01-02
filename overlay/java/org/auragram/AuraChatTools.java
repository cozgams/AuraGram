package org.auragram;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.text.style.URLSpan;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.TranslateAlert2;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * Nagram / Nekogram Chat Utilities for AuraGram:
 * - Real Inline (in-message) & Popup translator bridge using AuraTranslator
 * - Exact Message Details inspector (Message ID, Chat/Bot API ID, Sender, Local/UTC timestamps, Media/DC info)
 * - Quick Repeat (+1) cleanly supporting text + media messages
 * - Export visible chat messages to timestamped .txt and share via FileProvider
 */
public final class AuraChatTools {

    private static final int MAX_INLINE_KEYS = 512;
    private static final int MAX_DELETED_KEYS = 2000;
    private static final String DELETED_PREFS = "auragram_deleted_msgs";
    private static final String DELETED_KEYS_PREF = "keys_csv";
    private static final Set<String> INLINE_TRANSLATED_KEYS = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> INLINE_HIDDEN_KEYS = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> DELETED_MSG_KEYS = Collections.synchronizedSet(new LinkedHashSet<>());
    private static volatile boolean deletedKeysLoaded = false;

    private static void ensureDeletedLoaded() {
        if (deletedKeysLoaded) return;
        synchronized (DELETED_MSG_KEYS) {
            if (deletedKeysLoaded) return;
            try {
                Context app = ApplicationLoader.applicationContext;
                if (app != null) {
                    String csv = app.getSharedPreferences(DELETED_PREFS, Context.MODE_PRIVATE).getString(DELETED_KEYS_PREF, "");
                    if (!TextUtils.isEmpty(csv)) {
                        for (String tok : csv.split(",")) {
                            if (!TextUtils.isEmpty(tok)) DELETED_MSG_KEYS.add(tok);
                        }
                    }
                }
            } catch (Throwable ignore) {
            }
            deletedKeysLoaded = true;
        }
    }

    /**
     * Records remotely deleted message IDs when Anti-Delete is enabled so AuraGram can
     * display a subtle "deleted" badge next to the timestamp (AyuGram / Nagram style).
     */
    private static String deletedOwnerKey(int account) {
        try {
            long uid = org.telegram.messenger.UserConfig.getInstance(account).getClientUserId();
            if (uid > 0) return "u" + uid;
        } catch (Throwable ignore) {
        }
        return "s" + account;
    }

    public static void markMessagesDeleted(int account, long dialogId, java.util.List<Integer> msgIds) {
        if (msgIds == null || msgIds.isEmpty()) return;
        ensureDeletedLoaded();
        String ownerKey = deletedOwnerKey(account);
        boolean changed = false;
        synchronized (DELETED_MSG_KEYS) {
            for (Integer id : msgIds) {
                if (id == null || id <= 0) continue;
                String k = ownerKey + ":" + dialogId + ":" + id;
                if (DELETED_MSG_KEYS.add(k)) {
                    changed = true;
                }
            }
            while (DELETED_MSG_KEYS.size() > MAX_DELETED_KEYS) {
                java.util.Iterator<String> it = DELETED_MSG_KEYS.iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                } else {
                    break;
                }
            }
            if (changed) {
                try {
                    Context app = ApplicationLoader.applicationContext;
                    if (app != null) {
                        StringBuilder sb = new StringBuilder();
                        for (String k : DELETED_MSG_KEYS) {
                            if (sb.length() > 0) sb.append(',');
                            sb.append(k);
                        }
                        app.getSharedPreferences(DELETED_PREFS, Context.MODE_PRIVATE)
                                .edit().putString(DELETED_KEYS_PREF, sb.toString()).apply();
                    }
                } catch (Throwable ignore) {
                }
            }
        }
        if (changed) {
            AndroidUtilities.runOnUIThread(() -> {
                try {
                    NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_ALL, "aura_deleted");
                } catch (Throwable ignore) {
                }
            });
        }
    }

    public static boolean isMessageDeleted(MessageObject msg) {
        if (msg == null || msg.messageOwner == null || !AuraConfig.keepDeletedMessages) return false;
        ensureDeletedLoaded();
        if (DELETED_MSG_KEYS.isEmpty()) return false;
        int id = msg.getId();
        if (id <= 0) return false;
        long keyDialog = (msg.messageOwner.peer_id instanceof TLRPC.TL_peerChannel) ? msg.getDialogId() : 0L;
        return DELETED_MSG_KEYS.contains(deletedOwnerKey(msg.currentAccount) + ":" + keyDialog + ":" + id);
    }

    public static String formatTimeWithDeletedBadge(MessageObject current, String baseTime) {
        if (TextUtils.isEmpty(baseTime) || !isMessageDeleted(current)) return baseTime;
        if (baseTime.startsWith("deleted ")) return baseTime;
        return "deleted " + baseTime;
    }

    private AuraChatTools() {
    }

    private static String msgKey(MessageObject msg) {
        if (msg == null) return "";
        return msg.currentAccount + "_" + msg.getDialogId() + "_" + msg.getId();
    }

    public static boolean isInlineTranslated(MessageObject msg) {
        if (msg == null) return false;
        String k = msgKey(msg);
        if (INLINE_HIDDEN_KEYS.contains(k)) return false;
        if (INLINE_TRANSLATED_KEYS.contains(k)) return true;
        return msg.messageOwner != null
                && msg.messageOwner.translatedText != null
                && msg.messageOwner.translatedToLanguage != null
                && msg.messageOwner.translatedToLanguage.startsWith("aura:");
    }

    /**
     * Executes message translation using AuraConfig.translatorType:
     *   0 = In message (inline inside message bubble, toggleable back to original)
     *   1 = Popup (TranslateAlert2 modal sheet)
     * Returns true if a modal popup opened (so caller should keep dim until dismissed), false if inline.
     */
    public static boolean translateMessage(
            final ChatActivity chat,
            final int currentAccount,
            final MessageObject msg,
            final MessageObject.GroupedMessages group,
            final String fromLang,
            final String toLang,
            final boolean noforwards,
            final Utilities.CallbackReturn<URLSpan, Boolean> onLinkPress,
            final Runnable onDismiss) {
        if (chat == null || msg == null || chat.getParentActivity() == null) return false;
        final Context ctx = chat.getParentActivity();
        CharSequence seq = msg.getMessageTextToTranslate(group, null);
        if (TextUtils.isEmpty(seq)) seq = msg.messageText;
        if (TextUtils.isEmpty(seq) && msg.messageOwner != null) seq = msg.messageOwner.message;
        final String text = seq != null ? seq.toString() : "";
        if (TextUtils.isEmpty(text.trim())) {
            AuraUiHelper.showInfoBulletin(chat, "No text to translate in this message");
            return false;
        }
        final String resolvedTo = AuraTranslator.resolveTargetLanguage(toLang);
        final String resolvedFrom = !TextUtils.isEmpty(fromLang) ? fromLang : "auto";

        // In-message inline translation (toggle back to original if already inline-translated, even when Popup mode is active)
        if (msg.messageOwner != null && isInlineTranslated(msg) && msg.translated) {
            final String key = msgKey(msg);
            INLINE_TRANSLATED_KEYS.remove(key);
            synchronized (INLINE_HIDDEN_KEYS) {
                if (INLINE_HIDDEN_KEYS.size() >= MAX_INLINE_KEYS) {
                    java.util.Iterator<String> it = INLINE_HIDDEN_KEYS.iterator();
                    if (it.hasNext()) { it.next(); it.remove(); }
                }
                INLINE_HIDDEN_KEYS.add(key);
            }
            msg.messageOwner.translatedText = null;
            msg.messageOwner.translatedToLanguage = null;
            try {
                MessagesStorage.getInstance(currentAccount).updateMessageCustomParams(msg.getDialogId(), msg.messageOwner);
            } catch (Throwable ignore) {
            }
            NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.messageTranslated, msg);
            if (msg.translated) {
                msg.updateTranslation(true);
            }
            return false;
        }

        if (AuraConfig.translatorType == 1) {
            ArrayList<TLRPC.MessageEntity> entities = (msg.messageOwner != null && msg.messageOwner.entities != null)
                    ? new ArrayList<>(msg.messageOwner.entities) : null;
            TLRPC.InputPeer peer = MessagesController.getInstance(currentAccount).getInputPeer(msg.getDialogId());
            TranslateAlert2 alert = TranslateAlert2.showAlert(
                    ctx,
                    chat,
                    currentAccount,
                    peer,
                    msg.getId(),
                    msg.summarized,
                    "auto".equals(resolvedFrom) ? "und" : resolvedFrom,
                    resolvedTo,
                    seq,
                    entities,
                    noforwards,
                    onLinkPress,
                    onDismiss
            );
            if (onDismiss != null) {
                alert.setDimBehind(false);
            }
            return true;
        }

        if (msg.messageOwner == null) return false;
        final String key = msgKey(msg);

        NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.messageTranslating, msg);
        if (AuraConfig.translatorProvider == AuraTranslator.PROVIDER_TELEGRAM) {
            TLRPC.InputPeer peer = MessagesController.getInstance(currentAccount).getInputPeer(msg.getDialogId());
            TLRPC.TL_messages_translateText req = new TLRPC.TL_messages_translateText();
            if (peer != null) {
                req.flags |= 1;
                req.peer = peer;
                req.id.add(msg.getId());
            } else {
                req.flags |= 2;
                TLRPC.TL_textWithEntities srcTw = new TLRPC.TL_textWithEntities();
                srcTw.text = text;
                if (msg.messageOwner != null && msg.messageOwner.entities != null) {
                    srcTw.entities = new ArrayList<>(msg.messageOwner.entities);
                }
                req.text.add(srcTw);
            }
            String tgLang = resolvedTo.split("[-_]")[0];
            if ("nb".equals(tgLang)) tgLang = "no";
            req.to_lang = tgLang;
            ConnectionsManager.getInstance(currentAccount).sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
                if (res instanceof TLRPC.TL_messages_translateResult
                        && !((TLRPC.TL_messages_translateResult) res).result.isEmpty()
                        && ((TLRPC.TL_messages_translateResult) res).result.get(0) != null
                        && !TextUtils.isEmpty(((TLRPC.TL_messages_translateResult) res).result.get(0).text)) {
                    TLRPC.TL_textWithEntities outTw = ((TLRPC.TL_messages_translateResult) res).result.get(0);
                    if (AuraConfig.translatorWithOriginal && !outTw.text.trim().equalsIgnoreCase(text.trim())) {
                        TLRPC.TL_textWithEntities combined = new TLRPC.TL_textWithEntities();
                        combined.text = text + "\n\n" + outTw.text;
                        outTw = combined;
                    }
                    deliverInlineTranslation(chat, currentAccount, msg, key, resolvedTo, outTw, null, false);
                } else {
                    AuraTranslator.translateManual(text, resolvedFrom, resolvedTo, (translated, rateErr) -> AndroidUtilities.runOnUIThread(() ->
                            deliverInlineTranslation(chat, currentAccount, msg, key, resolvedTo, null, translated, Boolean.TRUE.equals(rateErr))));
                }
            }));
            return false;
        }
        AuraTranslator.translateManual(text, resolvedFrom, resolvedTo, (translated, err) -> AndroidUtilities.runOnUIThread(() ->
                deliverInlineTranslation(chat, currentAccount, msg, key, resolvedTo, null, translated, Boolean.TRUE.equals(err))));
        return false;
    }

    private static void deliverInlineTranslation(
            ChatActivity chat,
            int currentAccount,
            MessageObject msg,
            String key,
            String resolvedTo,
            TLRPC.TL_textWithEntities prebuiltTw,
            String translated,
            boolean err) {
        if (prebuiltTw != null || (!TextUtils.isEmpty(translated) && !err)) {
            TLRPC.TL_textWithEntities tw = prebuiltTw;
            if (tw == null) {
                tw = new TLRPC.TL_textWithEntities();
                tw.text = translated;
            }
            msg.messageOwner.translatedText = tw;
            msg.messageOwner.translatedToLanguage = "aura:" + resolvedTo;
            INLINE_HIDDEN_KEYS.remove(key);
            synchronized (INLINE_TRANSLATED_KEYS) {
                if (INLINE_TRANSLATED_KEYS.size() >= MAX_INLINE_KEYS) {
                    java.util.Iterator<String> it = INLINE_TRANSLATED_KEYS.iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
                INLINE_TRANSLATED_KEYS.add(key);
            }
            try {
                MessagesStorage.getInstance(currentAccount).updateMessageCustomParams(msg.getDialogId(), msg.messageOwner);
            } catch (Throwable ignore) {
            }
            NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.messageTranslated, msg);
            if (!msg.translated) {
                msg.updateTranslation(true);
            }
        } else {
            NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.messageTranslated, msg);
            Context host = chat != null ? chat.getParentActivity() : null;
            if (host != null) {
                AuraUiHelper.showErrorBulletin(chat, !TextUtils.isEmpty(translated) ? translated : "Translation unavailable");
            }
        }
    }

    public static void showMessageDetailsDialog(BaseFragment fragment, int currentAccount, MessageObject msg) {
        if (fragment == null || msg == null || fragment.getParentActivity() == null) return;
        Context ctx = fragment.getParentActivity();
        MessagesController mc = MessagesController.getInstance(currentAccount);

        long dialogId = msg.getDialogId();
        long senderId = msg.getSenderId();
        String senderName = "";
        String senderUser = "";
        if (senderId > 0) {
            TLRPC.User u = mc.getUser(senderId);
            if (u != null) {
                senderName = UserObject.getUserName(u);
                if (!TextUtils.isEmpty(u.username)) senderUser = "@" + u.username;
            }
        } else if (senderId < 0) {
            TLRPC.Chat c = mc.getChat(-senderId);
            if (c != null) {
                senderName = c.title != null ? c.title : "";
                if (!TextUtils.isEmpty(c.username)) senderUser = "@" + c.username;
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Message ID: ").append(msg.getId()).append("\n");
        sb.append("Dialog ID (Telegram): ").append(dialogId).append("\n");
        if (dialogId < 0) {
            TLRPC.Chat c = mc.getChat(-dialogId);
            String botId = (c != null && ChatObject.isChannel(c)) ? ("-100" + (-dialogId)) : String.valueOf(dialogId);
            sb.append("Dialog ID (Bot API): ").append(botId).append("\n");
        }
        sb.append("Sender ID: ").append(senderId);
        if (!TextUtils.isEmpty(senderName)) sb.append(" · ").append(senderName);
        if (!TextUtils.isEmpty(senderUser)) sb.append(" (").append(senderUser).append(")");
        sb.append("\n");

        if (msg.messageOwner != null && msg.messageOwner.date > 0) {
            long ms = msg.messageOwner.date * 1000L;
            SimpleDateFormat localFmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US);
            SimpleDateFormat utcFmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US);
            utcFmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            sb.append("Sent (Local): ").append(localFmt.format(new Date(ms))).append("\n");
            sb.append("Sent (UTC): ").append(utcFmt.format(new Date(ms))).append("\n");
            if (msg.messageOwner.edit_date > 0) {
                sb.append("Edited: ").append(localFmt.format(new Date(msg.messageOwner.edit_date * 1000L))).append("\n");
            }
            if (msg.messageOwner.fwd_from != null) {
                String fromName = !TextUtils.isEmpty(msg.messageOwner.fwd_from.from_name) ? msg.messageOwner.fwd_from.from_name : "Forwarded message";
                sb.append("Forwarded from: ").append(fromName);
                if (msg.messageOwner.fwd_from.date > 0) {
                    sb.append(" (").append(localFmt.format(new Date(msg.messageOwner.fwd_from.date * 1000L))).append(")");
                }
                sb.append("\n");
            }
        }

        TLRPC.Document doc = msg.getDocument();
        if (doc != null) {
            String docName = msg.getDocumentName();
            if (!TextUtils.isEmpty(docName)) sb.append("File: ").append(docName).append("\n");
            if (!TextUtils.isEmpty(doc.mime_type)) sb.append("MIME Type: ").append(doc.mime_type).append("\n");
            if (doc.size > 0) sb.append("Size: ").append(AuraCacheManager.formatBytes(doc.size)).append("\n");
            if (doc.dc_id > 0) sb.append("Media DC: DC").append(doc.dc_id).append("\n");
        } else if (msg.messageOwner != null && msg.messageOwner.media != null && msg.messageOwner.media.photo != null) {
            long sz = msg.getSize();
            if (sz > 0) sb.append("Photo Size: ").append(AuraCacheManager.formatBytes(sz)).append("\n");
            if (msg.messageOwner.media.photo.dc_id > 0) {
                sb.append("Media DC: DC").append(msg.messageOwner.media.photo.dc_id).append("\n");
            }
        }
        if (msg.messageOwner != null && !TextUtils.isEmpty(msg.messageOwner.originalLanguage)) {
            sb.append("Detected Lang: ").append(msg.messageOwner.originalLanguage).append("\n");
        }
        if (isMessageDeleted(msg)) {
            sb.append("Status: Deleted remotely (preserved locally)\n");
        }

        final String details = sb.toString().trim();
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Message Details");
        b.setMessage(details);
        b.setPositiveButton("Copy", (d, w) -> {
            AuraWebAppHelper.copyToClipboard(ctx, "Message Details", details);
            AuraUiHelper.showCopyBulletin(fragment, "Copied message details");
        });
        b.setNegativeButton("Close", null);
        fragment.showDialog(b.create());
    }

    public static void repeatMessage(ChatActivity chat, int currentAccount, MessageObject msg) {
        if (chat == null || msg == null || chat.getParentActivity() == null) return;
        Context ctx = chat.getParentActivity();
        long dialogId = chat.getDialogId();
        SendMessagesHelper smh = SendMessagesHelper.getInstance(currentAccount);
        MessageObject topMsg = chat.getThreadMessage();
        try {
            if (msg.type == MessageObject.TYPE_TEXT && msg.messageOwner != null && !TextUtils.isEmpty(msg.messageOwner.message)
                    && (msg.messageOwner.media == null || msg.messageOwner.media instanceof TLRPC.TL_messageMediaEmpty || msg.messageOwner.media instanceof TLRPC.TL_messageMediaWebPage)) {
                smh.sendMessage(SendMessagesHelper.SendMessageParams.of(
                        msg.messageOwner.message, dialogId, null, topMsg, null,
                        true, msg.messageOwner.entities != null ? new ArrayList<>(msg.messageOwner.entities) : null, null, null, true, 0, 0, null, false));
            } else {
                ArrayList<MessageObject> arr = new ArrayList<>();
                arr.add(msg);
                smh.sendMessage(arr, dialogId, AuraConfig.forwardNoQuote, false, true, 0, topMsg, -1, 0);
            }
            AuraUiHelper.showSuccessBulletin(chat, "Repeated (+1)");
        } catch (Throwable e) {
            AuraUiHelper.showErrorBulletin(chat, "Could not repeat message");
        }
    }

    public static void exportVisibleChat(ChatActivity chat, int currentAccount) {
        if (chat == null || chat.getParentActivity() == null) return;
        Context ctx = chat.getParentActivity();
        ArrayList<MessageObject> msgs = chat.messages;
        if (msgs == null || msgs.isEmpty()) {
            AuraUiHelper.showInfoBulletin(chat, "No loaded messages to export yet");
            return;
        }
        long dialogId = chat.getDialogId();
        MessagesController mc = MessagesController.getInstance(currentAccount);
        String chatTitle = "chat_" + dialogId;
        if (dialogId > 0) {
            TLRPC.User u = mc.getUser(dialogId);
            if (u != null) chatTitle = UserObject.getUserName(u);
        } else {
            TLRPC.Chat c = mc.getChat(-dialogId);
            if (c != null && !TextUtils.isEmpty(c.title)) chatTitle = c.title;
        }

        // ChatActivity.messages holds newest at index 0 -> iterate oldest-to-newest up to 500
        int count = Math.min(500, msgs.size());
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("AuraGram Chat Export: ").append(chatTitle).append(" (dialogId=").append(dialogId).append(")\n");
        sb.append("Exported: ").append(fmt.format(new Date())).append(" · Messages: ").append(count).append("\n");
        sb.append("============================================================\n\n");

        for (int i = count - 1; i >= 0; i--) {
            MessageObject m = msgs.get(i);
            if (m == null || m.type < 0) continue;
            String ts = m.messageOwner != null && m.messageOwner.date > 0
                    ? fmt.format(new Date(m.messageOwner.date * 1000L))
                    : "";
            long sid = m.getSenderId();
            String sender = String.valueOf(sid);
            if (sid > 0) {
                TLRPC.User u = mc.getUser(sid);
                if (u != null) sender = UserObject.getUserName(u);
            } else if (sid < 0) {
                TLRPC.Chat c = mc.getChat(-sid);
                if (c != null && !TextUtils.isEmpty(c.title)) sender = c.title;
            }
            CharSequence body = m.messageText;
            if (TextUtils.isEmpty(body) && m.messageOwner != null) body = m.messageOwner.message;
            if (TextUtils.isEmpty(body) && m.caption != null) body = m.caption;
            if (TextUtils.isEmpty(body) && m.getDocument() != null) {
                String dn = m.getDocumentName();
                body = !TextUtils.isEmpty(dn) ? ("[File: " + dn + "]") : "[Media]";
            }
            if (TextUtils.isEmpty(body)) continue;
            sb.append("[").append(ts).append("] ").append(sender).append(": ").append(body).append("\n");
        }

        final String exportText = sb.toString();
        final String titleFinal = chatTitle;
        final Context app = ctx.getApplicationContext();
        Thread exportThread = new Thread(() -> {
            try {
                File cacheDir = new File(app.getFilesDir(), "cache");
                if (!cacheDir.exists()) cacheDir.mkdirs();
                File outFile = new File(cacheDir, "auragram_chat_" + dialogId + "_" + System.currentTimeMillis() + ".txt");
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(exportText.getBytes(StandardCharsets.UTF_8));
                }
                File[] oldExports = cacheDir.listFiles((dir, name) -> name != null && name.startsWith("auragram_chat_") && name.endsWith(".txt"));
                if (oldExports != null && oldExports.length > 10) {
                    Arrays.sort(oldExports, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                    for (int i = 10; i < oldExports.length; i++) {
                        try {
                            oldExports[i].delete();
                        } catch (Throwable ignore) {
                        }
                    }
                }
                try {
                    File kFile = new File(AuraAppKnowledge.getKnowledgeDir(app), "chat_" + dialogId + ".txt");
                    AuraAiWorkspace.writeTextRaw(kFile, exportText);
                } catch (Throwable ignore) {
                }
                AndroidUtilities.runOnUIThread(() -> {
                    android.app.Activity act = chat.getParentActivity();
                    if (act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
                        return;
                    }
                    try {
                        Uri uri = FileProvider.getUriForFile(act, ApplicationLoader.getApplicationId() + ".provider", outFile);
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType("text/plain");
                        send.putExtra(Intent.EXTRA_STREAM, uri);
                        send.putExtra(Intent.EXTRA_SUBJECT, "AuraGram Chat Export · " + titleFinal);
                        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        act.startActivity(Intent.createChooser(send, "Share Chat Export"));
                    } catch (Throwable e) {
                        AuraUiHelper.showSuccessBulletin(chat, "Saved export: " + outFile.getName());
                    }
                });
            } catch (Throwable e) {
                AndroidUtilities.runOnUIThread(() -> {
                    android.app.Activity act = chat.getParentActivity();
                    if (act != null && !act.isFinishing() && (android.os.Build.VERSION.SDK_INT < 17 || !act.isDestroyed())) {
                        AuraUiHelper.showErrorBulletin(chat, "Could not export chat");
                    }
                });
            }
        }, "AuraChatExport");
        exportThread.setDaemon(true);
        exportThread.start();
    }

    /**
     * Transcribes any voice message, video note, or audio file cleanly via on-device TinyASR
     * (offline-first when a pack is downloaded), Cloudflare Whisper (free, 0-key), or Groq Whisper.
     */
    public static void transcribeVoiceMessage(final ChatActivity chat, final int currentAccount, final MessageObject msg) {
        if (chat == null || msg == null || chat.getParentActivity() == null || msg.messageOwner == null) return;
        final Context ctx = chat.getParentActivity();
        File f = FileLoader.getInstance(currentAccount).getPathToMessage(msg.messageOwner);
        if (f == null || !f.exists() || f.length() == 0L) {
            TLRPC.Document doc = msg.getDocument();
            if (doc != null) {
                FileLoader.getInstance(currentAccount).loadFile(doc, msg, FileLoader.PRIORITY_HIGH, 0);
            }
            AuraUiHelper.showInfoBulletin(chat, "Downloading audio \u2014 tap Transcribe again in a moment");
            return;
        }
        final boolean offlineReady = AuraAiKeyRouter.hasOfflineTinyAsrPack();
        final long maxBytes = offlineReady ? 25_000_000L : 3_500_000L;
        if (f.length() > maxBytes) {
            AuraUiHelper.showInfoBulletin(chat, offlineReady
                    ? "Audio exceeds 25 MB limit"
                    : "Audio exceeds 3.5 MB cloud limit \u2014 download an offline TinyASR pack for larger files");
            return;
        }
        AuraUiHelper.showInfoBulletin(chat, offlineReady ? "Transcribing offline with TinyASR..." : "Transcribing audio...");
        final Context app = ctx.getApplicationContext();
        final File targetFile = f;
        Thread t = new Thread(() -> {
            String raw = AuraAiKeyRouter.transcribeAudioFile(app, targetFile, "");
            AndroidUtilities.runOnUIThread(() -> {
                android.app.Activity act = chat.getParentActivity();
                if (act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
                    return;
                }
                if (TextUtils.isEmpty(raw) || raw.startsWith("ERROR:")) {
                    AuraUiHelper.showErrorBulletin(chat, TextUtils.isEmpty(raw) ? "Transcription failed" : raw);
                    return;
                }
                final String clean = raw.replaceFirst("^\\[[^\\]]+\\]\\s*", "").trim();
                AlertDialog.Builder b = new AlertDialog.Builder(act);
                b.setTitle(raw.startsWith("[On-Device TinyASR]") ? "Voice Transcription (Offline TinyASR)" : "Voice Transcription (Free AI)");
                b.setMessage(raw);
                b.setPositiveButton("Copy", (d, w) -> {
                    AuraWebAppHelper.copyToClipboard(act, "Transcription", clean);
                    AuraUiHelper.showCopyBulletin(chat, "Copied transcription");
                });
                b.setNeutralButton("Ask Aura AI", (d, w) ->
                        AuraAiChatFragment.openWithContext(chat, "Help me with this voice transcription:\n\n" + clean));
                b.setNegativeButton("Close", null);
                chat.showDialog(b.create());
            });
        }, "AuraVoiceTranscribe");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Copies a downloaded photo message to the Android clipboard via FileProvider URI
     * so users can paste images directly into other chats or apps (ExteraGram / Nagram feature).
     */
    public static void copyPhotoToClipboard(ChatActivity chat, int currentAccount, MessageObject msg) {
        if (chat == null || msg == null || chat.getParentActivity() == null || msg.messageOwner == null) return;
        Context ctx = chat.getParentActivity();
        try {
            File f = FileLoader.getInstance(currentAccount).getPathToMessage(msg.messageOwner);
            if (f == null || !f.exists() || f.length() == 0L) {
                if (msg.photoThumbs != null && !msg.photoThumbs.isEmpty()) {
                    TLRPC.PhotoSize best = FileLoader.getClosestPhotoSizeWithSize(msg.photoThumbs, 1280);
                    if (best != null) {
                        FileLoader.getInstance(currentAccount).loadFile(
                                org.telegram.messenger.ImageLocation.getForObject(best, msg.photoThumbsObject),
                                msg, "jpg", FileLoader.PRIORITY_HIGH, 0);
                    }
                }
                AuraUiHelper.showInfoBulletin(chat, "Downloading photo \u2014 tap Copy Photo again in a moment");
                return;
            }
            final File srcFile = f;
            final Context appCtx = ctx.getApplicationContext();
            Thread copyThread = new Thread(() -> {
                try {
                    Uri uri;
                    try {
                        uri = FileProvider.getUriForFile(appCtx, ApplicationLoader.getApplicationId() + ".provider", srcFile);
                    } catch (IllegalArgumentException ex) {
                        File cacheDir = new File(appCtx.getFilesDir(), "cache");
                        if (!cacheDir.exists()) cacheDir.mkdirs();
                        File copyFile = new File(cacheDir, "auragram_clip_photo.jpg");
                        try (java.io.FileInputStream fis = new java.io.FileInputStream(srcFile);
                             FileOutputStream fos = new FileOutputStream(copyFile)) {
                            byte[] buf = new byte[16384];
                            int n;
                            while ((n = fis.read(buf)) > 0) {
                                fos.write(buf, 0, n);
                            }
                        }
                        uri = FileProvider.getUriForFile(appCtx, ApplicationLoader.getApplicationId() + ".provider", copyFile);
                    }
                    final Uri finalUri = uri;
                    AndroidUtilities.runOnUIThread(() -> {
                        android.app.Activity act = chat.getParentActivity();
                        if (act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
                            return;
                        }
                        android.content.ClipboardManager cm = (android.content.ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            android.content.ClipData clip = android.content.ClipData.newUri(act.getContentResolver(), "Photo", finalUri);
                            cm.setPrimaryClip(clip);
                            AuraUiHelper.showSuccessBulletin(chat, "Photo copied to clipboard");
                        }
                    });
                } catch (Throwable e) {
                    AndroidUtilities.runOnUIThread(() -> {
                        android.app.Activity act = chat.getParentActivity();
                        if (act != null && !act.isFinishing() && (android.os.Build.VERSION.SDK_INT < 17 || !act.isDestroyed())) {
                            AuraUiHelper.showErrorBulletin(chat, "Could not copy photo");
                        }
                    });
                }
            }, "AuraCopyPhoto");
            copyThread.setDaemon(true);
            copyThread.start();
        } catch (Throwable e) {
            AuraUiHelper.showErrorBulletin(chat, "Could not copy photo");
        }
    }

    /**
     * Jumps straight to the earliest existing message in any DM, group, or channel
     * (Nekogram / Nagram / Cherrygram "Jump to First Message").
     */
    private static boolean isHostDead(ChatActivity chat) {
        if (chat == null) return true;
        android.app.Activity act = chat.getParentActivity();
        return act == null || act.isFinishing()
                || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed());
    }

    public static void jumpToFirstMessage(ChatActivity chat, int currentAccount, long dialogId) {
        if (chat == null || chat.getParentActivity() == null) return;
        TLRPC.InputPeer peer = MessagesController.getInstance(currentAccount).getInputPeer(dialogId);
        if (peer == null) {
            chat.scrollToMessageId(1, 0, false, 0, true, 0);
            return;
        }
        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = peer;
        req.offset_id = 1;
        req.add_offset = -1;
        req.limit = 1;
        ConnectionsManager.getInstance(currentAccount).sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            if (isHostDead(chat)) return;
            int targetId = 1;
            if (res instanceof TLRPC.messages_Messages) {
                ArrayList<TLRPC.Message> list = ((TLRPC.messages_Messages) res).messages;
                if (list != null && !list.isEmpty() && list.get(0) != null && list.get(0).id > 0) {
                    targetId = list.get(0).id;
                }
            }
            chat.scrollToMessageId(targetId, 0, false, 0, true, 0);
        }));
    }

    /**
     * Copies a chat's public https://t.me/<username> link or formatted Telegram / Bot API ID.
     */
    public static void copyChatLinkOrId(ChatActivity chat, int currentAccount, long dialogId) {
        if (chat == null || chat.getParentActivity() == null) return;
        Context ctx = chat.getParentActivity();
        MessagesController mc = MessagesController.getInstance(currentAccount);
        String copyText = null;
        String label = "Chat ID";
        if (dialogId > 0) {
            TLRPC.User u = mc.getUser(dialogId);
            if (u != null && !TextUtils.isEmpty(u.username)) {
                copyText = "https://t.me/" + u.username;
                label = "Link";
            } else {
                copyText = String.valueOf(dialogId);
            }
        } else if (dialogId < 0) {
            TLRPC.Chat c = mc.getChat(-dialogId);
            if (c != null && !TextUtils.isEmpty(c.username)) {
                copyText = "https://t.me/" + c.username;
                label = "Link";
            } else if (c != null && ChatObject.isChannel(c) && AuraConfig.chatIdDisplayMode == 2) {
                copyText = "-100" + (-dialogId);
            } else {
                copyText = String.valueOf(dialogId);
            }
        }
        if (!TextUtils.isEmpty(copyText)) {
            AuraWebAppHelper.copyToClipboard(ctx, label, copyText);
            AuraUiHelper.showSuccessBulletin(chat, "Copied " + label + ": " + copyText);
        }
    }

    /**
     * Deletes all of the current user's own messages in a supergroup (Nagram / Nekogram feature),
     * falling back cleanly to loaded own messages if server restricts participant history deletion.
     */
    public static void confirmDeleteMyMessages(ChatActivity chat, int currentAccount, TLRPC.Chat currentChat) {
        if (chat == null || currentChat == null || chat.getParentActivity() == null) return;
        Context ctx = chat.getParentActivity();
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Delete My Messages");
        b.setMessage("Permanently delete your messages in " + (!TextUtils.isEmpty(currentChat.title) ? currentChat.title : "this group") + "?");
        b.setPositiveButton("Delete All", (d, w) -> deleteMyMessagesPass(chat, currentAccount, currentChat, 0));
        b.setNegativeButton("Cancel", null);
        AlertDialog dlg = b.create();
        chat.showDialog(dlg);
        android.view.View pos = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (pos instanceof android.widget.TextView) ((android.widget.TextView) pos).setTextColor(0xFFE53935);
    }

    private static void deleteMyMessagesPass(ChatActivity chat, int currentAccount, TLRPC.Chat currentChat, int pass) {
        if (pass >= 10 || chat == null || currentChat == null) return;
        long selfId = org.telegram.messenger.UserConfig.getInstance(currentAccount).getClientUserId();
        TLRPC.TL_channels_deleteParticipantHistory req = new TLRPC.TL_channels_deleteParticipantHistory();
        req.channel = MessagesController.getInputChannel(currentChat);
        req.participant = MessagesController.getInstance(currentAccount).getInputPeer(selfId);
        ConnectionsManager.getInstance(currentAccount).sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            if (isHostDead(chat)) return;
            if (err == null && res instanceof TLRPC.TL_messages_affectedHistory) {
                TLRPC.TL_messages_affectedHistory ah = (TLRPC.TL_messages_affectedHistory) res;
                if (ah.offset > 0) {
                    deleteMyMessagesPass(chat, currentAccount, currentChat, pass + 1);
                } else {
                    AuraUiHelper.showSuccessBulletin(chat, "Deleted your messages in this group");
                }
            } else {
                // Fallback for non-admin members: delete loaded own messages cleanly
                ArrayList<Integer> ownIds = new ArrayList<>();
                if (chat.messages != null) {
                    for (MessageObject m : chat.messages) {
                        if (m != null && m.getId() > 0 && m.getSenderId() == selfId) {
                            ownIds.add(m.getId());
                            if (ownIds.size() >= 100) break;
                        }
                    }
                }
                if (!ownIds.isEmpty()) {
                    MessagesController.getInstance(currentAccount).deleteMessages(ownIds, null, null, chat.getDialogId(), 0, true, 0);
                    AuraUiHelper.showSuccessBulletin(chat, "Deleted " + ownIds.size() + " of your loaded messages");
                } else {
                    AuraUiHelper.showErrorBulletin(chat, friendlyRpcError(err, "No own messages found to delete"));
                }
            }
        }));
    }

    /**
     * Outgoing "Translate Input / Translate & Send" sheet triggered by long-pressing Send
     * in any chat (Nagram / Nekogram signature feature).
     */
    public static void showOutgoingTranslateSheet(
            final ChatActivity chat,
            final org.telegram.ui.Components.ChatActivityEnterView enterView,
            final Runnable onSendAfterTranslate) {
        if (chat == null || enterView == null || chat.getParentActivity() == null) return;
        final Context ctx = chat.getParentActivity();
        CharSequence rawSeq = enterView.getFieldText();
        final String sourceText = rawSeq != null ? rawSeq.toString().trim() : "";
        if (TextUtils.isEmpty(sourceText)) {
            AuraUiHelper.showInfoBulletin(chat, "Type a message first to translate");
            return;
        }
        try {
            AndroidUtilities.hideKeyboard(enterView);
            android.app.Activity act = chat.getParentActivity();
            if (act != null && act.getCurrentFocus() != null) {
                AndroidUtilities.hideKeyboard(act.getCurrentFocus());
            }
        } catch (Throwable ignore) {
        }
        AndroidUtilities.runOnUIThread(() -> {
            if (isHostDead(chat)) return;
            AuraConfig.ensureLoaded();
        final String[] pickedLang = new String[]{
                !TextUtils.isEmpty(AuraConfig.outgoingTranslateLang) ? AuraConfig.outgoingTranslateLang : "en"
        };

        String preview = sourceText.length() > 90 ? (sourceText.substring(0, 87) + "...") : sourceText;
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, "Translate Outgoing Message", "Provider: " + AuraTranslator.getProviderName(AuraConfig.translatorProvider) + " · \"" + preview + "\"");

        android.widget.ScrollView scroll = new android.widget.ScrollView(ctx);
        android.widget.LinearLayout col = new android.widget.LinearLayout(ctx);
        col.setOrientation(android.widget.LinearLayout.VERTICAL);
        scroll.addView(col, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        int maxH = Math.min(AndroidUtilities.dp(320), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.48f));
        root.addView(scroll, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        root.setFlexChild(scroll, maxH);

        android.widget.LinearLayout btnRow = new android.widget.LinearLayout(ctx);
        btnRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, AndroidUtilities.dp(12), 0, AndroidUtilities.dp(4));

        android.widget.TextView replaceBtn = new android.widget.TextView(ctx);
        replaceBtn.setText("Replace Input");
        replaceBtn.setGravity(android.view.Gravity.CENTER);
        replaceBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        replaceBtn.setTypeface(AndroidUtilities.bold());
        replaceBtn.setTextColor(AuraUiHelper.accentBlue());
        replaceBtn.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 12));
        replaceBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12));
        android.widget.LinearLayout.LayoutParams rLp = new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        rLp.rightMargin = AndroidUtilities.dp(8);
        btnRow.addView(replaceBtn, rLp);

        android.widget.TextView sendBtn = new android.widget.TextView(ctx);
        sendBtn.setText("Translate & Send");
        sendBtn.setGravity(android.view.Gravity.CENTER);
        sendBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        sendBtn.setTypeface(AndroidUtilities.bold());
        sendBtn.setTextColor(0xFFFFFFFF);
        sendBtn.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.accentBlue(), 0, 12));
        sendBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12));
        btnRow.addView(sendBtn, new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(btnRow, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));

        final org.telegram.ui.ActionBar.BottomSheet sheet = new org.telegram.ui.ActionBar.BottomSheet.Builder(ctx, false)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(root)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, scroll, true);

        final ArrayList<android.widget.TextView> nameViews = new ArrayList<>();
        final ArrayList<android.widget.TextView> badgeViews = new ArrayList<>();
        final ArrayList<String> codes = new ArrayList<>();

        Runnable refreshSelection = () -> {
            for (int i = 0; i < codes.size(); i++) {
                boolean sel = codes.get(i).equalsIgnoreCase(pickedLang[0]);
                nameViews.get(i).setTypeface(sel ? AndroidUtilities.bold() : android.graphics.Typeface.DEFAULT);
                nameViews.get(i).setTextColor(sel ? AuraUiHelper.accentBlue() : AuraUiHelper.textPrimary());
                String c = codes.get(i).toUpperCase(Locale.US);
                badgeViews.get(i).setText(sel ? (c + " \u2713") : c);
                badgeViews.get(i).setTextColor(sel ? AuraUiHelper.softBlueText() : AuraUiHelper.textSecondary());
                if (sel) {
                    badgeViews.get(i).setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 8));
                    badgeViews.get(i).setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(3), AndroidUtilities.dp(8), AndroidUtilities.dp(3));
                } else {
                    badgeViews.get(i).setBackground(null);
                    badgeViews.get(i).setPadding(0, 0, 0, 0);
                }
            }
        };

        for (int i = 1; i < AuraTranslator.LANG_NAMES.length; i++) {
            final String code = AuraTranslator.LANG_CODES[i];
            codes.add(code);
            android.widget.LinearLayout row = new android.widget.LinearLayout(ctx);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10));
            row.setBackground(org.telegram.ui.ActionBar.Theme.createSelectorDrawable(
                    org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_listSelector), 2));

            android.widget.TextView nameTv = new android.widget.TextView(ctx);
            nameTv.setText(AuraTranslator.LANG_NAMES[i]);
            nameTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15);
            row.addView(nameTv, new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            nameViews.add(nameTv);

            android.widget.TextView badge = new android.widget.TextView(ctx);
            badge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            badge.setTypeface(AndroidUtilities.bold());
            row.addView(badge);
            badgeViews.add(badge);

            row.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                pickedLang[0] = code;
                AuraConfig.setString(AuraConfig.KEY_OUTGOING_TRANSLATE_LANG, code);
                refreshSelection.run();
            });
            col.addView(row);
        }
        refreshSelection.run();

        Utilities.Callback<Boolean> runOutgoing = (autoSend) -> {
            final String targetCode = pickedLang[0];
            AuraConfig.setString(AuraConfig.KEY_OUTGOING_TRANSLATE_LANG, targetCode);
            sheet.dismiss();
            AuraUiHelper.showInfoBulletin(chat, "Translating to " + AuraTranslator.getLanguageDisplayName(targetCode) + "...");
            final Runnable fallbackTranslate = () -> AuraTranslator.translateOutgoing(sourceText, targetCode, (translated, err) -> {
                if (isHostDead(chat)) return;
                if (TextUtils.isEmpty(translated) || Boolean.TRUE.equals(err)) {
                    AuraUiHelper.showErrorBulletin(chat, "Translation failed \u2014 try another provider");
                    return;
                }
                CharSequence curCs = enterView.getFieldText();
                String curDraft = curCs != null ? curCs.toString().trim() : "";
                if (!sourceText.equals(curDraft)) {
                    AuraWebAppHelper.copyToClipboard(ctx, "Translation", translated);
                    AuraUiHelper.showInfoBulletin(chat, "Draft changed \u2014 translation copied");
                    return;
                }
                enterView.setFieldText(translated);
                if (Boolean.TRUE.equals(autoSend) && onSendAfterTranslate != null) {
                    onSendAfterTranslate.run();
                } else {
                    AuraUiHelper.showSuccessBulletin(chat, "Translated input to " + AuraTranslator.getLanguageDisplayName(targetCode));
                }
            });
            if (AuraConfig.translatorProvider == AuraTranslator.PROVIDER_TELEGRAM) {
                TLRPC.TL_messages_translateText req = new TLRPC.TL_messages_translateText();
                req.flags |= 2;
                TLRPC.TL_textWithEntities srcTw = new TLRPC.TL_textWithEntities();
                srcTw.text = sourceText;
                req.text.add(srcTw);
                String tgLang = targetCode.split("[-_]")[0];
                if ("nb".equals(tgLang)) tgLang = "no";
                req.to_lang = tgLang;
                ConnectionsManager.getInstance(chat.getCurrentAccount()).sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
                    if (isHostDead(chat)) return;
                    if (res instanceof TLRPC.TL_messages_translateResult
                            && !((TLRPC.TL_messages_translateResult) res).result.isEmpty()
                            && ((TLRPC.TL_messages_translateResult) res).result.get(0) != null
                            && !TextUtils.isEmpty(((TLRPC.TL_messages_translateResult) res).result.get(0).text)) {
                        String translated = ((TLRPC.TL_messages_translateResult) res).result.get(0).text;
                        CharSequence curCs = enterView.getFieldText();
                        String curDraft = curCs != null ? curCs.toString().trim() : "";
                        if (!sourceText.equals(curDraft)) {
                            AuraWebAppHelper.copyToClipboard(ctx, "Translation", translated);
                            AuraUiHelper.showInfoBulletin(chat, "Draft changed \u2014 translation copied");
                            return;
                        }
                        enterView.setFieldText(translated);
                        if (Boolean.TRUE.equals(autoSend) && onSendAfterTranslate != null) {
                            onSendAfterTranslate.run();
                        } else {
                            AuraUiHelper.showSuccessBulletin(chat, "Translated input to " + AuraTranslator.getLanguageDisplayName(targetCode));
                        }
                    } else {
                        fallbackTranslate.run();
                    }
                }));
            } else {
                fallbackTranslate.run();
            }
        };

        replaceBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            runOutgoing.run(false);
        });
        sendBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            runOutgoing.run(true);
        });
        chat.showDialog(sheet);
        }, 180);
    }

    private static String friendlyRpcError(TLRPC.TL_error err, String fallback) {
        String txt = (err != null && err.text != null) ? err.text : "";
        if (txt.contains("CHAT_ADMIN_REQUIRED")) return "Admin permission required to delete others' messages.";
        if (txt.contains("CHANNEL_PRIVATE")) return "This channel or group is private or unavailable.";
        if (txt.startsWith("FLOOD_WAIT_")) return "Telegram rate limit active — please wait and try again.";
        if (txt.contains("ACCESS_TOKEN_INVALID")) return "Invalid bot token — copy the exact token from @BotFather.";
        if (txt.contains("AUTH_TOKEN_EXPIRED")) return "Login token expired — please try again.";
        return fallback;
    }

    public static boolean confirmSendBypass = false;

    /**
     * Optional confirmation guardrail before sending a sticker or GIF (Cherrygram / Nekogram feature).
     */
    public static void confirmSendMediaIfEnabled(Context ctx, String kind, Runnable onConfirm) {
        if (onConfirm == null) return;
        AuraConfig.ensureLoaded();
        if (!AuraConfig.confirmSendSticker || ctx == null) {
            onConfirm.run();
            return;
        }
        try {
            if (ctx instanceof android.app.Activity) {
                android.app.Activity act = (android.app.Activity) ctx;
                if (act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
                    return;
                }
            }
            AlertDialog.Builder b = new AlertDialog.Builder(ctx);
            b.setTitle("Send " + kind + "?");
            b.setMessage("Confirm sending this " + kind.toLowerCase(Locale.US) + " to the chat.");
            b.setPositiveButton("Send", (d, w) -> onConfirm.run());
            b.setNegativeButton("Cancel", null);
            b.show();
        } catch (Throwable ignore) {
            onConfirm.run();
        }
    }

    /**
     * 1-Tap "Summarize Unread" for any DM, group, or channel using free built-in AI.
     */
    public static void summarizeUnreadChat(ChatActivity chat, int currentAccount, long dialogId) {
        if (chat == null || chat.getParentActivity() == null) return;
        final android.app.Activity act = chat.getParentActivity();
        final Context appCtx = act.getApplicationContext();
        final MessagesController mc = MessagesController.getInstance(currentAccount);

        String titleTmp = "Chat";
        int unreadCount = 0;
        if (dialogId > 0) {
            TLRPC.User u = mc.getUser(dialogId);
            if (u != null) titleTmp = UserObject.getUserName(u);
        } else if (dialogId < 0) {
            TLRPC.Chat c = mc.getChat(-dialogId);
            if (c != null && !TextUtils.isEmpty(c.title)) titleTmp = c.title;
        }
        TLRPC.Dialog dlg = mc.dialogs_dict.get(dialogId);
        if (dlg != null) unreadCount = Math.max(0, dlg.unread_count);
        final String chatTitle = !TextUtils.isEmpty(titleTmp) ? titleTmp : "Chat";
        final int fetchLimit = unreadCount > 0 ? Math.min(Math.max(unreadCount, 25), 100) : 50;
        final String heading = unreadCount > 0 ? ("Summarize Unread · " + chatTitle) : ("Recent Summary · " + chatTitle);

        final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
        final String[] summaryHolder = new String[]{""};

        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(act, heading, null);
        final android.widget.TextView statusTv = new android.widget.TextView(act);
        statusTv.setText("Reading last " + fetchLimit + " messages...");
        statusTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13);
        statusTv.setTextColor(AuraUiHelper.textSecondary());
        statusTv.setPadding(0, AndroidUtilities.dp(3), 0, AndroidUtilities.dp(6));
        root.addView(statusTv, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
        android.widget.ScrollView sv = new android.widget.ScrollView(act);
        sv.setVerticalScrollBarEnabled(false);
        android.widget.LinearLayout bodyBox = new android.widget.LinearLayout(act);
        bodyBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        bodyBox.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(6), AndroidUtilities.dp(4), AndroidUtilities.dp(10));
        android.widget.TextView bodyTv = new android.widget.TextView(act);
        bodyTv.setText("Loading messages and generating a concise summary...");
        bodyTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        bodyTv.setTextColor(AuraUiHelper.textPrimary());
        bodyTv.setTextIsSelectable(true);
        bodyTv.setLineSpacing(AndroidUtilities.dp(3), 1f);
        bodyBox.addView(bodyTv, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
        sv.addView(bodyBox, new android.widget.ScrollView.LayoutParams(
                android.widget.ScrollView.LayoutParams.MATCH_PARENT, android.widget.ScrollView.LayoutParams.WRAP_CONTENT));
        int maxH = Math.min(AndroidUtilities.dp(360), (int) (act.getResources().getDisplayMetrics().heightPixels * 0.52f));
        root.addView(sv, new android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        root.setFlexChild(sv, maxH);

        final String[] translatedHolder = new String[]{""};
        final boolean[] showingTranslated = new boolean[]{false};
        final boolean[] translating = new boolean[]{false};
        final int[] msgCountHolder = new int[]{0};

        android.widget.LinearLayout footer = new android.widget.LinearLayout(act);
        footer.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        android.widget.TextView copyBtn = new android.widget.TextView(act);
        copyBtn.setText("Copy");
        copyBtn.setSingleLine(true);
        copyBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        copyBtn.setTypeface(AndroidUtilities.bold());
        copyBtn.setTextColor(AuraUiHelper.softGrayText());
        copyBtn.setGravity(android.view.Gravity.CENTER);
        copyBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10));
        copyBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 12));
        copyBtn.setEnabled(false);
        copyBtn.setAlpha(0.45f);

        android.widget.TextView transBtn = new android.widget.TextView(act);
        transBtn.setText("Translate");
        transBtn.setSingleLine(true);
        transBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        transBtn.setTypeface(AndroidUtilities.bold());
        transBtn.setTextColor(AuraUiHelper.softBlueText());
        transBtn.setGravity(android.view.Gravity.CENTER);
        transBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10));
        transBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 12));
        transBtn.setEnabled(false);
        transBtn.setAlpha(0.45f);

        android.widget.TextView askBtn = new android.widget.TextView(act);
        askBtn.setText("Aura AI");
        askBtn.setSingleLine(true);
        askBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        askBtn.setTypeface(AndroidUtilities.bold());
        askBtn.setTextColor(android.graphics.Color.WHITE);
        askBtn.setGravity(android.view.Gravity.CENTER);
        askBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10));
        askBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 12));
        askBtn.setEnabled(false);
        askBtn.setAlpha(0.45f);

        android.widget.LinearLayout.LayoutParams cLp = new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 0.75f);
        cLp.rightMargin = AndroidUtilities.dp(8);
        android.widget.LinearLayout.LayoutParams tLp = new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f);
        tLp.rightMargin = AndroidUtilities.dp(8);
        footer.addView(copyBtn, cLp);
        footer.addView(transBtn, tLp);
        footer.addView(askBtn, new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f));
        root.addView(footer, new android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));

        final org.telegram.ui.ActionBar.BottomSheet sheet = new org.telegram.ui.ActionBar.BottomSheet.Builder(act, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(root)
                .create();
        final int[] histReqId = new int[]{0};
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);
        sheet.setOnDismissListener(d -> {
            cancelled.set(true);
            if (histReqId[0] != 0) {
                try { ConnectionsManager.getInstance(currentAccount).cancelRequest(histReqId[0], true); } catch (Throwable ignore) {}
                histReqId[0] = 0;
            }
        });

        copyBtn.setOnClickListener(v -> {
            String activeSum = (showingTranslated[0] && !TextUtils.isEmpty(translatedHolder[0]))
                    ? translatedHolder[0] : summaryHolder[0];
            if (!TextUtils.isEmpty(activeSum)) {
                AuraWebAppHelper.copyToClipboard(act, "Summary", activeSum);
                AuraUiHelper.showCopyBulletin(chat, "Summary copied");
            }
        });
        transBtn.setOnClickListener(v -> {
            if (translating[0] || TextUtils.isEmpty(summaryHolder[0])) return;
            if (showingTranslated[0]) {
                AuraAiMarkdown.renderInto(act, bodyBox, summaryHolder[0]);
                showingTranslated[0] = false;
                transBtn.setText("Translate");
                statusTv.setText("Summarized " + msgCountHolder[0] + " messages");
                return;
            }
            if (!TextUtils.isEmpty(translatedHolder[0])) {
                AuraAiMarkdown.renderInto(act, bodyBox, translatedHolder[0]);
                showingTranslated[0] = true;
                transBtn.setText("Original");
                String targetLang = AuraTranslator.resolveTargetLanguage(null);
                statusTv.setText("Translated (" + AuraTranslator.getLanguageDisplayName(targetLang) + ")");
                return;
            }
            final String targetLang = AuraTranslator.resolveTargetLanguage(null);
            translating[0] = true;
            transBtn.setEnabled(false);
            transBtn.setAlpha(0.6f);
            transBtn.setText("...");
            AuraTranslator.translateOutgoing(summaryHolder[0], targetLang, (res, rateLimited) -> {
                translating[0] = false;
                android.app.Activity hostAct = chat.getParentActivity();
                if (cancelled.get() || hostAct == null || hostAct.isFinishing()
                        || (android.os.Build.VERSION.SDK_INT >= 17 && hostAct.isDestroyed())) return;
                transBtn.setEnabled(true);
                transBtn.setAlpha(1f);
                if (!Boolean.TRUE.equals(rateLimited) && !TextUtils.isEmpty(res)) {
                    translatedHolder[0] = res.trim();
                    AuraAiMarkdown.renderInto(hostAct, bodyBox, translatedHolder[0]);
                    showingTranslated[0] = true;
                    transBtn.setText("Original");
                    statusTv.setText("Translated (" + AuraTranslator.getLanguageDisplayName(targetLang) + ")");
                } else {
                    transBtn.setText("Translate");
                    AuraUiHelper.showErrorBulletin(chat, Boolean.TRUE.equals(rateLimited)
                            ? "Translator busy — try again in a moment"
                            : "Could not translate summary");
                }
            });
        });
        askBtn.setOnClickListener(v -> {
            String activeSum = (showingTranslated[0] && !TextUtils.isEmpty(translatedHolder[0]))
                    ? translatedHolder[0] : summaryHolder[0];
            if (!TextUtils.isEmpty(activeSum)) {
                sheet.dismiss();
                AuraAiChatFragment.openWithContext(chat,
                        "Here is the summary of " + chatTitle + ":\n\n" + activeSum + "\n\nAsk me anything or draft replies.");
            }
        });
        chat.showDialog(sheet);

        final Utilities.Callback2<String, Integer> runSummary = (finalTranscript, msgCount) -> {
            if (msgCount <= 0 || TextUtils.isEmpty(finalTranscript)) {
                AndroidUtilities.runOnUIThread(() -> {
                    android.app.Activity hostAct = chat.getParentActivity();
                    if (!cancelled.get() && hostAct != null && !hostAct.isFinishing()
                            && (android.os.Build.VERSION.SDK_INT < 17 || !hostAct.isDestroyed())) {
                        statusTv.setText("No recent text messages");
                        bodyTv.setText("No text messages found in the recent history to summarize.");
                    }
                });
                return;
            }
            AndroidUtilities.runOnUIThread(() -> {
                android.app.Activity hostAct = chat.getParentActivity();
                if (!cancelled.get() && hostAct != null && !hostAct.isFinishing()
                        && (android.os.Build.VERSION.SDK_INT < 17 || !hostAct.isDestroyed())) {
                    statusTv.setText("Summarizing " + msgCount + " messages...");
                }
            });
            Thread sumT = new Thread(() -> {
                java.util.List<AuraAiKeyRouter.ChatMsg> aiMsgs = new ArrayList<>();
                aiMsgs.add(new AuraAiKeyRouter.ChatMsg("system",
                        "Summarize this Telegram chat excerpt clearly in plain bullet points: main topics, key decisions/news, important links or dates, and any action items. Be concise."));
                aiMsgs.add(new AuraAiKeyRouter.ChatMsg("user",
                        "Chat: " + chatTitle + " (" + msgCount + " messages)\n\n" + finalTranscript));
                AuraAiKeyRouter.CompletionResult cr = AuraAiKeyRouter.complete(
                        appCtx, aiMsgs, AuraAiKeyRouter.TIER_FAST, false, null, cancelled);
                if (cancelled.get()) return;
                AndroidUtilities.runOnUIThread(() -> {
                    android.app.Activity hostAct = chat.getParentActivity();
                    if (cancelled.get() || hostAct == null || hostAct.isFinishing()
                            || (android.os.Build.VERSION.SDK_INT >= 17 && hostAct.isDestroyed())) return;
                    if (cr != null && cr.ok && !TextUtils.isEmpty(cr.text)) {
                        String sum = AuraAiAgent.stripThinkTags(cr.text);
                        if (TextUtils.isEmpty(sum)) {
                            statusTv.setText("Unable to summarize");
                            bodyTv.setText("Could not summarize: AI returned an empty summary.");
                            return;
                        }
                        summaryHolder[0] = sum;
                        msgCountHolder[0] = msgCount;
                        statusTv.setText("Summarized " + msgCount + " messages");
                        AuraAiMarkdown.renderInto(hostAct, bodyBox, sum);
                        copyBtn.setEnabled(true);
                        copyBtn.setAlpha(1f);
                        transBtn.setEnabled(true);
                        transBtn.setAlpha(1f);
                        askBtn.setEnabled(true);
                        askBtn.setAlpha(1f);
                    } else {
                        String errMsg = cr != null && !TextUtils.isEmpty(cr.error) ? cr.error : "AI summary unavailable right now.";
                        statusTv.setText("Unable to summarize");
                        bodyTv.setText("Could not summarize: " + errMsg);
                    }
                });
            }, "AuraSummarizeUnread");
            sumT.setDaemon(true);
            sumT.start();
        };

        if (org.telegram.messenger.DialogObject.isEncryptedDialog(dialogId)) {
            ArrayList<String> lines = new ArrayList<>();
            int totalChars = 0;
            int included = 0;
            ArrayList<MessageObject> localMsgs = chat.messages;
            if (localMsgs != null) {
                for (int i = 0; i < localMsgs.size() && included < fetchLimit; i++) {
                    MessageObject mo = localMsgs.get(i);
                    if (mo == null || mo.messageOwner == null || TextUtils.isEmpty(mo.messageOwner.message)) continue;
                    String lineTxt = mo.messageOwner.message.trim();
                    if (lineTxt.isEmpty()) continue;
                    String sender = mo.isOut() ? "Me" : chatTitle;
                    String entry = "[" + sender + "]: " + lineTxt + "\n";
                    if (totalChars + entry.length() > 14_000) {
                        if (lines.isEmpty()) {
                            lines.add(entry.substring(0, 14_000));
                            included++;
                        }
                        break;
                    }
                    lines.add(entry);
                    totalChars += entry.length();
                    included++;
                }
            }
            StringBuilder transcript = new StringBuilder(totalChars);
            for (int j = lines.size() - 1; j >= 0; j--) transcript.append(lines.get(j));
            runSummary.run(transcript.toString(), included);
            return;
        }

        TLRPC.InputPeer peer = mc.getInputPeer(dialogId);
        if (peer == null) {
            statusTv.setText("Unable to summarize");
            bodyTv.setText("Could not open chat history for summarizing.");
            return;
        }
        final org.telegram.tgnet.TLObject reqObj;
        MessageObject threadTop = chat.getThreadMessage();
        if (threadTop != null && threadTop.getId() > 0) {
            TLRPC.TL_messages_getReplies repReq = new TLRPC.TL_messages_getReplies();
            repReq.peer = peer;
            repReq.msg_id = threadTop.getId();
            repReq.limit = fetchLimit;
            reqObj = repReq;
        } else {
            TLRPC.TL_messages_getHistory histReq = new TLRPC.TL_messages_getHistory();
            histReq.peer = peer;
            histReq.limit = fetchLimit;
            reqObj = histReq;
        }
        histReqId[0] = ConnectionsManager.getInstance(currentAccount).sendRequest(reqObj, (res, err) -> {
            histReqId[0] = 0;
            if (cancelled.get()) return;
            if (err != null || !(res instanceof TLRPC.messages_Messages)) {
                AndroidUtilities.runOnUIThread(() -> {
                    android.app.Activity hostAct = chat.getParentActivity();
                    if (!cancelled.get() && hostAct != null && !hostAct.isFinishing()
                            && (android.os.Build.VERSION.SDK_INT < 17 || !hostAct.isDestroyed())) {
                        statusTv.setText("Unable to summarize");
                        bodyTv.setText("Could not load messages from Telegram.");
                    }
                });
                return;
            }
            TLRPC.messages_Messages mm = (TLRPC.messages_Messages) res;
            java.util.HashMap<Long, String> names = new java.util.HashMap<>();
            if (mm.users != null) {
                for (TLRPC.User u : mm.users) {
                    if (u != null) names.put(u.id, UserObject.getUserName(u));
                }
            }
            if (mm.chats != null) {
                for (TLRPC.Chat c : mm.chats) {
                    if (c != null && !TextUtils.isEmpty(c.title)) names.put(-c.id, c.title);
                }
            }
            ArrayList<TLRPC.Message> msgs = mm.messages != null ? mm.messages : new ArrayList<>();
            ArrayList<String> lines = new ArrayList<>();
            int totalChars = 0;
            int included = 0;
            // Returns newest-first; keep newest 14,000 chars then reverse for chronological order
            for (int i = 0; i < msgs.size(); i++) {
                TLRPC.Message m = msgs.get(i);
                if (m == null || TextUtils.isEmpty(m.message)) continue;
                String lineTxt = m.message.trim();
                if (lineTxt.isEmpty()) continue;
                String sender = "Member";
                if (m.from_id instanceof TLRPC.TL_peerUser) {
                    String n = names.get(m.from_id.user_id);
                    if (!TextUtils.isEmpty(n)) sender = n;
                } else if (m.from_id instanceof TLRPC.TL_peerChannel) {
                    String n = names.get(-m.from_id.channel_id);
                    if (!TextUtils.isEmpty(n)) sender = n;
                } else if (dialogId > 0) {
                    sender = m.out ? "Me" : chatTitle;
                }
                String entry = "[" + sender + "]: " + lineTxt + "\n";
                if (totalChars + entry.length() > 14_000) {
                    if (lines.isEmpty()) {
                        lines.add(entry.substring(0, 14_000));
                        included++;
                    }
                    break;
                }
                lines.add(entry);
                totalChars += entry.length();
                included++;
            }
            StringBuilder transcript = new StringBuilder(totalChars);
            for (int j = lines.size() - 1; j >= 0; j--) {
                transcript.append(lines.get(j));
            }
            runSummary.run(transcript.toString(), included);
        });
    }
}
