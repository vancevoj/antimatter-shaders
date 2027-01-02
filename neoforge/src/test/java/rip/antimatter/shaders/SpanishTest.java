package rip.antimatter.shaders;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Every text has a Spanish one with the same places for names and numbers. */
class SpanishTest {
    private static JsonObject file(String name) throws Exception {
        return JsonParser.parseString(Files.readString(Path.of("src/main/resources/assets/antimatter_shaders/lang/" + name + ".json"))).getAsJsonObject();
    }

    @Test
    void complete() throws Exception {
        JsonObject en = file("en_us"), es = file("es_es");
        assertEquals(en.keySet(), es.keySet());
        for (String k : en.keySet()) assertEquals(places(en.get(k).getAsString()), places(es.get(k).getAsString()), k);
    }

    private static java.util.List<String> places(String s) {
        return Pattern.compile("%(?:\\d\\$)?s").matcher(s).results().map(MatchResult::group).sorted().toList();
    }
}
