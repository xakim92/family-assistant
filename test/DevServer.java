import com.sun.net.httpserver.HttpServer;
import io.github.semperfoderis.familyassistant.Core;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** For testing the screen on a computer: the real page and the real Core, localhost only. */
public class DevServer {
    public static void main(String[] args) throws Exception {
        CoreTest.Mem mem = new CoreTest.Mem();
        Core core = new Core(mem);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 8347), 0);
        server.createContext("/", x -> {
            byte[] body;
            try {
                String path = x.getRequestURI().getPath();
                if (path.equals("/")) body = Files.readAllBytes(Path.of(args[0]));
                else {
                    JSONObject in = new JSONObject(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    JSONObject out = new JSONObject();
                    try {
                        String action = in.getString("action");
                        JSONObject a = in.getJSONObject("args");
                        if (action.equals("receive"))
                            core.receive(a.getString("pkg"), a.getString("sender"), a.getString("text"));
                        else if (!action.equals("state")) out.put("result", core.act(action, a));
                        out.put("ok", true).put("state", core.state().put("listener", true).put("secureDevice", true).put("version", "0.7.2"));
                    } catch (Exception e) {
                        out.put("ok", false).put("error", e.getMessage());
                    }
                    body = out.toString().getBytes(StandardCharsets.UTF_8);
                }
                x.sendResponseHeaders(200, body.length);
                try (OutputStream o = x.getResponseBody()) {
                    o.write(body);
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        server.start();
    }
}
