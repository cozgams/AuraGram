package org.auragram;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.text.style.URLSpan;
import android.widget.Toast;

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
import java.util.HashSet;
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
    private static final Set<String> INLINE_TRANSLATED_KEYS = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Set<String> INLINE_HIDDEN_KEYS = Collections.synchronizedSet(new LinkedHashSet<>());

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
        try {
            MessagesController mc = MessagesController.getInstance(msg.currentAccount);
            org.telegram.messenger.TranslateController tc = mc != null ? mc.getTranslateController() : null;
            if (tc != null && tc.isTranslateDialogHidden(msg.getDialogId())) {
                return false;
            }
        } catch (Throwable ignore) {
        }
        return AuraConfig.freeTranslation && msg.messageOwner != null && msg.messageOwner.translatedText != null;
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
            Toast.makeText(ctx, "No text to translate in this message", Toast.LENGTH_SHORT).show();
            return false;
        }
        final String resolvedTo = AuraTranslator.resolveTargetLanguage(toLang);
        final String resolvedFrom = !TextUtils.isEmpty(fromLang) ? fromLang : "auto";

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

        // In-message inline translation (toggle back to original if already inline-translated)
        final String key = msgKey(msg);
        if (msg.messageOwner == null) return false;
        if (isInlineTranslated(msg) && msg.translated) {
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
            msg.updateTranslation(true);
            try {
                MessagesStorage.getInstance(currentAccount).updateMessageCustomParams(msg.getDialogId(), msg.messageOwner);
            } catch (Throwable ignore) {
            }
            NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.messageTranslated, msg);
            return false;
        }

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
                    AuraTranslator.translate(text, resolvedFrom, resolvedTo, (translated, rateErr) -> AndroidUtilities.runOnUIThread(() ->
                            deliverInlineTranslation(chat, currentAccount, msg, key, resolvedTo, null, translated, Boolean.TRUE.equals(rateErr))));
                }
            }));
            return false;
        }
        AuraTranslator.translate(text, resolvedFrom, resolvedTo, (translated, err) -> AndroidUtilities.runOnUIThread(() ->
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
            msg.messageOwner.translatedToLanguage = resolvedTo;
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
            msg.updateTranslation(true);
            try {
                MessagesStorage.getInstance(currentAccount).updateMessageCustomParams(msg.getDialogId(), msg.messageOwner);
            } catch (Throwable ignore) {
            }
            NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.messageTranslated, msg);
        } else {
            NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.messageTranslated, msg);
            Context host = chat != null ? chat.getParentActivity() : null;
            if (host != null) {
                Toast.makeText(host, !TextUtils.isEmpty(translated) ? translated : "Translation unavailable", Toast.LENGTH_SHORT).show();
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

        final String details = sb.toString().trim();
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Message Details");
        b.setMessage(details);
        b.setPositiveButton("Copy", (d, w) -> {
            AuraWebAppHelper.copyToClipboard(ctx, "Message Details", details);
            Toast.makeText(ctx, "Copied message details", Toast.LENGTH_SHORT).show();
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
            Toast.makeText(ctx, "Repeated (+1)", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            Toast.makeText(ctx, "Could not repeat message: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    public static void exportVisibleChat(ChatActivity chat, int currentAccount) {
        if (chat == null || chat.getParentActivity() == null) return;
        Context ctx = chat.getParentActivity();
        ArrayList<MessageObject> msgs = chat.messages;
        if (msgs == null || msgs.isEmpty()) {
            Toast.makeText(ctx, "No loaded messages to export yet", Toast.LENGTH_SHORT).show();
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
        new Thread(() -> {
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
                        Toast.makeText(act, "Saved export: " + outFile.getAbsolutePath(), Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Throwable e) {
                AndroidUtilities.runOnUIThread(() -> {
                    android.app.Activity act = chat.getParentActivity();
                    if (act != null && !act.isFinishing() && (android.os.Build.VERSION.SDK_INT < 17 || !act.isDestroyed())) {
                        Toast.makeText(act, "Export failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }, "AuraChatExport").start();
    }

    /**
     * Transcribes any voice message, video note, or audio file cleanly via Cloudflare Whisper (free, 0-key)
     * or Groq Whisper if configured.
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
            Toast.makeText(ctx, "Downloading audio — tap Transcribe again in a moment", Toast.LENGTH_LONG).show();
            return;
        }
        if (f.length() > 3_500_000L) {
            Toast.makeText(ctx, "Audio exceeds 3.5 MB free Whisper limit", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(ctx, "Transcribing with Free Whisper AI...", Toast.LENGTH_SHORT).show();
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
                    Toast.makeText(act, TextUtils.isEmpty(raw) ? "Transcription failed" : raw, Toast.LENGTH_LONG).show();
                    return;
                }
                final String clean = raw.replaceFirst("^\\[[^\\]]+\\]\\s*", "").trim();
                AlertDialog.Builder b = new AlertDialog.Builder(act);
                b.setTitle("Voice Transcription (Free AI)");
                b.setMessage(raw);
                b.setPositiveButton("Copy", (d, w) -> {
                    AuraWebAppHelper.copyToClipboard(act, "Transcription", clean);
                    Toast.makeText(act, "Copied transcription", Toast.LENGTH_SHORT).show();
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
}
