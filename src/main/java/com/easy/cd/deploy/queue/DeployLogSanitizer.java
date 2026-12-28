package com.easy.cd.deploy.queue;

import java.util.regex.Pattern;

public final class DeployLogSanitizer {

    private static final Pattern URL_PASSWORD = Pattern.compile("(://[^\\s/:@]*:)[^\\s/@]+@");
    private static final Pattern AUTH = Pattern.compile("(?i)(\\b(?:Bearer|Basic)\\h+)[^\\s,;\"']+");
    private static final String SECRET_KEY = "(?:password|passwd|pwd|token|secret|api[-_]?key|access[-_]?key|authorization)";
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
        masked = ENV.matcher(masked).replaceAll("$1***");
        masked = AUTH.matcher(masked).replaceAll("$1***");
        return SECRET.matcher(masked).replaceAll("$1***");
    }
}
