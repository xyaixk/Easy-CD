package com.easy.cd.deploy.queue;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DeployLogSanitizer {

    private static final Pattern URL_PASSWORD = Pattern.compile("(://[^\\s/:@]*:)[^\\s/@]+@");
    private static final Pattern AUTH = Pattern.compile("(?i)(\\b(?:Bearer|Basic)\\h+)[^\\s,;\"']+");
    private static final String SECRET_KEY = "(?:password|passwd|pwd|token|secret|api[-_]?key|access[-_]?key|authorization)";
    private static final String OPTION_KEY = "--?[\\w.-]{0,128}" + SECRET_KEY;
    private static final Pattern OPTION = Pattern.compile(
            "(?i)(?<![\\w.-])" + OPTION_KEY + "(?:\\h*+[:=]\\h*+|\\h++)(?=\\S)(?!" + OPTION_KEY + "[\\h:=])");
    private static final String SHELL_SINGLE_QUOTE = "'\\''";
    private static final Pattern JSON_OPTION = Pattern.compile(
            "(?i)(\"" + OPTION_KEY + "(?:\"\\h*,\\h*\"|=))[^\"\\\\\\r\\n]*+(?:\\\\.[^\"\\\\\\r\\n]*+)*+");
    private static final Pattern ENV = Pattern.compile(
            "(?i)([\"'][\\w.-]{0,128}" + SECRET_KEY + "=)[^\"'\\r\\n]*");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(" + SECRET_KEY
                    + "[\"']?\\h*[:=]\\h*)(?:\"[^\"\\r\\n]*\"|'[^'\\r\\n]*'|[^\\s,;&\"']+)");

    private DeployLogSanitizer() { }

    public static String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = URL_PASSWORD.matcher(text).replaceAll("$1***@");
        masked = JSON_OPTION.matcher(masked).replaceAll("$1***");
        masked = ENV.matcher(masked).replaceAll("$1***");
        masked = AUTH.matcher(masked).replaceAll("$1***");
        return SECRET.matcher(maskOptions(masked)).replaceAll("$1***");
    }

    private static String maskOptions(String text) {
        Matcher option = OPTION.matcher(text);
        if (!option.find()) {
            return text;
        }
        StringBuilder masked = new StringBuilder();
        int offset = 0;
        char outer = 0;
        do {
            for (int i = offset; i < option.start(); i++) {
                char ch = text.charAt(i);
                if (ch == '\n' || ch == '\r') outer = 0;
                else if (ch == '\\' && outer != '\'') i++;
                else if (ch == outer) outer = 0;
                else if (outer == 0 && (ch == '"' || ch == '\'')) outer = ch;
            }
            masked.append(text, offset, option.end()).append("***");
            offset = argumentEnd(text, option.end(), outer);
        } while (option.find(offset));
        return masked.append(text, offset, text.length()).toString();
    }

    // 逐字符消费一个参数，避免长串转义符触发正则递归；截断的引号最多遮蔽当前行。
    private static int argumentEnd(String text, int start, char outer) {
        String quote = null;
        int i = start;
        while (i < text.length()) {
            char ch = text.charAt(i);
            if (ch == '\r' || ch == '\n' || (quote == null && Character.isWhitespace(ch))) {
                break;
            }
            if (quote != null && text.startsWith(quote, i)) {
                i += quote.length();
                if (SHELL_SINGLE_QUOTE.equals(quote) && text.startsWith("'", i)) {
                    return i;
                }
                quote = null;
                continue;
            }
            if (i > start && quote == null && ch == outer && !text.startsWith(SHELL_SINGLE_QUOTE, i)) {
                break;
            }
            if (i == start && text.startsWith(SHELL_SINGLE_QUOTE, i)) {
                // docker service update --args 的单引号转义。
                quote = SHELL_SINGLE_QUOTE;
            } else if (i == start && (text.startsWith("\\\"", i) || text.startsWith("\\'", i))) {
                quote = text.substring(i, i + 2);
            } else if (quote == null && (ch == '"' || ch == '\'')) {
                quote = String.valueOf(ch);
            } else {
                if (ch == '\\' && i + 1 < text.length()
                        && text.charAt(i + 1) != '\r' && text.charAt(i + 1) != '\n') {
                    i++;
                }
                i++;
                continue;
            }
            i += quote.length();
        }
        return i;
    }
}
