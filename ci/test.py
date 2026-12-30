import json, os, re, subprocess, sys, time
PKG='app.imdbcheck'; D=f'/data/data/{PKG}'
out='results'; os.makedirs(out, exist_ok=True)
def sh(*a, t=60):
    try: return subprocess.run(['adb','shell',' '.join(a)],capture_output=True,text=True,timeout=t).stdout
    except subprocess.TimeoutExpired: return ''
def adb(*a): return subprocess.run(['adb',*a],capture_output=True,text=True)
def shot(n):
    with open(f'{out}/{n}.png','wb') as f: subprocess.run(['adb','exec-out','screencap','-p'],stdout=f)
def nodes():
    sh('uiautomator dump /sdcard/u.xml'); x=sh('cat /sdcard/u.xml')
    return [(m[0] or m[1],[int(v) for v in re.findall(r'\d+',m[2])]) for m in re.findall(r'<node[^>]*? text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="([^"]*)"',x)]
def tap(text, exact=False, idx=0):
    hits=[b for t,b in nodes() if (t==text if exact else text in t)]
    if len(hits)<=idx: print('  !! not found:',text); return False
    b=hits[idx]; sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); return True
def texts(): return [t for t,_ in nodes() if t]
N=300
now=int(time.time()*1000)
ids=[f'tt{i:07d}' for i in range(1,N+1)]
items=[dict(id=i,title=f'Titel {n}',yearText='1895',year=1895,kind='tvSeries' if n%3==0 else 'movie',poster=None,rating=round(5+(n%45)/10,1),votes=1000+n,addedAt=now-n*1000,updatedAt=now,watched=n%4==0,categories=['Anime'] if n%5==0 else [],status='Ended',next=None) for n,i in enumerate(ids)]
offer=lambda n:dict(name=n,type='ABO',url='https://www.netflix.com/title/70143836?something=long&and=more',icon='https://images.justwatch.com/icon/207360008/s100/netflix.png')
streams={i:dict(o=[offer(f'Dienst {k}') for k in range(6)],t=now) for i in ids}
fsk={i:dict(f='12',t=now) for i in ids}
def seed(last, full=True):
    sh(f'am force-stop {PKG}'); sh(f'pm clear {PKG}'); 
    sh(f'mkdir -p {D}/files {D}/shared_prefs')
    fs={'files/list.json':json.dumps(dict(app='ImdbCheck',version=2,categories=['Anime'],items=items),indent=2)}
    if full: fs.update({'files/streams.json':json.dumps(streams),'files/fsk.json':json.dumps(fsk)})
    fs['shared_prefs/settings.xml']=f'<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map><long name="lastRefresh" value="{last}" /></map>'
    for k,v in fs.items():
        open('/tmp/x','w').write(v); adb('push','/tmp/x','/data/local/tmp/x'); sh(f'cp /data/local/tmp/x {D}/{k}')
    uid=sh(f'stat -c %u {D}').strip()
    sh(f'chown -R {uid}:{uid} {D}/files {D}/shared_prefs; restorecon -R {D}')
def start():
    o=sh('am start -W -n app.imdbcheck/.MainActivity'); m=re.search(r'TotalTime: (\d+)',o); return int(m[1]) if m else None
def gfx():
    o=sh(f'dumpsys gfxinfo {PKG}'); g=lambda p:(re.search(p,o) or [0,'?'])[1]
    return dict(frames=g(r'Total frames rendered: (\d+)'),janky=g(r'Janky frames: (.*)'),p50=g(r'50th percentile: (\w+)'),p90=g(r'90th percentile: (\w+)'),p95=g(r'95th percentile: (\w+)'),p99=g(r'99th percentile: (\w+)'))
def last(): 
    m=re.search(r'lastRefresh" value="(\d+)"',sh(f'cat {D}/shared_prefs/settings.xml')); return int(m[1]) if m else 0
def scroll(n):
    for k in range(n): sh('input swipe 500 1500 500 500 180' if k%6<4 else 'input swipe 500 600 500 1500 180')
def step(name, f):
    try: r=f(); print(f'[{TAG}] {name}: {r}',flush=True)
    except Exception as e: print(f'[{TAG}] {name}: ERROR {e!r}',flush=True)
def cold():
    seed(now); start(); time.sleep(5); r=[]
    for _ in range(15):
        sh(f'am force-stop {PKG}'); time.sleep(1.5); r.append(start()); time.sleep(1)
    s=sorted(r); return f'median {s[len(s)//2]} ms, all {r}'
def scrolling():
    seed(now); start(); time.sleep(6); scroll(6); sh(f'dumpsys gfxinfo {PKG} reset'); scroll(30); g=gfx(); shot(TAG+'-liste'); return g
