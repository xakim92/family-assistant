import io.github.semperfoderis.familyassistant.Core;
import java.nio.file.Files;
import java.nio.file.Path;

/** How many ordinary products land in the right department. "name:dept" overrides the line's department. */
public class DictTest {
    public static void main(String[] args) throws Exception {
        Core core = new Core(new CoreTest.Mem());
        for (String file : args) {
            int right = 0, all = 0;
            StringBuilder wrong = new StringBuilder();
            for (String line : Files.readAllLines(Path.of(file))) {
                String[] parts = line.split("\t");
                for (String item : parts[1].split(",")) {
                    String[] pair = item.split(":");
                    String want = pair.length > 1 ? pair[1] : parts[0];
                    String got = core.deptFor(pair[0]);
                    all++;
                    if (got.equals(want)) right++;
                    else wrong.append(pair[0]).append('=').append(got).append("; ");
                }
            }
            System.out.println(Path.of(file).getFileName() + ": " + right + "/" + all + (wrong.length() > 0 ? "  wrong: " + wrong : ""));
        }
    }
}
