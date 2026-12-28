package yg.tmm.addon.zhcast;

import org.tinymediamanager.core.entities.Person;
import org.tinymediamanager.core.tvshow.TvShowEpisodeSearchAndScrapeOptions;
import org.tinymediamanager.core.tvshow.TvShowSearchAndScrapeOptions;
import org.tinymediamanager.scraper.MediaMetadata;
import org.tinymediamanager.scraper.MediaProviderInfo;
import org.tinymediamanager.scraper.MediaProviders;
import org.tinymediamanager.scraper.MediaSearchResult;
import org.tinymediamanager.scraper.entities.MediaEpisodeGroup;
import org.tinymediamanager.scraper.entities.MediaLanguages;
import org.tinymediamanager.scraper.exceptions.ScrapeException;
import org.tinymediamanager.scraper.interfaces.ITvShowMetadataProvider;
import org.tinymediamanager.scraper.interfaces.ITvShowTmdbMetadataProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;

/**
 * TMDb TV metadata plus Chinese character names.
 *
 * The data itself is still fetched by the built-in TMDb provider. This addon
 * only rewrites the cast role names after that provider returns.
 */
public final class ZhCastTvShowProvider implements ITvShowMetadataProvider, ITvShowTmdbMetadataProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(ZhCastTvShowProvider.class);
    public static final String ID = "tmdb_zh";
    private final MediaProviderInfo providerInfo;
    private final ITvShowMetadataProvider delegate;
    private final Map<String, ShowInfo> showCache = new HashMap<>();

    public ZhCastTvShowProvider() {
        MediaProviderInfo info = new MediaProviderInfo(ID, "tvshow", "TMDb 中文角色名",
                "<html><h3>TMDb 中文角色名</h3><br />使用内置 TMDb 刮削，并把演员表 / 声优表的角色名转换为中文。<br />"
                        + "优先读取内置与 addons/zh-cast-overrides.tsv 中的映射，再查中文维基百科。</html>",
                ZhCastTvShowProvider.class.getResource("/org/tinymediamanager/scraper/tmm_logo.svg"), 40);
        info.getConfig().addBoolean("onlineLookup", true);
        info.getConfig().addBoolean("onlineActorLookup", true);
        info.getConfig().addBoolean("doubanLookup", true);
        info.getConfig().addBoolean("machineTranslate", true);
        info.getConfig().addBoolean("translateEpisodeList", true);
        info.getConfig().load();
        this.providerInfo = info;
        this.delegate = MediaProviders.getProviderById("tmdb", ITvShowMetadataProvider.class);
        LOGGER.info("ZhCastTvShowProvider initialized (delegate available: {})", this.delegate != null);
    }

    @Override
    public MediaProviderInfo getProviderInfo() {
        return providerInfo;
    }

    @Override
    public boolean isActive() {
        return delegate != null && delegate.isActive();
    }

    @Override
    public SortedSet<MediaSearchResult> search(TvShowSearchAndScrapeOptions options) throws ScrapeException {
        return delegate(options).search(options);
    }

    @Override
    public List<MediaMetadata> getEpisodeList(TvShowSearchAndScrapeOptions options) throws ScrapeException {
        List<MediaMetadata> episodes = delegate(options).getEpisodeList(options);
        boolean machine = true;
        boolean translateEpisodes = true;
        try {
            machine = providerInfo.getConfig().getValueAsBool("machineTranslate");
            translateEpisodes = providerInfo.getConfig().getValueAsBool("translateEpisodeList");
        }
        catch (Exception ignored) {
        }
        if (episodes != null) {
            for (MediaMetadata episode : episodes) {
                if (translateEpisodes) {
                    ZhRoleResolver.translateMetadataTexts(episode, machine, false);
                }
                ZhRoleResolver.simplifyMetadata(episode);
            }
        }
        return episodes;
    }

    @Override
    public MediaMetadata getMetadata(TvShowSearchAndScrapeOptions options) throws ScrapeException {
        TvShowSearchAndScrapeOptions zhOptions = new TvShowSearchAndScrapeOptions(options);
        zhOptions.setLanguage(MediaLanguages.zh);
        MediaMetadata tmdbMetadata = delegate(zhOptions).getMetadata(zhOptions);
        MediaMetadata metadata = new MediaMetadata(ID);
        metadata.mergeFrom(tmdbMetadata);
        List<String> extra = extraTitles(metadata);
        if (options.getSearchQuery() != null && !options.getSearchQuery().trim().isEmpty()) {
            extra.add(options.getSearchQuery().trim());
        }
        try {
            if (options.getMetadata() != null && options.getMetadata().getTitle() != null
                    && !options.getMetadata().getTitle().trim().isEmpty()) {
                extra.add(options.getMetadata().getTitle().trim());
            }
        }
        catch (Exception ignored) {
        }
        cacheShow(metadata, extra);
        String firstCast = "";
        if (!metadata.getCastMembers().isEmpty()) {
            Person first = metadata.getCastMembers().get(0);
            firstCast = first.getName() + " / " + first.getRole();
        }
        LOGGER.info("ZhCastTvShowProvider metadata for '{}' lang={} cast={} first={}",
                metadata.getTitle(), zhOptions.getLanguage(), metadata.getCastMembers().size(), firstCast);
        translate(metadata, metadata.getTitle(), metadata.getOriginalTitle(), extra);
        ZhRoleResolver.simplifyMetadata(metadata);
        return metadata;
    }

    @Override
    public MediaMetadata getMetadata(TvShowEpisodeSearchAndScrapeOptions options) throws ScrapeException {
        TvShowEpisodeSearchAndScrapeOptions zhOptions = new TvShowEpisodeSearchAndScrapeOptions(options);
        zhOptions.setLanguage(MediaLanguages.zh);
        ITvShowMetadataProvider tmdb = delegate(zhOptions);
        MediaMetadata tmdbEpisode = tmdb.getMetadata(zhOptions);
        MediaMetadata episode = new MediaMetadata(ID);
        episode.mergeFrom(tmdbEpisode);

        ShowInfo show = showInfo(zhOptions, tmdb);
        translate(episode, show == null ? "" : show.title, show == null ? "" : show.originalTitle,
                show == null ? Collections.emptyList() : show.extraTitles);
        ZhRoleResolver.simplifyMetadata(episode);
        return episode;
    }

    private ITvShowMetadataProvider delegate(TvShowSearchAndScrapeOptions options) throws ScrapeException {
        ITvShowMetadataProvider provider = MediaProviders.getProviderById("tmdb", ITvShowMetadataProvider.class);
        if (provider == null) {
            throw new ScrapeException("Built-in TMDb TV scraper is not available");
        }
        return provider;
    }

    private ITvShowMetadataProvider delegate(TvShowEpisodeSearchAndScrapeOptions options) throws ScrapeException {
        ITvShowMetadataProvider provider = MediaProviders.getProviderById("tmdb", ITvShowMetadataProvider.class);
        if (provider == null) {
            throw new ScrapeException("Built-in TMDb TV scraper is not available");
        }
        return provider;
    }

    private ShowInfo showInfo(TvShowEpisodeSearchAndScrapeOptions options, ITvShowMetadataProvider tmdb) {
        Object tmdbId = options.getTvShowIds() == null ? null : options.getTvShowIds().get("tmdb");
        String key = tmdbId == null ? String.valueOf(options.getTvShowIds()) : String.valueOf(tmdbId);
        synchronized (showCache) {
            ShowInfo cached = showCache.get(key);
            if (cached != null) {
                return cached;
            }
            try {
                TvShowSearchAndScrapeOptions showOptions = options.createTvShowSearchAndScrapeOptions();
                showOptions.setLanguage(MediaLanguages.zh);
                MediaMetadata show = tmdb.getMetadata(showOptions);
                ShowInfo info = new ShowInfo(show.getTitle(), show.getOriginalTitle(), extraTitles(show));
                showCache.put(key, info);
                return info;
            }
            catch (Exception ignored) {
                return null;
            }
        }
    }

    private void cacheShow(MediaMetadata metadata, List<String> extraTitles) {
        if (metadata == null) {
            return;
        }
        Object id = metadata.getId("tmdb");
        if (id == null || String.valueOf(id).trim().isEmpty() || "0".equals(String.valueOf(id))) {
            return;
        }
        synchronized (showCache) {
            showCache.put(String.valueOf(id), new ShowInfo(metadata.getTitle(), metadata.getOriginalTitle(),
                    new ArrayList<>(extraTitles)));
        }
    }

    private static List<String> extraTitles(MediaMetadata metadata) {
        List<String> extra = new ArrayList<>();
        try {
            if (metadata.getSeasonNames() != null) {
                for (Map.Entry<MediaEpisodeGroup, Map<Integer, String>> e : metadata.getSeasonNames().entrySet()) {
                    if (e.getValue() != null) {
                        for (String name : e.getValue().values()) {
                            if (name != null && !name.trim().isEmpty()) {
                                extra.add(name.trim());
                            }
                        }
                    }
                }
            }
        }
        catch (Exception ignored) {
        }
        return extra;
    }

    private void translate(MediaMetadata metadata, String title, String originalTitle, Collection<String> extraTitles) {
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
                ? ZhRoleResolver.resolveRoles(title, originalTitle, actorNames, extraTitles, online, actorPages, douban, metadata.getYear())
                : java.util.Collections.emptyMap();
        List<String> unresolved = new ArrayList<>();
        for (Person person : cast) {
            if (person == null || person.getName() == null || person.getRole() == null) {
                continue;
            }
            String actorKey = ZhRoleResolver.normalizeActor(person.getName());
            String chinese = roles.get(actorKey);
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
        ZhRoleResolver.translateMetadataTexts(metadata, machine, true);
        ZhRoleResolver.translatePersonNames(metadata, machine);
    }

    private static final class ShowInfo {
        final String title;
        final String originalTitle;
        final List<String> extraTitles;

        ShowInfo(String title, String originalTitle, List<String> extraTitles) {
            this.title = title;
            this.originalTitle = originalTitle;
            this.extraTitles = extraTitles;
        }
    }
}
