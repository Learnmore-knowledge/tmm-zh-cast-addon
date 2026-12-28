import json
import os
import shutil
import sys
import time
from pathlib import Path

MOVIE_ART = ["POSTER", "FANART", "BANNER", "CLEARLOGO", "CLEARART", "THUMB", "DISCART", "KEYART", "SQUAREART", "EXTRAFANART", "CHARACTERART"]
TV_ART = ["POSTER", "FANART", "BANNER", "CLEARLOGO", "CLEARART", "THUMB", "SEASON_POSTER", "SEASON_FANART", "SEASON_BANNER", "SEASON_THUMB", "KEYART", "SQUAREART", "EXTRAFANART", "CHARACTERART"]
MOVIE_META = ["TITLE", "ORIGINAL_TITLE", "ENGLISH_TITLE", "TAGLINE", "PLOT", "YEAR", "RELEASE_DATE", "RATING", "TOP250", "RUNTIME", "CERTIFICATION", "GENRES", "SPOKEN_LANGUAGES", "COUNTRY", "PRODUCTION_COMPANY", "TAGS", "COLLECTION", "TRAILER", "ACTORS", "CREW"]
TV_META = ["ID", "TITLE", "ORIGINAL_TITLE", "ENGLISH_TITLE", "PLOT", "TAGLINE", "YEAR", "AIRED", "STATUS", "RATING", "TOP250", "RUNTIME", "CERTIFICATION", "GENRES", "COUNTRY", "STUDIO", "TAGS", "TRAILER", "SEASON_NAMES", "SEASON_OVERVIEW", "ACTORS", "CREW", "THEME"]
EPISODE_META = ["TITLE", "ORIGINAL_TITLE", "ENGLISH_TITLE", "PLOT", "SEASON_EPISODE", "AIRED", "RATING", "TAGS", "RUNTIME", "ACTORS", "CREW"]
EPISODE_ART = ["THUMB"]

def apply_doc(doc, config_key, meta_fields, art_fields, metadata_overwrite, image_overwrite):
    doc["doNotOverwriteExistingData"] = not (metadata_overwrite or image_overwrite)
    doc["forceOverwrite"] = False
    doc["writeActorImages"] = bool(image_overwrite)
    doc["scrapeBestImage"] = bool(image_overwrite)
    if "scrapeBestImageMovieSet" in doc:
        doc["scrapeBestImageMovieSet"] = bool(image_overwrite)
    if metadata_overwrite and image_overwrite:
        config = meta_fields + art_fields
    elif metadata_overwrite and not image_overwrite:
        config = list(meta_fields)
    elif image_overwrite and not metadata_overwrite:
        config = list(art_fields)
    else:
        config = list(meta_fields) + list(art_fields)
    doc[config_key] = config
    if config_key == 'tvShowScraperMetadataConfig':
        if metadata_overwrite and image_overwrite:
            episode_config = EPISODE_META + EPISODE_ART
        elif metadata_overwrite and not image_overwrite:
            episode_config = list(EPISODE_META)
        elif image_overwrite and not metadata_overwrite:
            episode_config = list(EPISODE_ART)
        else:
            episode_config = EPISODE_META + EPISODE_ART
        doc['episodeScraperMetadataConfig'] = episode_config
        if not image_overwrite:
            doc['extractArtworkFromVsmeta'] = False

def main():
    args = [a for a in sys.argv[1:] if a != '--data-dir']
    data_dir = None
    if '--data-dir' in sys.argv:
        idx = sys.argv.index('--data-dir')
        data_dir = Path(sys.argv[idx + 1])
        args = [a for i, a in enumerate(sys.argv[1:], 1) if i not in (idx, idx + 1)]
    if len(args) < 2:
        print('usage: apply_overwrite_policy.py <metadata_overwrite 0|1> <image_overwrite 0|1> [--data-dir PATH]')
        return 2
    metadata_overwrite = args[0] == '1'
    image_overwrite = args[1] == '1'
    base = data_dir or Path(os.environ['APPDATA']) / 'tinyMediaManager' / 'data'
    mv_path = base / 'movies.json'
    tv_path = base / 'tvShows.json'
    if not mv_path.exists() or not tv_path.exists():
        print(f'config missing under {base}', file=sys.stderr)
        return 3
    backup = base / ('overwrite-policy-backup-' + time.strftime('%Y%m%d-%H%M%S'))
    backup.mkdir(parents=True, exist_ok=True)
    shutil.copy2(mv_path, backup / mv_path.name)
    shutil.copy2(tv_path, backup / tv_path.name)
    mv = json.loads(mv_path.read_text(encoding='utf-8'))
    tv = json.loads(tv_path.read_text(encoding='utf-8'))
    apply_doc(mv, 'scraperMetadataConfig', MOVIE_META, MOVIE_ART, metadata_overwrite, image_overwrite)
    apply_doc(tv, 'tvShowScraperMetadataConfig', TV_META, TV_ART, metadata_overwrite, image_overwrite)
    mv_path.write_text(json.dumps(mv, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    tv_path.write_text(json.dumps(tv, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'backup={backup}')
    print(f'metadataOverwrite={metadata_overwrite}; imageOverwrite={image_overwrite}')

if __name__ == '__main__':
    raise SystemExit(main())
