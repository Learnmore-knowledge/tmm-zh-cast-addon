import argparse, json, os, re, shutil, sys, time
from datetime import datetime

# 请通过 --tv-root / --movie-root 传入自己的媒体库根目录。
TV_ROOTS = []
MOVIE_ROOTS = []
SEASON_RE = re.compile(r'^(season\s*\d+|specials?|s\d{1,2}|第.{1,4}季|sp|ova|oad)$', re.I)
EPISODE_RE = re.compile(r'(s\d{1,2}e\d{1,3}|ep?\d{1,3}|第\d+集|\d{1,2}x\d{1,3})', re.I)
VIDEO_EXT = {'.mkv','.mp4','.avi','.mov','.wmv','.ts','.m2ts','.rmvb','.flv','.webm','.strm','.iso','.m4v','.mpg','.mpeg','.vob','.ogm'}
SKIP_DIRS = {'.actors','extrafanart','extrathumbs','certificate','$recycle.bin','system volume information','@eadir'}

def norm(p):
    return os.path.normcase(os.path.normpath(p))

def is_under(path, root):
    p = norm(path); r = norm(root)
    return p == r or p.startswith(r + os.sep)

def is_show_root(path):
    try:
        with os.scandir(path) as it:
            for e in it:
                n = e.name
                if e.is_dir(follow_symlinks=False):
                    if n.lower() == '.actors' or SEASON_RE.match(n):
                        return True
                elif e.is_file(follow_symlinks=False):
                    if n.lower() == 'tvshow.nfo':
                        return True
                    ext = os.path.splitext(n)[1].lower()
                    if ext in VIDEO_EXT and EPISODE_RE.search(n):
                        return True
    except OSError:
        return False
    return False

def find_show_roots(root):
    roots = []
    stack = [root]
    while stack:
        d = stack.pop()
        try:
            with os.scandir(d) as it:
                entries = list(it)
        except OSError:
            continue
        if is_show_root(d):
            roots.append(d)
            continue
        for e in entries:
            if not e.is_dir(follow_symlinks=False):
                continue
            n = e.name
            if n.startswith('.') or n.lower() in SKIP_DIRS or SEASON_RE.match(n):
                continue
            stack.append(e.path)
    return roots

def build_tv_sources(roots, log):
    parents = []
    seen = set()
    total_roots = 0
    for root in roots:
        t0 = time.time()
        shows = find_show_roots(root)
        total_roots += len(shows)
        log(f'TV root: {root} -> {len(shows)} show roots, {time.time()-t0:.1f}s')
        for s in shows:
            parent = os.path.dirname(s.rstrip('\\/'))
            key = norm(parent)
            if key not in seen:
                seen.add(key); parents.append(parent)
    log(f'TV show roots total: {total_roots}, unique data-source parents: {len(parents)}')
    return parents

def backup(path):
    stamp = datetime.now().strftime('%Y%m%d-%H%M%S')
    dst = path + '.bak-' + stamp
    shutil.copy2(path, dst)
    return dst

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--config-dir', default=os.path.join(os.environ.get('APPDATA',''),'tinyMediaManager','data'))
    ap.add_argument('--apply', action='store_true')
    ap.add_argument('--tv-root', action='append', dest='tv_roots')
    ap.add_argument('--movie-root', action='append', dest='movie_roots')
    ap.add_argument('--no-tv', action='store_true')
    ap.add_argument('--no-movie', action='store_true')
    ap.add_argument('--force', action='store_true', help='skip process check after confirming tMM Java process is closed')
    args = ap.parse_args()
    tv_roots = args.tv_roots if args.tv_roots else TV_ROOTS
    movie_roots = args.movie_roots if args.movie_roots else MOVIE_ROOTS
    def log(s): print(s, flush=True)
    if not args.no_tv and not tv_roots:
        log('缺少 --tv-root；请传入电视剧库根目录，或使用 --no-tv 跳过电视剧索引。')
        return 2
    if not args.no_movie and not movie_roots:
        log('缺少 --movie-root；请传入电影库根目录，或使用 --no-movie 跳过电影索引。')
        return 2
    tv_cfg = os.path.join(args.config_dir, 'tvShows.json')
    movie_cfg = os.path.join(args.config_dir, 'movies.json')
    if not os.path.isfile(tv_cfg) or not os.path.isfile(movie_cfg):
        log('tMM config files not found: ' + args.config_dir); return 2
    with open(tv_cfg, encoding='utf-8') as f: tv = json.load(f)
    with open(movie_cfg, encoding='utf-8') as f: movies = json.load(f)
    new_tv = []
    if not args.no_tv:
        generated = build_tv_sources(tv_roots, log)
        new_tv = [s for s in tv.get('tvShowDataSource', []) if not any(is_under(s, r) for r in tv_roots)]
        new_tv.extend(generated)
    else:
        new_tv = list(tv.get('tvShowDataSource', []))
    new_movies = []
    if not args.no_movie:
        new_movies = [s for s in movies.get('movieDataSource', []) if not any(is_under(s, r) for r in movie_roots)]
        new_movies.extend(movie_roots)
    else:
        new_movies = list(movies.get('movieDataSource', []))
    # stable unique
    def uniq(xs):
        out=[]; seen=set()
        for x in xs:
            k=norm(x)
            if k not in seen:
                seen.add(k); out.append(x)
        return out
    new_tv=uniq(new_tv); new_movies=uniq(new_movies)
    log('--- new tvShowDataSource ('+str(len(new_tv))+')')
    for s in new_tv: log(s)
    log('--- new movieDataSource ('+str(len(new_movies))+')')
    for s in new_movies: log(s)
    if not args.apply:
        log('DRY RUN: config not changed. Add --apply and stop tinyMediaManager first.')
        return 0
    # refuse while tMM is running unless explicitly forced
    import subprocess
    if not args.force:
        try:
            out = subprocess.check_output(['tasklist'], stderr=subprocess.DEVNULL).decode('mbcs', errors='ignore').lower()
            if 'tinymediamanager' in out:
                log('tinyMediaManager is running; stop it before applying.'); return 3
        except Exception as e:
            log('process check failed: '+str(e)); return 3
    tv['tvShowDataSource']=new_tv
    movies['movieDataSource']=new_movies
    tv_bak=backup(tv_cfg); mv_bak=backup(movie_cfg)
    with open(tv_cfg,'w',encoding='utf-8') as f: json.dump(tv,f,ensure_ascii=False,indent=2)
    with open(movie_cfg,'w',encoding='utf-8') as f: json.dump(movies,f,ensure_ascii=False,indent=2)
    log('APPLIED. backups: '+tv_bak+' ; '+mv_bak)
    return 0

if __name__=='__main__':
    sys.exit(main())