def refresh():
    seed(0); start(); t=time.time(); time.sleep(2); sh(f'dumpsys gfxinfo {PKG} reset')
    k=0
    while last()==0 and time.time()-t<420:
        if k<30: scroll(3)
        else: time.sleep(1)
        if k==10: print('  while refreshing',gfx())
        k+=1
    r=time.time()-t; shot(TAG+'-nach-refresh'); return f'{r:.0f}s done={last()!=0} {gfx()} texts={texts()[:12]}'
def anbieter():
    seed(now, full=False); start(); t=time.time(); n=0
    while time.time()-t<150:
        time.sleep(5)
        try: n=len(json.loads(sh(f'cat {D}/files/streams.json')))
        except Exception: pass
        if n>=N: break
    return f'{n} von {N} nach {time.time()-t:.0f}s'
def top_and_back():
    seed(now); start(); time.sleep(4); tap('Top 50',True); time.sleep(15); shot(TAG+'-top'); print('  ',texts()[:14])
    scroll(3); time.sleep(2); a=texts()[3:12]; shot(TAG+'-top-vor'); 
    sh('input tap 500 1100'); time.sleep(1); shot(TAG+'-detail-1s'); time.sleep(12); shot(TAG+'-detail'); print('  detail',texts()[:25])
    sh('input swipe 500 1800 500 500 300'); time.sleep(2); shot(TAG+'-detail-unten')
    sh('input swipe 500 1800 500 700 300'); time.sleep(2); sh('input tap 330 1000'); time.sleep(2); shot(TAG+'-heatmap-tap')
    if tap('Verlauf',True): time.sleep(2); shot(TAG+'-verlauf')
    if tap('Heatmap',True): 
        if tap('Waagerecht',True): time.sleep(2); shot(TAG+'-waagerecht')
    sh('input keyevent 4'); time.sleep(2); b=texts()[3:12]; shot(TAG+'-top-zurueck'); 
    r=f'gleiche Stelle nach Zurück: {a==b}'
    # offline erneut öffnen
    sh(f'am force-stop {PKG}'); sh('svc wifi disable; svc data disable'); time.sleep(3)
    start(); time.sleep(3); tap('Top 50',True); time.sleep(2); scroll(3); time.sleep(1); sh('input tap 500 1100'); time.sleep(4); shot(TAG+'-detail-offline'); print('  offline',texts()[:25])
    sh('svc wifi enable; svc data enable'); time.sleep(8); return r
def suche():
    seed(now); start(); time.sleep(3); tap('Suche',True); time.sleep(2); sh('input text breaking'); time.sleep(6); shot(TAG+'-suche'); print('  ',texts()[:16])
    if tap('Breaking Bad',True): time.sleep(1); shot(TAG+'-bb-1s'); time.sleep(12); shot(TAG+'-bb'); print('  bb',texts()[:25])
    return 'ok'
def persist():
    # Gesehen-Haken setzen, sofort beenden, neu lesen
    seed(now); start(); time.sleep(4); n=[(t,b) for t,b in nodes() if t.startswith('Titel ')][1]
    b=n[1]; x,y=(b[0]+b[2])//2,(b[1]+b[3])//2; sh(f'input swipe {x} {y} {x} {y} 900'); time.sleep(2); shot(TAG+'-dialog')
    before=json.loads(sh(f'cat {D}/files/list.json')); w=lambda l:{i['id']:i['watched'] for i in l['items']}
    ok=tap('Als gesehen markieren',True) or tap('✓ Gesehen',True); sh(f'am force-stop {PKG}')
    after=json.loads(sh(f'cat {D}/files/list.json')); d=[k for k in w(before) if w(before)[k]!=w(after)[k]]
    return f'getippt={ok} geändert={d} Einträge={len(after["items"])}'
adb('root'); time.sleep(3); adb('wait-for-device')
sh('settings put global window_animation_scale 0'); sh('locale'); 
order=sys.argv[1:]
def install(path):
    global TAG
    TAG='alt' if 'old' in path else 'neu'
    subprocess.run(['adb','uninstall',PKG],capture_output=True); print(TAG, adb('install','-r',path).stdout.strip().split()[-1],flush=True)
def ui_times():
    o=sh(f'dumpsys gfxinfo {PKG} framestats'); r=[]
    for blk in o.split('---PROFILEDATA---')[1::2]:
        ls=blk.strip().splitlines(); h=ls[0].split(',')
        a,b=h.index('HandleInputStart'),h.index('SyncQueued')
        for l in ls[1:]:
            v=l.split(',')
            if v[0]=='0': r.append((int(v[b])-int(v[a]))/1e6)
    return r
