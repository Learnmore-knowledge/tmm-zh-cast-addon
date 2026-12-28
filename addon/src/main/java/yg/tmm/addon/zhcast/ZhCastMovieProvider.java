package yg.tmm.addon.zhcast;

import org.tinymediamanager.core.entities.Person;
import org.tinymediamanager.core.movie.MovieSearchAndScrapeOptions;
import org.tinymediamanager.scraper.MediaMetadata;
import org.tinymediamanager.scraper.MediaProviderInfo;
import org.tinymediamanager.scraper.MediaProviders;
import org.tinymediamanager.scraper.MediaSearchResult;
import org.tinymediamanager.scraper.entities.MediaLanguages;
import org.tinymediamanager.scraper.exceptions.ScrapeException;
import org.tinymediamanager.scraper.interfaces.IMovieMetadataProvider;
import org.tinymediamanager.scraper.interfaces.IMovieTmdbMetadataProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;

/**
 * TMDb movie metadata plus Chinese character names.
 */
public final class ZhCastMovieProvider implements IMovieMetadataProvider, IMovieTmdbMetadataProvider {
    public static final String ID = "tmdb_zh";
    private final MediaProviderInfo providerInfo;

    public ZhCastMovieProvider() {
        MediaProviderInfo info = new MediaProviderInfo(ID, "movie", "TMDb 中文角色名",
                "<html><h3>TMDb 中文角色名</h3><br />使用内置 TMDb 刮削，并把演员表的角色名转换为中文。<br />"
                        + "优先读取内置与 addons/zh-cast-overrides.tsv 中的映射，再查中文维基百科。</html>",
                ZhCastMovieProvider.class.getResource("/org/tinymediamanager/scraper/tmm_logo.svg"), 40);
        info.getConfig().addBoolean("onlineLookup", true);
        info.getConfig().addBoolean("onlineActorLookup", true);
        info.getConfig().addBoolean("doubanLookup", true);
        info.getConfig().addBoolean("machineTranslate", true);
        info.getConfig().load();
        this.providerInfo = info;
    }

    @Override
    public MediaProviderInfo getProviderInfo() {
        return providerInfo;
    }

    @Override
    public boolean isActive() {
        IMovieMetadataProvider tmdb = MediaProviders.getProviderById("tmdb", IMovieMetadataProvider.class);
        return tmdb != null && tmdb.isActive();
    }

    @Override
    public SortedSet<MediaSearchResult> search(MovieSearchAndScrapeOptions options) throws ScrapeException {
        return delegate().search(options);
    }

    @Override
    public MediaMetadata getMetadata(MovieSearchAndScrapeOptions options) throws ScrapeException {
        MovieSearchAndScrapeOptions zhOptions = new MovieSearchAndScrapeOptions(options);
        zhOptions.setLanguage(MediaLanguages.zh);
        MediaMetadata tmdbMetadata = delegate().getMetadata(zhOptions);
        MediaMetadata metadata = new MediaMetadata(ID);
        metadata.mergeFrom(tmdbMetadata);
        List<String> extraTitles = new ArrayList<>();
        try {
            if (options.getSearchQuery() != null) {
                extraTitles.add(options.getSearchQuery());
            }
            if (options.getMetadata() != null) {
                extraTitles.add(options.getMetadata().getTitle());
                extraTitles.add(options.getMetadata().getOriginalTitle());
            }
        }
        catch (Exception ignored) {
        }
        translate(metadata, extraTitles);
        ZhRoleResolver.simplifyMetadata(metadata);
        return metadata;
    }

    private IMovieMetadataProvider delegate() throws ScrapeException {
        IMovieMetadataProvider provider = MediaProviders.getProviderById("tmdb", IMovieMetadataProvider.class);
        if (provider == null) {
            throw new ScrapeException("Built-in TMDb movie scraper is not available");
        }
        return provider;
    }

    private void translate(MediaMetadata metadata, List<String> extraTitles) {
        if (metadata == null) {
            return;
        }
        boolean online = true;
        boolean actorPages = true;
        boolean douban = true;
        boolean machine = true;
        try {
            online = providerInfo.getConfig().getValueAsBool("onlineLookup");
            actorPages = providerInfo.getConfig().getValueAsBool("onlineActorLookup");
            douban = providerInfo.getConfig().getValueAsBool("doubanLookup");
            machine = providerInfo.getConfig().getValueAsBool("machineTranslate");
        }
        catch (Exception ignored) {
        }
        List<Person> cast = new ArrayList<>(metadata.getCastMembers());
        List<String> actorNames = new ArrayList<>();
        boolean needRoleResolution = false;
        for (Person person : cast) {
            if (person == null || person.getName() == null || person.getName().trim().isEmpty()) {
                continue;
            }
            if (person.getType() == Person.Type.ACTOR || person.getType() == Person.Type.GUEST) {
                actorNames.add(person.getName().trim());
                if (person.getRole() != null && !ZhRoleResolver.isChinese(person.getRole())) {
                    needRoleResolution = true;
                }
            }
        }
        Map<String, String> roles = needRoleResolution
                ? ZhRoleResolver.resolveRoles(metadata.getTitle(), metadata.getOriginalTitle(), actorNames, extraTitles, online, actorPages, douban, metadata.getYear())
                : java.util.Collections.emptyMap();
        List<String> unresolved = new ArrayList<>();
        for (Person person : cast) {
            if (person == null || person.getName() == null || person.getRole() == null) {
                continue;
            }
            String chinese = roles.get(ZhRoleResolver.normalizeActor(person.getName()));
            if (chinese == null || chinese.isEmpty()) {
                chinese = ZhRoleResolver.genericRole(person.getRole());
            }
            if (chinese != null && !chinese.isEmpty()) {
                person.setRole(chinese);
            }
            else if (!ZhRoleResolver.isChinese(person.getRole())) {
                unresolved.add(person.getRole());
            }
        }
        if (machine && !unresolved.isEmpty()) {
            Map<String, String> translated = ZhRoleResolver.machineTranslateRoles(unresolved);
            for (Person person : cast) {
                if (person == null || person.getRole() == null || ZhRoleResolver.isChinese(person.getRole())) {
                    continue;
                }
                String value = translated.get(person.getRole());
                if (value != null && !value.isEmpty()) {
                    person.setRole(value);
                }
            }
        }
        ZhRoleResolver.translateMetadataTexts(metadata, machine, false);
        ZhRoleResolver.translatePersonNames(metadata, machine);
    }
}
