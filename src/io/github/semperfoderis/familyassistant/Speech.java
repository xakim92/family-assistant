package io.github.semperfoderis.familyassistant;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Splits dictated shopping ("картошка три килограмма молоко два литра") into products. Speech recognition
 * gives no punctuation, so the borders come from quantities, known product words and word forms.
 * It is a set of rules, not a grammar: the screen shows what was added and can undo it.
 */
final class Speech {
    private Speech() {}

    interface Known {
        /** True when the word is a product from the dictionary. */
        boolean product(String word);
    }

    private static final String[][] NUMBERS = {
            {"1", "один одна одно одну one"}, {"2", "два две пара пару two couple"}, {"3", "три three"},
            {"4", "четыре four"}, {"5", "пять five"}, {"6", "шесть six"}, {"7", "семь seven"}, {"8", "восемь eight"},
            {"9", "девять nine"}, {"10", "десять ten"}, {"11", "одиннадцать eleven"}, {"12", "двенадцать twelve"},
            {"13", "тринадцать"}, {"14", "четырнадцать"}, {"15", "пятнадцать fifteen"}, {"16", "шестнадцать"},
            {"17", "семнадцать"}, {"18", "восемнадцать"}, {"19", "девятнадцать"}, {"20", "двадцать twenty"},
            {"30", "тридцать thirty"}, {"40", "сорок forty"}, {"50", "пятьдесят fifty"}, {"100", "сто hundred"},
            {"200", "двести"}, {"250", "двести-пятьдесят"}, {"300", "триста"}, {"400", "четыреста"},
            {"500", "пятьсот"}, {"0.5", "пол половина половину half"}, {"1.5", "полтора полторы"}};

    private static final String[][] UNITS = {
            {"kg", "kg|kilos?|kilograms?|кг|кило|килограмм(а|ов)?"}, {"g", "g|grams?|г|гр|грамм(а|ов)?"},
            {"l", "l|liters?|litres?|л|литр(а|ов)?"}, {"ml", "ml|мл|миллилитр(а|ов)?"},
            {"pcs", "pcs|pieces?|шт|штук(а|и|у)?"}, {"pack", "packs?|packets?|уп|упаков(ка|ки|ок|ку)|пач(ка|ки|ек|ку)|пакет(а|ов|ика|иков)?"},
            {"bottle", "bottles?|бутыл(ка|ки|ок|ку)"}};

    /** Names that are two words although each could be a product on its own. */
    private static final String[] PHRASES = {"кока кола", "coca cola", "apple juice", "orange juice", "tomato juice",
            "tomato paste", "olive oil", "sunflower oil", "peanut butter", "ice cream", "toilet paper", "paper towels",
            "chicken breast", "chicken thighs", "chicken wings", "cottage cheese", "sour cream", "bell pepper",
            "black pepper", "trash bags", "green tea", "washing powder", "dish soap", "baking soda", "chicken fillet",
            "филе минтая", "филе индейки", "филе курицы", "филе трески", "филе лосося", "грудка индейки",
            "крылья курицы", "ножки курицы", "печень трески"};

    private static final Set<String> ADJECTIVES_EN = new HashSet<>(Arrays.asList(
            "green", "red", "white", "black", "brown", "fresh", "greek", "minced", "whole", "frozen", "sweet", "young"));
    private static final Set<String> GLUE = new HashSet<>(Arrays.asList("для", "из", "без", "со", "с", "на", "в", "for", "with", "without"));
    /** These end like adjectives but are nouns. */
    private static final Set<String> NOUNS = new HashSet<>(Arrays.asList(
            "мороженое", "мороженого", "пирожное", "пирожные", "пирожных", "шампанское", "шампанского"));

    private static final class Part {
        final List<String> words = new ArrayList<>();
        String head = "";
        double qty;
        String unit = "";
        boolean quantity, of;
    }

