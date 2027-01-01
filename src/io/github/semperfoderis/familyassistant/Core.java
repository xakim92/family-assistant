package io.github.semperfoderis.familyassistant;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * All the data and rules. One JSON document, saved through Store (encrypted on the phone).
 * No Android classes here, so the same code is tested on a computer.
 */
public final class Core {
    public interface Store {
        /** "" when there is no data yet. Must throw, not return "", when data exists but can't be read. */
        String load() throws Exception;
        void save(String data) throws Exception;
    }

    private static final String[] LISTS = {"sources", "templates", "tx", "unknown", "tasks", "shopping", "docs", "debts", "seen"};
    private static final String[] OBJECTS = {"settings", "merchants", "limits", "history", "depts"};

    private static final String[] IGNORE = {"one-time password", "one time password", "verification code",
            "код подтверждения", "никому не сообщайте", "одноразовый пароль", "رمز التحقق", "كلمة المرور لمرة واحدة"};
    private static final String[] DECLINED = {"declined", "insufficient funds", "отклонен", "отклонён", "отказ",
            "недостаточно средств", "تم رفض", "مرفوض"};

    private final Store store;
    private final SecureRandom random = new SecureRandom();
    private JSONObject data;
    private String undoShopping, undoHistory;

    public Core(Store store) throws Exception {
        this.store = store;
        load();
    }

    private void load() throws Exception {
        String text = store.load();
        data = text.isEmpty() ? new JSONObject() : new JSONObject(text);
        for (String k : LISTS) if (!data.has(k)) data.put(k, new JSONArray());
        for (String k : OBJECTS) if (!data.has(k)) data.put(k, new JSONObject());
    }

    private boolean closed;

    /** Called before the data is wiped: work still holding this object must not bring it back. */
    public synchronized void close() {
        closed = true;
    }

    private void save() throws Exception {
        if (closed) throw new IllegalStateException("wiped");
        store.save(data.toString());
    }

    public synchronized String exportJson() throws JSONException {
        return data.toString(2);
    }

