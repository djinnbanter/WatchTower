package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** No class of core or common may keep a LimitResolver in a static field: the resolver lives on the service. */
class LimitResolverHolderTest {

    private static Path root(Class<?> anchor) throws URISyntaxException, IOException {
        Path p = Path.of(anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (Files.isRegularFile(p)) {
            FileSystem fs = FileSystems.newFileSystem(p);
            return fs.getPath("/");
        }
        return p;
    }

    private static List<String> classNames(Path root) throws IOException {
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.walk(root)) {
            s.filter(f -> f.toString().endsWith(".class")).forEach(f -> {
                String rel = root.relativize(f).toString().replace(f.getFileSystem().getSeparator(), ".");
                rel = rel.substring(0, rel.length() - ".class".length());
                if (rel.startsWith("dev.mcstatus.watchtower.") && !rel.equals("module-info")) {
                    out.add(rel);
                }
            });
        }
        return out;
    }

    @Test
    void noStaticResolverField() throws Exception {
        List<String> names = new ArrayList<>();
        names.addAll(classNames(root(LimitResolver.class)));
        names.addAll(classNames(root(RulebookRuntime.class)));
        assertTrue(names.size() > 200, "class scan found only " + names.size());
        List<String> bad = new ArrayList<>();
        int unreadable = 0;
        for (String n : names) {
            Class<?> c;
            Field[] fields;
            try {
                c = Class.forName(n, false, LimitResolverHolderTest.class.getClassLoader());
                fields = c.getDeclaredFields();
            } catch (LinkageError | ReflectiveOperationException e) {
                unreadable++;
                continue;
            }
            for (Field f : fields) {
                if (Modifier.isStatic(f.getModifiers()) && LimitResolver.class.isAssignableFrom(f.getType())) {
                    bad.add(n + "." + f.getName());
                }
            }
        }
        assertEquals(List.of(), bad);
        assertTrue(unreadable < names.size() / 20, unreadable + " of " + names.size() + " classes could not be read");
    }
}
