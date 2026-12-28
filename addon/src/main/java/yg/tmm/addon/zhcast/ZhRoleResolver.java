package yg.tmm.addon.zhcast;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.tinymediamanager.Globals;
import org.tinymediamanager.core.entities.Person;
import org.tinymediamanager.scraper.MediaMetadata;
import org.tinymediamanager.scraper.entities.MediaEpisodeGroup;
import org.tinymediamanager.scraper.http.ProxySettings;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves Chinese character names for TMDb cast entries.
 *
 * Order of resolution:
 *   1. bundled / user supplied overrides (title + actor -> Chinese role)
 *   2. zh.wikipedia.org show page (nihongo / 声优 lines)
 *   3. zh.wikipedia.org actor filmography pages (batched)
 *   4. a conservative glossary for generic roles such as "Boy" / "Narrator"
 */
final class ZhRoleResolver {
    private static final String WIKI_API = "https://zh.wikipedia.org/w/api.php";
    private static final String USER_AGENT = "YG-tmm-zh-cast/1.0 (tinyMediaManager addon; local)";
    private static final Path ACTOR_CACHE_DIR = Paths.get(Globals.ADDON_FOLDER, "zh-cast-actor-cache");
    private static final long ACTOR_CACHE_TTL_MS = 30L * 24L * 60L * 60L * 1000L;
    private static final Map<String, Map<String, String>> DOUBAN_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> ROLE_TRANSLATION_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> TEXT_TRANSLATION_CACHE = new ConcurrentHashMap<>();
    private static final long REQUEST_INTERVAL_MS = 900L;

    private static final Map<String, String> EMBEDDED = new HashMap<>();
    private static final Map<String, String> GENERIC = new HashMap<>();
    private static final Map<String, ShowCache> SHOW_CACHE = new ConcurrentHashMap<>();
    private static final Object HTTP_LOCK = new Object();
    private static long lastRequestAt = 0L;

    private static final Pattern LINK_PATTERN = Pattern.compile("\\[\\[([^\\]|#]+)(?:\\|[^\\]]*)?\\]\\]");
    private static final Pattern VOICE_MARKER = Pattern.compile("(?:声优|声優|声|聲|配音|CV|cv)\\s*[：:]");
    private static final Pattern VOICE_LINE = Pattern.compile("^\\s*[:;*]?\\s*(?:声优|声優|声|聲|配音|CV|cv)\\s*[：:]\\s*(.+)$");
    private static final Pattern INLINE_ROLE = Pattern.compile("([^（(\\n]{1,40})[（(][^\\n（）]*?(?:声优|声優|声|聲|配音|CV|cv)\\s*[：:]\\s*([^\\n）]+)");
    private static final Pattern CAST_ROLE_LINE = Pattern.compile("^\\s*\\*\\s*(.+?)\\s*(?:饰演|飾演|扮演|饰|飾)\\s*([^\\n（(]{1,40})");
    private static final Pattern VOICE_SUFFIX = Pattern.compile("(?i)\\s*\\(\\s*voice[^)]*\\)\\s*");
    private static final Pattern CITATION = Pattern.compile("\\[\\d+\\]");
    private static final Set<String> INVALID_ROLES = new HashSet<>(java.util.Arrays.asList(
            "动画", "漫画", "电视动画", "网络动画", "剧场版", "游戏", "小说", "作品", "制作", "配音",
            "演员", "声优", "主角", "配角", "初代", "导演", "编剧", "原画", "音乐", "主题曲"));

    static {
        loadCastResource("cast_zh.tsv", EMBEDDED);
        loadUserOverrides(EMBEDDED);
        loadTsvResource("generic_roles.tsv", GENERIC);
    }

    private ZhRoleResolver() {
    }

