import argparse, os, re, sys, time
from pathlib import Path

DICT_DIR = Path(__file__).resolve().parents[2] / 'addon' / 'src' / 'main' / 'resources' / 'yg' / 'tmm' / 'addon' / 'zhcast'
DEFAULT_ROOTS = []
TEXT_TAGS = [
    'title','showtitle','sorttitle','originaltitle','plot','outline','tagline',
    'namedseason','seasonplot','role','name','genre','country','studio','tag',
    'collectionname','setname'
]
TAG_RE = {t: re.compile(r'(<'+re.escape(t)+r'(?:\s[^>]*)?>)(.*?)(</'+re.escape(t)+r'>)', re.S|re.I) for t in TEXT_TAGS}

def load_dict(name):
    d={}
    p=DICT_DIR/name
    for line in p.read_text(encoding='utf-8').splitlines():
        if not line or line.startswith('#'): continue
        if '\t' not in line: continue
        k,v=line.split('\t',1)
        v=v.strip().split(' ')[0] if v.strip() else ''
        if k and v: d[k]=v
    return d
TS_CHAR=load_dict('TSCharacters.txt'); TS_PHRASES=load_dict('TSPhrases.txt')
MAX_PHRASE=max([len(k) for k in TS_PHRASES] or [1])

def has_kana(s):
    return any('\u3040' <= ch <= '\u30ff' for ch in s)

def t2s(text):
    if not text: return text
    out=[]; i=0; n=len(text)
    while i<n:
        matched=None
        for ln in range(min(MAX_PHRASE,n-i),1,-1):
            cand=text[i:i+ln]
            v=TS_PHRASES.get(cand)
            if v:
                matched=v; out.append(v); i+=ln; break
        if matched is not None: continue
        ch=text[i]; out.append(TS_CHAR.get(ch,ch)); i+=1
    return ''.join(out)

def convert_text(s):
    if not s or not s.strip() or has_kana(s): return s
    # Skip pure ASCII/URLs quickly; conversion leaves them unchanged anyway.
    return t2s(s)

def convert_nfo_text(text):
    for tag,pat in TAG_RE.items():
        def repl(m):
            old=m.group(2)
            if old.startswith('<![CDATA['):
                inner=old[9:-3]
                new='<![CDATA['+convert_text(inner)+']]>'
            else:
                new=convert_text(old)
            return m.group(1)+new+m.group(3)
        text=pat.sub(repl,text)
    return text

def iter_nfos(roots):
    seen=set()
    for root in roots:
        for dp,dn,fn in os.walk(root):
            # skip metadata cache folders
            dn[:] = [d for d in dn if d.lower() not in {'.actors','extrathumbs','extrafanart'}]
            for f in fn:
                if f.lower().endswith('.nfo'):
                    p=os.path.join(dp,f)
                    k=os.path.normcase(os.path.normpath(p))
                    if k not in seen:
                        seen.add(k); yield p

def read_text(p):
    b=Path(p).read_bytes()
    if b.startswith(b'\xff\xfe') or b.startswith(b'\xfe\xff'):
        return b.decode('utf-16'), 'utf-16'
    try:
        return b.decode('utf-8-sig'), 'utf-8'
    except UnicodeDecodeError:
        return b.decode('gb18030',errors='replace'), 'gb18030'

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument('--root', action='append', dest='roots')
    ap.add_argument('--apply', action='store_true')
    ap.add_argument('--limit', type=int, default=0)
    ap.add_argument('--only', action='append', help='only convert these tags (comma separated)')
    ap.add_argument('--dict-dir', help='OpenCC dictionary directory')
    args=ap.parse_args()
    global TAG_RE, DICT_DIR, TS_CHAR, TS_PHRASES, MAX_PHRASE
    if args.dict_dir:
        DICT_DIR = Path(args.dict_dir)
        TS_CHAR = load_dict('TSCharacters.txt')
        TS_PHRASES = load_dict('TSPhrases.txt')
        MAX_PHRASE = max([len(k) for k in TS_PHRASES] or [1])
    if args.only:
        tags=[]
        for x in args.only: tags.extend([t.strip().lower() for t in x.split(',') if t.strip()])
        TAG_RE={t:TAG_RE[t] for t in tags if t in TAG_RE}
    roots=args.roots or DEFAULT_ROOTS
    if not roots:
        print('缺少 --root；请传入要处理的媒体库目录。', flush=True)
        return 2
    scanned=changed=0; t0=time.time()
    for p in iter_nfos(roots):
        scanned+=1
        if args.limit and scanned>args.limit: break
        try:
            text, enc=read_text(p)
            new=convert_nfo_text(text)
            if new==text: continue
            changed+=1
            if args.apply:
                # Write UTF-8 to keep NFO portable; preserve UTF-16 if original was UTF-16.
                if enc=='utf-16': data=new.encode('utf-16')
                else: data=new.encode('utf-8')
                tmp=p+'.zh-cast.tmp'
                with open(tmp,'wb') as f: f.write(data)
                os.replace(tmp,p)
            if changed<=20:
                print(('CHANGED ' if args.apply else 'WOULD CHANGE ')+p, flush=True)
        except Exception as e:
            print('ERROR '+p+' :: '+repr(e), flush=True)
    print(f'scanned={scanned} changed={changed} mode={"APPLY" if args.apply else "DRY-RUN"} elapsed={time.time()-t0:.1f}s', flush=True)
    return 0

if __name__=='__main__':
    sys.exit(main())
