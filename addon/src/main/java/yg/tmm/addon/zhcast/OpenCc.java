package yg.tmm.addon.zhcast;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Small, dependency-free Traditional -> Simplified / Simplified -> Traditional
 * converter backed by the OpenCC character and phrase dictionaries.
 *
 * Only the dictionaries needed by the cast lookup are bundled, which keeps the
 * addon self-contained while still handling the Traditional Chinese page titles
 * and actor links returned by zh.wikipedia.org.
 */
final class OpenCc {
    private static final Map<String, String> TS_CHAR = new HashMap<>();
    private static final Map<String, String> ST_CHAR = new HashMap<>();
    private static final Map<String, String> TS_PHRASES = new HashMap<>();
    private static final int MAX_PHRASE;

    static {
        loadDictionary("TSCharacters.txt", TS_CHAR);
        loadDictionary("STCharacters.txt", ST_CHAR);
        loadDictionary("TSPhrases.txt", TS_PHRASES);
        int max = 1;
        for (String key : TS_PHRASES.keySet()) {
            max = Math.max(max, key.length());
        }
        MAX_PHRASE = max;
    }

    private OpenCc() {
    }

    private static void loadDictionary(String name, Map<String, String> target) {
        try (InputStream in = OpenCc.class.getResourceAsStream(name)) {
            if (in == null) {
                return;
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty() || line.charAt(0) == '#') {
                        continue;
                    }
                    int tab = line.indexOf('\t');
                    if (tab <= 0) {
                        continue;
                    }
                    String key = line.substring(0, tab);
                    String rest = line.substring(tab + 1).trim();
                    if (rest.isEmpty()) {
                        continue;
                    }
                    int space = rest.indexOf(' ');
                    String value = space < 0 ? rest : rest.substring(0, space);
                    if (!value.isEmpty()) {
                        target.put(key, value);
                    }
                }
            }
        }
        catch (Exception ignored) {
            // A missing optional dictionary just means that no conversion is done.
        }
    }

    static String t2s(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            int limit = Math.min(MAX_PHRASE, text.length() - i);
            String matched = null;
            for (int len = limit; len >= 2; len--) {
                String candidate = text.substring(i, i + len);
                String value = TS_PHRASES.get(candidate);
                if (value != null) {
                    matched = value;
                    i += len;
                    break;
                }
            }
            if (matched != null) {
                out.append(matched);
                continue;
            }
            char ch = text.charAt(i++);
            out.append(TS_CHAR.getOrDefault(String.valueOf(ch), String.valueOf(ch)));
        }
        return out.toString();
    }

    static String s2t(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            String ch = String.valueOf(text.charAt(i));
            out.append(ST_CHAR.getOrDefault(ch, ch));
        }
        return out.toString();
    }
}
