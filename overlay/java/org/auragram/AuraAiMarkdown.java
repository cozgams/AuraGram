package org.auragram;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.Components.LayoutHelper;

import java.util.Locale;

/**
 * Lightweight zero-dependency Markdown renderer for Aura AI responses:
 * - Headings (#, ##, ###), bullet lists (- / *), blockquotes (>)
 * - Bold (**text**), italic (*text*), and inline code (`code`) pills
 * - Syntax-framed horizontal-scroll dark slate code blocks (```lang ... ```) with 1-tap Copy
 */
public final class AuraAiMarkdown {

    private AuraAiMarkdown() {
    }

    public static void renderInto(Context ctx, LinearLayout container, String rawText) {
        if (ctx == null || container == null) return;
        container.removeAllViews();
        if (TextUtils.isEmpty(rawText)) return;

        String normalized = rawText.replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = normalized.split("\n", -1);

        StringBuilder proseBuf = new StringBuilder();
        StringBuilder codeBuf = new StringBuilder();
        String codeLang = "";
        boolean inCode = false;

        for (String line : lines) {
            String trimmed = line.trim();
            if (!inCode && trimmed.startsWith("```")) {
                flushProse(ctx, container, proseBuf);
                codeLang = trimmed.substring(3).trim();
                inCode = true;
            } else if (inCode && trimmed.startsWith("```")) {
                flushCodeCard(ctx, container, codeLang, codeBuf.toString());
                codeBuf.setLength(0);
                codeLang = "";
                inCode = false;
            } else if (inCode) {
                if (codeBuf.length() > 0) codeBuf.append('\n');
                codeBuf.append(line);
            } else {
                if (proseBuf.length() > 0) proseBuf.append('\n');
                proseBuf.append(line);
            }
        }

        flushProse(ctx, container, proseBuf);
        if (inCode) {
            // Render unclosed code fence cleanly during live streaming
            flushCodeCard(ctx, container, codeLang, codeBuf.toString());
        }
    }

    private static void flushProse(Context ctx, LinearLayout container, StringBuilder buf) {
        String block = buf.toString().trim();
        buf.setLength(0);
        if (block.isEmpty()) return;

        TextView tv = new TextView(ctx);
        tv.setText(formatProse(block));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        tv.setTextColor(0xFF1E293B);
        tv.setLineSpacing(AndroidUtilities.dp(3), 1.08f);
        tv.setTextIsSelectable(true);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (container.getChildCount() > 0) {
            lp.topMargin = AndroidUtilities.dp(8);
        }
        container.addView(tv, lp);
    }

    private static void flushCodeCard(Context ctx, LinearLayout container, String langHeader, String code) {
        String cleanCode = code != null ? code : "";
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFF1E293B);
        cardBg.setCornerRadius(AndroidUtilities.dp(12));
        cardBg.setStroke(AndroidUtilities.dp(1), 0xFF334155);
        card.setBackground(cardBg);
        card.setClipToOutline(true);