    private static void loadCastResource(String name, Map<String, String> target) {
        try (InputStream in = ZhRoleResolver.class.getResourceAsStream(name)) {
            if (in == null) {
                return;
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty() || line.charAt(0) == '#') {
                        continue;
                    }
                    String[] parts = line.split("\\t", -1);
                    if (parts.length >= 3) {
                        target.put(titleActorKey(parts[0], parts[1]), parts[2].trim());
                    }
                }
            }
        }
        catch (Exception ignored) {
        }
    }

    private static void loadTsvResource(String name, Map<String, String> target) {
        try (InputStream in = ZhRoleResolver.class.getResourceAsStream(name)) {
            if (in == null) {
                return;
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty() || line.charAt(0) == '#') {
                        continue;
                    }
                    String[] parts = line.split("\\t", -1);
                    if (parts.length >= 2) {
                        target.put(parts[0].trim(), parts[1].trim());
                    }
                }
            }
        }
        catch (Exception ignored) {
        }
    }

    private static void loadUserOverrides(Map<String, String> target) {
        try {
            Path dir = Paths.get(Globals.ADDON_FOLDER);
            File file = dir.resolve("zh-cast-overrides.tsv").toFile();
            if (!file.isFile()) {
                return;
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty() || line.charAt(0) == '#') {
                        continue;
                    }
                    String[] parts = line.split("\\t", -1);
                    if (parts.length >= 3) {
                        String key = titleActorKey(parts[0], parts[1]);
                        target.put(key, parts[2].trim());
                    }
                }
            }
        }
        catch (Exception ignored) {
        }
    }

    static String normalizeTitle(String s) {
        if (s == null) {
            return "";
        }
        String v = OpenCc.t2s(s).toLowerCase(Locale.ROOT).replace("½", "1/2");
        v = v.replaceAll("[\\s\\u00b7\\u30fb\\u2022.,，。:：;；!！?？'\"`~～\\-—_/\\\\()（）\\[\\]【】&《》「」『』〈〉]", "");
        return v;
    }

    static String normalizeActor(String s) {
        if (s == null) {
            return "";
        }
        String v = OpenCc.t2s(s).toLowerCase(Locale.ROOT);
        v = v.replaceAll("[\\s\\u00b7\\u30fb\\u2022.,，。:：;；'\"`~\\-—_/\\\\()（）\\[\\]【】&]", "");
        return v;
    }

    private static String titleActorKey(String title, String actor) {
        return normalizeTitle(title) + "|" + normalizeActor(actor);
    }

    private static boolean containsKana(String s) {
        if (s == null) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u3040' && c <= '\u30ff') {
                return true;
            }
        }
        return false;
    }

    static boolean isChinese(String s) {
        return containsCjk(s) && !containsKana(s);
    }

    static boolean needsTranslation(String s) {
        if (s == null || s.trim().isEmpty()) {
            return false;
        }
        return containsKana(s) || !containsCjk(s);
    }

    private static boolean containsCjk(String s) {
        if (s == null) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '\u3400' && c <= '\u9fff') || (c >= '\uf900' && c <= '\ufaff')) {
                return true;
            }
        }
        return false;
    }

    static String simplify(String s) {
        if (s == null || s.isEmpty() || containsKana(s)) {
            return s;
        }
        return OpenCc.t2s(s);
    }

    private static List<String> simplifyList(Collection<String> values) {
        List<String> out = new ArrayList<>();
        if (values != null) {
            for (String value : values) {
                out.add(simplify(value));
            }
        }
        return out;
    }

    private static void simplifySeasonMap(Map<MediaEpisodeGroup, Map<Integer, String>> map) {
        if (map == null) {
            return;
        }
        for (Map<Integer, String> names : map.values()) {
            if (names == null) {
                continue;
            }
            for (Map.Entry<Integer, String> e : names.entrySet()) {
                e.setValue(simplify(e.getValue()));
            }
        }
    }

    static void simplifyMetadata(MediaMetadata md) {
        if (md == null) {
            return;
        }
        md.setTitle(simplify(md.getTitle()));
        md.setOriginalTitle(simplify(md.getOriginalTitle()));
        md.setEnglishTitle(simplify(md.getEnglishTitle()));
        md.setPlot(simplify(md.getPlot()));
        md.setOutline(simplify(md.getOutline()));
        md.setTagline(simplify(md.getTagline()));
        md.setCollectionName(simplify(md.getCollectionName()));
        md.setCountries(simplifyList(md.getCountries()));
        simplifySeasonMap(md.getSeasonNames());
        simplifySeasonMap(md.getSeasonOverview());
        if (md.getCastMembers() != null) {
            for (Person person : md.getCastMembers()) {
                if (person != null) {
                    person.setName(simplify(person.getName()));
                    person.setRole(simplify(person.getRole()));
                }
            }
        }
    }

    static void translateMetadataTexts(MediaMetadata md, boolean machine, boolean translateSeasonData) {
        if (md == null) {
            return;
        }
        md.setTitle(translateText(md.getTitle(), machine));
        md.setPlot(translateText(md.getPlot(), machine));
        md.setOutline(translateText(md.getOutline(), machine));
        md.setTagline(translateText(md.getTagline(), machine));
        md.setCollectionName(translateText(md.getCollectionName(), machine));
        if (translateSeasonData) {
            translateSeasonMap(md.getSeasonNames(), machine);
            translateSeasonMap(md.getSeasonOverview(), machine);
        }
    }

    private static void translateSeasonMap(Map<MediaEpisodeGroup, Map<Integer, String>> map, boolean machine) {
        if (map == null) {
            return;
        }
        for (Map<Integer, String> values : map.values()) {
            if (values == null) {
                continue;
            }
            for (Map.Entry<Integer, String> e : values.entrySet()) {
                e.setValue(translateText(e.getValue(), machine));
            }
        }
    }

    static void translatePersonNames(MediaMetadata md, boolean machine) {
        if (md == null || md.getCastMembers() == null) {
            return;
        }
        for (Person person : md.getCastMembers()) {
            if (person == null) {
                continue;
            }
            String name = person.getName();
            if (needsTranslation(name)) {
                String translated = translateText(name, machine);
                if (translated != null && !translated.trim().isEmpty()) {
                    person.setName(translated);
                }
            }
        }
    }

    static String translateText(String value, boolean machine) {
        if (value == null || value.trim().isEmpty()) {
            return value;
        }
        if (!needsTranslation(value)) {
            return simplify(value);
        }
        if (!machine) {
            return simplify(value);
        }
        String cached = TEXT_TRANSLATION_CACHE.get(value);
        if (cached != null) {
            return simplify(cached);
        }
        Map<String, String> translated = machineTranslateTexts(Collections.singletonList(value));
        String result = translated.get(value);
        return result == null || result.trim().isEmpty() ? simplify(value) : simplify(result);
    }

    static Map<String, String> machineTranslateTexts(Collection<String> texts) {
        Map<String, String> out = new HashMap<>();
        if (texts == null || texts.isEmpty()) {
            return out;
        }
        List<String> pending = new ArrayList<>();
        for (String text : texts) {
            if (text == null || text.trim().isEmpty() || !needsTranslation(text)) {
                continue;
            }
            String cached = TEXT_TRANSLATION_CACHE.get(text);
            if (cached != null) {
                out.put(text, cached);
            }
            else if (!pending.contains(text)) {
                pending.add(text);
            }
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36");
        for (int offset = 0; offset < pending.size(); offset += 20) {
            List<String> batch = pending.subList(offset, Math.min(offset + 20, pending.size()));
            StringBuilder url = new StringBuilder("https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=zh-CN");
            for (String text : batch) {
                url.append("&q=").append(URLEncoder.encode(text, StandardCharsets.UTF_8));
            }
            try {
                JsonElement result = httpJson(url.toString(), headers);
                if (result == null || !result.isJsonArray()) {
                    continue;
                }
                JsonArray arr = result.getAsJsonArray();
                for (int i = 0; i < batch.size() && i < arr.size(); i++) {
                    JsonElement item = arr.get(i);
                    if (item != null && item.isJsonArray() && item.getAsJsonArray().size() > 0) {
                        item = item.getAsJsonArray().get(0);
                    }
                    if (item == null || !item.isJsonPrimitive()) {
                        continue;
                    }
                    String translated = item.getAsString();
                    if (translated != null && containsCjk(translated)) {
                        translated = simplify(translated);
                        TEXT_TRANSLATION_CACHE.put(batch.get(i), translated);
                        out.put(batch.get(i), translated);
                    }
                }
            }
            catch (Exception ignored) {
            }
        }
        return out;
    }

    private static List<String> titleCandidates(String title, String originalTitle, Collection<String> extraTitles) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        addTitle(out, title);
        addTitle(out, originalTitle);
        if (extraTitles != null) {
            for (String t : extraTitles) {
                addTitle(out, t);
            }
        }
        if (title != null) {
            String t = title.trim();
            if (t.contains("½")) {
                out.add(t.replace("½", "1/2"));
            }
            if (t.endsWith("。")) {
                out.add(t.substring(0, t.length() - 1));
            }
            if (t.toUpperCase(Locale.ROOT).contains("JOJO")) {
                out.add("JoJo");
                out.add("飙马野郎");
                out.add("Steel Ball Run");
            }
            if (t.contains("乱马")) {
                out.add("乱马1/2");
            }
        }
        if (originalTitle != null && originalTitle.toUpperCase(Locale.ROOT).contains("JOJO")) {
            out.add("JoJo");
            out.add("飙马野郎");
            out.add("Steel Ball Run");
        }
        return new ArrayList<>(out);
    }

    private static void addTitle(Collection<String> out, String title) {
        if (title != null) {
            String t = title.trim();
            if (!t.isEmpty()) {
                out.add(t);
                String traditional = OpenCc.s2t(t);
                if (!traditional.equals(t)) {
                    out.add(traditional);
                }
            }
        }
    }

    /**
     * Returns a map whose keys are produced by {@link #normalizeActor(String)}
     * and whose values are Chinese character names.
     */
    static Map<String, String> resolveRoles(String title, String originalTitle, Collection<String> actorNames,
            Collection<String> extraTitles, boolean onlineLookup, boolean actorPageLookup,
            boolean doubanLookup, int year) {
        String cacheKey = normalizeTitle(title) + "|" + normalizeTitle(originalTitle) + "|" + year;
        ShowCache cache = SHOW_CACHE.computeIfAbsent(cacheKey, k -> new ShowCache());
        List<String> candidates = titleCandidates(title, originalTitle, extraTitles);
        List<String> actors = new ArrayList<>();
        if (actorNames != null) {
            for (String a : actorNames) {
                if (a != null && !a.trim().isEmpty() && !actors.contains(a.trim())) {
                    actors.add(a.trim());
                }
            }
        }

        synchronized (cache) {
            // Bundled and user overrides first: no network needed.
            for (String actor : actors) {
                String key = normalizeActor(actor);
                if (key.isEmpty() || cache.roles.containsKey(key)) {
                    continue;
                }
                for (String candidate : candidates) {
                    String role = EMBEDDED.get(titleActorKey(candidate, actor));
                    if (role != null && !role.isEmpty()) {
                        cache.roles.put(key, role);
                        break;
                    }
                }
            }

            if (!onlineLookup) {
                return copy(cache.roles, actors);
            }

            if (doubanLookup && !cache.doubanFetched) {
                cache.doubanFetched = true;
                try {
                    Map<String, String> doubanRoles = resolveFromDouban(title, originalTitle, extraTitles, year);
                    for (Map.Entry<String, String> e : doubanRoles.entrySet()) {
                        cache.roles.putIfAbsent(e.getKey(), e.getValue());
                    }
                }
                catch (Exception ignored) {
                }
            }

            // A show page is fetched at most once per session/show.
            if (!cache.showPageFetched) {
                cache.showPageFetched = true;
                try {
                    WikiPageSet pages = fetchWikiPages(candidates);
                    for (String candidate : candidates) {
                        String content = pages.contentFor(candidate);
                        if (content != null && !content.isEmpty()) {
                            Map<String, String> parsed = parseShowPage(content);
                            for (Map.Entry<String, String> e : parsed.entrySet()) {
                                cache.roles.putIfAbsent(e.getKey(), e.getValue());
                            }
                            if (!parsed.isEmpty()) {
                                break;
                            }
                        }
                    }
                }
                catch (Exception ignored) {
                }
            }

            List<String> missing = new ArrayList<>();
            Map<String, String> originalByKey = new LinkedHashMap<>();
            for (String actor : actors) {
                String key = normalizeActor(actor);
                if (key.isEmpty() || cache.roles.containsKey(key)) {
                    continue;
                }
                originalByKey.putIfAbsent(key, actor);
                if (!cache.attempted.contains(key)) {
                    missing.add(actor);
                }
            }

            if (actorPageLookup && !missing.isEmpty()) {
                Set<String> attemptedNow = new HashSet<>();
                try {
                    resolveFromActorPages(cache, candidates, missing, originalByKey, attemptedNow);
                }
                catch (Exception ignored) {
                }
                cache.attempted.addAll(attemptedNow);
            }

            return copy(cache.roles, actors);
        }
    }

    private static Map<String, String> copy(Map<String, String> roles, Collection<String> actors) {
        Map<String, String> out = new HashMap<>();
        for (String actor : actors) {
            String key = normalizeActor(actor);
            String role = roles.get(key);
            if (role != null) {
                out.put(key, role);
            }
        }
        return out;
    }

    private static void resolveFromActorPages(ShowCache cache, List<String> candidates, List<String> actors,
            Map<String, String> originalByKey, Set<String> attemptedNow) throws IOException {
        // A JoJo actor filmography contains roles from many different parts.
        // Without knowing which part an item belongs to, it is safer to use the
        // curated mapping than to guess from a filmography line.
        for (String candidate : candidates) {
            if (candidate != null && candidate.toUpperCase(Locale.ROOT).contains("JOJO")) {
                return;
            }
        }
        Map<String, String> candidateToActor = new LinkedHashMap<>();
        for (String actor : actors) {
            String key = normalizeActor(actor);
            if (key.isEmpty() || cache.attempted.contains(key)) {
                continue;
            }
            attemptedNow.add(key);
            String cached = readActorPageCache(actor);
            if (cached != null) {
                if (!cache.roles.containsKey(key)) {
                    String role = parseActorPage(cached, candidates);
                    if (role != null && !role.isEmpty()) {
                        cache.roles.put(key, role);
                    }
                }
                continue;
            }
            String traditional = OpenCc.s2t(actor);
            candidateToActor.putIfAbsent(traditional, actor);
            candidateToActor.putIfAbsent(actor, actor);
        }
        if (candidateToActor.isEmpty()) {
            return;
        }
        List<String> allCandidates = new ArrayList<>(candidateToActor.keySet());
        for (int offset = 0; offset < allCandidates.size(); offset += 40) {
            List<String> batch = allCandidates.subList(offset, Math.min(offset + 40, allCandidates.size()));
            WikiPageSet pages = fetchWikiPages(batch);
            Map<String, String> actorContents = new LinkedHashMap<>();
            for (String candidate : batch) {
                String actor = candidateToActor.get(candidate);
                String content = pages.contentFor(candidate);
                if (actor == null || content == null || content.isEmpty()) {
                    continue;
                }
                actorContents.putIfAbsent(actor, content);
            }
            for (Map.Entry<String, String> e : actorContents.entrySet()) {
                String actor = e.getKey();
                String content = e.getValue();
                writeActorPageCache(actor, content);
                String key = normalizeActor(actor);
                if (cache.roles.containsKey(key)) {
                    continue;
                }
                String role = parseActorPage(content, candidates);
                if (role != null && !role.isEmpty()) {
                    cache.roles.put(key, role);
                }
            }
        }
    }

    private static Path actorCacheFile(String actor) {
        String key = normalizeActor(actor);
        String hash;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xff));
            }
            hash = sb.toString();
        }
        catch (Exception e) {
            hash = Integer.toHexString(key.hashCode());
        }
        return ACTOR_CACHE_DIR.resolve(hash + ".txt");
    }

    private static String readActorPageCache(String actor) {
        try {
            Path file = actorCacheFile(actor);
            if (!Files.isRegularFile(file)) {
                return null;
            }
            long age = System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis();
            if (age > ACTOR_CACHE_TTL_MS) {
                return null;
            }
            return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        }
        catch (Exception e) {
            return null;
        }
    }

    private static synchronized void writeActorPageCache(String actor, String content) {
        if (content == null || content.isEmpty()) {
            return;
        }
        try {
            Files.createDirectories(ACTOR_CACHE_DIR);
            Files.write(actorCacheFile(actor), content.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        }
        catch (Exception ignored) {
        }
    }

    static Map<String, String> machineTranslateRoles(Collection<String> roles) {
        Map<String, String> out = new HashMap<>();
        if (roles == null || roles.isEmpty()) {
            return out;
        }
        List<String> pending = new ArrayList<>();
        for (String role : roles) {
            if (role == null || role.trim().isEmpty() || isChinese(role)) {
                continue;
            }
            String cached = ROLE_TRANSLATION_CACHE.get(role);
            if (cached != null) {
                out.put(role, cached);
            }
            else if (!pending.contains(role)) {
                pending.add(role);
            }
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36");
        for (int offset = 0; offset < pending.size(); offset += 20) {
            List<String> batch = pending.subList(offset, Math.min(offset + 20, pending.size()));
            StringBuilder url = new StringBuilder("https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=zh-CN");
            for (String role : batch) {
                url.append("&q=").append(URLEncoder.encode(role, StandardCharsets.UTF_8));
            }
            try {
                JsonElement result = httpJson(url.toString(), headers);
                if (result == null || !result.isJsonArray()) {
                    continue;
                }
                JsonArray arr = result.getAsJsonArray();
                for (int i = 0; i < batch.size() && i < arr.size(); i++) {
                    JsonElement item = arr.get(i);
                    if (item != null && item.isJsonArray() && item.getAsJsonArray().size() > 0) {
                        item = item.getAsJsonArray().get(0);
                    }
                    if (item == null || !item.isJsonPrimitive()) {
                        continue;
                    }
                    String translated = item.getAsString();
                    if (translated != null && containsCjk(translated)) {
                        translated = simplify(translated);
                        ROLE_TRANSLATION_CACHE.put(batch.get(i), translated);
                        out.put(batch.get(i), translated);
                    }
                }
            }
            catch (Exception ignored) {
            }
        }
        return out;
    }

    private static Map<String, String> resolveFromDouban(String title, String originalTitle, Collection<String> extraTitles, int year) {
        LinkedHashSet<String> queries = new LinkedHashSet<>();
        if (title != null && !title.trim().isEmpty()) {
            queries.add(title.trim());
        }
        if (extraTitles != null) {
            for (String t : extraTitles) {
                if (t != null && !t.trim().isEmpty()) {
                    queries.add(t.trim());
                }
            }
        }
        if (originalTitle != null && !originalTitle.trim().isEmpty()) {
            queries.add(originalTitle.trim());
        }
        for (String query : queries) {
            String key = normalizeTitle(query) + "|" + year;
            Map<String, String> cached = DOUBAN_CACHE.get(key);
            if (cached != null) {
                if (!cached.isEmpty()) {
                    return cached;
                }
                continue;
            }
            Map<String, String> roles = fetchDoubanRoles(query, year);
            DOUBAN_CACHE.put(key, roles);
            if (!roles.isEmpty()) {
                return roles;
            }
        }
        return Collections.emptyMap();
    }

    private static Map<String, String> fetchDoubanRoles(String query, int year) {
        Map<String, String> roles = new HashMap<>();
        try {
            String searchUrl = "https://movie.douban.com/j/subject_suggest?q="
                    + URLEncoder.encode(OpenCc.t2s(query), StandardCharsets.UTF_8);
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148");
            JsonElement searchResult = httpJson(searchUrl, headers);
            if (searchResult == null || !searchResult.isJsonArray()) {
                return roles;
            }
            JsonArray results = searchResult.getAsJsonArray();
            String queryNorm = normalizeTitle(query);
            JsonObject best = null;
            int bestScore = Integer.MIN_VALUE;
            for (JsonElement element : results) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject item = element.getAsJsonObject();
                String t = safeString(item, "title");
                String sub = safeString(item, "sub_title");
                int score = 0;
                String tn = normalizeTitle(t);
                String sn = normalizeTitle(sub);
                if (!queryNorm.isEmpty() && tn.equals(queryNorm)) {
                    score += 100;
                }
                if (!queryNorm.isEmpty() && sn.equals(queryNorm)) {
                    score += 80;
                }
                if (!queryNorm.isEmpty() && !tn.isEmpty() && (tn.contains(queryNorm) || queryNorm.contains(tn))) {
                    score += 20;
                }
                int resultYear = parseInt(safeString(item, "year"));
                if (year > 0 && resultYear > 0) {
                    if (resultYear == year) {
                        score += 50;
                    }
                    else if (Math.abs(resultYear - year) > 1) {
                        score -= 25;
                    }
                }
                if (item.has("id") && !item.get("id").isJsonNull()) {
                    score += 5;
                }
                if (score > bestScore) {
                    bestScore = score;
                    best = item;
                }
            }
            if (best == null) {
                return roles;
            }
            String id = safeString(best, "id");
            if (id.isEmpty()) {
                return roles;
            }
            for (String kind : new String[] { "movie", "tv" }) {
                String creditsUrl = "https://m.douban.com/rexxar/api/v2/" + kind + "/" + id + "/credits";
                headers.put("Referer", "https://m.douban.com/movie/subject/" + id + "/");
                JsonElement credits = httpJson(creditsUrl, headers);
                if (credits == null || !credits.isJsonObject()) {
                    continue;
                }
                JsonObject obj = credits.getAsJsonObject();
                if (!obj.has("items") || !obj.get("items").isJsonArray()) {
                    continue;
                }
                for (JsonElement ce : obj.getAsJsonArray("items")) {
                    if (!ce.isJsonObject()) {
                        continue;
                    }
                    JsonObject credit = ce.getAsJsonObject();
                    String actor = safeString(credit, "name");
                    if (actor.isEmpty()) {
                        continue;
                    }
                    String character = safeString(credit, "simple_character");
                    if (character.isEmpty()) {
                        character = safeString(credit, "character");
                    }
                    String role = extractDoubanRole(character);
                    if (role != null && !role.isEmpty()) {
                        roles.putIfAbsent(normalizeActor(actor), role);
                    }
                }
                if (!roles.isEmpty()) {
                    break;
                }
            }
        }
        catch (Exception ignored) {
        }
        return roles;
    }

    private static String safeString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        try {
            return obj.get(key).getAsString().trim();
        }
        catch (Exception e) {
            return "";
        }
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        }
        catch (Exception e) {
            return 0;
        }
    }

    private static String extractDoubanRole(String character) {
        if (character == null) {
            return null;
        }
        String s = OpenCc.t2s(character).trim();
        if (s.isEmpty()) {
            return null;
        }
        int shi = s.indexOf("饰");
        if (shi >= 0) {
            s = s.substring(shi + 1).trim();
        }
        s = s.replaceAll("^[（(\\s]+", "").replaceAll("[）)\\s]+$", "").trim();
        if (s.isEmpty() || s.equals("配音") || s.equals("演员") || s.equals("Voice") || s.equals("Actor")
                || s.equals("Actress") || s.equals("配音 Voice") || s.equals("演员 Actor") || s.equals("演员 Actress")) {
            return null;
        }
        // Keep the leading Chinese part of strings like "安迪·杜佛兰 Andy Dufresne".
        int latinCut = -1;
        boolean hasCjkBefore = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u3400' && c <= '\u9fff') {
                hasCjkBefore = true;
                continue;
            }
            if (hasCjkBefore && ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))) {
                latinCut = i;
                break;
            }
        }
        if (latinCut > 0) {
            s = s.substring(0, latinCut).trim();
        }
        s = s.replaceAll("[\\s·•\\-—]+$", "").trim();
        if (s.isEmpty() || s.length() > 40) {
            return null;
        }
        boolean hasCjk = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u3400' && c <= '\u9fff') {
                hasCjk = true;
                break;
            }
        }
        return hasCjk ? s : null;
    }

    private static final class ShowCache {
        final Map<String, String> roles = new ConcurrentHashMap<>();
        final Set<String> attempted = ConcurrentHashMap.newKeySet();
        boolean showPageFetched = false;
        boolean doubanFetched = false;
    }

    private static final class WikiPageSet {
        final Map<String, String> contentByTitle = new HashMap<>();
        final Map<String, String> redirects = new HashMap<>();
        final Map<String, String> normalized = new HashMap<>();

        String contentFor(String requested) {
            if (requested == null) {
                return null;
            }
            String title = requested;
            String t = normalized.get(title);
            if (t != null) {
                title = t;
            }
            String r = redirects.get(title);
            if (r != null) {
                title = r;
            }
            return contentByTitle.get(title);
        }
    }

    private static WikiPageSet fetchWikiPages(Collection<String> titles) throws IOException {
        WikiPageSet result = new WikiPageSet();
        List<String> unique = new ArrayList<>(new LinkedHashSet<>(titles));
        if (unique.isEmpty()) {
            return result;
        }
        if (unique.size() > 40) {
            unique = unique.subList(0, 40);
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("action", "query");
        params.put("prop", "revisions");
        params.put("rvprop", "content");
        params.put("rvslots", "main");
        params.put("titles", String.join("|", unique));
        params.put("redirects", "1");
        params.put("format", "json");
        params.put("utf8", "1");
        JsonObject root = wikiApi(params);
        if (root == null) {
            return result;
        }
        JsonObject query = root.has("query") && root.get("query").isJsonObject() ? root.getAsJsonObject("query") : null;
        if (query == null) {
            return result;
        }
        if (query.has("normalized") && query.get("normalized").isJsonArray()) {
            for (JsonElement e : query.getAsJsonArray("normalized")) {
                if (e.isJsonObject()) {
                    JsonObject o = e.getAsJsonObject();
                    if (o.has("from") && o.has("to")) {
                        result.normalized.put(o.get("from").getAsString(), o.get("to").getAsString());
                    }
                }
            }
        }
        if (query.has("redirects") && query.get("redirects").isJsonArray()) {
            for (JsonElement e : query.getAsJsonArray("redirects")) {
                if (e.isJsonObject()) {
                    JsonObject o = e.getAsJsonObject();
                    if (o.has("from") && o.has("to")) {
                        result.redirects.put(o.get("from").getAsString(), o.get("to").getAsString());
                    }
                }
            }
        }
        if (query.has("pages") && query.get("pages").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : query.getAsJsonObject("pages").entrySet()) {
                if (!e.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject page = e.getValue().getAsJsonObject();
                if (!page.has("title") || !page.has("revisions")) {
                    continue;
                }
                JsonArray revisions = page.getAsJsonArray("revisions");
                if (revisions.isEmpty() || !revisions.get(0).isJsonObject()) {
                    continue;
                }
                JsonObject revision = revisions.get(0).getAsJsonObject();
                if (!revision.has("slots") || !revision.get("slots").isJsonObject()) {
                    continue;
                }
                JsonObject slots = revision.getAsJsonObject("slots");
                if (!slots.has("main") || !slots.get("main").isJsonObject()) {
                    continue;
                }
                JsonObject main = slots.getAsJsonObject("main");
                if (main.has("*")) {
                    result.contentByTitle.put(page.get("title").getAsString(), main.get("*").getAsString());
                }
            }
        }
        return result;
    }

    private static JsonObject wikiApi(Map<String, String> params) throws IOException {
        StringBuilder query = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (query.length() > 0) {
                query.append('&');
            }
            query.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        String urlString = WIKI_API + "?" + query;
        synchronized (HTTP_LOCK) {
            for (int attempt = 0; attempt < 4; attempt++) {
                long wait = REQUEST_INTERVAL_MS - (System.currentTimeMillis() - lastRequestAt);
                if (wait > 0) {
                    try {
                        Thread.sleep(wait);
                    }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(urlString);
                    String proxyHost = ProxySettings.INSTANCE.getHost();
                    int proxyPort = ProxySettings.INSTANCE.getPort();
                    boolean useProxy = proxyHost != null && !proxyHost.isEmpty() && proxyPort > 0;
                    Proxy proxy = null;
                    if (useProxy) {
                        proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxyHost, proxyPort));
                    }
                    conn = (HttpURLConnection) (proxy == null ? url.openConnection() : url.openConnection(proxy));
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(25000);
                    conn.setRequestProperty("User-Agent", USER_AGENT);
                    conn.setRequestProperty("Accept", "application/json");
                    if (useProxy) {
                        String user = ProxySettings.INSTANCE.getUsername();
                        String pass = ProxySettings.INSTANCE.getPassword();
                        if (user != null && !user.isEmpty()) {
                            String token = Base64.getEncoder().encodeToString((user + ":" + (pass == null ? "" : pass)).getBytes(StandardCharsets.UTF_8));
                            conn.setRequestProperty("Proxy-Authorization", "Basic " + token);
                        }
                    }
                    lastRequestAt = System.currentTimeMillis();
                    int code = conn.getResponseCode();
                    if (code == 429 || code >= 500) {
                        try {
                            Thread.sleep(5000L * (attempt + 1));
                        }
                        catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return null;
                        }
                        continue;
                    }
                    if (code != 200) {
                        return null;
                    }
                    InputStream stream = conn.getInputStream();
                    String body;
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) {
                            sb.append(line);
                        }
                        body = sb.toString();
                    }
                    JsonElement parsed = JsonParser.parseString(body);
                    return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
                }
                catch (Exception e) {
                    try {
                        Thread.sleep(2000L * (attempt + 1));
                    }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }
                finally {
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
            }
        }
        return null;
    }

    private static JsonElement httpJson(String urlString, Map<String, String> headers) {
        synchronized (HTTP_LOCK) {
            for (int attempt = 0; attempt < 3; attempt++) {
                long wait = REQUEST_INTERVAL_MS - (System.currentTimeMillis() - lastRequestAt);
                if (wait > 0) {
                    try {
                        Thread.sleep(wait);
                    }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(urlString);
                    String proxyHost = ProxySettings.INSTANCE.getHost();
                    int proxyPort = ProxySettings.INSTANCE.getPort();
                    boolean useProxy = proxyHost != null && !proxyHost.isEmpty() && proxyPort > 0;
                    Proxy proxy = useProxy ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxyHost, proxyPort)) : null;
                    conn = (HttpURLConnection) (proxy == null ? url.openConnection() : url.openConnection(proxy));
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(20000);
                    conn.setRequestProperty("Accept", "application/json");
                    if (headers != null) {
                        for (Map.Entry<String, String> e : headers.entrySet()) {
                            conn.setRequestProperty(e.getKey(), e.getValue());
                        }
                    }
                    if (useProxy) {
                        String user = ProxySettings.INSTANCE.getUsername();
                        String pass = ProxySettings.INSTANCE.getPassword();
                        if (user != null && !user.isEmpty()) {
                            String token = Base64.getEncoder().encodeToString((user + ":" + (pass == null ? "" : pass)).getBytes(StandardCharsets.UTF_8));
                            conn.setRequestProperty("Proxy-Authorization", "Basic " + token);
                        }
                    }
                    lastRequestAt = System.currentTimeMillis();
                    int code = conn.getResponseCode();
                    if (code == 429 || code >= 500) {
                        Thread.sleep(4000L * (attempt + 1));
                        continue;
                    }
                    if (code != 200) {
                        return null;
                    }
                    String body;
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) {
                            sb.append(line).append('\n');
                        }
                        body = sb.toString();
                    }
                    return JsonParser.parseString(body);
                }
                catch (Exception e) {
                    try {
                        Thread.sleep(1500L * (attempt + 1));
                    }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }
                finally {
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // zh.wikipedia.org wikitext parsing
    // ---------------------------------------------------------------------

    private static Map<String, String> parseShowPage(String wikitext) {
        Map<String, String> mapping = new HashMap<>();
        String text = OpenCc.t2s(wikitext);
        String lastRole = "";
        boolean inCharacterSection = false;
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine;
            String trimmed = line.trim();

            // Character lists live in headings such as "登场角色", "主要角色" or
            // "登場人物". Restricting template parsing to those sections avoids
            // infobox / staff-list false positives.
            if (trimmed.startsWith("==")) {
                int level = 0;
                while (level < trimmed.length() && trimmed.charAt(level) == '=') {
                    level++;
                }
                String heading = trimmed.replaceAll("^=+|\\s*=+$", "").trim();
                if (heading.contains("角色") || heading.contains("人物") || heading.contains("配音") || heading.contains("声优")
                        || heading.contains("演员") || heading.contains("演员表")) {
                    inCharacterSection = true;
                }
                else if (level <= 2) {
                    inCharacterSection = false;
                }
                lastRole = "";
                continue;
            }
            if (!inCharacterSection) {
                continue;
            }

            Matcher voiceLine = VOICE_LINE.matcher(trimmed);
            if (voiceLine.matches() && !lastRole.isEmpty()) {
                for (String actor : extractActors(voiceLine.group(1))) {
                    mapping.putIfAbsent(normalizeActor(actor), lastRole);
                }
                lastRole = "";
                continue;
            }

            ArrayList<String> rolesOnLine = new ArrayList<>();
            for (String template : findTemplates(line)) {
                List<String> parts = splitTop(template, '|');
                if (parts.isEmpty()) {
                    continue;
                }
                String name = parts.get(0).trim().toLowerCase(Locale.ROOT);
                if (!(name.equals("nihongo") || name.equals("nihongo2") || name.equals("nihongo3") || name.equals("nihongo4"))
                        || parts.size() < 2) {
                    continue;
                }
                String role = cleanWiki(parts.get(1));
                if (role.isEmpty() || role.length() > 40 || INVALID_ROLES.contains(role)) {
                    continue;
                }
                rolesOnLine.add(role);
                for (int i = 2; i < parts.size(); i++) {
                    String part = parts.get(i);
                    if (VOICE_MARKER.matcher(part).find()) {
                        for (String actor : extractActors(part)) {
                            mapping.putIfAbsent(normalizeActor(actor), role);
                        }
                    }
                }
            }

            Matcher inline = INLINE_ROLE.matcher(line);
            if (inline.find()) {
                String role = cleanWiki(inline.group(1));
                if (!role.isEmpty() && role.length() <= 40 && !role.contains("。") && !INVALID_ROLES.contains(role)) {
                    for (String actor : extractActors(inline.group(2))) {
                        mapping.putIfAbsent(normalizeActor(actor), role);
                    }
                }
            }

            String castLine = cleanActorText(line);
            Matcher castRole = CAST_ROLE_LINE.matcher(castLine);
            if (castRole.find()) {
                String role = cleanWiki(castRole.group(2)).trim();
                String actorPart = castRole.group(1);
                if (!role.isEmpty() && role.length() <= 40 && !role.contains("。") && !role.matches(".*\\d.*")
                        && !INVALID_ROLES.contains(role) && !actorPart.contains("由") && !actorPart.contains("是")) {
                    for (String actor : extractActors(actorPart)) {
                        mapping.putIfAbsent(normalizeActor(actor), role);
                    }
                }
            }

            if (!rolesOnLine.isEmpty()) {
                lastRole = rolesOnLine.get(0);
            }
            else if (!voiceLine.matches()) {
                lastRole = "";
            }
        }
        return mapping;
    }

    private static String parseActorPage(String wikitext, List<String> titleCandidates) {
        String tableRole = parseActorPageTable(wikitext, titleCandidates);
        if (tableRole != null) {
            return tableRole;
        }
        String text = cleanActorText(wikitext);
        if (text.isEmpty()) {
            return null;
        }
        String lowerText = text.toLowerCase(Locale.ROOT);
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || !line.startsWith("*")) {
                continue;
            }
            String lowerLine = line.toLowerCase(Locale.ROOT);
            for (String title : titleCandidates) {
                String key = OpenCc.t2s(title).toLowerCase(Locale.ROOT);
                if (key.length() < 2) {
                    continue;
                }
                int pos = lowerLine.indexOf(key);
                if (pos < 0) {
                    continue;
                }
                String rest = line.substring(Math.min(line.length(), pos + key.length()));
                if (rest.length() > 40) {
                    rest = rest.substring(0, 40);
                }
                Matcher m = Pattern.compile("[（(]([^（）()]{1,40})[）)]").matcher(rest);
                if (!m.find()) {
                    continue;
                }
                String role = cleanWiki(m.group(1)).trim();
                if (role.length() < 2 || role.length() > 40 || INVALID_ROLES.contains(role)) {
                    continue;
                }
                if (role.contains("。") || role.matches(".*\\d.*") || role.contains("声") || role.contains("配音")
                        || role.contains("CV") || role.contains("年") || role.contains("月") || role.contains("主演")
                        || role.contains("导演") || role.contains("编剧")) {
                    continue;
                }
                int sep = role.indexOf('、');
                if (sep > 0) {
                    role = role.substring(0, sep);
                }
                if (!containsCjk(role)) {
                    continue;
                }
                return role;
            }
        }
        return null;
    }

    private static String parseActorPageTable(String wikitext, List<String> titleCandidates) {
        if (wikitext == null || wikitext.isEmpty() || titleCandidates == null || titleCandidates.isEmpty()) {
            return null;
        }
        String text = OpenCc.t2s(wikitext);
        text = text.replaceAll("(?s)<ref.*?</ref>", "").replaceAll("<ref[^>]*/>", "");
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (!line.startsWith("|") || line.startsWith("|-") || line.startsWith("|}")) {
                continue;
            }
            String body = line.substring(1);
            List<String> rawCells = splitTopString(body, "||");
            if (rawCells.size() < 2) {
                continue;
            }
            List<String> cells = new ArrayList<>();
            for (String cell : rawCells) {
                cells.add(cleanWiki(stripCellAttributes(cell)).trim());
            }
            for (int i = 0; i < cells.size(); i++) {
                if (!cellMatchesTitle(cells.get(i), titleCandidates)) {
                    continue;
                }
                for (int j = i + 1; j < Math.min(cells.size(), i + 4); j++) {
                    String role = cleanFilmographyRole(cells.get(j));
                    if (role != null) {
                        return role;
                    }
                }
            }
        }
        return null;
    }

    private static String stripCellAttributes(String raw) {
        if (raw == null) {
            return "";
        }
        String c = raw.trim();
        int p = c.indexOf('|');
        if (p > 0) {
            String prefix = c.substring(0, p).toLowerCase(Locale.ROOT);
            if (prefix.matches(".*\\b(rowspan|colspan|align|style|scope|class|bgcolor|width|height|id|data-[a-z0-9_-]+)\\b.*")) {
                c = c.substring(p + 1).trim();
            }
        }
        return c;
    }

    private static boolean cellMatchesTitle(String cell, List<String> titleCandidates) {
        String normalizedCell = normalizeTitle(cell);
        if (normalizedCell.length() < 2) {
            return false;
        }
        for (String candidate : titleCandidates) {
            String normalizedCandidate = normalizeTitle(candidate);
            if (normalizedCandidate.length() >= 2 && normalizedCell.contains(normalizedCandidate)) {
                return true;
            }
        }
        return false;
    }

    private static String cleanFilmographyRole(String cell) {
        String role = cleanWiki(cell).trim();
        role = role.replaceAll("^[（(【\\[]+", "").replaceAll("[）)】\\]]+$", "").trim();
        role = role.replaceFirst("^(饰演|飾演|扮演|饰|飾|角色|声演|聲演|配音|CV)\\s*[:：]?\\s*", "").trim();
        if (role.isEmpty() || role.length() > 40 || INVALID_ROLES.contains(role)) {
            return null;
        }
        if (role.contains("。") || role.matches(".*\\d.*") || role.contains("配音") || role.contains("CV")
                || role.contains("主演") || role.contains("导演") || role.contains("導演") || role.contains("编剧")
                || role.contains("編劇") || role.contains("制片") || role.contains("製片") || role.contains("监制")
                || role.contains("監製") || role.contains("演员") || role.contains("演員")) {
            return null;
        }
        int sep = role.indexOf('、');
        if (sep > 0) {
            role = role.substring(0, sep).trim();
        }
        return role.isEmpty() || !containsCjk(role) ? null : role;
    }

    private static List<String> splitTopString(String s, String sep) {
        List<String> parts = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        int depthSq = 0;
        int depthCur = 0;
        int i = 0;
        while (i < s.length()) {
            if (s.startsWith("[[", i)) {
                depthSq++;
                buf.append("[[");
                i += 2;
                continue;
            }
            if (s.startsWith("]]", i)) {
                depthSq = Math.max(0, depthSq - 1);
                buf.append("]]");
                i += 2;
                continue;
            }
            if (s.startsWith("{{", i)) {
                depthCur++;
                buf.append("{{");
                i += 2;
                continue;
            }
            if (s.startsWith("}}", i)) {
                depthCur = Math.max(0, depthCur - 1);
                buf.append("}}");
                i += 2;
                continue;
            }
            if (s.startsWith(sep, i) && depthSq == 0 && depthCur == 0) {
                parts.add(buf.toString());
                buf.setLength(0);
                i += sep.length();
                continue;
            }
            buf.append(s.charAt(i++));
        }
        parts.add(buf.toString());
        return parts;
    }

    private static String cleanActorText(String wikitext) {
        String s = OpenCc.t2s(wikitext);
        s = s.replaceAll("(?s)<ref.*?</ref>", "").replaceAll("<ref[^>]*/>", "");
        for (int i = 0; i < 3; i++) {
            String next = s.replaceAll("\\{\\{[^{}]*\\}\\}", "");
            if (next.equals(s)) {
                break;
            }
            s = next;
        }
        s = LINK_PATTERN.matcher(s).replaceAll("$1");
        s = s.replaceAll("\\[https?://[^\\s\\]]+\\s*([^\\]]*)\\]", "$1");
        s = s.replace("'''", "").replace("''", "");
        s = s.replaceAll("<[^>]+>", "");
        return s;
    }

    private static List<String> findTemplates(String text) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (true) {
            int start = text.indexOf("{{", i);
            if (start < 0) {
                return out;
            }
            int depth = 0;
            int j = start;
            boolean closed = false;
            while (j < text.length() - 1) {
                if (text.startsWith("{{", j)) {
                    depth++;
                    j += 2;
                }
                else if (text.startsWith("}}", j)) {
                    depth--;
                    j += 2;
                    if (depth == 0) {
                        out.add(text.substring(start + 2, j - 2));
                        closed = true;
                        break;
                    }
                }
                else {
                    j++;
                }
            }
            if (!closed) {
                return out;
            }
            i = j;
        }
    }

    private static List<String> splitTop(String s, char sep) {
        List<String> parts = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        int depthSq = 0;
        int depthCur = 0;
        int i = 0;
        while (i < s.length()) {
            if (s.startsWith("[[", i)) {
                depthSq++;
                buf.append("[[");
                i += 2;
                continue;
            }
            if (s.startsWith("]]", i)) {
                depthSq = Math.max(0, depthSq - 1);
                buf.append("]]");
                i += 2;
                continue;
            }
            if (s.startsWith("{{", i)) {
                depthCur++;
                buf.append("{{");
                i += 2;
                continue;
            }
            if (s.startsWith("}}", i)) {
                depthCur = Math.max(0, depthCur - 1);
                buf.append("}}");
                i += 2;
                continue;
            }
            if (s.charAt(i) == sep && depthSq == 0 && depthCur == 0) {
                parts.add(buf.toString());
                buf.setLength(0);
                i++;
                continue;
            }
            buf.append(s.charAt(i++));
        }
        parts.add(buf.toString());
        return parts;
    }

    private static String cleanWiki(String s) {
        if (s == null) {
            return "";
        }
        String v = s;
        v = v.replaceAll("(?s)<ref.*?</ref>", "").replaceAll("<ref[^>]*/>", "");
        v = v.replaceAll("\\{\\{R\\|[^}]*\\}\\}", "");
        for (int i = 0; i < 3; i++) {
            String next = v.replaceAll("\\{\\{[^{}]*\\}\\}", "");
            if (next.equals(v)) {
                break;
            }
            v = next;
        }
        v = LINK_PATTERN.matcher(v).replaceAll("$1");
        v = v.replaceAll("\\[https?://[^\\s\\]]+\\s*([^\\]]*)\\]", "$1");
        v = v.replace("'''", "").replace("''", "");
        v = v.replaceAll("<[^>]+>", "");
        v = v.replaceAll("^[\\s;*:：、，,]+", "");
        v = v.replaceAll("[\\s;*:：、，,]+$", "");
        return v.trim();
    }

    private static List<String> extractActors(String segment) {
        List<String> out = new ArrayList<>();
        if (segment == null) {
            return out;
        }
        Matcher links = LINK_PATTERN.matcher(segment);
        while (links.find()) {
            String actor = OpenCc.t2s(links.group(1).replace('_', ' ').trim());
            int colon = actor.indexOf(':');
            if (colon >= 0) {
                actor = actor.substring(colon + 1);
            }
            addActor(out, actor);
        }
        String plain = cleanWiki(segment);
        plain = VOICE_MARKER.matcher(plain).replaceFirst("");
        plain = CITATION.matcher(plain).replaceAll("");
        plain = plain.replaceAll("[（(][^）)]*[）)]", "");
        for (String part : plain.split("[、,，;；/／&]")) {
            part = part.replaceAll("\\s+", "");
            addActor(out, part);
        }
        return out;
    }

    private static void addActor(List<String> out, String actor) {
        if (actor == null) {
            return;
        }
        String a = actor.trim().replaceAll("^[\\[\\]【】]+|[\\[\\]【】]+$", "");
        if (a.length() < 2 || a.length() > 12 || !a.matches(".*[\\u4e00-\\u9fff].*")) {
            return;
        }
        if (!out.contains(a)) {
            out.add(a);
        }
    }

    // ---------------------------------------------------------------------
    // Generic role fallback
    // ---------------------------------------------------------------------

    static String genericRole(String englishRole) {
        if (englishRole == null) {
            return null;
        }
        String base = VOICE_SUFFIX.matcher(englishRole).replaceAll("").trim();
        if (base.isEmpty()) {
            return englishRole.toLowerCase(Locale.ROOT).contains("voice") ? "配音" : null;
        }
        String exact = GENERIC.get(base.toLowerCase(Locale.ROOT));
        if (exact != null) {
            return exact;
        }
        String lower = base.toLowerCase(Locale.ROOT);
        if (lower.startsWith("female ")) {
            String rest = base.substring(7).trim();
            String t = GENERIC.get(rest.toLowerCase(Locale.ROOT));
            if (t != null) {
                return "女" + t;
            }
        }
        if (lower.startsWith("male ")) {
            String rest = base.substring(5).trim();
            String t = GENERIC.get(rest.toLowerCase(Locale.ROOT));
            if (t != null) {
                return "男" + t;
            }
        }
        if (lower.startsWith("young ")) {
            String rest = base.substring(6).trim();
            String t = GENERIC.get(rest.toLowerCase(Locale.ROOT));
            if (t != null) {
                return "年轻的" + t;
            }
        }
        if (lower.endsWith("'s mother")) {
            return "母亲";
        }
        if (lower.endsWith("'s father")) {
            return "父亲";
        }
        if (lower.endsWith("'s friend")) {
            return "朋友";
        }
        if (lower.endsWith("'s girlfriend")) {
            return "女朋友";
        }
        if (lower.endsWith("'s boyfriend")) {
            return "男朋友";
        }
        return null;
    }
}
