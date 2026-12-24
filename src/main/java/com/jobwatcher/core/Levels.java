package com.jobwatcher.core;

import java.util.Locale;
import java.util.regex.Pattern;

public final class Levels {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_]+");

    private Levels() { }

    public static String detect(String... texts) {
        for (String text : texts) {
            if (text == null) continue;
            var matcher = WORD.matcher(text.toLowerCase(Locale.ROOT));
            while (matcher.find()) {
                String level = switch (matcher.group()) {
                    case "junior", "джун", "джуниор", "intern", "стажер", "стажёр" -> "junior";
                    case "middle", "мидл", "миддл" -> "middle";
                    case "senior", "сеньор", "сениор" -> "senior";
                    case "lead", "ведущий", "ведущая", "тимлид" -> "lead";
                    default -> null;
                };
                if (level != null) return level;
            }
        }
        return "—";
    }
}
