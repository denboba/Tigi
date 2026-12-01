package org.nilak.writer;

import android.text.Spannable;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;

import org.telegram.messenger.Utilities;
import org.telegram.utils.code.highlight.CodeHighlighting;
import org.telegram.utils.code.highlight.PrismaTokenStyles;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Code blocks in a Barruu: the languages a writer can pick, a guess when none is picked, and syntax colours made for
 * the dark code card (the same in light and dark themes). Highlighting is Telegram's own (Prism), run off the main thread.
 */
public final class WriterCode {

    /** Language ids as Prism knows them, and how they are shown */
    public static final String[] LANGUAGES = {
        "python", "javascript", "typescript", "java", "kotlin", "c", "cpp", "csharp", "go", "rust", "swift", "php",
        "ruby", "sql", "markup", "css", "json", "bash"
    };
    private static final String[] NAMES = {
        "Python", "JavaScript", "TypeScript", "Java", "Kotlin", "C", "C++", "C#", "Go", "Rust", "Swift", "PHP",
        "Ruby", "SQL", "HTML", "CSS", "JSON", "Bash"
    };

    public static final int CARD = 0xFF1E1A26;
    public static final int TEXT = 0xFFE9E3F5;
    public static final int LABEL = 0xFFB9A6E0;
    private static final int KEYWORD = 0xFFC792EA;
    private static final int OPERATOR = 0xFF89DDFF;
    private static final int CONSTANT = 0xFFFFCB6B;
    private static final int STRING = 0xFFC3E88D;
    private static final int NUMBER = 0xFFF78C6C;
    private static final int COMMENT = 0xFF8A8399;
    private static final int FUNCTION = 0xFF82AAFF;

    private static final Pattern PYTHON = Pattern.compile("(^|\\n)\\s*(def |import |from \\S+ import |print\\(|elif |class \\w+(\\(.*\\))?:)");
    private static final Pattern JAVA = Pattern.compile("(public|private|protected) (static )?(class|void|final|int|String)|System\\.out\\.");
    private static final Pattern KOTLIN = Pattern.compile("(^|\\n)\\s*(fun |val |var \\w+\\s*[:=])");
    private static final Pattern JAVASCRIPT = Pattern.compile("(^|\\n)\\s*(const |let |function |export |import .* from )|=>|console\\.log");
    private static final Pattern C_FAMILY = Pattern.compile("#include\\s*<|int main\\s*\\(|std::|printf\\(");
    private static final Pattern GO = Pattern.compile("(^|\\n)\\s*(package \\w+|func \\w+\\(|fmt\\.)");
    private static final Pattern RUST = Pattern.compile("(^|\\n)\\s*(fn \\w+|let mut |use std::)|println!");
    private static final Pattern PHP = Pattern.compile("<\\?php|\\$\\w+\\s*=");
    private static final Pattern SQL = Pattern.compile("(?i)\\b(select .+ from|insert into|create table|update \\w+ set)\\b");
    private static final Pattern MARKUP = Pattern.compile("(?i)<(html|div|span|body|p|a|head)[\\s>]");
    private static final Pattern JSON = Pattern.compile("^\\s*[\\[{]\\s*\"");
    private static final Pattern BASH = Pattern.compile("(^|\\n)\\s*(#!/bin/|sudo |apt |npm |git |cd |echo )");

    /** A code block's own colour span, so a new highlight can replace the old one */
    public static final class Color extends ForegroundColorSpan {
        public Color(int color) {
            super(color);
        }
    }

    private WriterCode() {
    }

    /** "Python" for "python"; null when the id is not one of the list */
    public static String name(String language) {
        for (int i = 0; i < LANGUAGES.length; i++) {
            if (LANGUAGES[i].equals(language)) {
                return NAMES[i];
            }
        }
        return null;
    }

    /** The language the writer picked, otherwise a guess from the code (empty when it cannot tell) */
    public static String effective(String picked, CharSequence code) {
        return !TextUtils.isEmpty(picked) ? picked : guess(code);
    }

    public static String guess(CharSequence code) {
        if (TextUtils.isEmpty(code)) {
            return "";
        }
        final String text = code.toString();
        if (JSON.matcher(text).find()) return "json";
        if (MARKUP.matcher(text).find()) return "markup";
        if (PHP.matcher(text).find() && text.contains("<?")) return "php";
        if (JAVA.matcher(text).find()) return "java";
        if (KOTLIN.matcher(text).find()) return "kotlin";
        if (C_FAMILY.matcher(text).find()) return "cpp";
        if (GO.matcher(text).find()) return "go";
        if (RUST.matcher(text).find()) return "rust";
        if (PYTHON.matcher(text).find()) return "python";
        if (JAVASCRIPT.matcher(text).find()) return "javascript";
        if (SQL.matcher(text).find()) return "sql";
        if (BASH.matcher(text).find()) return "bash";
        return "";
    }

    /** Colours `target` (whose text must stay as it is) for `language`; `onDone` runs on the main thread */
    public static void highlight(Spannable target, String language, Runnable onDone) {
        final String code = target.toString();
        if (TextUtils.isEmpty(language) || code.isEmpty()) {
            clear(target);
            if (onDone != null) {
                onDone.run();
            }
            return;
        }
        CodeHighlighting.highlightEditable(code, language.toLowerCase(Locale.ROOT), (Utilities.Callback<android.text.SpannableString>) result -> {
            if (!code.equals(target.toString())) {
                // The code changed meanwhile: the next highlight brings it up to date
                return;
            }
            clear(target);
            for (CodeHighlighting.ColorSpan span : result.getSpans(0, result.length(), CodeHighlighting.ColorSpan.class)) {
                final int color = color(span.group);
                if (color != 0) {
                    target.setSpan(new Color(color), result.getSpanStart(span), result.getSpanEnd(span), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            if (onDone != null) {
                onDone.run();
            }
        });
    }

    private static void clear(Spannable target) {
        for (Color span : target.getSpans(0, target.length(), Color.class)) {
            target.removeSpan(span);
        }
    }

    private static int color(int group) {
        switch (PrismaTokenStyles.legacyGroup(group)) {
            case CodeHighlighting.MATCH_KEYWORD: return KEYWORD;
            case CodeHighlighting.MATCH_OPERATOR: return OPERATOR;
            case CodeHighlighting.MATCH_CONSTANT: return CONSTANT;
            case CodeHighlighting.MATCH_STRING: return STRING;
            case CodeHighlighting.MATCH_NUMBER: return NUMBER;
            case CodeHighlighting.MATCH_COMMENT: return COMMENT;
            case CodeHighlighting.MATCH_FUNCTION: return FUNCTION;
            default: return 0;
        }
    }
}
