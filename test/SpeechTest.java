import io.github.semperfoderis.familyassistant.Core;

import org.json.JSONArray;
import org.json.JSONObject;

/** Dictated phrases without punctuation -> "name qty unit; ...". */
public class SpeechTest {
    static final String[][] CASES = {
            {"картошка три килограмма молоко два литра", "картошка 3 kg; молоко 2 l"},
            {"три килограмма картошки два литра молока", "картошки 3 kg; молока 2 l"},
            {"картошка помидоры хлеб", "картошка; помидоры; хлеб"},
            {"десять яиц и хлеб", "яиц 10 pcs; хлеб"},
            {"полтора кило говядины", "говядины 1.5 kg"},
            {"полкило сыра батон", "сыра 0.5 kg; батон"},
            {"пара лимонов", "лимонов 2 pcs"},
            {"десяток яиц", "яиц 10 pcs"},
            {"куриное филе два кило", "куриное филе 2 kg"},
            {"томатная паста макароны", "томатная паста; макароны"},
            {"яблочный сок молоко", "яблочный сок; молоко"},
            {"молоко 3,2 процента два литра", "молоко 3,2 процента 2 l"},
            {"молоко 3,2% хлеб", "молоко 3,2%; хлеб"},
            {"хлеб два литра молока", "хлеб; молока 2 l"},
            {"картошка три килограмма молоко", "картошка 3 kg; молоко"},
            {"молоко два литра хлеб", "молоко 2 l; хлеб"},
            {"яйца десяток молоко", "яйца 10 pcs; молоко"},
            {"хлеб десять яиц", "хлеб; яиц 10 pcs"},
            {"2 кг картошки 1 л кефира", "картошки 2 kg; кефира 1 l"},
            {"картошка 2кг лук 1кг морковь 1кг", "картошка 2 kg; лук 1 kg; морковь 1 kg"},
            {"литр молока пачка масла бутылка воды", "молока 1 l; масла 1 pack; воды 1 bottle"},
            {"сливочное масло сметана творог", "сливочное масло; сметана; творог"},
            {"туалетная бумага мыло шампунь", "туалетная бумага; мыло; шампунь"},
            {"стиральный порошок пакеты для мусора", "стиральный порошок; пакеты для мусора"},
            {"вода без газа две бутылки", "вода без газа 2 bottle"},
            {"сок яблочный молоко", "сок яблочный; молоко"},
            {"паста томатная две штуки лук репчатый", "паста томатная 2 pcs; лук репчатый"},
            {"зеленый лук укроп петрушка", "зеленый лук; укроп; петрушка"},
            {"болгарский перец огурцы килограмм", "болгарский перец; огурцы 1 kg"},
            {"двести грамм сыра триста грамм колбасы", "сыра 200 g; колбасы 300 g"},
            {"два с половиной килограмма мяса", "мяса 2.5 kg"},
            {"двадцать пять яиц", "яиц 25 pcs"},
            {"филе минтая килограмм кока кола две бутылки", "филе минтая 1 kg; кока кола 2 bottle"},
            {"кофе якобс сахар", "кофе якобс; сахар"},
            {"мороженое пельмени две пачки", "мороженое; пельмени 2 pack"},
            {"черный хлеб белый батон", "черный хлеб; белый батон"},
            {"помидоры два кило огурцы кило", "помидоры 2 kg; огурцы 1 kg"},
            {"два кило помидоров три кило огурцов", "помидоров 2 kg; огурцов 3 kg"},
            {"молоко яйца хлеб", "молоко; яйца; хлеб"},
            {"куриное филе", "куриное филе"},
            {"potatoes three kilos milk two litres", "potatoes 3 kg; milk 2 l"},
            {"three kilos of potatoes two litres of milk", "potatoes 3 kg; milk 2 l"},
            {"potatoes tomatoes bread", "potatoes; tomatoes; bread"},
            {"a dozen eggs and bread", "eggs 12 pcs; bread"},
            {"bread two litres of milk", "bread; milk 2 l"},
            {"apple juice tomato paste olive oil", "apple juice; tomato paste; olive oil"},
            {"a bottle of water half a kilo of cheese", "water 1 bottle; cheese 0.5 kg"},
            {"chicken breast two kilos toilet paper", "chicken breast 2 kg; toilet paper"},
            {"two packs of butter green tea", "butter 2 pack; green tea"}};

    public static void main(String[] args) throws Exception {
        int right = 0;
        for (String[] c : CASES) {
            Core core = new Core(new CoreTest.Mem());
            core.act("addItems", new JSONObject().put("text", c[0]).put("spoken", true));
            JSONArray list = core.state().getJSONArray("shopping");
            StringBuilder got = new StringBuilder();
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.getJSONObject(i);
                if (i > 0) got.append("; ");
                got.append(o.getString("text"));
                double q = o.getDouble("qty");
                if (q > 0) got.append(' ').append(q == Math.floor(q) ? String.valueOf((long) q) : String.valueOf(q))
                        .append(' ').append(o.getString("unit"));
            }
            if (got.toString().equals(c[1])) right++;
            else System.out.println("WRONG \"" + c[0] + "\" -> " + got);
        }
        System.out.println(right + "/" + CASES.length);
    }
}