    static List<Core.Item> split(String text, Known known) {
        List<Core.Item> out = new ArrayList<>();
        String clean = Parser.clean(text)
                .replaceAll("(?<=\\d)(?=(?:кг|г|гр|л|мл|шт|kg|g|l|ml|pcs)(?![\\p{L}]))", " ");
        // Commas, semicolons and "и"/"and" are certain borders. "3,2" stays one number.
        for (String segment : clean.split("(?:(?<!\\d),|,(?!\\d)|[;\\n]|(?<![\\p{L}])(?:и|and|ещё|еще)(?![\\p{L}]))+"))
            resolve(parts(segment.trim(), known), out);
        return out;
    }

    private static String unitOf(String word) {
        for (String[] u : UNITS) if (word.matches(u[1])) return u[0];
        return "";
    }

    private static double numberOf(String word) {
        if (word.matches("\\d+([.,]\\d+)?")) return Double.parseDouble(word.replace(',', '.'));
        for (String[] n : NUMBERS) for (String w : n[1].split(" ")) if (w.equals(word)) return Double.parseDouble(n[0]);
        return 0;
    }

    private static boolean adjective(String w) {
        if (ADJECTIVES_EN.contains(w)) return true;
        return w.length() >= 5 && !NOUNS.contains(w) && w.matches(".*(ый|ий|ой|ая|яя|ое|ее|ые|ие|ого|его|ых|их|ую|юю|ей)")
                && !w.matches(".*(стей|лей|ней|чей|рей)");
    }

    /** m, f, n or p (plural) by the ending; good enough to tie an adjective to its noun. */
    private static char gender(String w) {
        if (w.matches(".*(ые|ие|ы|и)")) return 'p';
        if (w.matches(".*(ая|яя|а|я)")) return 'f';
        if (w.matches(".*(ое|ее|о|е)")) return 'n';
        return 'm';
    }

    /** Words and quantities in the order they were said. */
    private static List<Part> parts(String segment, Known known) {
        List<Part> out = new ArrayList<>();
        if (segment.isEmpty()) return out;
        String[] said = segment.split(" +");
        String[] low = new String[said.length];
        for (int i = 0; i < said.length; i++) low[i] = said[i].toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("\\.$", "");
        Part current = null;
        List<String> held = new ArrayList<>(); // adjectives waiting for their noun
        for (int i = 0; i < said.length; i++) {
            String w = low[i], next = i + 1 < said.length ? low[i + 1] : "";

            // ----- quantity -----
            double n = 0;
            String unit = "";
            int used = 0;
            boolean percent = w.endsWith("%") || (numberOf(w) > 0 && next.matches("процент(а|ов)?|percent|%"));
            if (!percent) {
                if (w.equals("полкило") || w.equals("поллитра")) {
                    n = 0.5;
                    unit = w.equals("полкило") ? "kg" : "l";
                    used = 1;
                } else if (w.equals("десяток") || w.equals("dozen")) {
                    n = w.equals("dozen") ? 12 : 10;
                    unit = "pcs";
                    used = 1;
                } else if ((w.equals("a") || w.equals("an")) && (next.equals("dozen") || !unitOf(next).isEmpty())) {
                    continue;
                } else if (numberOf(w) > 0) {
                    n = numberOf(w);
                    used = 1;
                    // "двадцать пять", "два с половиной"
                    if (n >= 20 && numberOf(next) > 0 && numberOf(next) < n && numberOf(next) >= 1) {
                        n += numberOf(next);
                        used = 2;
                    } else if (next.equals("с") && i + 2 < said.length && low[i + 2].startsWith("половин")) {
                        n += 0.5;
                        used = 3;
                    } else if (w.equals("half") && next.equals("a")) used = 2;
                    String after = i + used < said.length ? low[i + used] : "";
                    if (!unitOf(after).isEmpty()) {
                        unit = unitOf(after);
                        used++;
                    } else unit = "pcs";
                } else if (w.length() > 3 && !unitOf(w).isEmpty() && !next.equals("для")) {
                    n = 1; // "литр молока", "пачка масла"
                    unit = unitOf(w);
                    used = 1;
                }
            }
            if (used > 0) {
                flush(out, current, held);
                current = null;
                Part q = new Part();
                q.quantity = true;
                q.qty = n;
                q.unit = unit;
                i += used - 1;
                if (i + 1 < said.length && low[i + 1].equals("of")) {
                    q.of = true;
                    i++;
                }
                out.add(q);
                continue;
            }

            // ----- product words -----
            if (percent) {
                if (current == null) current = new Part();
                current.words.add(said[i]);
                if (!w.endsWith("%")) current.words.add(said[++i]);
                continue;
            }
            if (GLUE.contains(w) && current != null && i + 1 < said.length) {
                current.words.add(said[i]);
                current.words.add(said[++i]);
                continue;
            }
            int phrase = 0;
            for (String p : PHRASES) {
                String[] two = p.split(" ");
                if (two[0].equals(w) && two[1].equals(next)) phrase = 2;
            }
            if (phrase == 0 && adjective(w)) {
                held.add(said[i]);
                continue;
            }
            boolean product = phrase > 0 || next.equals("для") || known.product(w); // "пакеты для мусора"
            if (current != null && !current.head.isEmpty() && !product && held.isEmpty()) {
                current.words.add(said[i]); // a brand or a detail after the product: "кофе якобс"
                continue;
            }
            if (current != null && !current.head.isEmpty()) {
                // "сок яблочный молоко": the adjective agrees with what came before, not with what follows.
                List<String> back = new ArrayList<>();
                for (String a : held) {
                    char g = gender(a.toLowerCase(Locale.ROOT));
                    if (g == gender(current.head) && g != gender(w)) back.add(a);
                }
                current.words.addAll(back);
                held.removeAll(back);
                out.add(current);
                current = null;
            }
            if (current == null) current = new Part();
            current.words.addAll(held);
            held.clear();
            current.words.add(said[i]);
            current.head = w;
            if (phrase == 2) current.words.add(said[++i]);
        }
        flush(out, current, held);
        return out;
    }

