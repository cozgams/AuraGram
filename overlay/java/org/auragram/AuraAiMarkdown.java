package org.auragram;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.QuoteSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.URLSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight zero-dependency Markdown renderer for Aura AI responses (Light & Dark theme adaptive):
 * - Headings (#, ##, ###), bullet, numbered & task checklist (- [ ], - [x]) items, blockquotes (>), HR (---)
 * - Bold (**text**), italic (*text*), strikethrough (~~text~~), clickable links, and inline code (`code`) pills
 * - Bordered responsive Markdown tables (| col | col |) with inline formatting inside cells
 * - Syntax-framed horizontal-scroll dark slate code blocks (```lang ... ```) with 1-tap Copy & HTML/SVG Live Preview
 */
public final class AuraAiMarkdown {

    private static final Pattern NUMBERED_RE = Pattern.compile("^(\\d+\\.)\\s+(.*)$");
    private static final Pattern HR_RE = Pattern.compile("^([-*_])(?:\\s*\\1){2,}\\s*$");
    private static final Pattern TABLE_SEP_RE = Pattern.compile("^\\|?(?:\\s*:?-{2,}:?\\s*\\|)+\\s*:?-{2,}:?\\s*\\|?\\s*$");
    // Put strings BEFORE comments so "//" and "#" inside quotes never corrupt highlighting!
    private static final Pattern CODE_TOKEN_SLASH_RE = Pattern.compile(
            "(\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|`(?:\\\\.|[^`\\\\\\n])*`)"
                    + "|((?<![:'\"\\w])//[^\\n]*|/\\*[\\s\\S]*?\\*/)"
                    + "|(</?[A-Za-z][A-Za-z0-9:-]*)"
                    + "|(\\b(?:const|let|var|function|return|if|else|for|while|import|export|from|class|public|private|static|void|new|true|false|null|undefined|async|await|def|try|catch|final|int|boolean|String)\\b)"
                    + "|(\\b\\d+(?:\\.\\d+)?\\b)");
    private static final Pattern CODE_TOKEN_HASH_RE = Pattern.compile(
            "(\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|`(?:\\\\.|[^`\\\\\\n])*`)"
                    + "|((?<![&'\"\\w])#[^\\n]*)"
                    + "|(</?[A-Za-z][A-Za-z0-9:-]*)"
                    + "|(\\b(?:const|let|var|function|return|if|else|for|while|import|export|from|class|public|private|static|void|new|true|false|null|undefined|async|await|def|try|catch|final|int|boolean|String|elif|None|True|False|lambda|with|as|pass|yield)\\b)"
                    + "|(\\b\\d+(?:\\.\\d+)?\\b)");

    public interface CodePreviewCallback {
        void onPreviewCode(String langHeader, String code);
    }

    private AuraAiMarkdown() {
    }

    public static void renderInto(Context ctx, LinearLayout container, String rawText) {
        renderInto(ctx, container, rawText, null);
    }

    public static void renderInto(Context ctx, LinearLayout container, String rawText, CodePreviewCallback previewCb) {
        if (ctx == null || container == null) return;
        container.removeAllViews();
        if (TextUtils.isEmpty(rawText)) return;

        String normalized = rawText.replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = normalized.split("\n", -1);

        StringBuilder proseBuf = new StringBuilder();
        StringBuilder codeBuf = new StringBuilder();
        String codeLang = "";
        int codeFenceLen = 0;
        boolean inCode = false;

        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();
            int ticks = 0;
            while (ticks < trimmed.length() && trimmed.charAt(ticks) == '`') {
                ticks++;
            }
            if (!inCode && ticks >= 3) {
                String afterOpen = trimmed.substring(ticks);
                String fence = trimmed.substring(0, ticks);
                int closeIdx = afterOpen.indexOf(fence);
                if (closeIdx >= 0 && afterOpen.substring(closeIdx + ticks).trim().isEmpty()) {
                    flushProse(ctx, container, proseBuf);
                    flushCodeCard(ctx, container, "", afterOpen.substring(0, closeIdx).trim(), previewCb);
                    i++;
                    continue;
                }
                flushProse(ctx, container, proseBuf);
                codeFenceLen = ticks;
                codeLang = afterOpen.trim();
                inCode = true;
                i++;
            } else if (inCode && ticks >= codeFenceLen && trimmed.substring(ticks).trim().isEmpty()) {
                flushCodeCard(ctx, container, codeLang, codeBuf.toString(), previewCb);
                codeBuf.setLength(0);
                codeLang = "";
                codeFenceLen = 0;
                inCode = false;
                i++;
            } else if (inCode) {
                if (codeBuf.length() > 0) codeBuf.append('\n');
                codeBuf.append(line);
                i++;
            } else if (looksLikeTableRow(trimmed) && i + 1 < lines.length && TABLE_SEP_RE.matcher(lines[i + 1].trim()).matches()) {
                flushProse(ctx, container, proseBuf);
                List<String> header = splitTableCells(trimmed);
                List<List<String>> rows = new ArrayList<>();
                i += 2;
                while (i < lines.length && looksLikeTableRow(lines[i].trim())) {
                    rows.add(splitTableCells(lines[i].trim()));
                    i++;
                }
                flushTableCard(ctx, container, header, rows);
            } else if (HR_RE.matcher(trimmed).matches()) {
                flushProse(ctx, container, proseBuf);
                View hr = new View(ctx);
                hr.setBackgroundColor(AuraUiHelper.dividerCol());
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, AndroidUtilities.dp(1)));
                lp.topMargin = AndroidUtilities.dp(8);
                lp.bottomMargin = AndroidUtilities.dp(6);
                container.addView(hr, lp);
                i++;
            } else {
                if (proseBuf.length() > 0) proseBuf.append('\n');
                proseBuf.append(line);
                i++;
            }
        }

        flushProse(ctx, container, proseBuf);
        if (inCode) {
            // Render unclosed code fence cleanly during live streaming
            flushCodeCard(ctx, container, codeLang, codeBuf.toString(), previewCb);
        }
    }

    private static boolean looksLikeTableRow(String trimmed) {
        return !TextUtils.isEmpty(trimmed) && trimmed.contains("|") && trimmed.length() >= 3;
    }

    private static List<String> splitTableCells(String trimmed) {
        String s = trimmed;
        if (s.startsWith("|")) s = s.substring(1);
        if (s.endsWith("|") && (s.length() < 2 || s.charAt(s.length() - 2) != '\\')) {
            s = s.substring(0, s.length() - 1);
        }
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inTick = false;
        boolean escaped = false;
        for (int idx = 0; idx < s.length(); idx++) {
            char c = s.charAt(idx);
            if (escaped) {
                cur.append(c);
                escaped = false;
                continue;
            }
            if (c == '\\') {
                if (idx + 1 < s.length() && s.charAt(idx + 1) == '|') {
                    escaped = true;
                    continue;
                }
                cur.append(c);
                continue;
            }
            if (c == '`') {
                inTick = !inTick;
                cur.append(c);
                continue;
            }
            if (c == '|' && !inTick) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString().trim());
        return out;
    }

    private static void flushTableCard(Context ctx, LinearLayout container, List<String> header, List<List<String>> rows) {
        if (header.isEmpty()) return;
        int colCount = header.size();
        for (List<String> r : rows) {
            if (r.size() > colCount) colCount = r.size();
        }

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 12));
        card.setClipToOutline(true);

        HorizontalScrollView hScroll = new HorizontalScrollView(ctx);
        hScroll.setFillViewport(true);
        hScroll.setHorizontalScrollBarEnabled(true);

        TableLayout table = new TableLayout(ctx);
        table.setStretchAllColumns(true);

        // Header row
        TableRow hdrRow = new TableRow(ctx);
        hdrRow.setBackgroundColor(AuraUiHelper.isDarkSurface() ? 0xFF1A2433 : 0xFFEFF4FA);
        for (int c = 0; c < colCount; c++) {
            String txt = c < header.size() ? header.get(c) : "";
            hdrRow.addView(buildTableCell(ctx, txt, true));
        }
        table.addView(hdrRow);

        View hdrSep = new View(ctx);
        hdrSep.setBackgroundColor(AuraUiHelper.cardBorder());
        table.addView(hdrSep, new TableLayout.LayoutParams(TableLayout.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(1)));

        for (int r = 0; r < rows.size(); r++) {
            if (r > 0) {
                View sep = new View(ctx);
                sep.setBackgroundColor(AuraUiHelper.dividerCol());
                table.addView(sep, new TableLayout.LayoutParams(TableLayout.LayoutParams.MATCH_PARENT, 1));
            }

            TableRow tr = new TableRow(ctx);
            tr.setBackgroundColor((r % 2 == 0) ? AuraUiHelper.cardBg() : AuraUiHelper.surfaceAltBg());
            List<String> rowCells = rows.get(r);
            for (int c = 0; c < colCount; c++) {
                String txt = c < rowCells.size() ? rowCells.get(c) : "";
                tr.addView(buildTableCell(ctx, txt, false));
            }
            table.addView(tr);
        }

        hScroll.addView(table, new HorizontalScrollView.LayoutParams(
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

    private static TextView buildTableCell(Context ctx, String raw, boolean isHeader) {
        TextView tv = new TextView(ctx);
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        boolean[] hasLinks = new boolean[]{false};
        appendInlineFormatted(ssb, raw != null ? raw : "", hasLinks);
        tv.setText(ssb);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tv.setTypeface(isHeader ? AndroidUtilities.bold() : Typeface.DEFAULT);
        tv.setTextColor(AuraUiHelper.textPrimary());
        tv.setLinkTextColor(AuraUiHelper.accentBlue());
        tv.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
        tv.setMaxWidth(AndroidUtilities.dp(240));
        if (hasLinks[0]) {
            tv.setMovementMethod(LinkMovementMethod.getInstance());
        }
        return tv;
    }

    private static void flushProse(Context ctx, LinearLayout container, StringBuilder buf) {
        String block = buf.toString().trim();
        buf.setLength(0);
        if (block.isEmpty()) return;

        boolean[] hasLinks = new boolean[]{false};
        TextView tv = new TextView(ctx);
        tv.setText(formatProse(block, hasLinks));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        tv.setTextColor(AuraUiHelper.textPrimary());
        tv.setLinkTextColor(AuraUiHelper.accentBlue());
        tv.setLineSpacing(AndroidUtilities.dp(3), 1.08f);
        if (hasLinks[0]) {
            tv.setMovementMethod(LinkMovementMethod.getInstance());
        } else {
            tv.setTextIsSelectable(true);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (container.getChildCount() > 0) {
            lp.topMargin = AndroidUtilities.dp(8);
        }
        container.addView(tv, lp);
    }

    private static boolean isPreviewableLang(String langHeader) {
        if (TextUtils.isEmpty(langHeader)) return false;
        String lower = langHeader.trim().replaceAll("[\"']$", "").toLowerCase(Locale.US);
        return lower.equals("html") || lower.equals("htm") || lower.equals("svg")
                || lower.startsWith("html ") || lower.startsWith("svg ")
                || lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".svg");
    }

    private static void flushCodeCard(Context ctx, LinearLayout container, String langHeader, String code, CodePreviewCallback previewCb) {
        String cleanCode = code != null ? code : "";
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFF1E293B);
        cardBg.setCornerRadius(AndroidUtilities.dp(12));
        cardBg.setStroke(AndroidUtilities.dp(1), 0xFF334155);
        card.setBackground(cardBg);
        card.setClipToOutline(true);

        // Header bar with language badge + optional Preview + Copy button
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(0xFF0F172A);
        header.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(7), AndroidUtilities.dp(10), AndroidUtilities.dp(7));

        TextView langTv = new TextView(ctx);
        String label = formatCodeHeader(langHeader);
        langTv.setText(label);
        langTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        langTv.setTypeface(AndroidUtilities.bold());
        langTv.setTextColor(0xFF94A3B8);
        langTv.setSingleLine(true);
        langTv.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(langTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (previewCb != null && isPreviewableLang(langHeader)) {
            TextView prevBtn = new TextView(ctx);
            prevBtn.setText("Preview");
            prevBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            prevBtn.setTypeface(AndroidUtilities.bold());
            prevBtn.setTextColor(0xFFFFFFFF);
            prevBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 8));
            prevBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(4), AndroidUtilities.dp(10), AndroidUtilities.dp(4));
            prevBtn.setOnClickListener(v -> {
                AuraUiHelper.hapticTap(v);
                previewCb.onPreviewCode(langHeader, cleanCode);
            });
            header.addView(prevBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));
        }

        TextView copyBtn = new TextView(ctx);
        copyBtn.setText("Copy");
        copyBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        copyBtn.setTypeface(AndroidUtilities.bold());
        copyBtn.setTextColor(0xFFE2E8F0);
        copyBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(0xFF1E293B, 0xFF334155, 8));
        copyBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(4), AndroidUtilities.dp(10), AndroidUtilities.dp(4));
        copyBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            AuraWebAppHelper.copyToClipboard(ctx, "Aura AI Code", cleanCode);
            copyBtn.setText("Copied");
            copyBtn.setTextColor(0xFF4ADE80);
            copyBtn.postDelayed(() -> {
                if (copyBtn.isAttachedToWindow()) {
                    copyBtn.setText("Copy");
                    copyBtn.setTextColor(0xFFE2E8F0);
                }
            }, 1500);
        });
        header.addView(copyBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        card.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        HorizontalScrollView hScroll = new HorizontalScrollView(ctx);
        hScroll.setFillViewport(true);
        hScroll.setHorizontalScrollBarEnabled(true);

        TextView codeTv = new TextView(ctx);
        codeTv.setText(highlightCode(langHeader, cleanCode));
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

    private static CharSequence highlightCode(String langHeader, String code) {
        if (TextUtils.isEmpty(code) || code.length() > 16_000) {
            return code != null ? code : "";
        }
        String lang = TextUtils.isEmpty(langHeader) ? "" : langHeader.trim().split("\\s+")[0].toLowerCase(Locale.US);
        boolean allowHashComment = lang.equals("sh") || lang.equals("bash") || lang.equals("shell")
                || lang.equals("zsh") || lang.equals("py") || lang.equals("python")
                || lang.equals("yml") || lang.equals("yaml") || lang.equals("toml")
                || lang.equals("rb") || lang.equals("ruby") || lang.equals("makefile") || lang.equals("ini");
        SpannableStringBuilder ssb = new SpannableStringBuilder(code);
        try {
            Pattern tokPat = allowHashComment ? CODE_TOKEN_HASH_RE : CODE_TOKEN_SLASH_RE;
            Matcher m = tokPat.matcher(code);
            while (m.find()) {
                int color = 0;
                if (m.group(1) != null) {
                    color = 0xFF86EFAC;
                } else if (m.group(2) != null) {
                    color = 0xFF64748B;
                } else if (m.group(3) != null) {
                    color = 0xFFF472B6;
                } else if (m.group(4) != null) {
                    color = 0xFF93C5FD;
                } else if (m.group(5) != null) {
                    color = 0xFFFDBA74;
                }
                if (color != 0) {
                    ssb.setSpan(new ForegroundColorSpan(color), m.start(), m.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        } catch (Throwable ignore) {
        }
        return ssb;
    }

    private static String formatCodeHeader(String raw) {
        if (TextUtils.isEmpty(raw)) return "CODE";
        int fileIdx = raw.indexOf("file=");
        if (fileIdx >= 0) {
            String langPart = raw.substring(0, fileIdx).trim();
            String filePart = raw.substring(fileIdx + 5).trim().replaceAll("^[\"']+|[\"']+$", "");
            return (langPart.isEmpty() ? "FILE" : langPart.toUpperCase(Locale.US)) + " · " + filePart;
        }
        return raw.toUpperCase(Locale.US);
    }

    private static SpannableStringBuilder formatProse(String prose, boolean[] hasLinks) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        String[] lines = prose.split("\n", -1);
        int textPrimary = AuraUiHelper.textPrimary();
        int textSecondary = AuraUiHelper.textSecondary();
        int accent = AuraUiHelper.accentBlue();
        int greenCol = AuraUiHelper.softGreenText();

        List<int[]> quoteRanges = null;

        for (int i = 0; i < lines.length; i++) {
            if (i > 0) out.append('\n');
            String line = lines[i];
            String trimmed = line.trim();

            // Heading (#, ##, ###)
            if (trimmed.startsWith("#")) {
                int lvl = 0;
                while (lvl < trimmed.length() && lvl < 6 && trimmed.charAt(lvl) == '#') lvl++;
                if (lvl > 0 && lvl < trimmed.length() && trimmed.charAt(lvl) == ' ') {
                    int start = out.length();
                    appendInlineFormatted(out, trimmed.substring(lvl + 1).trim(), hasLinks);
                    int end = out.length();
                    if (end > start) {
                        out.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new ForegroundColorSpan(textPrimary), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        float scale = lvl == 1 ? 1.20f : (lvl == 2 ? 1.12f : 1.05f);
                        out.setSpan(new RelativeSizeSpan(scale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    continue;
                }
            }

            // Blockquote (>) — defer ParagraphStyle spans until after '\n' exists to respect Android paragraph boundaries
            if (trimmed.startsWith("> ") || trimmed.equals(">")) {
                int qStart = out.length();
                if (trimmed.length() > 2) {
                    appendInlineFormatted(out, trimmed.substring(2), hasLinks);
                } else {
                    out.append(" ");
                }
                int qEnd = out.length();
                if (qEnd > qStart) {
                    if (quoteRanges == null) quoteRanges = new ArrayList<>();
                    quoteRanges.add(new int[]{qStart, qEnd});
                    out.setSpan(new ForegroundColorSpan(textSecondary), qStart, qEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new StyleSpan(Typeface.ITALIC), qStart, qEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                continue;
            }

            // Task checklist (- [ ] or - [x] / - [X])
            if (trimmed.startsWith("- [ ] ") || trimmed.startsWith("* [ ] ")) {
                int cStart = out.length();
                out.append("\u2610  ");
                out.setSpan(new ForegroundColorSpan(accent), cStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appendInlineFormatted(out, trimmed.substring(6), hasLinks);
                continue;
            }
            if (trimmed.startsWith("- [x] ") || trimmed.startsWith("- [X] ")
                    || trimmed.startsWith("* [x] ") || trimmed.startsWith("* [X] ")) {
                int cStart = out.length();
                out.append("\u2611  ");
                out.setSpan(new ForegroundColorSpan(greenCol), cStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                int tStart = out.length();
                appendInlineFormatted(out, trimmed.substring(6), hasLinks);
                if (out.length() > tStart) {
                    out.setSpan(new ForegroundColorSpan(textSecondary), tStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new StrikethroughSpan(), tStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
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
                out.setSpan(new ForegroundColorSpan(accent), bulletStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appendInlineFormatted(out, trimmed.substring(2), hasLinks);
                continue;
            }

            // Numbered list item (1. text, 2. text, ...)
            Matcher nm = NUMBERED_RE.matcher(trimmed);
            if (nm.matches()) {
                int numStart = out.length();
                out.append(nm.group(1)).append("  ");
                out.setSpan(new StyleSpan(Typeface.BOLD), numStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new ForegroundColorSpan(accent), numStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appendInlineFormatted(out, nm.group(2), hasLinks);
                continue;
            }

            appendInlineFormatted(out, line, hasLinks);
        }
        if (quoteRanges != null) {
            int totalLen = out.length();
            for (int[] qr : quoteRanges) {
                int qStart = qr[0];
                int qEnd = qr[1];
                int spanEnd = (qEnd < totalLen && out.charAt(qEnd) == '\n') ? (qEnd + 1) : qEnd;
                if (spanEnd > qStart && spanEnd <= totalLen) {
                    if (Build.VERSION.SDK_INT >= 28) {
                        out.setSpan(new QuoteSpan(accent, AndroidUtilities.dp(3), AndroidUtilities.dp(10)), qStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    } else {
                        out.setSpan(new QuoteSpan(accent), qStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new LeadingMarginSpan.Standard(AndroidUtilities.dp(12)), qStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                }
            }
        }
        return out;
    }

    private static void appendInlineFormatted(SpannableStringBuilder out, String text, boolean[] hasLinks) {
        appendInlineFormatted(out, text, hasLinks, 0);
    }

    private static void appendInlineFormatted(SpannableStringBuilder out, String text, boolean[] hasLinks, int depth) {
        if (depth > 8) {
            out.append(text);
            return;
        }
        int codeBg = AuraUiHelper.softGrayBg();
        int codeFg = AuraUiHelper.textPrimary();
        int linkCol = AuraUiHelper.accentBlue();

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
                    out.append('\u2009').append(inner).append('\u2009');
                    int e = out.length();
                    out.setSpan(new TypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new BackgroundColorSpan(codeBg), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new ForegroundColorSpan(codeFg), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new RelativeSizeSpan(0.92f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = close + 1;
                    continue;
                }
            }
            // Markdown link [label](https://...) with balanced parentheses support
            if (c == '[') {
                int labelClose = text.indexOf(']', i + 1);
                if (labelClose > i + 1 && labelClose + 1 < n && text.charAt(labelClose + 1) == '(') {
                    int urlClose = -1;
                    int depthParen = 1;
                    for (int p = labelClose + 2; p < n; p++) {
                        char uc = text.charAt(p);
                        if (Character.isWhitespace(uc)) break;
                        if (uc == '(') {
                            depthParen++;
                        } else if (uc == ')') {
                            depthParen--;
                            if (depthParen == 0) {
                                urlClose = p;
                                break;
                            }
                        }
                    }
                    if (urlClose > labelClose + 2) {
                        String rawUrl = text.substring(labelClose + 2, urlClose).trim();
                        if ((rawUrl.startsWith("https://") || rawUrl.startsWith("http://")) && !rawUrl.contains(" ")) {
                            int s = out.length();
                            appendInlineFormatted(out, text.substring(i + 1, labelClose), hasLinks, depth + 1);
                            int e = out.length();
                            if (e > s) {
                                out.setSpan(new SafeUrlSpan(rawUrl), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                                out.setSpan(new ForegroundColorSpan(linkCol), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                                if (hasLinks != null) hasLinks[0] = true;
                            }
                            i = urlClose + 1;
                            continue;
                        }
                    }
                }
            }
            // Bare http(s):// link
            if (c == 'h' && (text.startsWith("https://", i) || text.startsWith("http://", i))
                    && (i == 0 || !Character.isLetterOrDigit(text.charAt(i - 1)))) {
                int end = i;
                int parenDepth = 0;
                while (end < n && !Character.isWhitespace(text.charAt(end))) {
                    char ch = text.charAt(end);
                    if (ch == '(') {
                        parenDepth++;
                    } else if (ch == ')') {
                        if (parenDepth == 0) break;
                        parenDepth--;
                    } else if (ch == ']' || ch == '>' || ch == '"' || ch == '\'') {
                        break;
                    }
                    end++;
                }
                while (end > i + 8 && (text.charAt(end - 1) == '.' || text.charAt(end - 1) == ',' || text.charAt(end - 1) == ';'
                        || text.charAt(end - 1) == '!' || text.charAt(end - 1) == '?' || text.charAt(end - 1) == ':')) {
                    end--;
                }
                String url = text.substring(i, end);
                if (url.length() > 10) {
                    int s = out.length();
                    out.append(url);
                    out.setSpan(new SafeUrlSpan(url), s, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new ForegroundColorSpan(linkCol), s, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    if (hasLinks != null) hasLinks[0] = true;
                    i = end;
                    continue;
                }
            }
            // Strikethrough ~~text~~
            if (c == '~' && i + 1 < n && text.charAt(i + 1) == '~') {
                int close = text.indexOf("~~", i + 2);
                if (close > i + 2) {
                    int s = out.length();
                    appendInlineFormatted(out, text.substring(i + 2, close), hasLinks, depth + 1);
                    int e = out.length();
                    if (e > s) {
                        out.setSpan(new StrikethroughSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    i = close + 2;
                    continue;
                }
            }
            // Bold+Italic ***text*** (must precede **bold**)
            if (c == '*' && i + 2 < n && text.charAt(i + 1) == '*' && text.charAt(i + 2) == '*') {
                int close = text.indexOf("***", i + 3);
                if (close > i + 3) {
                    int s = out.length();
                    appendInlineFormatted(out, text.substring(i + 3, close), hasLinks, depth + 1);
                    int e = out.length();
                    if (e > s) {
                        out.setSpan(new StyleSpan(Typeface.BOLD_ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    i = close + 3;
                    continue;
                }
            }
            // Bold **text**
            if (c == '*' && i + 1 < n && text.charAt(i + 1) == '*') {
                int close = text.indexOf("**", i + 2);
                if (close > i + 2) {
                    int s = out.length();
                    appendInlineFormatted(out, text.substring(i + 2, close), hasLinks, depth + 1);
                    int e = out.length();
                    if (e > s) {
                        out.setSpan(new StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    i = close + 2;
                    continue;
                }
            }
            // Italic *text* (guarded against arithmetic/identifiers like 2*3*4 or foo_bar*baz)
            if (c == '*' && (i + 1 >= n || text.charAt(i + 1) != ' ')) {
                char prevCh = i > 0 ? text.charAt(i - 1) : ' ';
                boolean prevBoundary = !(Character.isLetterOrDigit(prevCh) || prevCh == '_');
                if (prevBoundary) {
                    int close = text.indexOf('*', i + 1);
                    int nl = text.indexOf('\n', i + 1);
                    if (close > i + 1 && text.charAt(close - 1) != ' ' && (nl < 0 || nl > close)) {
                        char nextCh = close + 1 < n ? text.charAt(close + 1) : ' ';
                        boolean nextBoundary = !(Character.isLetterOrDigit(nextCh) || nextCh == '_');
                        if (nextBoundary) {
                            int s = out.length();
                            appendInlineFormatted(out, text.substring(i + 1, close), hasLinks, depth + 1);
                            int e = out.length();
                            if (e > s) {
                                out.setSpan(new StyleSpan(Typeface.ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                            }
                            i = close + 1;
                            continue;
                        }
                    }
                }
            }
            out.append(c);
            i++;
        }
    }

    private static final class SafeUrlSpan extends URLSpan {
        SafeUrlSpan(String url) {
            super(url);
        }

        @Override
        public void onClick(View widget) {
            try {
                Context ctx = widget != null ? widget.getContext() : null;
                if (ctx != null && !TextUtils.isEmpty(getURL())) {
                    Browser.openUrl(ctx, getURL());
                    return;
                }
                super.onClick(widget);
            } catch (Throwable ignore) {
                try {
                    super.onClick(widget);
                } catch (Throwable ignore2) {
                }
            }
        }
    }
}