def pct(r):
    r=sorted(r); q=lambda p:round(r[min(len(r)-1,int(len(r)*p))],1)
    return f'UI-Thread je Bild: n={len(r)} median {q(.5)} p90 {q(.9)} p99 {q(.99)} max {r[-1]:.1f} ms' if r else 'keine'
def scrolling2():
    seed(now); start(); time.sleep(6); scroll(6); sh(f'dumpsys gfxinfo {PKG} reset'); r=[]
    for _ in range(8): scroll(4); r+=ui_times(); sh(f'dumpsys gfxinfo {PKG} reset')
    return pct(r)
def refresh2():
    seed(0); start(); t=time.time(); time.sleep(1); sh(f'dumpsys gfxinfo {PKG} reset'); r=[]
    while last()==0 and time.time()-t<300: scroll(2); r+=ui_times(); sh(f'dumpsys gfxinfo {PKG} reset')
    return f'{time.time()-t:.0f}s, '+pct(r)
def heat():
    seed(now); start(); time.sleep(4); tap('Top 50',True); time.sleep(12); shot(TAG+'-top'); tap('Breaking Bad',True); time.sleep(12); shot(TAG+'-bb'); print('  ',texts()[:14])
    sh('input swipe 500 1900 500 700 600'); time.sleep(2)
    b=[b for t,b in nodes() if t=='Senkrecht']
    if b: sh(f'input tap 230 {b[0][3]+330}'); time.sleep(1); shot(TAG+'-zelle')
    if tap('Verlauf',True): time.sleep(1); shot(TAG+'-verlauf'); sh('input tap 500 1500'); time.sleep(1); shot(TAG+'-verlauf-tap')
    sh('input keyevent 4'); time.sleep(1); sh(f'am force-stop {PKG}'); sh('svc wifi disable; svc data disable'); time.sleep(3)
    start(); time.sleep(4); tap('Top 50',True); time.sleep(2); tap('Breaking Bad',True); time.sleep(4); shot(TAG+'-offline'); print('  offline',texts()[:30])
    sh('svc wifi enable; svc data enable'); time.sleep(8); return 'ok'
def anbieter2():
    seed(now, full=False)
    top=json.loads(sh(f'cat {D}/files/top50.json') or '{}'); start(); time.sleep(2); tap('Top 50',True); t=time.time(); log=[]
    while time.time()-t<100:
        time.sleep(3)
        try: n=len(json.loads(sh(f'cat {D}/files/streams.json')))
        except Exception: n=0
        log.append((round(time.time()-t),n))
        if n>=50: break
    shot(TAG+'-anbieter'); return log
def liste300():
    seed(now, full=False); start(); t=time.time(); log=[]
    while time.time()-t<240:
        time.sleep(15)
        try: n=len(json.loads(sh(f'cat {D}/files/streams.json')))
        except Exception: n=0
        log.append((round(time.time()-t),n))
        if n>=N: break
    return log
def fold():
    size=lambda x:(sh(f'wm size {x}'),time.sleep(3))
    where=lambda n:(shot('fold-'+n),print(n,[t for t in texts() if t][:60]))
    sh('settings put global hide_error_dialogs 1'); sh('wm density 420'); size('1248x1972'); seed(now); start(); time.sleep(4); where('1-zu-liste')
    tap('Top 50',True); time.sleep(8); tap('Breaking Bad',True); time.sleep(8); where('2-zu-detail')
    size('2448x1848'); time.sleep(3); where('3-auf-quer')
    sh('input swipe 1900 1500 1900 500 600'); time.sleep(1); where('4-auf-quer-gescrollt')
    tap('Chernobyl'); time.sleep(8); where('5-auf-anderer')
    size('1848x2448'); time.sleep(2); where('6-auf-hoch')
    size('1248x1972'); time.sleep(2); where('7-zugeklappt')
    size('2448x1848'); sh('input keyevent 4'); time.sleep(2); where('8-auf-leer')
    tap('Meine Liste'); time.sleep(3); tap('Einstellungen',True); time.sleep(2); where('9-einstellungen')
    tap('Suche',True); time.sleep(2); sh('input text dark'); time.sleep(6); where('10-suche'); tap('Dark',True); time.sleep(8); where('11-suche-detail')
    sh('input keyevent 4'); sh('input keyevent 4'); time.sleep(1); sh('wm size reset; wm density reset'); return 'ok'
adb('logcat','-c'); install(order[1]); step('Fold',fold); print('Abstürze',adb('logcat','-d').stdout.count('FATAL EXCEPTION'))
