package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * R65 T12 (WIRE-07): which JSON keys each POST and PUT route reads. The keys come from the handler source, so a
 * Desk call that sends a key no handler reads shows up as a failing test. Written to {@code writes.json}; a write
 * route that reads no JSON goes to {@code skipped.json} with its reason.
 *
 * <p>The scan starts at the method a route row names ({@code Class::method}, or the method a {@code req ->} lambda
 * calls) and follows every call that is handed the request or the body, up to {@link #DEPTH} calls deep. It collects
 * the string literals in {@code body.has("x")}, {@code body.get("x")} and in a helper call that takes the body first,
 * such as {@code text(body, "x")} or {@code Json.str(json, "x")}.
 */
final class WireWrites {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int DEPTH = 6;

    /** One route reads its body through a method shared with a sibling route; the scan starts at the branch it takes. */
    private static final Map<String, String> ENTRY_OVERRIDE = Map.of(
            "/api/rulebook/rules/switch", "RulebookRoutes::switchRule",
            "/api/rulebook/update", "RulebookRoutes::update");

    /** Keys built at run time, so no literal names them. The row says {@code *}. */
    private static final Map<String, String> WILDCARD = Map.of(
            "/api/settings", "The form builds its keys from the settings table and the checks map at run time.",
            "/api/settings/data-kept/preview", "The Data kept form submits proposed retention keys from GET /api/settings/data-kept.");

    /** The handler fills its own variable named body, so the scan would mistake it for the request. */
    private static final Set<String> OWN_BODY = Set.of("/api/backups/external/test");

    record Output(List<JsonObject> writes, List<JsonObject> skipped) {
    }

    private final Map<String, String> sources = new LinkedHashMap<>();
    private final Map<String, String[]> entries = new LinkedHashMap<>();

    private WireWrites(Path repoRoot) throws IOException {
        for (String module : List.of("watchtower-neoforge-common", "watchtower-core")) {
            Path root = repoRoot.resolve(module).resolve("src").resolve("main").resolve("java");
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path file : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".java"))::iterator) {
                    String name = file.getFileName().toString();
                    sources.putIfAbsent(name.substring(0, name.length() - ".java".length()),
                            Files.readString(file, StandardCharsets.UTF_8));
                }
            }
        }
        readEntries();
    }

    static Output build(Path repoRoot, List<Route> routes) throws IOException {
        return new WireWrites(repoRoot).run(routes);
    }

    private void readEntries() {
        Pattern header = Pattern.compile("^\\s*\"([^\"]+)\"\\s*,\\s*Set\\.of\\(([^)]*)\\)");
        Pattern ref = Pattern.compile("(\\w+)::(\\w+)\\s*\\)");
        Pattern lambda = Pattern.compile("req\\s*->\\s*(\\w+)\\(");
        for (Map.Entry<String, String> file : sources.entrySet()) {
            String[] parts = file.getValue().split("new Route\\(");
            for (int i = 1; i < parts.length; i++) {
                Matcher h = header.matcher(parts[i]);
                if (!h.find()) {
                    continue;
                }
                String cut = parts[i].substring(0, Math.min(parts[i].length(), 700));
                Matcher r = ref.matcher(cut);
                Matcher l = lambda.matcher(cut);
                boolean hasRef = r.find();
                boolean hasLambda = l.find();
                String[] entry;
                if (hasRef && (!hasLambda || r.start() < l.start())) {
                    entry = new String[] {sources.containsKey(r.group(1)) ? r.group(1) : file.getKey(), r.group(2)};
                } else if (hasLambda) {
                    entry = new String[] {file.getKey(), l.group(1)};
                } else {
                    continue;
                }
                entries.put(h.group(1) + "|" + methodsKey(h.group(2)), entry);
            }
        }
    }

    private static String methodsKey(String setBody) {
        TreeSet<String> methods = new TreeSet<>();
        Matcher m = Pattern.compile("\"([A-Za-z]+)\"").matcher(setBody);
        while (m.find()) {
            methods.add(m.group(1).toUpperCase(java.util.Locale.ROOT));
        }
        return String.join(",", methods);
    }

    private Output run(List<Route> routes) {
        List<Route> sorted = new ArrayList<>(routes);
        sorted.sort(Comparator.comparing(Route::path).thenComparing(r -> String.join(",", new TreeSet<>(r.methods()))));
        List<JsonObject> writes = new ArrayList<>();
        List<JsonObject> skipped = new ArrayList<>();
        for (Route route : sorted) {
            for (String method : new TreeSet<>(route.methods())) {
                if (!"POST".equals(method) && !"PUT".equals(method)) {
                    continue;
                }
                String[] entry = entries.get(route.path() + "|" + String.join(",", new TreeSet<>(route.methods())));
                String override = ENTRY_OVERRIDE.get(route.path());
                if (override != null) {
                    String[] p = override.split("::");
                    entry = new String[] {p[0], p[1]};
                }
                if (entry == null) {
                    throw new IllegalStateException("No handler found in the source for " + method + " " + route.path());
                }
                JsonObject row = new JsonObject();
                row.addProperty("path", route.path());
                row.addProperty("method", method);
                String wild = WILDCARD.get(route.path());
                TreeSet<String> fields = wild != null || OWN_BODY.contains(route.path()) ? new TreeSet<>() : fieldsOf(entry[0], entry[1]);
                if (wild != null) {
                    JsonArray star = new JsonArray();
                    star.add("*");
                    row.add("fields", star);
                    row.addProperty("reason", wild);
                    writes.add(row);
                } else if (fields.isEmpty()) {
                    if (route.upload() != Upload.OCTET_STREAM && (route.upload() == Upload.JSON || route.bodyCap() > 0)) {
                        throw new IllegalStateException(method + " " + route.path() + " takes a body (bodyCap " + route.bodyCap() + ") but the scan of "
                                + entry[0] + "::" + entry[1] + " found no key. Extend WireWrites or add a wildcard reason.");
                    }
                    JsonObject skip = new JsonObject();
                    skip.addProperty("route", route.path());
                    skip.addProperty("method", method);
                    skip.addProperty("reason", route.upload() == Upload.OCTET_STREAM
                            ? "binary upload, no JSON body" : "reads no JSON body");
                    skipped.add(skip);
                } else {
                    JsonArray list = new JsonArray();
                    fields.forEach(list::add);
                    row.add("fields", list);
                    writes.add(row);
                }
            }
        }
        return new Output(writes, skipped);
    }

    static String render(List<JsonObject> writes) {
        List<String> lines = new ArrayList<>();
        for (JsonObject row : writes) {
            lines.add("    " + GSON.toJson(row));
        }
        return "{\n  \"note\": \"R65 T12. The JSON keys each POST and PUT route reads, taken from the handler source."
                + " Written by WireShapeRecorder; a route that reads no JSON is in skipped.json.\",\n  \"count\": "
                + writes.size() + ",\n  \"writes\": [\n" + String.join(",\n", lines) + "\n  ]\n}\n";
    }

    // ---- the source scan ----

    private TreeSet<String> fieldsOf(String cls, String name) {
        TreeSet<String> out = new TreeSet<>();
        walk(cls, name, 0, new HashSet<>(), out);
        return out;
    }

    private void walk(String cls, String name, int depth, Set<String> seen, Set<String> out) {
        if (depth > DEPTH || !sources.containsKey(cls) || !seen.add(cls + "." + name)) {
            return;
        }
        for (String[] method : methods(sources.get(cls), name)) {
            String sig = method[0];
            String body = method[1];
            String vars = bodyVars(sig, body);
            Matcher a = Pattern.compile("\\b(?:" + vars
                    + ")\\s*\\.\\s*(?:has|get|getAsJsonObject|getAsJsonArray|getAsString|remove)\\(\\s*\"([^\"]+)\"")
                    .matcher(body);
            while (a.find()) {
                out.add(a.group(1));
            }
            Matcher b = Pattern.compile("\\w+(?:\\.\\w+)?\\(\\s*(?:\\w+(?:\\.\\w+)?\\(\\s*)?(?:" + vars
                    + ")\\s*\\)?\\s*((?:,\\s*\"[^\"]+\"\\s*)+)").matcher(body);
            while (b.find()) {
                Matcher lit = Pattern.compile("\"([^\"]+)\"").matcher(b.group(1));
                while (lit.find()) {
                    out.add(lit.group(1));
                }
            }
            Pattern uses = Pattern.compile("\\b(?:" + vars + "|req|ex|bodyBytes|request)\\b");
            Matcher call = Pattern.compile("(?:(\\w+)\\.)?(\\w+)\\(").matcher(body);
            while (call.find()) {
                int open = call.end() - 1;
                int close = balanced(body, open);
                if (close < 0 || !uses.matcher(body.substring(open + 1, close)).find()) {
                    continue;
                }
                String callee = call.group(2);
                if (callee.matches("has|get|getAs\\w+|remove|open|json|body|exchange")) {
                    continue;
                }
                String target = call.group(1) == null ? cls : (sources.containsKey(call.group(1)) ? call.group(1) : null);
                if (target != null) {
                    walk(target, callee, depth + 1, seen, out);
                }
            }
        }
    }

    /** The variables in one method that hold the request body. */
    private static String bodyVars(String sig, String body) {
        Set<String> vars = new TreeSet<>(Set.of("json", "body"));
        Matcher param = Pattern.compile("JsonObject\\s+(\\w+)").matcher(sig);
        while (param.find()) {
            vars.add(param.group(1));
        }
        Matcher decl = Pattern.compile("(?:JsonObject|var)\\s+(\\w+)\\s*=\\s*(?:[\\w.]*parseBody|[\\w.]*\\.json\\(\\)"
                + "|[\\w.]*jsonBody|[\\w.]*readJson|[\\w.]*parseObject|[\\w.]*requireJson)").matcher(body);
        while (decl.find()) {
            vars.add(decl.group(1));
        }
        return String.join("|", vars);
    }

    private static int balanced(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** Every definition of {@code name} in the file: its parameter list and its body. */
    private static List<String[]> methods(String s, String name) {
        List<String[]> found = new ArrayList<>();
        Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*\\(").matcher(s);
        while (m.find()) {
            int open = m.end() - 1;
            int close = balanced(s, open);
            if (close < 0) {
                continue;
            }
            int brace = s.indexOf('{', close);
            if (brace < 0 || !s.substring(close + 1, brace).matches("\\s*(throws [\\w., ]+)?\\s*")) {
                continue;
            }
            int depth = 0;
            int end = brace;
            for (; end < s.length(); end++) {
                char c = s.charAt(end);
                if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        break;
                    }
                }
            }
            found.add(new String[] {s.substring(open, close + 1), s.substring(brace, Math.min(end, s.length()))});
        }
        return found;
    }
}
