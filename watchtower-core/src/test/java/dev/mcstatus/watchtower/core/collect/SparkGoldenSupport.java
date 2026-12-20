package dev.mcstatus.watchtower.core.collect;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.spark.proto.SparkSamplerProtos;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * R53 T5: the nine Spark fixtures and a golden record of what {@code SparkParser.toFacts} gave for each of them
 * before the split. A profile is up to 18 MB of protobuf and its JSON runs to tens of MB, so the golden keeps a
 * SHA-256 of the compact JSON text (key order included) for the whole profile and for every top-level section,
 * plus the verdict in clear. The records live in {@code src/test/resources/spark-golden}. They are written by
 * {@code SparkGoldenCaptureTest} (marker file {@code build/spark-golden-write}) and never by the split tests.
 */
public final class SparkGoldenSupport {

    public static final Path FIXTURE_DIR = Path.of("..", "samples", "fixtures", "spark");
    public static final Path GOLDEN_DIR = Path.of("src", "test", "resources", "spark-golden");
    public static final Instant CAPTURED = Instant.parse("2026-07-13T12:00:00Z");
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().create();
    private static final Gson COMPACT = new Gson();

    private SparkGoldenSupport() {
    }

    public static List<Path> fixtures() throws IOException {
        try (Stream<Path> s = Files.list(FIXTURE_DIR)) {
            List<Path> out = new ArrayList<>(s.filter(p -> p.getFileName().toString().endsWith(".sparkprofile"))
                    .toList());
            out.sort(null);
            return out;
        }
    }

    public static String name(Path fixture) {
        return fixture.getFileName().toString().replace(".sparkprofile", "").replaceAll("[^A-Za-z0-9._-]", "_");
    }

    public static SparkSamplerProtos.SamplerData data(Path fixture) throws IOException {
        return SparkSamplerProtos.SamplerData.parseFrom(Files.readAllBytes(fixture));
    }

    public static SparkCollectResult result(Path fixture) throws IOException {
        return new SparkCollectResult(fixture, fixture.getFileName().toString(), fixture.getFileName().toString(),
                "config_spark", CAPTURED, data(fixture));
    }

    public static ReportConfig config() {
        return ReportConfig.builder().sparkFreshHours(24).build();
    }

    public static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    /** SHA-256 of the compact JSON text of {@code element}, streamed so a huge call tree never becomes one string. */
    public static String hash(JsonElement element) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            OutputStream sink = new OutputStream() {
                @Override
                public void write(int b) {
                    md.update((byte) b);
                }

                @Override
                public void write(byte[] b, int off, int len) {
                    md.update(b, off, len);
                }
            };
            try (JsonWriter w = new JsonWriter(new OutputStreamWriter(sink, StandardCharsets.UTF_8))) {
                COMPACT.toJson(element, w);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The golden record of one profile: whole-profile hash, ordered key list, one hash per section, the verdict. */
    public static JsonObject record(JsonObject facts) {
        JsonObject out = new JsonObject();
        out.addProperty("sha256", hash(facts));
        com.google.gson.JsonArray keys = new com.google.gson.JsonArray();
        JsonObject sections = new JsonObject();
        for (Map.Entry<String, JsonElement> e : facts.entrySet()) {
            keys.add(e.getKey());
            sections.addProperty(e.getKey(), hash(e.getValue()));
        }
        out.add("keys", keys);
        out.add("sections", sections);
        out.add("verdict", facts.get("verdict"));
        return out;
    }

    /** The verdict after {@code SparkRecommendationBuilder.enrich}, where the R13 live-limits header grade settles. */
    public static JsonElement enrichedVerdict(JsonObject facts) {
        SparkRecommendationBuilder.enrich(facts, limits());
        return facts.get("verdict").deepCopy();
    }

    public static JsonObject golden(Path fixture) throws IOException {
        Path file = GOLDEN_DIR.resolve(name(fixture) + ".json");
        return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    public static String goldenSection(Path fixture, String section) throws IOException {
        return golden(fixture).getAsJsonObject("sections").get(section).getAsString();
    }

    public static void write(Path fixture, JsonObject facts) throws IOException {
        Files.createDirectories(GOLDEN_DIR);
        JsonObject rec = record(facts);
        rec.add("enriched_verdict", enrichedVerdict(facts));
        Files.writeString(GOLDEN_DIR.resolve(name(fixture) + ".json"), PRETTY.toJson(rec),
                StandardCharsets.UTF_8);
    }
}
