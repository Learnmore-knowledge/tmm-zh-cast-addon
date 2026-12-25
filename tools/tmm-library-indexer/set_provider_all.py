import argparse, os, re, shutil, sys
from datetime import datetime

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument('--config-dir', default=os.path.join(os.environ.get('APPDATA',''),'tinyMediaManager','data'))
    ap.add_argument('--apply', action='store_true')
    ap.add_argument('--provider', default='tmdb_zh')
    args=ap.parse_args()
    for name in ['scraper_universal_movie.conf','scraper_universal_tvshow.conf']:
        p=os.path.join(args.config_dir,name)
        if not os.path.isfile(p):
            print('missing',p); continue
        lines=open(p,encoding='utf-8').read().splitlines()
        out=[]; changed=0
        for line in lines:
            m=re.match(r'^([A-Za-z0-9_]+)=tmdb$',line)
            if m:
                out.append(m.group(1)+'='+args.provider); changed+=1
            else:
                out.append(line)
        print(name,'replace tmdb ->',args.provider,'count',changed)
        if args.apply:
            bak=p+'.bak-'+datetime.now().strftime('%Y%m%d-%H%M%S')
            shutil.copy2(p,bak)
            open(p,'w',encoding='utf-8',newline='').write('\n'.join(out)+'\n')
            print('backup',bak)
    print('mode', 'APPLY' if args.apply else 'DRY-RUN')
    return 0
if __name__=='__main__': sys.exit(main())
