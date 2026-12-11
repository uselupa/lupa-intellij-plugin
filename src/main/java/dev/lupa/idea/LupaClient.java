package dev.lupa.idea;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Talks to the Lupa server with the same interface the web screen uses. Call it off the event thread. */
public final class LupaClient {

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static String session;

    private LupaClient() {
    }

    public static synchronized void forgetSession() {
        session = null;
    }

    public static boolean configured() {
        LupaSettings.Values values = LupaSettings.get().getState();
        return !values.server.isBlank() && !values.app.isBlank();
    }

    /**
     * Starts a watch. Line 0 with kind "exception" watches the errors of a class; an endLine after
     * line makes one block watch that reports at every line of the block.
     */
    public static JsonObject watch(String kind, String className, int line, int endLine, String label) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("app", LupaSettings.get().getState().app);
        body.addProperty("kind", kind);
        body.addProperty("class", className);
        if ("line".equals(kind)) {
            body.addProperty("line", line);
            if (endLine > line) {
                body.addProperty("endLine", endLine);
            }
            body.add("expr", new JsonArray());
            if (label != null) {
                body.addProperty("label", label);
            }
        }
        return call("POST", "/probes", body.toString()).getAsJsonObject();
    }

    /**
     * Compares where a method is in the running application with where it is in the open file.
     * Answers a sentence when they do not match, which means the code on screen is another version
     * than the one that is running; answers null when they match or it cannot be told.
     */
    public static String otherVersion(String className, String method, int line) {
        if (method == null || method.isEmpty()) {
            return null;
        }
        try {
            String app = URLEncoder.encode(LupaSettings.get().getState().app, StandardCharsets.UTF_8);
            String path = "/describe?app=" + app + "&class=" + URLEncoder.encode(className, StandardCharsets.UTF_8);
            for (int attempt = 0; attempt < 8; attempt++) {
                JsonObject outline = call("GET", path, null).getAsJsonObject();
                if (outline.has("pending") && outline.get("pending").getAsBoolean()) {
                    Thread.sleep(900);
                    continue;
                }
                if (!outline.has("methods")) {
                    return null;
                }
                StringBuilder places = new StringBuilder();
                for (JsonElement element : outline.getAsJsonArray("methods")) {
                    JsonObject running = element.getAsJsonObject();
                    if (!method.equals(running.get("name").getAsString())) {
                        continue;
                    }
                    int first = running.get("line").getAsInt();
                    int last = running.get("end").getAsInt();
                    if (line >= first - 1 && line <= last) {
                        return null;
                    }
                    places.append(places.length() == 0 ? "" : " and ").append(first).append("–").append(last);
                }
                return places.length() == 0
                        ? "The running application has no method " + method + " in this class. The code open here is another version than the one that is running."
                        : "In the running application " + method + " is on lines " + places + ", not around line " + line
                                + ". The code open here is another version than the one that is running, so this watch is on the wrong code.";
            }
        } catch (IOException | RuntimeException unknown) {
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return null;
    }

    /** How many copies of the chosen application are running now. */
    public static int running() throws IOException {
        String app = LupaSettings.get().getState().app;
        int running = 0;
        for (JsonElement element : call("GET", "/apps", null).getAsJsonArray()) {
            JsonObject one = element.getAsJsonObject();
            if (!app.equals(one.get("app").getAsString()) || !one.has("agents")) {
                continue;
            }
            for (JsonElement agent : one.getAsJsonArray("agents")) {
                if (agent.getAsJsonObject().has("online") && agent.getAsJsonObject().get("online").getAsBoolean()) {
                    running++;
                }
            }
        }
        return running;
    }

    public static void stop(String watchId) throws IOException {
        call("DELETE", "/probes/" + URLEncoder.encode(watchId, StandardCharsets.UTF_8), null);
    }

    public static JsonArray watches() throws IOException {
        return call("GET", "/probes", null).getAsJsonArray();
    }

    public static JsonArray captures(String probeId) throws IOException {
        String app = URLEncoder.encode(LupaSettings.get().getState().app, StandardCharsets.UTF_8);
        return call("GET", "/events?limit=100&app=" + app + "&probe=" + URLEncoder.encode(probeId, StandardCharsets.UTF_8), null)
                .getAsJsonArray();
    }

    private static JsonElement call(String method, String path, String body) throws IOException {
        HttpResponse<String> response = send(method, path, body, token(false));
        if (response.statusCode() == 401) {
            response = send(method, path, body, token(true));
        }
        if (response.statusCode() / 100 != 2) {
            throw new IOException(message(response));
        }
        return response.body() == null || response.body().isBlank() ? JsonNull.INSTANCE : JsonParser.parseString(response.body());
    }

    private static synchronized String token(boolean fresh) throws IOException {
        if (session != null && !fresh) {
            return session;
        }
        LupaSettings settings = LupaSettings.get();
        if (settings.getState().name.isBlank()) {
            // No name: what is in the password field is an access token, used as it is.
            session = settings.password();
            if (session.isBlank()) {
                throw new IOException("enter a name and password, or an access token, in Settings | Tools | Lupa");
            }
            return session;
        }
        JsonObject body = new JsonObject();
        body.addProperty("name", settings.getState().name);
        body.addProperty("password", settings.password());
        HttpResponse<String> response = send("POST", "/session", body.toString(), null);
        if (response.statusCode() / 100 != 2) {
            throw new IOException(response.statusCode() == 401 ? "the name or the password is not right" : message(response));
        }
        session = JsonParser.parseString(response.body()).getAsJsonObject().get("token").getAsString();
        return session;
    }

    private static HttpResponse<String> send(String method, String path, String body, String token) throws IOException {
        String server = LupaSettings.get().getState().server;
        String base = server.endsWith("/") ? server.substring(0, server.length() - 1) : server;
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try {
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } catch (IllegalArgumentException invalid) {
            throw new IOException("the server address is not valid: " + server);
        }
    }

    private static String message(HttpResponse<String> response) {
        try {
            JsonObject answer = JsonParser.parseString(response.body()).getAsJsonObject();
            if (answer.has("error")) {
                return answer.get("error").getAsString();
            }
        } catch (RuntimeException notJson) {
            // fall through to the status code
        }
        return "the server answered " + response.statusCode();
    }
}
