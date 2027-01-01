package io.github.semperfoderis.familyassistant;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns a bank message into a record using the user's template. Pure Java, no Android, no network. */
public final class Parser {
    private Parser() {}

    public static final class Record {
        public String kind, currency = "", merchant = "", card = "", date, time = "";
        public double amount;
        public Double balance;
    }

    private static final Pattern FIELD =
            Pattern.compile("\\{(amount|currency|merchant|card|date|time|balance|any)\\}");
    private static final String NUMBER = "\\d(?:[\\d\\u0020\\u00a0\\u202f,.']*\\d)?";

    /** Direction marks removed, Arabic digits converted, whitespace collapsed. */
    public static String clean(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\u200e' || c == '\u200f' || (c >= '\u202a' && c <= '\u202e')
                    || (c >= '\u2066' && c <= '\u2069')) continue;
            if (c >= '\u0660' && c <= '\u0669') c = (char) ('0' + c - '\u0660');
            else if (c >= '\u06f0' && c <= '\u06f9') c = (char) ('0' + c - '\u06f0');
            else if (c == '\u066b') c = '.';
            else if (c == '\u066c') c = ',';
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) c = ' ';
            b.append(c);
        }
        return b.toString().replaceAll(" +", " ").trim();
    }

    /** "1,234.50", "1 234,50" and "1234" to a number. */
    public static double number(String text) {
        String s = text == null ? "" : text.replaceAll("[\\s\\u00a0\\u202f']", "").replaceAll("^[.,]+|[.,]+$", "");
        if (s.contains(",") && s.contains(".")) {
            char thousands = s.lastIndexOf(',') < s.lastIndexOf('.') ? ',' : '.';
            s = s.replace(String.valueOf(thousands), "");
        } else if (s.matches("\\d{1,3}(,\\d{3})+") || s.matches("[1-9]\\d{0,2}(\\.\\d{3})+")) {
            s = s.replace(",", "").replace(".", "");
        }
        return Double.parseDouble(s.replace(',', '.'));
    }

    /** Template with {placeholders} to a regular expression. "re:..." is taken as a raw expression. */
    public static Pattern compile(String template) {
        int flags = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        if (template.startsWith("re:")) return Pattern.compile(template.substring(3), flags);
        String t = clean(template);
        Matcher m = FIELD.matcher(t);
        StringBuilder rx = new StringBuilder();
        List<String> used = new ArrayList<>();
        int at = 0;
        boolean lazyTail = false;
        int wildcards = 0;
        while (m.find()) {
            literal(rx, t.substring(at, m.start()));
            String name = m.group(1);
            String body;
            switch (name) {
                case "amount": case "balance": body = NUMBER; break;
                case "currency": body = "[^\\s\\d.,;:*]{1,4}"; break;
                case "card": body = "\\d{3,8}"; break;
                case "date": body = "\\d{1,4}[./-]\\d{1,2}(?:[./-]\\d{1,4})?"; break;
                case "time": body = "\\d{1,2}:\\d{2}(?::\\d{2})?"; break;
                default: body = ".{1,80}?";
            }
            if (name.equals("any")) rx.append("(?:").append(body).append(')');
            else if (used.contains(name)) rx.append("(?:").append(body).append(')');
            else {
                rx.append("(?<").append(name).append('>').append(body).append(')');
                used.add(name);
            }
            at = m.end();
            lazyTail = body.equals(".{1,80}?") && at == t.length();
            if (body.equals(".{1,80}?") && ++wildcards > 3) throw new IllegalArgumentException("too many wildcards");
        }
        literal(rx, t.substring(at));
        if (lazyTail) rx.append("(?=\\.?$)");
        if (!used.contains("amount")) throw new IllegalArgumentException("no {amount}");
        return Pattern.compile(rx.toString(), flags);
    }

    private static void literal(StringBuilder rx, String text) {
        String[] parts = text.split(" ", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) rx.append("\\s*");
            if (!parts[i].isEmpty()) rx.append(Pattern.quote(parts[i]));
        }
    }

    private static String group(Matcher m, String name) {
        try {
            String g = m.group(name);
            return g == null ? "" : g.trim();
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /** null when the template does not match. */
    public static Record apply(String template, String kind, String text, String defaultCurrency, LocalDate today) {
        Matcher m = compile(template).matcher(clean(text));
        if (!m.find()) return null;
        Record r = new Record();
        r.kind = kind;
        try {
            String amount = group(m, "amount");
            // Some currencies have three decimals: there "12.500" is twelve and a half.
            boolean three = (group(m, "currency") + " " + defaultCurrency).toUpperCase(Locale.ROOT)
                    .matches("(KWD|BHD|OMR|JOD|TND) .*");
            r.amount = Math.round((three && amount.matches("\\d+\\.\\d{3}") ? Double.parseDouble(amount) : number(amount))
                    * 100) / 100.0;
            String balance = group(m, "balance");
            if (!balance.isEmpty()) r.balance = number(balance);
        } catch (NumberFormatException e) {
            return null;
        }
        if (!(r.amount > 0)) return null;
        String currency = group(m, "currency");
        r.currency = (currency.isEmpty() ? defaultCurrency : currency).toUpperCase(Locale.ROOT);
        String merchant = group(m, "merchant");
        r.merchant = merchant.length() > 80 ? merchant.substring(0, 80) : merchant;
        r.card = group(m, "card");
        r.time = group(m, "time");
        r.date = date(group(m, "date"), today);
        return r;
    }

    /** Day first (31.12.2026, 31/12/26, 31.12) or year first (2026-12-31); otherwise today. */
    public static String date(String text, LocalDate today) {
        try {
            String[] p = text.split("[./-]");
            int y, mo, d;
            if (p[0].length() == 4) {
                y = Integer.parseInt(p[0]); mo = Integer.parseInt(p[1]); d = Integer.parseInt(p[2]);
            } else {
                d = Integer.parseInt(p[0]); mo = Integer.parseInt(p[1]);
                y = p.length > 2 ? Integer.parseInt(p[2]) : today.getYear();
                if (y < 100) y += 2000;
                if (p.length == 2 && LocalDate.of(y, mo, d).isAfter(today.plusDays(2))) y--;
            }
            return LocalDate.of(y, mo, d).toString();
        } catch (RuntimeException e) {
            return today.toString();
        }
    }
}