    private static void flush(List<Part> out, Part current, List<String> held) {
        if (current == null && held.isEmpty()) return;
        if (current == null) current = new Part();
        current.words.addAll(held);
        if (current.head.isEmpty() && !held.isEmpty()) current.head = held.get(held.size() - 1).toLowerCase(Locale.ROOT);
        held.clear();
        out.add(current);
    }

    /** The form a noun takes after a number: "молока", "яиц", "помидоров". */
    private static boolean genitive(String w) {
        if (w.endsWith("ка") && !w.matches(".*(ока|ака|ука)")) return false; // "картошка", but "молока"
        return w.matches(".*(а|я|у|ы|и|ов|ев|ей|иц)") || w.equals("яблок") || w.equals("груш") || w.equals("слив");
    }

    /** Give every quantity to the product before or after it. */
    private static void resolve(List<Part> parts, List<Core.Item> out) {
        boolean endsWithQuantity = !parts.isEmpty() && parts.get(parts.size() - 1).quantity;
        for (int i = 0; i < parts.size(); i++) {
            Part q = parts.get(i);
            if (!q.quantity) continue;
            Part before = i > 0 && !parts.get(i - 1).quantity ? parts.get(i - 1) : null;
            Part after = i + 1 < parts.size() && !parts.get(i + 1).quantity ? parts.get(i + 1) : null;
            boolean back;
            if (before == null || before.qty > 0) back = false;
            else if (after == null) back = true;
            else if (q.of) back = false;
            else if (endsWithQuantity) back = true;
            else if (after.head.matches("[a-z].*")) back = true;
            else back = !genitive(after.head);
            Part to = back ? before : after;
            if (to != null) {
                to.qty = q.qty;
                to.unit = q.unit;
            }
        }
        for (Part p : parts) {
            if (p.quantity || p.words.isEmpty()) continue;
            String name = String.join(" ", p.words);
            if (name.length() > 120) name = name.substring(0, 120);
            out.add(new Core.Item(name, p.qty, p.qty > 0 ? p.unit : ""));
        }
    }
}
