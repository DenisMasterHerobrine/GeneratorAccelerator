package dev.denismasterherobrine.generatoraccelerator2.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** {@link ModNotices} and Fabric's metadata name the same mods. */
class ModNoticesTest {
    /** Tests run in the fabric project's folder. */
    private static String resource(String project, String file) throws IOException {
        return Files.readString(Path.of("..", project, "src", "main", "resources").resolve(file));
    }

    @Test
    void fabricMetadataMatches() throws IOException {
        Set<String> listed = ModNotices.ENTRIES.stream().filter(ModNotices.Entry::inMetadata).map(ModNotices.Entry::modId).collect(Collectors.toSet());
        Set<String> found = JsonParser.parseString(resource("fabric", "fabric.mod.json")).getAsJsonObject().getAsJsonObject("conflicts").keySet();
        assertEquals(listed, found);
    }

    /** Smooth Chunk Save 3 saves unfinished chunks and has no unload limit. */
    @Test
    void smoothChunkNoticeIsForVersionFour() {
        ModNotices.Entry smooth = ModNotices.ENTRIES.stream().filter(e -> e.modId().equals("smoothchunk")).findFirst().orElseThrow();
        assertTrue(ModNotices.applies(smooth, "1.20.1-4.1"));
        assertTrue(ModNotices.applies(smooth, "4.1"));
        assertFalse(ModNotices.applies(smooth, "1.20.1-3.5"));
        assertFalse(ModNotices.applies(smooth, "3.5"));
    }

    @Test
    void textsPassThroughMessageFormat() {
        for (ModNotices.Entry e : ModNotices.ENTRIES) {
            assertFalse(Pattern.compile("['{}%$\\\\\"]").matcher(e.text()).find(), e.modId());
        }
    }
}