        // Header bar with language badge + 1-tap Copy button
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(0xFF0F172A);
        header.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(7), AndroidUtilities.dp(10), AndroidUtilities.dp(7));

        TextView langTv = new TextView(ctx);
        String label = formatCodeHeader(langHeader);
        langTv.setText(label);
        langTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        langTv.setTypeface(AndroidUtilities.bold());
        langTv.setTextColor(0xFF94A3B8);
        langTv.setSingleLine(true);
        langTv.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(langTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView copyBtn = new TextView(ctx);
        copyBtn.setText("Copy");
        copyBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        copyBtn.setTypeface(AndroidUtilities.bold());
        copyBtn.setTextColor(0xFFE2E8F0);
        GradientDrawable copyBg = new GradientDrawable();
        copyBg.setColor(0xFF1E293B);
        copyBg.setCornerRadius(AndroidUtilities.dp(7));
        copyBg.setStroke(AndroidUtilities.dp(1), 0xFF334155);
        copyBtn.setBackground(copyBg);
        copyBtn.setPadding(AndroidUtilities.dp(9), AndroidUtilities.dp(4), AndroidUtilities.dp(9), AndroidUtilities.dp(4));
        copyBtn.setOnClickListener(v -> {
            AuraWebAppHelper.copyToClipboard(ctx, "Aura AI Code", cleanCode);
            Toast.makeText(ctx, "Code copied", Toast.LENGTH_SHORT).show();
        });
        header.addView(copyBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        card.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        HorizontalScrollView hScroll = new HorizontalScrollView(ctx);
        hScroll.setFillViewport(true);
        hScroll.setHorizontalScrollBarEnabled(true);

        TextView codeTv = new TextView(ctx);
        codeTv.setText(cleanCode);
        codeTv.setTypeface(Typeface.MONOSPACE);
        codeTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        codeTv.setTextColor(0xFFF1F5F9);
        codeTv.setLineSpacing(AndroidUtilities.dp(2), 1.05f);
        codeTv.setTextIsSelectable(true);
        codeTv.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        hScroll.addView(codeTv, new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT, HorizontalScrollView.LayoutParams.WRAP_CONTENT));

        card.addView(hScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (container.getChildCount() > 0) {
            lp.topMargin = AndroidUtilities.dp(8);
        }
        lp.bottomMargin = AndroidUtilities.dp(2);
        container.addView(card, lp);
    }

    private static String formatCodeHeader(String raw) {
        if (TextUtils.isEmpty(raw)) return "CODE";
        int fileIdx = raw.indexOf("file=");
        if (fileIdx >= 0) {
            String langPart = raw.substring(0, fileIdx).trim();
            String filePart = raw.substring(fileIdx + 5).trim();
            return (langPart.isEmpty() ? "FILE" : langPart.toUpperCase(Locale.US)) + " · " + filePart;
        }
        return raw.toUpperCase(Locale.US);
    }

    private static SpannableStringBuilder formatProse(String prose) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        String[] lines = prose.split("\n", -1);

        for (int i = 0; i < lines.length; i++) {
            if (i > 0) out.append('\n');
            String line = lines[i];
            String trimmed = line.trim();

            // Heading (#, ##, ###)
            if (trimmed.startsWith("#")) {
                int lvl = 0;
                while (lvl < trimmed.length() && lvl < 4 && trimmed.charAt(lvl) == '#') lvl++;
                if (lvl > 0 && lvl < trimmed.length() && trimmed.charAt(lvl) == ' ') {
                    int start = out.length();
                    appendInlineFormatted(out, trimmed.substring(lvl + 1).trim());
                    int end = out.length();
                    if (end > start) {
                        out.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new ForegroundColorSpan(0xFF0F172A), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        float scale = lvl == 1 ? 1.20f : (lvl == 2 ? 1.12f : 1.05f);
                        out.setSpan(new RelativeSizeSpan(scale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    continue;
                }
            }

            // Blockquote (>)
            if (trimmed.startsWith("> ")) {
                int barStart = out.length();
                out.append("\u2502 ");
                out.setSpan(new ForegroundColorSpan(0xFF1E88E5), barStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new StyleSpan(Typeface.BOLD), barStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                int textStart = out.length();
                appendInlineFormatted(out, trimmed.substring(2));
                if (out.length() > textStart) {
                    out.setSpan(new ForegroundColorSpan(0xFF475569), textStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new StyleSpan(Typeface.ITALIC), textStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                continue;
            }

            // Bullet item (- text or * text)
            if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                int leadSpaces = 0;
                while (leadSpaces < line.length() && line.charAt(leadSpaces) == ' ') leadSpaces++;
                String indent = leadSpaces >= 2 ? "   " : "";
                out.append(indent);
                int bulletStart = out.length();
                out.append("\u2022  ");
                out.setSpan(new StyleSpan(Typeface.BOLD), bulletStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new ForegroundColorSpan(0xFF1E88E5), bulletStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appendInlineFormatted(out, trimmed.substring(2));
                continue;
            }

            appendInlineFormatted(out, line);
        }
        return out;
    }

    private static void appendInlineFormatted(SpannableStringBuilder out, String text) {
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            // Inline `code`
            if (c == '`') {
                int close = text.indexOf('`', i + 1);
                if (close > i + 1) {
                    String inner = text.substring(i + 1, close);
                    int s = out.length();
                    out.append(inner);
                    int e = out.length();
                    out.setSpan(new TypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new BackgroundColorSpan(0xFFEEF2F7), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new ForegroundColorSpan(0xFF0F172A), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new RelativeSizeSpan(0.92f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = close + 1;
                    continue;
                }
            }
            // Bold **text**
            if (c == '*' && i + 1 < n && text.charAt(i + 1) == '*') {
                int close = text.indexOf("**", i + 2);
                if (close > i + 2) {
                    int s = out.length();
                    appendInlineFormatted(out, text.substring(i + 2, close));
                    int e = out.length();
                    if (e > s) {
                        out.setSpan(new StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    i = close + 2;
                    continue;
                }
            }
            // Italic *text*
            if (c == '*' && (i + 1 >= n || text.charAt(i + 1) != ' ')) {
                int close = text.indexOf('*', i + 1);
                if (close > i + 1 && text.charAt(close - 1) != ' ') {
                    int s = out.length();
                    out.append(text, i + 1, close);
                    int e = out.length();
                    out.setSpan(new StyleSpan(Typeface.ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = close + 1;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
    }
}