    public synchronized JSONObject state() throws JSONException {
        JSONObject copy = new JSONObject(data.toString());
        copy.remove("seen");
        copy.remove("depts");
        JSONArray items = copy.getJSONArray("shopping");
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.getJSONObject(i);
            // Also re-read "other" saved by an older, narrower dictionary. A user's own choice is remembered.
            String dept = o.optString("dept");
            if (!o.optBoolean("deleted") && (dept.isEmpty() || dept.equals("other")))
                o.put("dept", deptFor(o.optString("text")));
        }
        copy.put("today", LocalDate.now().toString());
        return copy;
    }

    public synchronized String setting(String key) {
        return data.optJSONObject("settings").optString(key, "");
    }

    /** True when some source listens to this app. Checked before the notification text is even read. */
    public synchronized boolean listens(String pkg) {
        JSONArray sources = data.optJSONArray("sources");
        for (int i = 0; i < sources.length(); i++)
            if (sources.optJSONObject(i).optString("pkg").equals(pkg)) return true;
        return false;
    }

    // ----- incoming notification -----

    /**
     * Nothing is stored unless one of the user's sources matches. Returns "money", "duplicate",
     * "unknown", "task", "money+task" or "" (dropped).
     */
    public synchronized String receive(String pkg, String sender, String message) throws Exception {
        return receive(pkg, sender, message, 0);
    }

    /** when: the time of the message in milliseconds, 0 if unknown. It tells a repeat from a new message. */
    public synchronized String receive(String pkg, String sender, String message, long when) throws Exception {
        String text = cut(Parser.clean(message), 1000);
        sender = cut(Parser.clean(sender), 80);
        if (text.isEmpty()) return "";
        String low = text.toLowerCase(Locale.ROOT);
        boolean secret = secret(low);
        LocalDate day = day(when);
        List<String> out = new ArrayList<>();
        JSONObject budget = match("budget", pkg, sender, low);
        if (budget != null) {
            boolean declined = false;
            for (String w : DECLINED) if (low.contains(w)) declined = true;
            if (!declined) {
                // The user's own template wins over the "one-time code" words.
                Parser.Record rec = parse(text, budget, day);
                if (rec != null) {
                    out.add(addRecord(rec, budget, when) ? "money" : "duplicate");
                } else if (!secret && low.matches(".*\\d.*") && !hasText("unknown", text)) {
                    JSONArray unknown = data.getJSONArray("unknown");
                    unknown.put(new JSONObject().put("uid", uid()).put("text", text).put("pkg", pkg)
                            .put("source", budget.getString("uid")).put("date", day.toString()).put("at", when));
                    while (unknown.length() > 30) unknown.remove(0);
                    out.add("unknown");
                }
            }
        }
        JSONObject task = match("task", pkg, sender, low);
        if (task != null && !secret) {
            // Group titles may carry a changing counter, "Home (3 messages)".
            String hash = hash(pkg + "|" + sender.replaceAll("\\s*\\(\\d+[^)]*\\)", "") + "|" + text + "|" + when);
            JSONArray seen = data.getJSONArray("seen");
            boolean old = false;
            for (int i = 0; i < seen.length(); i++) if (seen.getString(i).equals(hash)) old = true;
            if (!old && count("tasks", "status", "proposed") < 100) {
                seen.put(hash);
                while (seen.length() > 2000) seen.remove(0);
                data.getJSONArray("tasks").put(new JSONObject().put("uid", uid()).put("title", cut(text, 200))
                        .put("due", "").put("assignee", task.optString("owner")).put("status", "proposed")
                        .put("from", task.optString("appName") + (sender.isEmpty() ? "" : " · " + sender))
                        .put("shared", task.optBoolean("shared")).put("updated", now()));
                out.add("task");
            }
        }
        if (out.isEmpty()) return "";
        save();
        return String.join("+", out);
    }

    private static boolean secret(String low) {
        if (Pattern.compile("(?<![\\p{L}])otp(?![\\p{L}])(?!\\s*bank)").matcher(low).find()) return true;
        for (String w : IGNORE)
            if (Pattern.compile("(?<![\\p{L}])" + Pattern.quote(w)).matcher(low).find()) return true;
        return false;
    }

    private static LocalDate day(long when) {
        return when > 0 ? java.time.Instant.ofEpochMilli(when).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                : LocalDate.now();
    }

    /** A chosen name must appear as whole words: "Ann" is not "Joanna". */
    private static boolean named(String commaList, String sender) {
        String from = sender.replace(',', ' ').replaceAll("\\s+", " ");
        for (String w : commaList.split(",")) {
            String name = w.trim().replaceAll("\\s+", " ");
            if (!name.isEmpty() && Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(name) + "(?![\\p{L}\\p{N}])")
                    .matcher(from).find()) return true;
        }
        return false;
    }

    private JSONObject match(String purpose, String pkg, String sender, String low) throws JSONException {
        JSONArray sources = data.getJSONArray("sources");
        String from = sender.toLowerCase(Locale.ROOT);
        for (int i = 0; i < sources.length(); i++) {
            JSONObject s = sources.getJSONObject(i);
            if (!s.getString("purpose").equals(purpose) || !s.getString("pkg").equals(pkg)) continue;
            String wantSender = s.optString("sender").toLowerCase(Locale.ROOT);
            if (!wantSender.isEmpty() && !named(wantSender, from)) continue;
            String words = s.optString("words").toLowerCase(Locale.ROOT);
            if (!words.isEmpty() && !anyOf(words, low)) continue;
            String card = s.optString("card");
            if (!card.isEmpty() && !Pattern.compile("(?<!\\d)" + Pattern.quote(card) + "(?!\\d)").matcher(low).find())
                continue;
            return s;
        }
        return null;
    }

    private static boolean anyOf(String commaList, String haystack) {
        for (String w : commaList.split(",")) if (!w.trim().isEmpty() && haystack.contains(w.trim())) return true;
        return false;
    }

    private Parser.Record parse(String text, JSONObject source, LocalDate day) throws JSONException {
        JSONArray templates = data.getJSONArray("templates");
        text = cut(text, 300); // bank messages are short; long text makes wildcard matching slow
        String currency = setting("currency").isEmpty() ? "USD" : setting("currency");
        for (int i = 0; i < templates.length(); i++) {
            JSONObject t = templates.getJSONObject(i);
            try {
                Parser.Record r = Parser.apply(t.getString("template"), t.getString("kind"), text, currency,
                        day);
                if (r != null) return r;
            } catch (RuntimeException ignored) {
                // A broken raw expression must not stop the others.
            }
        }
        return null;
    }

    /**
     * Same kind, amount, currency, card, merchant within a day. Another time or balance = two real purchases.
     * With neither in the text, only the same message time means a repeat.
     */
    private boolean addRecord(Parser.Record r, JSONObject source, long when) throws JSONException {
        JSONArray tx = data.getJSONArray("tx");
        LocalDate day = LocalDate.parse(r.date);
        for (int i = 0; i < tx.length(); i++) {
            JSONObject o = tx.getJSONObject(i);
            if (o.optBoolean("manual") || (o.optBoolean("deleted") && o.optString("sig").isEmpty())) continue;
            JSONObject s = o.optBoolean("deleted") ? new JSONObject(o.getString("sig")) : o;
            if (!s.optString("kind").equals(r.kind) || s.optDouble("amount") != r.amount
                    || !s.optString("currency").equals(r.currency) || !s.optString("card").equals(r.card)
                    || !s.optString("merchant").equalsIgnoreCase(r.merchant)) continue;
            if (Math.abs(LocalDate.parse(s.getString("date")).toEpochDay() - day.toEpochDay()) > 1) continue;
            if (!r.time.isEmpty() && !s.optString("time").isEmpty() && !r.time.equals(s.optString("time"))) continue;
            if (r.balance != null && s.has("balance") && s.getDouble("balance") != r.balance) continue;
            boolean detail = (!r.time.isEmpty() && !s.optString("time").isEmpty()) || (r.balance != null && s.has("balance"));
            if (!detail && when > 0 && s.optLong("at") > 0 && Math.abs(when - s.optLong("at")) > 120_000) continue;
            return false;
        }
        JSONObject o = new JSONObject().put("uid", uid()).put("kind", r.kind).put("amount", r.amount)
                .put("currency", r.currency).put("merchant", r.merchant).put("card", r.card).put("date", r.date)
                .put("time", r.time).put("category", category(r.kind, r.merchant)).put("who", source.optString("owner"))
                .put("shared", source.optBoolean("shared")).put("at", when).put("updated", now());
        if (r.balance != null) o.put("balance", (double) r.balance);
        tx.put(o);
        return true;
    }

    private static final String[][] CATEGORIES = {
            {"groceries", "market|grocer|bakery|продукт|пекарн|супермаркет"},
            {"cafes", "cafe|coffee|restaurant|pizza|кафе|кофе|ресторан"},
            {"transport", "taxi|uber|fuel|petrol|metro|такси|азс|метро"},
            {"health", "pharm|clinic|dental|аптек|клиник"},
            {"utilities", "electric|water|internet|mobile|telecom|связь|интернет|жкх"},
            {"clothes", "cloth|shoes|fashion|одежд|обувь"},
            {"home", "furniture|hardware|home|мебел|стройтовар"}};

    private String category(String kind, String merchant) {
        if (kind.equals("income")) return "income";
        String m = merchant.toLowerCase(Locale.ROOT);
        String learned = data.optJSONObject("merchants").optString(m);
        if (!learned.isEmpty()) return learned;
        for (String[] c : CATEGORIES) if (Pattern.compile(c[1]).matcher(m).find()) return c[0];
        return "other";
    }

    // ----- actions from the screen -----

    public synchronized JSONObject act(String action, JSONObject a) throws Exception {
        String before = data.toString();
        JSONObject out = new JSONObject();
        if (action.matches("setItem|addItem|toggleItem|delItem|clearDone")) undoShopping = null;
        try {
            apply(action, a, out);
            save();
        } catch (Exception e) {
            data = new JSONObject(before);
            throw e;
        }
        return out;
    }

    private void apply(String action, JSONObject a, JSONObject out) throws Exception {
        switch (action) {
            case "settings": {
                JSONObject s = data.getJSONObject("settings");
                for (Iterator<String> it = a.keys(); it.hasNext(); ) {
                    String k = it.next();
                    s.put(k, cut(String.valueOf(a.get(k)), 80));
                }
                break;
            }
            case "addSource": {
                String purpose = a.getString("purpose");
                if (!purpose.equals("budget") && !purpose.equals("task")) fail("purpose");
                String pkg = req(a, "pkg", 200);
                boolean all = a.optBoolean("all");
                String sender = str(a, "sender", 200), words = str(a, "words", 200);
                String card = purpose.equals("budget") ? str(a, "card", 8) : "";
                if (sender.isEmpty() && words.isEmpty() && card.isEmpty() && !all) fail("filter");
                data.getJSONArray("sources").put(new JSONObject().put("uid", uid()).put("purpose", purpose)
                        .put("pkg", pkg).put("appName", str(a, "appName", 60)).put("sender", sender)
                        .put("words", words).put("card", card).put("owner", str(a, "owner", 40))
                        .put("shared", a.optBoolean("shared")));
                break;
            }
            case "delSource": remove("sources", a.getString("uid")); break;
            case "addTemplate": {
                String kind = a.getString("kind");
                if (!kind.equals("expense") && !kind.equals("income")) fail("kind");
                String template = req(a, "template", 600);
                try {
                    Parser.compile(template);
                } catch (RuntimeException e) {
                    fail("template");
                }
                data.getJSONArray("templates").put(new JSONObject().put("uid", uid())
                        .put("name", str(a, "name", 60)).put("kind", kind).put("template", template));
                reparse(out);
                break;
            }
            case "delTemplate": remove("templates", a.getString("uid")); break;
            case "testTemplate": {
                Parser.Record r = null;
                try {
                    r = Parser.apply(req(a, "template", 600), a.optString("kind", "expense"), a.optString("text"),
                            setting("currency").isEmpty() ? "USD" : setting("currency"), LocalDate.now());
                } catch (RuntimeException e) {
                    fail("template");
                }
                if (r != null) out.put("result", new JSONObject().put("amount", r.amount).put("currency", r.currency)
                        .put("merchant", r.merchant).put("card", r.card).put("date", r.date).put("time", r.time)
                        .put("balance", r.balance == null ? "" : r.balance));
                break;
            }
            case "delUnknown": remove("unknown", a.getString("uid")); break;
            case "addMoney": {
                String kind = a.getString("kind");
                if (!kind.equals("expense") && !kind.equals("income")) fail("kind");
                double amount = amount(a.getString("amount"));
                if (!(amount > 0)) fail("amount");
                String currency = currency(a.optString("currency"));
                String date = day(a.optString("date"));
                String uid = uid();
                data.getJSONArray("tx").put(new JSONObject().put("uid", uid).put("kind", kind)
                        .put("amount", amount).put("currency", currency).put("merchant", "").put("note", str(a, "note", 200))
                        .put("card", "").put("date", date.isEmpty() ? LocalDate.now().toString() : date).put("time", "")
                        .put("category", kind.equals("income") ? "income" : or(str(a, "category", 40), "other"))
                        .put("who", str(a, "who", 40)).put("shared", a.optBoolean("shared")).put("manual", true)
                        .put("updated", now()));
                out.put("uid", uid);
                break;
            }
            case "setNote": find("tx", a.getString("uid")).put("note", str(a, "note", 200)).put("updated", now()); break;
            case "setReceipt": {
                JSONObject t = find("tx", a.getString("uid"));
                if (!t.optString("receipt").isEmpty()) out.put("deleteReceipt", t.getString("receipt"));
                t.put("receipt", str(a, "receipt", 40));
                break;
            }
            case "setCategory": {
                JSONObject t = find("tx", a.getString("uid"));
                String category = or(str(a, "category", 40), "other");
                t.put("category", category).put("updated", now());
                if (!t.optString("merchant").isEmpty())
                    data.getJSONObject("merchants").put(t.getString("merchant").toLowerCase(Locale.ROOT), category);
                break;
            }
            case "shareTx": find("tx", a.getString("uid")).put("shared", a.getBoolean("shared")).put("updated", now()); break;
            case "delTx": {
                JSONObject t = find("tx", a.getString("uid"));
                // Keep only what is needed so the same notification is not added again.
                String sig = signature(t);
                if (!t.optString("receipt").isEmpty()) out.put("deleteReceipt", t.getString("receipt"));
                boolean manual = t.optBoolean("manual");
                tombstone("tx", t).put("sig", sig).put("manual", manual);
                break;
            }
            case "limit": {
                String category = req(a, "category", 40), currency = currency(a.optString("currency"));
                double amount = a.optString("amount").trim().isEmpty() ? 0 : amount(a.getString("amount"));
                if (amount > 0) data.getJSONObject("limits").put(category + "|" + currency, amount);
                else data.getJSONObject("limits").remove(category + "|" + currency);
                break;
            }
            case "addTask": {
                data.getJSONArray("tasks").put(new JSONObject().put("uid", uid()).put("title", req(a, "title", 200))
                        .put("due", day(a.optString("due"))).put("period", period(a))
                        .put("assignee", str(a, "assignee", 40)).put("status", "open").put("from", "").put("shared", a.optBoolean("shared"))
                        .put("cal", a.optBoolean("cal")).put("updated", now()));
                break;
            }
            case "task": {
                JSONObject t = find("tasks", a.getString("uid"));
                String status = t.getString("status"), op = a.getString("op");
                if (op.equals("accept") && status.equals("proposed")) {
                    // The message text goes away here: only the title the user confirmed stays.
                    t.put("title", or(str(a, "title", 200), t.getString("title"))).put("due", day(a.optString("due"))).put("period", period(a))
                            .put("assignee", or(str(a, "assignee", 40), t.optString("assignee")))
                            .put("status", "open").put("shared", a.optBoolean("shared")).put("cal", a.optBoolean("cal"))
                            .put("from", "").put("updated", now());
                } else if (op.equals("done") && status.equals("open")) {
                    t.put("status", "done").put("updated", now());
                } else if (op.equals("reopen") && status.equals("done")) {
                    t.put("status", "open").put("updated", now());
                } else if (op.equals("reject") && status.equals("proposed")) {
                    remove("tasks", t.getString("uid"));
                } else if (op.equals("delete") && !status.equals("proposed")) {
                    String event = t.optString("eventId");
                    if (!event.isEmpty()) out.put("deleteEvent", event);
                    tombstone("tasks", t).put("status", "deleted");
                } else fail("state");
                break;
            }
            case "addItems": {
                // Kept in memory only, so the last addition can be taken back.
                undoShopping = data.getJSONArray("shopping").toString();
                undoHistory = data.getJSONObject("history").toString();
                List<Item> items = new ArrayList<>();
                if (a.optBoolean("spoken")) items = Speech.split(a.getString("text"), word -> !deptFor(word).equals("other"));
                else for (String part : a.getString("text").split("(?:(?<!\\d),|,(?!\\d)|[;\\n]|\\s+(?:и|and)\\s+)+")) {
                    Item item = parseItem(part);
                    if (item != null) items.add(item);
                }
                JSONArray added = new JSONArray();
                for (Item item : items) {
                    addItem(item, str(a, "who", 40));
                    added.put(new JSONObject().put("name", item.name).put("qty", item.qty).put("unit", item.unit));
                }
                out.put("added", added);
                break;
            }
            case "undoAdd": {
                if (undoShopping == null) fail("gone");
                data.put("shopping", new JSONArray(undoShopping)).put("history", new JSONObject(undoHistory));
                undoShopping = null;
                break;
            }
            case "addItem": {
                String name = req(a, "name", 120), q = a.optString("qty").trim();
                double qty = quantity(q);
                String unit = str(a, "unit", 10);
                String dept = str(a, "dept", 30);
                if (!dept.isEmpty()) data.getJSONObject("depts").put(key(name), dept);
                addItem(new Item(name, qty, qty > 0 ? or(unit, "pcs") : ""), str(a, "who", 40));
                break;
            }
            case "parseItem": {
                Item item = parseItem(a.getString("text"));
                if (item != null) out.put("name", item.name).put("qty", item.qty).put("unit", item.unit);
                break;
            }
            case "setItem": {
                JSONObject o = find("shopping", a.getString("uid"));
                String name = a.has("name") ? req(a, "name", 120) : o.optString("text");
                String dept = str(a, "dept", 30);
                boolean renamed = !key(name).equals(key(o.optString("text")));
                // A department the user picked, as opposed to the one the screen already showed.
                boolean picked = !dept.isEmpty()
                        && !dept.equals(o.optString("dept").isEmpty() ? deptFor(o.optString("text")) : o.optString("dept"));
                o.put("text", name).put("key", key(name));
                if (a.has("qty")) {
                    double qty = quantity(a.optString("qty").trim());
                    o.put("qty", qty).put("unit", qty > 0 ? or(str(a, "unit", 10), "pcs") : "");
                }
                if (picked) {
                    o.put("dept", dept);
                    data.getJSONObject("depts").put(key(name), dept);
                } else if (renamed) o.put("dept", deptFor(name));
                o.put("updated", now());
                break;
            }
            case "deptOrder": {
                JSONArray in = a.getJSONArray("order"), order = new JSONArray();
                for (int i = 0; i < in.length() && i < 60; i++) order.put(cut(in.getString(i), 30));
                data.put("deptOrder", order);
                break;
            }
            case "delItem": tombstone("shopping", find("shopping", a.getString("uid"))); break;
            case "toggleItem": {
                JSONObject o = find("shopping", a.getString("uid"));
                boolean done = !o.optBoolean("done");
                o.put("done", done).put("doneBy", done ? str(a, "who", 40) : "").put("updated", now());
                break;
            }
            case "clearDone": {
                JSONArray list = data.getJSONArray("shopping");
                for (int i = 0; i < list.length(); i++) {
                    JSONObject o = list.getJSONObject(i);
                    if (o.optBoolean("done") && !o.optBoolean("deleted")) tombstone("shopping", o);
                }
                break;
            }
            case "addDoc": {
                String expires = day(a.getString("expires"));
                if (expires.isEmpty()) fail("date");
                data.getJSONArray("docs").put(new JSONObject().put("uid", uid()).put("name", req(a, "name", 80))
                        .put("owner", str(a, "owner", 40)).put("expires", expires).put("cal", a.optBoolean("cal")));
                break;
            }
            case "delDoc": {
                String event = find("docs", a.getString("uid")).optString("eventId");
                if (!event.isEmpty()) out.put("deleteEvent", event);
                remove("docs", a.getString("uid"));
                break;
            }
            // ----- debts: notes only, no money moves -----
            case "addDebt": {
                String dir = a.getString("dir");
                if (!dir.equals("mine") && !dir.equals("theirs")) fail("dir");
                JSONObject d = new JSONObject().put("uid", uid()).put("dir", dir).put("returns", new JSONArray())
                        .put("created", LocalDate.now().toString()).put("closed", "").put("updated", now());
                fillDebt(d, a);
                data.getJSONArray("debts").put(d);
                break;
            }
            case "editDebt": {
                JSONObject d = find("debts", a.getString("uid"));
                String before = d.getString("due") + "|" + d.getString("name") + "|" + d.optBoolean("cal");
                fillDebt(d, a);
                if (!before.equals(d.getString("due") + "|" + d.getString("name") + "|" + d.optBoolean("cal")))
                    dropEvent(d, out);
                if (d.getDouble("left") == 0) closeDebt(d, out);
                break;
            }
            case "returnDebt": {
                JSONObject d = find("debts", a.getString("uid"));
                if (!d.getString("closed").isEmpty()) fail("state");
                double amount = amount(a.getString("amount"));
                if (!(amount > 0)) fail("amount");
                amount = Math.min(amount, d.getDouble("left")); // never more than what is left
                d.getJSONArray("returns").put(new JSONObject().put("amount", amount).put("at", LocalDate.now().toString()));
                d.put("left", cents(d.getDouble("left") - amount)).put("updated", now());
                if (d.getDouble("left") == 0) closeDebt(d, out);
                break;
            }
            case "closeDebt": closeDebt(find("debts", a.getString("uid")), out); break;
            case "reopenDebt": {
                JSONObject d = find("debts", a.getString("uid"));
                // Closed by a tap with something still left: keep the history. Fully repaid: start over.
                if (d.getDouble("left") == 0) d.put("left", d.getDouble("amount")).put("returns", new JSONArray());
                d.put("closed", "").put("updated", now());
                break;
            }
            case "delDebt": {
                dropEvent(find("debts", a.getString("uid")), out);
                remove("debts", a.getString("uid"));
                break;
            }
            default: fail("action");
        }
    }

    public static final class Item {
        public final String name, unit;
        public final double qty;

        Item(String name, double qty, String unit) {
            this.name = name;
            this.qty = qty;
            this.unit = unit;
        }
    }

    private static final String[][] NUMBERS = {{"one", "один", "одна", "одно"}, {"two", "два", "две", "пару", "пара"},
            {"three", "три"}, {"four", "четыре"}, {"five", "пять"}, {"six", "шесть"}, {"seven", "семь"},
            {"eight", "восемь"}, {"nine", "девять"}, {"ten", "десять"}};
    private static final String[][] UNITS = {
            {"kg", "kg|кг|кило|килограмм(а|ов)?"}, {"g", "g|г|гр|грамм(а|ов)?"},
            {"l", "l|л|литр(а|ов)?|liters?|litres?"}, {"ml", "ml|мл|миллилитр(а|ов)?"},
            {"pcs", "pcs|шт|штук(а|и)?|pieces?"}, {"pack", "packs?|уп|упаков(ка|ки|ок|ку)|пач(ка|ки|ек|ку)"},
            {"bottle", "bottles?|бутыл(ка|ки|ок|ку)"}};

    private static String unitOf(String token) {
        String t = token.replaceAll("\\.$", "");
        for (String[] u : UNITS) if (t.matches(u[1])) return u[0];
        return "";
    }

    private static double numberOf(String t) {
        if (t.matches("\\d+([.,]\\d+)?")) return Double.parseDouble(t.replace(',', '.'));
        if (t.equals("полтора") || t.equals("полторы")) return 1.5;
        if (t.equals("пол") || t.equals("половина") || t.equals("half")) return 0.5;
        for (int i = 0; i < NUMBERS.length; i++) for (String w : NUMBERS[i]) if (w.equals(t)) return i + 1;
        return 0;
    }

    /** "два литра молока" or "potatoes 2kg" to name, quantity and unit. null when there is nothing to add. */
    public static Item parseItem(String text) {
        String clean = cut(Parser.clean(text).replaceAll("^[\\s.\\-•*]+|[\\s.\\-•*]+$", ""), 120);
        if (clean.isEmpty()) return null;
        String[] tokens = clean.replaceAll("(?<=\\d)(?=(кг|г|гр|л|мл|шт|kg|g|l|ml|pcs)(?![\\p{L}]))", " ").split(" ");
        double qty = 0;
        String unit = "";
        List<String> name = new ArrayList<>();
        for (int i = 0; i < tokens.length; i++) {
            String t = tokens[i].toLowerCase(Locale.ROOT);
            if (qty == 0) {
                if (t.equals("полкило") || t.equals("поллитра")) {
                    qty = 0.5;
                    unit = t.equals("полкило") ? "kg" : "l";
                    continue;
                }
                if (t.equals("десяток") || t.equals("dozen")) {
                    qty = t.equals("dozen") ? 12 : 10;
                    unit = "pcs";
                    continue;
                }
                double n = numberOf(t);
                if (n > 0) {
                    qty = n;
                    String next = i + 1 < tokens.length ? unitOf(tokens[i + 1].toLowerCase(Locale.ROOT)) : "";
                    unit = next.isEmpty() ? "pcs" : next;
                    if (!next.isEmpty()) i++;
                    continue;
                }
                // A unit said without a number: "литр молока". One-letter forms need a number.
                String alone = t.length() > 3 ? unitOf(t) : "";
                if (!alone.isEmpty()) {
                    qty = 1;
                    unit = alone;
                    continue;
                }
            }
            name.add(tokens[i]);
        }
        if (name.isEmpty()) return new Item(clean, 0, "");
        return new Item(String.join(" ", name), qty, unit);
    }

    private void addItem(Item item, String who) throws JSONException {
        JSONArray list = data.getJSONArray("shopping");
        JSONObject history = data.getJSONObject("history");
        String key = key(item.name);
        JSONObject same = null;
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.getJSONObject(i);
            if (!o.optBoolean("deleted") && !o.optBoolean("done") && o.optString("key").equals(key)) same = o;
        }
        if (same != null) {
            same.put("text", item.name).put("dept", deptFor(item.name)).put("updated", now());
            if (item.qty > 0) same.put("qty", item.qty).put("unit", item.unit);
            return;
        }
        list.put(new JSONObject().put("uid", uid()).put("text", item.name).put("key", key).put("qty", item.qty)
                .put("unit", item.unit).put("dept", deptFor(item.name)).put("done", false).put("addedBy", who).put("doneBy", "").put("updated", now()));
        JSONObject h = history.optJSONObject(key);
        history.put(key, new JSONObject().put("text", item.name).put("times", h == null ? 1 : h.optInt("times") + 1));
    }

    /** A quantity has no thousands separators: "0,500" kg is half a kilo. Empty is 0. */
    private static double quantity(String q) {
        double qty = 0;
        if (!q.isEmpty()) try {
            qty = Double.parseDouble(q.replace(',', '.'));
        } catch (NumberFormatException e) {
            fail("amount");
        }
        if (!(qty >= 0 && qty < 100000)) fail("amount");
        return qty;
    }

    // Department -> beginnings of words, English and Russian, after ё is written as е.
    // The first match wins, so compound names are settled by the order of the lines.
    private static final String[][] DEPARTMENTS = {
            {"frozen", "frozen|ice cream|заморож|замороз|морожен|пломбир|эскимо|пельмен|вареник|хинкал|манты"},
            {"chem", "soap|shampoo|detergent|toothpaste|toothbrush|toilet|napkin|paper|bleach|sponge|diaper|trash|bin bag|deodorant|razor|foil|conditioner|"
                    + "мыл|шампун|порошок|стиральн|кондиционер|ополаскиват|зубн|щетк|туалетн|бумаж|бумаг|салфет|губк|губок|отбелив|белизна|подгуз|памперс|чистящ|средство|"
                    + "гель для|крем для|мусорн|пакет(?:ы|ов)? для|дезодорант|бритв|прокладк|фольг|освежител|ватн|перчатк"},
            {"other", "корм|батарейк|лампочк"},
            {"drinks", "water(?!melon)|juice|tea(?!\\p{L})|coffee|cocoa|cola|soda|drink|lemonade|beer|вода|воды|водичк|минерал|сок(?!ол)|чай|чая|чаю|кофе|какао|"
                    + "кола(?!\\p{L})|колы|лимонад|напит|компот|квас(?!ол)|морс(?!к)|газиров|энергетик|нектар(?!ин)|смузи|пиво"},
            {"pantry", "tomato paste|peanut butter|black pepper|flakes|томатн\\p{L}* паст|арахисов|соус|варень|повидл|джем|консерв|чипс|бульон|уксус|крахмал|сода|"
                    + "перец (?:черн|молот|горош|душист)|(?:черный|молотый|душистый) перец|(?:подсолнечн|оливков|растительн|кунжутн|кукурузн)\\p{L}* масл|"
                    + "масл\\p{L}* (?:подсолн|оливк|растит|кунжут)|лапш|макарон|спагетти|икра кабач|лукум"},
            {"dairy", "milk|yog|kefir|butter|eggs?(?!\\p{L})|cream|cheese|молок|молочк|кефир|йогурт|творог|творож|сметан|яйц|яиц|яичн|сливк|сливоч|"
                    + "сыр(?:а|у|ы|ок|ка|ки|ков|ник|ники)?(?!\\p{L})|моцарелл|брынз|фета|ряженк|простокваш|айран|сгущенк|маргарин"},
            {"meat", "meat|chicken|beef|pork|lamb|turkey|ham(?!\\p{L})|bacon|salami|fish|salmon|tuna|sausage|shrimp|"
                    + "мяс|куриц|курин|курят|курочк|говяд|говяж|баранин|свинин|свиной|телят|фарш|колбас|сосис|сардел|ветчин|бекон|салями|хамон|паштет|шашлык|"
                    + "рыб|креветк|кальмар|краб|лосос|семг|форел|тунец|тунц|скумбр|сельд(?:ь|и)(?!\\p{L})|селедк|минта|треск|икра|"
                    + "индейк|индюш|утка|утки|кролик|котлет|крылышк|окорочк|бедр|филе|печень(?!\\p{L})|печени(?!\\p{L})|печенк"},
            {"bread", "bread|bun|baguette|toast|cake|pastr|croissant|хлеб|батон|булк|булоч|лаваш|багет|лепешк|выпечк|круассан|торт|пирож|пирог|суш(?:ки|ек)(?!\\p{L})|"
                    + "баранки|сухар|пончик|тесто"},
            {"pantry", "rice|pasta|flour|sugar|salt|oil(?!\\p{L})|vinegar|sauce|ketchup|mayo|cereal|oats?(?!\\p{L})|nuts?(?!\\p{L})|beans|lentil|spice|honey|jam|chocolate|cookie|"
                    + "рис|мук|сахар|соль(?!\\p{L})|соли(?!\\p{L})|гречк|греч|крупа|крупы|овсян|хлопь|мюсли|манк|манн|пшен|булгур|кускус|перлов|масл|кетчуп|майонез|горчиц|"
                    + "фасол|чечевиц|горох|горош|нут(?!\\p{L})|специ|приправ|мед(?:а|у)?(?!\\p{L})|шоколад|печенье|печенья|печеньк|конфет|орех|изюм|курага|чернослив|семечк|дрожж"},
            {"veg", "apple|banana|tomato|potato|onion|carrot|lemon|lime|orange|salad|lettuce|spinach|cucumber|cabbage|broccoli|cauliflower|beet|radish|pumpkin|zucchini|eggplant|"
                    + "pepper|garlic|dill|parsley|cilantro|basil|celery|ginger|mint|mushroom|avocado|pear|peach|plum|cherr|strawberr|blueberr|raspberr|grape|watermelon|melon|"
                    + "pineapple|kiwi|mango|pomegranate|fruit|vegetable|corn|"
                    + "яблок|яблоч|банан|помид|томат|картоф|картош|лук|морков|лимон|лайм|апельсин|мандарин|грейпфрут|помело|салат|шпинат|щавел|огур|перец|перц|чеснок|капуст|"
                    + "брокколи|свекл|свекол|редис|редьк|репа(?!\\p{L})|тыкв|кабач|цукини|баклажан|зелень|зелени|укроп|петрушк|кинз|базилик|сельдере|имбир|мят[аыу](?!\\p{L})|руккол|рукол|"
                    + "кукуруз|гриб|шампиньон|вешенк|авокадо|груш|персик|нектарин|абрикос|слив(?:а|ы|у)?(?!\\p{L})|вишн|черешн|клубни|малин|черник|голубик|смородин|крыжовник|"
                    + "облепих|ежевик|клюкв|брусник|виноград|арбуз|дын[яиюь]|ананас|киви|манго|гранат|хурм|инжир|финик|айв|ягод|фрукт|овощ"}};

    // Whole words used only when nothing matched: one mistyped or misheard letter is forgiven.
    private static final String[][] TYPOS = {
            {"veg", "картошка|морковь|помидоры|огурцы|капуста|бананы|яблоки|апельсины|мандарины|клубника|баклажаны|кабачки|брокколи|potatoes|tomatoes|banana|carrot"},
            {"dairy", "молоко|кефир|йогурт|творог|сметана|cheese|yogurt"},
            {"meat", "говядина|свинина|курица|колбаса|сосиски|креветки|chicken|sausage"},
            {"pantry", "гречка|макароны|шоколад|печенье|майонез|кетчуп"},
            {"chem", "шампунь|порошок|салфетки|shampoo"},
            {"frozen", "пельмени|мороженое"}};

    /** True when the words differ by one letter added, lost or replaced. */
    private static boolean close(String a, String b) {
        if (Math.abs(a.length() - b.length()) > 1) return false;
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) i++;
        int skipA = a.length() >= b.length() ? 1 : 0, skipB = b.length() >= a.length() ? 1 : 0;
        return a.substring(Math.min(a.length(), i + skipA)).equals(b.substring(Math.min(b.length(), i + skipB)));
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT).replace('ё', 'е').trim();
    }

    /** The user's earlier choice for this product, else a guess by its name, else "other". */
    public synchronized String deptFor(String name) {
        String key = key(name);
        String learned = data.optJSONObject("depts").optString(key);
        if (!learned.isEmpty()) return learned;
        for (String[] d : DEPARTMENTS)
            if (Pattern.compile("(?<![\\p{L}])(?:" + d[1] + ")").matcher(key).find()) return d[0];
        for (String word : key.split("[^\\p{L}]+"))
            if (word.length() >= 5) for (String[] d : TYPOS)
                for (String right : d[1].split("\\|")) if (close(word, right)) return d[0];
        return "other";
    }

    /** How exact the due date is: a day, or some time during a week or a month. */
    private static String period(JSONObject a) {
        String p = a.optString("period");
        return p.equals("week") || p.equals("month") ? p : "";
    }

    private void fillDebt(JSONObject d, JSONObject a) throws JSONException {
        double amount = amount(a.getString("amount"));
        if (!(amount > 0)) fail("amount");
        double returned = 0;
        JSONArray returns = d.getJSONArray("returns");
        for (int i = 0; i < returns.length(); i++) returned += returns.getJSONObject(i).getDouble("amount");
        if (amount < cents(returned)) fail("less");
        d.put("name", req(a, "name", 80)).put("amount", amount).put("left", cents(amount - returned))
                .put("currency", currency(a.optString("currency"))).put("due", day(a.optString("due")))
                .put("note", str(a, "note", 300)).put("cal", a.optBoolean("cal")).put("calTitle", str(a, "calTitle", 120))
                .put("updated", now());
    }

    private void closeDebt(JSONObject d, JSONObject out) throws JSONException {
        dropEvent(d, out);
        d.put("closed", LocalDate.now().toString()).put("updated", now());
        // Keep the latest 50 repaid ones.
        JSONArray debts = data.getJSONArray("debts");
        while (debts.length() - open(debts) > 50) {
            int oldest = -1;
            for (int i = 0; i < debts.length(); i++) {
                JSONObject o = debts.getJSONObject(i);
                if (!o.getString("closed").isEmpty()
                        && (oldest < 0 || o.optLong("updated") < debts.getJSONObject(oldest).optLong("updated"))) oldest = i;
            }
            debts.remove(oldest);
        }
    }

    private static int open(JSONArray debts) throws JSONException {
        int n = 0;
        for (int i = 0; i < debts.length(); i++) if (debts.getJSONObject(i).getString("closed").isEmpty()) n++;
        return n;
    }

    private static void dropEvent(JSONObject d, JSONObject out) throws JSONException {
        String event = d.optString("eventId");
        if (!event.isEmpty()) out.put("deleteEvent", event);
        d.remove("eventId");
    }

    private static double cents(double x) {
        return Math.round(x * 100) / 100.0;
    }

    /** A new template also reads the messages that were waiting as unrecognized. */
    private void reparse(JSONObject out) throws JSONException {
        JSONArray unknown = data.getJSONArray("unknown"), sources = data.getJSONArray("sources");
        int added = 0;
        for (int i = unknown.length() - 1; i >= 0; i--) {
            JSONObject u = unknown.getJSONObject(i);
            JSONObject source = null;
            for (int j = 0; j < sources.length(); j++)
                if (sources.getJSONObject(j).getString("uid").equals(u.optString("source"))) source = sources.getJSONObject(j);
            if (source == null) continue;
            long at = u.optLong("at");
            LocalDate day = at > 0 ? day(at) : LocalDate.parse(u.getString("date"));
            Parser.Record r = parse(u.getString("text"), source, day);
            if (r == null) continue;
            if (addRecord(r, source, at)) added++;
            unknown.remove(i);
        }
        out.put("added", added);
    }

    /** Calendar events that still have to be created: tasks and documents the user ticked. */
    public synchronized List<String[]> pendingEvents() throws JSONException {
        List<String[]> out = new ArrayList<>();
        JSONArray tasks = data.getJSONArray("tasks");
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.getJSONObject(i);
            if (t.optBoolean("cal") && t.optString("status").equals("open") && !t.optString("due").isEmpty()
                    && t.optString("eventId").isEmpty())
                out.add(new String[]{"tasks", t.getString("uid"), t.getString("title"), t.getString("due")});
        }
        JSONArray debts = data.getJSONArray("debts");
        for (int i = 0; i < debts.length(); i++) {
            JSONObject d = debts.getJSONObject(i);
            if (d.optBoolean("cal") && d.getString("closed").isEmpty() && !d.getString("due").isEmpty()
                    && d.optString("eventId").isEmpty())
                out.add(new String[]{"debts", d.getString("uid"), d.optString("calTitle", d.getString("name")),
                        d.getString("due")});
        }
        JSONArray docs = data.getJSONArray("docs");
        for (int i = 0; i < docs.length(); i++) {
            JSONObject d = docs.getJSONObject(i);
            if (d.optBoolean("cal") && d.optString("eventId").isEmpty())
                out.add(new String[]{"docs", d.getString("uid"), d.getString("name"), d.getString("expires")});
        }
        return out;
    }

    public synchronized void eventCreated(String list, String uid, String eventId) throws Exception {
        find(list, uid).put("eventId", eventId);
        save();
    }

    public synchronized java.util.Set<String> receiptIds() throws JSONException {
        java.util.Set<String> ids = new java.util.HashSet<>();
        JSONArray tx = data.getJSONArray("tx");
        for (int i = 0; i < tx.length(); i++) {
            String id = tx.getJSONObject(i).optString("receipt");
            if (!id.isEmpty()) ids.add(id);
        }
        return ids;
    }

    // ----- sharing with a second phone -----

    private static final String[] SHARED_TX = {"uid", "kind", "amount", "currency", "merchant", "card", "date", "time",
            "category", "who", "note", "manual", "shared", "updated", "deleted"};
    private static final String[] SHARED_TASK = {"uid", "title", "due", "period", "assignee", "status", "shared", "updated", "deleted"};
    private static final String[] SHARED_ITEM = {"uid", "text", "key", "qty", "unit", "dept", "done", "addedBy", "doneBy", "updated", "deleted"};

    /** Only what is marked shared, plus the shopping list and the limits. Never sources, documents or messages. */
    public synchronized String shareData() throws JSONException {
        JSONObject out = new JSONObject().put("family", 1).put("limits", data.getJSONObject("limits"));
        out.put("tx", shared("tx", SHARED_TX, true));
        out.put("tasks", shared("tasks", SHARED_TASK, true));
        out.put("shopping", shared("shopping", SHARED_ITEM, false));
        return out.toString();
    }

    private JSONArray shared(String list, String[] fields, boolean onlyMarked) throws JSONException {
        JSONArray in = data.getJSONArray(list), out = new JSONArray();
        for (int i = 0; i < in.length(); i++) {
            JSONObject o = in.getJSONObject(i);
            if (onlyMarked && (!o.optBoolean("shared") || o.optString("status").equals("proposed"))) continue;
            out.put(new JSONObject(o, fields));
        }
        return out;
    }

    /** Merge a file from the other phone: the newer version of each record wins. Returns records changed. */
    public synchronized int merge(String text) throws Exception {
        JSONObject in = new JSONObject(text);
        if (in.optInt("family") != 1) fail("file");
        undoShopping = null;
        String before = data.toString();
        try {
            int n = mergeList(in, "tx", SHARED_TX) + mergeList(in, "tasks", SHARED_TASK)
                    + mergeList(in, "shopping", SHARED_ITEM);
            JSONObject limits = in.optJSONObject("limits");
            if (limits != null) for (Iterator<String> it = limits.keys(); it.hasNext(); ) {
                String k = it.next();
                if (!data.getJSONObject("limits").has(k)) data.getJSONObject("limits").put(k, limits.getDouble(k));
            }
            save();
            return n;
        } catch (Exception e) {
            data = new JSONObject(before);
            throw e;
        }
    }

    private int mergeList(JSONObject in, String name, String[] fields) throws JSONException {
        JSONArray from = in.optJSONArray(name), into = data.getJSONArray(name);
        int changed = 0;
        for (int i = 0; from != null && i < from.length(); i++) {
            JSONObject o = new JSONObject(from.getJSONObject(i), fields);
            if (o.optString("uid").isEmpty()) continue;
            checkTypes(o);
            if (!o.optBoolean("deleted")) {
                // Reject records the screen could not show.
                if (name.equals("tx")) {
                    LocalDate.parse(o.getString("date"));
                    o.getDouble("amount");
                    o.getString("currency");
                    o.getString("kind");
                } else if (name.equals("tasks")) {
                    day(o.optString("due"));
                    o.getString("title");
                    o.getString("status");
                } else o.getString("text");
            }
            int at = -1;
            for (int j = 0; j < into.length(); j++)
                if (into.getJSONObject(j).getString("uid").equals(o.getString("uid"))) at = j;
            if (at < 0) into.put(o);
            else if (o.optLong("updated") > into.getJSONObject(at).optLong("updated")) {
                // The calendar event belongs to this phone and is not part of the shared record.
                JSONObject mine = into.getJSONObject(at);
                // What only this phone knows: its calendar event, its photo, and what tells repeats apart.
                if (!o.optBoolean("deleted")) {
                    for (String local : new String[]{"eventId", "cal", "receipt", "at", "balance"})
                        if (mine.has(local)) o.put(local, mine.get(local));
                } else if (name.equals("tx")) {
                    // Deleted on the other phone: still don't add the same notification again.
                    if (!mine.optBoolean("deleted")) o.put("sig", signature(mine)).put("manual", mine.optBoolean("manual"));
                    else if (mine.has("sig")) o.put("sig", mine.get("sig"));
                }
                into.put(at, o);
            } else continue;
            changed++;
        }
        return changed;
    }

    private static String signature(JSONObject t) throws JSONException {
        return new JSONObject(t, new String[]{"kind", "amount", "currency", "card", "merchant", "date", "time",
                "balance", "at"}).toString();
    }

    /** A shared file is outside data: every field must be what the screen expects. */
    private static void checkTypes(JSONObject o) throws JSONException {
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            Object v = o.get(k);
            boolean good;
            if (k.equals("amount") || k.equals("qty") || k.equals("updated")) good = v instanceof Number;
            else if (k.equals("done") || k.equals("deleted") || k.equals("shared") || k.equals("manual"))
                good = v instanceof Boolean;
            else good = v instanceof String && ((String) v).length() <= 300;
            if (!good) fail("file");
        }
    }

    // ----- helpers -----

    private JSONObject find(String list, String uid) throws JSONException {
        JSONArray a = data.getJSONArray(list);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            if (o.getString("uid").equals(uid) && !o.optBoolean("deleted")) return o;
        }
        throw new IllegalArgumentException("gone");
    }

    private void remove(String list, String uid) throws JSONException {
        JSONArray a = data.getJSONArray(list);
        for (int i = a.length() - 1; i >= 0; i--)
            if (a.getJSONObject(i).getString("uid").equals(uid)) a.remove(i);
    }

    /** Erase the content, keep the id so the deletion reaches the other phone. */
    private JSONObject tombstone(String list, JSONObject o) throws JSONException {
        List<String> keys = new ArrayList<>();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) keys.add(it.next());
        boolean shared = o.optBoolean("shared");
        for (String k : keys) if (!k.equals("uid")) o.remove(k);
        return o.put("deleted", true).put("shared", shared).put("updated", now());
    }

    private int count(String list, String key, String value) throws JSONException {
        JSONArray a = data.getJSONArray(list);
        int n = 0;
        for (int i = 0; i < a.length(); i++) if (a.getJSONObject(i).optString(key).equals(value)) n++;
        return n;
    }

    private boolean hasText(String list, String text) throws JSONException {
        return count(list, "text", text) > 0;
    }

    private String uid() {
        byte[] b = new byte[9];
        random.nextBytes(b);
        return hex(b);
    }

    /** Keyed with a random salt kept inside the encrypted data: tells a repeat without keeping the text. */
    private String hash(String s) throws Exception {
        JSONObject settings = data.getJSONObject("settings");
        if (!settings.has("salt")) settings.put("salt", uid());
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        return hex(d.digest((settings.getString("salt") + s).getBytes(StandardCharsets.UTF_8)));
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xff));
        return s.toString();
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private static double amount(String s) {
        try {
            return Math.round(Parser.number(Parser.clean(s)) * 100) / 100.0;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("amount");
        }
    }

    private static String currency(String s) {
        s = s.trim().toUpperCase(Locale.ROOT);
        if (s.isEmpty() || s.length() > 4 || s.contains("|")) fail("currency");
        return s;
    }

    private static String day(String s) {
        if (s.isEmpty()) return "";
        try {
            return LocalDate.parse(s).toString();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("date");
        }
    }

    private static String cut(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }

    private static String str(JSONObject a, String key, int n) {
        return cut(a.optString(key).trim(), n);
    }

    private static String req(JSONObject a, String key, int n) {
        String s = str(a, key, n);
        if (s.isEmpty()) fail(key);
        return s;
    }

    private static String or(String a, String b) {
        return a.isEmpty() ? b : a;
    }

    private static void fail(String what) {
        throw new IllegalArgumentException(what);
    }
}
