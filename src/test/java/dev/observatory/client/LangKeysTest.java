package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;

class LangKeysTest {
    private static final Path LANG = Path.of("src/main/resources/assets/observatory_debug/lang/en_us.json");
    private static final Path CLIENT_SOURCES = Path.of("src/main/java/dev/observatory/client");
    /** Complete keys only; a literal ending in a dot is a prefix that code completes. */
    private static final Pattern KEY = Pattern.compile("\"(observatory_debug\\.[a-z0-9_.]*[a-z0-9_])\"");

    @Test void everyKeyNamedInClientCodeIsTranslated() throws IOException {
        JsonObject lang = JsonParser.parseString(Files.readString(LANG)).getAsJsonObject();
        var missing = new TreeSet<String>();
        List<Path> sources;
        try (Stream<Path> files = Files.walk(CLIENT_SOURCES)) {
            sources = files.filter(file -> file.toString().endsWith(".java")).toList();
        }
        int found = 0;
        for (Path source : sources) {
            var matcher = KEY.matcher(Files.readString(source));
            while (matcher.find()) {
                found++;
                if (!lang.has(matcher.group(1))) missing.add(matcher.group(1) + " in " + source.getFileName());
            }
        }
        assertTrue(found > 20, "The scan should see the panel's keys; found " + found);
        assertEquals(new TreeSet<String>(), missing);
    }

    @Test void everyDisabledReasonIsTranslated() throws IOException, IllegalAccessException {
        JsonObject lang = JsonParser.parseString(Files.readString(LANG)).getAsJsonObject();
        var keys = new ArrayList<String>();
        for (var field : Reasons.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) || field.getType() != Component.class
                    || !Modifier.isFinal(field.getModifiers())) continue;
            field.setAccessible(true);
            if (((Component) field.get(null)).getContents() instanceof TranslatableContents translatable) {
                keys.add(translatable.getKey());
            }
        }
        assertTrue(keys.size() > 10);
        assertEquals(List.of(), keys.stream().filter(key -> !lang.has(key)).toList());
    }
}
