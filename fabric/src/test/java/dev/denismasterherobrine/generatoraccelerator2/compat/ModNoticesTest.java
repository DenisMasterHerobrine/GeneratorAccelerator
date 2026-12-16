package dev.denismasterherobrine.generatoraccelerator2.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** {@link ModNotices} and both loaders' metadata name the same mods, with the same reasons. */
class ModNoticesTest {
    private static final Pattern DISCOURAGED = Pattern.compile("modId = \"([^\"]+)\"\\s+type = \"discouraged\"\\s+reason = \"([^\"]+)\"");

    private static Map<String, String> listed() {
        return ModNotices.ENTRIES.stream().filter(ModNotices.Entry::inMetadata)
            .collect(Collectors.toMap(ModNotices.Entry::modId, ModNotices.Entry::text));
    }

    /** Tests run in the fabric project's folder. */
    private static String resource(String project, String file) throws IOException {
        return Files.readString(Path.of("..", project, "src", "main", "resources").resolve(file));
    }

    @Test
    void neoForgeMetadataMatches() throws IOException {
        Map<String, String> found = new HashMap<>();
        Matcher m = DISCOURAGED.matcher(resource("neoforge", "META-INF/neoforge.mods.toml"));
        while (m.find()) {
            found.put(m.group(1), m.group(2));
        }
        assertEquals(listed(), found);
    }

    @Test
    void fabricMetadataMatches() throws IOException {
        Set<String> found = JsonParser.parseString(resource("fabric", "fabric.mod.json")).getAsJsonObject().getAsJsonObject("conflicts").keySet();
        assertEquals(listed().keySet(), found);
    }

    @Test
    void textsPassThroughMessageFormat() {
        for (ModNotices.Entry e : ModNotices.ENTRIES) {
            assertFalse(Pattern.compile("['{}%$\\\\\"]").matcher(e.text()).find(), e.modId());
        }
    }
}
