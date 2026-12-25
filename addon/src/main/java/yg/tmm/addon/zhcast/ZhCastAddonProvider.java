package yg.tmm.addon.zhcast;

import org.tinymediamanager.scraper.interfaces.IMediaProvider;
import org.tinymediamanager.scraper.spi.IAddonProvider;

import java.util.ArrayList;
import java.util.List;

/**
 * tinyMediaManager SPI entry point.
 *
 * Registering both providers under the same "tmdb_zh" id makes the addon usable
 * for movies and TV shows while leaving the built-in "tmdb" provider untouched.
 */
public final class ZhCastAddonProvider implements IAddonProvider {
    @Override
    public List<Class<? extends IMediaProvider>> getAddonClasses() {
        List<Class<? extends IMediaProvider>> classes = new ArrayList<>();
        classes.add(ZhCastMovieProvider.class);
        classes.add(ZhCastTvShowProvider.class);
        return classes;
    }
}
