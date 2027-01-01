import io.github.semperfoderis.familyassistant.Core;
import io.github.semperfoderis.familyassistant.Parser;
import io.github.semperfoderis.familyassistant.Sealed;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;

/** All data here is invented. Run: see README. */
public class CoreTest {
    static final class Mem implements Core.Store {
        String data = "";
        int saves;
        public String load() { return data; }
        public void save(String s) { data = s; saves++; }
    }

    static int checks;

    static void ok(boolean b, String what) {
        checks++;
        if (!b) throw new AssertionError(what);
    }

    static JSONObject j(Object... kv) throws Exception {
        JSONObject o = new JSONObject();
        for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        return o;
    }

    static int live(Core c, String list) throws Exception {
        JSONArray a = c.state().getJSONArray(list);
        int n = 0;
        for (int i = 0; i < a.length(); i++) if (!a.getJSONObject(i).optBoolean("deleted")) n++;
        return n;
    }

    static JSONObject first(Core c, String list) throws Exception {
        JSONArray a = c.state().getJSONArray(list);
        for (int i = 0; i < a.length(); i++) if (!a.getJSONObject(i).optBoolean("deleted")) return a.getJSONObject(i);
        return null;
    }

    static boolean fails(Core c, String action, JSONObject args) {
        try {
            c.act(action, args);
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    static final String BUY = "Purchase USD 23.45 with card *1111 at GREEN MARKET on 15.01.2027 18:02. Balance: USD 861.75.";
    static final String TPL = "Purchase {currency} {amount} with card *{card} at {merchant} on {date} {time}. Balance: {any} {balance}";
    static final String RU = "Покупка 1 250,50 RUB, карта *2222, АПТЕКА РОМАШКА, 16.01.2027 12:40";

    public static void main(String[] args) throws Exception {
        LocalDate today = LocalDate.of(2027, 1, 20);
        Parser.Record r = Parser.apply(TPL, "expense", BUY, "USD", today);
        ok(r != null && r.amount == 23.45 && r.card.equals("1111") && r.merchant.equals("GREEN MARKET")
                && r.date.equals("2027-01-15") && r.time.equals("18:02") && r.balance == 861.75, "english template");
        r = Parser.apply("Покупка {amount} {currency}, карта *{card}, {merchant}, {date} {time}", "expense", RU, "USD", today);
        ok(r != null && r.amount == 1250.5 && r.currency.equals("RUB") && r.merchant.equals("АПТЕКА РОМАШКА"), "russian template");
        r = Parser.apply("paid {amount} at {merchant}", "expense", "You paid ١٢٫٥٠ at Corner Shop.", "EUR", today);
        ok(r != null && r.amount == 12.5 && r.merchant.equals("Corner Shop") && r.currency.equals("EUR")
                && r.date.equals("2027-01-20"), "arabic digits, lazy tail: " + (r == null ? null : r.merchant));
        ok(Parser.number("1,234.50") == 1234.5 && Parser.number("1.234,50") == 1234.5 && Parser.number("1,000") == 1000, "numbers");
        ok(Parser.date("31.12", today).equals("2026-12-31"), "date without a year");
        ok(Parser.apply("re:Sum (?<amount>\\d+)", "expense", "Sum 5", "USD", today).amount == 5, "raw regex");

        Mem mem = new Mem();
        Core c = new Core(mem);
        // Nothing configured: nothing is read or written.
        ok(!c.listens("bank.app"), "no sources");
        ok(c.receive("bank.app", "DemoBank", BUY).equals("") && mem.saves == 0, "dropped without sources");
        ok(fails(c, "addSource", j("purpose", "budget", "pkg", "bank.app")), "a source needs a filter");
        ok(fails(c, "addTemplate", j("kind", "expense", "template", "no amount")), "template needs amount");
        c.act("addSource", j("purpose", "budget", "pkg", "bank.app", "appName", "DemoBank", "sender", "DemoBank", "owner", "Ann"));
        int saves = mem.saves;
        ok(c.receive("bank.app", "Stranger", "secret zebra 999").equals("") && mem.saves == saves, "other sender dropped");
        ok(c.receive("chat.app", "DemoBank", "secret zebra 999").equals(""), "other app dropped");
        ok(!mem.data.contains("zebra"), "dropped text not stored");
        ok(c.receive("bank.app", "DemoBank", "Your OTP is 000000").equals(""), "one-time code ignored");
        ok(c.receive("bank.app", "DemoBank", "Declined: card *1111 USD 5").equals(""), "declined");
        ok(c.receive("bank.app", "DemoBank", BUY).equals("unknown") && live(c, "unknown") == 1, "no template yet");
        ok(c.act("addTemplate", j("kind", "expense", "template", TPL)).getInt("added") == 1
                && live(c, "unknown") == 0 && live(c, "tx") == 1, "new template reads waiting messages");
        ok(!mem.data.contains("Purchase USD 23.45"), "message text removed once read");
        JSONObject tx = first(c, "tx");
        ok(tx.getString("category").equals("groceries") && tx.getString("who").equals("Ann") && !tx.getBoolean("shared"), "category, owner, private");
        ok(c.receive("bank.app", "DemoBank", BUY).equals("duplicate"), "duplicate");
        ok(c.receive("bank.app", "DemoBank", BUY.replace("18:02", "19:30")).equals("money"), "second real purchase");
        c.act("delTx", j("uid", tx.getString("uid")));
        ok(live(c, "tx") == 1 && c.receive("bank.app", "DemoBank", BUY).equals("duplicate"), "deleted stays deleted");
        c.act("setCategory", j("uid", first(c, "tx").getString("uid"), "category", "home"));
        c.receive("bank.app", "DemoBank", BUY.replace("23.45", "7").replace("18:02", "20:00"));
        ok(c.state().getJSONArray("tx").getJSONObject(2).getString("category").equals("home"), "learned category");

        // Tasks: only from the chosen contact, proposed first, text gone after the answer.
        c.act("addSource", j("purpose", "task", "pkg", "chat.app", "appName", "Chat", "sender", "Mom, Dad"));
        ok(c.receive("chat.app", "Stranger", "buy a yacht").equals(""), "stranger ignored");
        ok(c.receive("chat.app", "Mom", "please pay the water bill").equals("task"), "proposed");
        ok(c.receive("chat.app", "Mom", "please pay the water bill").equals(""), "repeat ignored");
        String uid = first(c, "tasks").getString("uid");
        ok(c.shareData().indexOf("water bill") < 0, "proposals are never shared");
        c.act("task", j("uid", uid, "op", "accept", "title", "Water bill", "due", "2027-02-01", "cal", true, "shared", true));
        ok(!mem.data.contains("please pay") && !mem.data.contains("Chat · Mom"), "text removed after accept");
        ok(c.pendingEvents().size() == 1, "calendar event pending");
        c.eventCreated("tasks", uid, "42");
        ok(c.pendingEvents().isEmpty(), "event created once");
        c.receive("chat.app", "Dad", "call the plumber zzz");
        JSONArray tasks = c.state().getJSONArray("tasks");
        String other = tasks.getJSONObject(tasks.length() - 1).getString("uid");
        c.act("task", j("uid", other, "op", "reject"));
        ok(!mem.data.contains("zzz"), "rejected text removed");
        ok(c.receive("chat.app", "Dad", "call the plumber zzz").equals(""), "rejected does not come back");
        ok(fails(c, "task", j("uid", uid, "op", "accept")), "wrong state");
        ok(fails(c, "addTask", j("title", "x", "due", "tomorrow")), "bad date");

        c.act("addItems", j("text", "Milk 1,5 l, bread; eggs", "who", "Ann"));
        ok(live(c, "shopping") == 3, "split items");
        c.act("addItems", j("text", "milk"));
        ok(live(c, "shopping") == 3, "same product once");
        c.act("toggleItem", j("uid", first(c, "shopping").getString("uid"), "who", "Bob"));
        c.act("addDoc", j("name", "Passport", "owner", "Ann", "expires", "2027-03-01"));
        c.act("limit", j("category", "home", "currency", "usd", "amount", "100"));
        c.act("addMoney", j("kind", "income", "amount", "1 000,50", "currency", "usd", "shared", true, "note", "salary"));
        ok(fails(c, "addMoney", j("kind", "income", "amount", "abc", "currency", "usd")), "bad amount");

        // Second phone.
        String share = c.shareData();
        ok(share.contains("salary") && share.contains("Water bill") && share.contains("bread"), "shared things");
        ok(!share.contains("Passport") && !share.contains("GREEN MARKET") && !share.contains("Mom"), "private things stay");
        byte[] file = Sealed.seal(share, "correct horse".toCharArray());
        ok(!new String(file, "ISO-8859-1").contains("salary"), "file encrypted");
        boolean wrong = false;
        try { Sealed.open(file, "wrong horse!".toCharArray()); } catch (IllegalArgumentException e) { wrong = true; }
        ok(wrong, "wrong passphrase");
        file[file.length - 1] ^= 1;
        boolean tampered = false;
        try { Sealed.open(file, "correct horse".toCharArray()); } catch (IllegalArgumentException e) { tampered = true; }
        ok(tampered, "tampering detected");
        file[file.length - 1] ^= 1;
        Core d = new Core(new Mem());
        int n = d.merge(Sealed.open(file, "correct horse".toCharArray()));
        ok(n == 5 && live(d, "shopping") == 3 && live(d, "tx") == 1 && live(d, "tasks") == 1, "merge " + n);
        ok(d.merge(share) == 0, "merge twice changes nothing");
        ok(d.pendingEvents().isEmpty(), "other phone's calendar untouched");
        Thread.sleep(5);
        d.act("task", j("uid", first(d, "tasks").getString("uid"), "op", "done"));
        ok(c.merge(d.shareData()) == 1, "change travels back");
        Thread.sleep(5);
        ok(c.act("task", j("uid", uid, "op", "delete")).getString("deleteEvent").equals("42"), "event removed with task");
        d.merge(c.shareData());
        ok(live(d, "tasks") == 0, "deletion travels");
        boolean bad = false;
        String before = d.exportJson();
        try { d.merge("{\"family\":1,\"tx\":[{\"uid\":\"q\"}]}"); } catch (Exception e) { bad = true; }
        ok(bad && d.exportJson().equals(before), "broken file changes nothing");

        Core x = new Core(new Mem());
        x.act("addSource", j("purpose", "task", "pkg", "chat.app", "sender", "Ann, Оля"));
        x.act("addSource", j("purpose", "budget", "pkg", "bank.app", "all", true));
        x.act("addTemplate", j("kind", "expense", "template", "Paid {amount} at {merchant}"));
        ok(x.receive("chat.app", "Joanna", "x1", 1000).equals("") && x.receive("chat.app", "Коля", "x2", 1000).equals(""), "whole names only");
        ok(x.receive("chat.app", "Home (2 messages): Ann", "buy bread", 1000).equals("task"), "group");
        ok(x.receive("chat.app", "Home (3 messages): Ann", "buy bread", 1000).equals(""), "same message, new counter");
        ok(x.receive("chat.app", "Home: Ann", "buy bread", 90_000_000).equals("task"), "asked again later");
        long monday = 1_800_000_000_000L;
        ok(x.receive("bank.app", "B", "Paid 5 at Metro", monday).equals("money"), "fare");
        ok(x.receive("bank.app", "B", "Paid 5 at Metro", monday).equals("duplicate"), "same notification");
        ok(x.receive("bank.app", "B", "Paid 5 at Metro", monday + 86_400_000).equals("money"), "next day fare");
        ok(first(x, "tx").getString("date").startsWith("2027-01-1"), "date of the message, not of today");
        ok(x.receive("bank.app", "B", "OTP Bank: Paid 9 at Shop", monday).equals("money"), "bank called OTP");
        ok(x.receive("bank.app", "B", "Your OTP 1234", monday).equals(""), "real one-time code");
        x.act("shareTx", j("uid", first(x, "tx").getString("uid"), "shared", true));
        x.receive("bank.app", "B", "Paid 3 at X", monday);
        x.act("delTx", j("uid", first(x, "tx").getString("uid")));
        ok(!x.shareData().contains("sig"), "deleted record sends no details");

        Core.Item it = Core.parseItem("два литра молока");
        ok(it.name.equals("молока") && it.qty == 2 && it.unit.equals("l"), "voice quantity");
        it = Core.parseItem("Potatoes 2kg");
        ok(it.name.equals("Potatoes") && it.qty == 2 && it.unit.equals("kg"), "quantity after the name");
        it = Core.parseItem("десяток яиц");
        ok(it.name.equals("яиц") && it.qty == 10 && it.unit.equals("pcs"), "a dozen");
        ok(Core.parseItem("хлеб").qty == 0 && Core.parseItem("литр кефира").unit.equals("l"), "no number");
        Core y = new Core(new Mem());
        y.act("addItems", j("text", "2 кг картошки и хлеб"));
        ok(live(y, "shopping") == 2 && first(y, "shopping").getDouble("qty") == 2, "dictated list");
        String made = y.act("addMoney", j("kind", "expense", "amount", "50", "currency", "eur", "note", "receipt")).getString("uid");
        y.act("setReceipt", j("uid", made, "receipt", "abc1"));
        ok(!y.shareData().contains("abc1"), "photos stay on this phone");
        ok(y.act("delTx", j("uid", made)).getString("deleteReceipt").equals("abc1"), "photo removed with the record");
        y.act("addTask", j("title", "x", "due", "2027-01-08", "period", "week"));
        ok(first(y, "tasks").getString("period").equals("week"), "week period");

        y.act("addItem", j("name", "мука", "qty", "0,500", "unit", "kg"));
        JSONArray sh = y.state().getJSONArray("shopping");
        ok(sh.getJSONObject(sh.length() - 1).getDouble("qty") == 0.5, "comma is decimal in quantities");

        Core z = new Core(new Mem());
        String[][] guesses = {{"молоко", "dairy"}, {"яблочный сок", "drinks"}, {"замороженные овощи", "frozen"},
                {"стиральный порошок", "chem"}, {"куриное филе", "meat"}, {"картошка", "veg"}, {"хлеб", "bread"},
                {"подсолнечное масло", "pantry"}, {"ice cream", "frozen"}, {"toilet paper", "chem"}, {"батарейки", "other"}};
        for (String[] g : guesses) ok(z.deptFor(g[0]).equals(g[1]), g[0] + " -> " + z.deptFor(g[0]));
        z.act("addItems", j("text", "батарейки"));
        z.act("setItem", j("uid", first(z, "shopping").getString("uid"), "dept", "Для дома"));
        ok(first(z, "shopping").getString("dept").equals("Для дома") && z.deptFor("Батарейки").equals("Для дома"), "choice remembered");
        z.act("setItem", j("uid", first(z, "shopping").getString("uid"), "qty", "4", "unit", "pcs"));
        ok(first(z, "shopping").getDouble("qty") == 4, "quantity changed in the list");

        z.act("addItems", j("text", "малоко"));
        JSONArray all = z.state().getJSONArray("shopping");
        String last = all.getJSONObject(all.length() - 1).getString("uid");
        ok(all.getJSONObject(all.length() - 1).getString("dept").equals("dairy"), "one typo forgiven");
        z.act("setItem", j("uid", last, "name", "Свёкла", "qty", "3", "unit", "kg", "dept", "dairy"));
        all = z.state().getJSONArray("shopping");
        JSONObject edited = all.getJSONObject(all.length() - 1);
        ok(edited.getString("text").equals("Свёкла") && edited.getDouble("qty") == 3 && edited.getString("dept").equals("veg"),
                "rename moves to the right department: " + edited.getString("dept"));
        z.act("deptOrder", j("order", new JSONArray().put("dairy").put("veg")));
        ok(z.state().getJSONArray("deptOrder").getString(0).equals("dairy"), "own order kept");

        Core w = new Core(new Mem());
        w.act("addDebt", j("dir", "mine", "name", "Alex", "amount", "100,50", "currency", "usd", "due", "2027-02-01", "cal", true, "calTitle", "Pay back: Alex"));
        ok(w.pendingEvents().size() == 1, "debt reminder pending");
        String debt = first(w, "debts").getString("uid");
        w.eventCreated("debts", debt, "7");
        w.act("returnDebt", j("uid", debt, "amount", "40"));
        ok(first(w, "debts").getDouble("left") == 60.5, "part repaid");
        ok(fails(w, "editDebt", j("uid", debt, "name", "Alex", "amount", "30", "currency", "USD")), "less than repaid");
        ok(w.act("returnDebt", j("uid", debt, "amount", "1000")).getString("deleteEvent").equals("7"), "event removed when repaid");
        ok(first(w, "debts").getDouble("left") == 0 && !first(w, "debts").getString("closed").isEmpty(), "closed, never negative");
        w.act("reopenDebt", j("uid", debt));
        ok(first(w, "debts").getDouble("left") == 100.5 && first(w, "debts").getJSONArray("returns").length() == 0, "reopened in full");
        ok(!w.shareData().contains("Alex"), "debts stay on this phone");
        for (int i = 0; i < 55; i++) {
            w.act("addDebt", j("dir", "theirs", "name", "n" + i, "amount", "1", "currency", "EUR"));
            JSONArray ds = w.state().getJSONArray("debts");
            w.act("closeDebt", j("uid", ds.getJSONObject(ds.length() - 1).getString("uid")));
        }
        ok(w.state().getJSONArray("debts").length() == 51, "archive keeps 50 plus the open one");

        // Review findings.
        Core p = new Core(new Mem()), q = new Core(new Mem());
        p.act("addSource", j("purpose", "budget", "pkg", "bank.app", "all", true, "shared", true));
        p.act("addTemplate", j("kind", "expense", "template", "Paid {amount} at {merchant}"));
        p.receive("bank.app", "B", "Paid 5 at Metro", monday);
        q.merge(p.shareData());
        Thread.sleep(5);
        q.act("setNote", j("uid", first(q, "tx").getString("uid"), "note", "fare"));
        p.merge(q.shareData());
        ok(p.receive("bank.app", "B", "Paid 5 at Metro", monday + 3_600_000).equals("money"), "second fare after a merge");
        Thread.sleep(5);
        q.act("delTx", j("uid", first(q, "tx").getString("uid")));
        p.merge(q.shareData());
        ok(p.receive("bank.app", "B", "Paid 5 at Metro", monday).equals("duplicate"), "deleted elsewhere stays deleted");
        boolean refused = false;
        try { p.merge("{\"family\":1,\"shopping\":[{\"uid\":\"z\",\"text\":{},\"updated\":1}]}"); } catch (Exception bad2) { refused = true; }
        ok(refused, "object instead of text refused");
        ok(Parser.number("1.500") == 1500 && Parser.number("0.500") == 0.5 && Parser.number("12.50") == 12.5, "dot thousands");
        ok(Parser.apply("Paid {amount} {currency}", "expense", "Paid 12.500 KWD", "USD", today).amount == 12.5, "three decimals");
        long started = System.currentTimeMillis();
        Core s = new Core(new Mem());
        s.act("addSource", j("purpose", "budget", "pkg", "bank.app", "all", true));
        s.act("addTemplate", j("kind", "expense", "template", "{any} {amount} {any} {currency} at {merchant} on {date}"));
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < 200; i++) digits.append("12 at ");
        s.receive("bank.app", "B", digits.toString(), monday);
        ok(System.currentTimeMillis() - started < 4000, "slow template: " + (System.currentTimeMillis() - started));
        ok(fails(s, "addTemplate", j("kind", "expense", "template", "{any} {amount} {any} {any} {merchant} x")), "too many wildcards");
        s.act("addItems", j("text", "bread"));
        s.act("setItem", j("uid", first(s, "shopping").getString("uid"), "qty", "2"));
        ok(fails(s, "undoAdd", j()), "undo gone after an edit");
        s.act("addDebt", j("dir", "mine", "name", "A", "amount", "1000", "currency", "USD"));
        String owed = first(s, "debts").getString("uid");
        s.act("returnDebt", j("uid", owed, "amount", "600"));
        s.act("closeDebt", j("uid", owed));
        s.act("reopenDebt", j("uid", owed));
        ok(first(s, "debts").getDouble("left") == 400 && first(s, "debts").getJSONArray("returns").length() == 1, "history kept");
        s.close();
        ok(fails(s, "addItems", j("text", "x")), "wiped instance cannot write");

        // Data that cannot be read must never be overwritten by an empty set.
        boolean threw = false;
        try {
            new Core(new Core.Store() {
                public String load() throws Exception { throw new Exception("key gone"); }
                public void save(String s) { throw new AssertionError("must not save"); }
            });
        } catch (Exception e) { threw = true; }
        ok(threw, "unreadable data");
        ok(new Core(mem).state().getJSONArray("docs").length() == 1, "reload");
        System.out.println("OK: " + checks + " checks");
    }
}
