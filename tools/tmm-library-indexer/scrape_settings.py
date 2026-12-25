import argparse, json, os, shutil, sys
from datetime import datetime

TV_FIELDS = ["ID","TITLE","ORIGINAL_TITLE","ENGLISH_TITLE","PLOT","TAGLINE","YEAR","AIRED","STATUS","RATING","TOP250","RUNTIME","CERTIFICATION","GENRES","COUNTRY","STUDIO","TAGS","SEASON_NAMES","SEASON_OVERVIEW","ACTORS","CREW"]
MOVIE_FIELDS = ["ID","TITLE","ORIGINAL_TITLE","ENGLISH_TITLE","TAGLINE","PLOT","YEAR","RELEASE_DATE","RATING","TOP250","RUNTIME","CERTIFICATION","GENRES","SPOKEN_LANGUAGES","COUNTRY","PRODUCTION_COMPANY","TAGS","COLLECTION","ACTORS","CREW"]

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument('--config-dir', default=os.path.join(os.environ.get('APPDATA',''),'tinyMediaManager','data'))
    ap.add_argument('--mode', choices=['prepare','restore'], default='prepare')
    ap.add_argument('--backup', help='backup json created by prepare')
    args=ap.parse_args()
    tvp=os.path.join(args.config_dir,'tvShows.json'); mvp=os.path.join(args.config_dir,'movies.json')
    if args.mode=='prepare':
        tv=json.load(open(tvp,encoding='utf-8')); mv=json.load(open(mvp,encoding='utf-8'))
        stamp=datetime.now().strftime('%Y%m%d-%H%M%S')
        bk=os.path.join(args.config_dir,'zh-cast-scrape-settings-'+stamp+'.json')
        json.dump({'tvShows':tv,'movies':mv}, open(bk,'w',encoding='utf-8'), ensure_ascii=False, indent=2)
        tv['tvShowScraperMetadataConfig']=TV_FIELDS
        tv['episodeScraperMetadataConfig']=[]
        tv['doNotOverwriteExistingData']=False
        tv['writeActorImages']=False
        tv['nfoWriteAllActors']=False
        mv['scraperMetadataConfig']=MOVIE_FIELDS
        mv['doNotOverwriteExistingData']=False
        mv['writeActorImages']=False
        json.dump(tv, open(tvp,'w',encoding='utf-8'), ensure_ascii=False, indent=2)
        json.dump(mv, open(mvp,'w',encoding='utf-8'), ensure_ascii=False, indent=2)
        print('prepared; backup:', bk)
    else:
        if not args.backup:
            print('--backup required'); return 2
        d=json.load(open(args.backup,encoding='utf-8'))
        # Keep episode guest actors out of tvshow.nfo; only the scraped show cast is written.
        d['tvShows']['nfoWriteAllActors'] = False
        json.dump(d['tvShows'], open(tvp,'w',encoding='utf-8'), ensure_ascii=False, indent=2)
        json.dump(d['movies'], open(mvp,'w',encoding='utf-8'), ensure_ascii=False, indent=2)
        print('restored from', args.backup)
    return 0
if __name__=='__main__': sys.exit(main())
