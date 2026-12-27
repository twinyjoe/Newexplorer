"""Drives the app over adb: does steps, waits until the screen is still, takes pictures. See README.md."""
import os,subprocess,sys,time
A=['adb','-s','127.0.0.1:5555']
def sh(c,t=40):
    try: return subprocess.run(A+['shell',c],capture_output=True,timeout=t).stdout.decode(errors='replace')
    except subprocess.TimeoutExpired: return ''
def frames():
    for l in sh('dumpsys gfxinfo com.newexplorer.android | grep "Total frames"').splitlines():
        return int(l.split(':')[1])
    return -1
def calm(most=40):
    end=time.time()+most; last=-2; same=0
    while time.time()<end:
        f=frames()
        same=same+1 if f==last and f>0 else 0
        if same>=2: return f
        last=f; time.sleep(.5)
    return last
def shot(n):
    # A busy screen gives an empty picture.
    for _ in range(8):
        sh('screencap -p /data/local/tmp/a.png')
        subprocess.run(A+['pull','/data/local/tmp/a.png',f'/tmp/shot-{n}.png'],capture_output=True,timeout=40)
        if os.path.exists(f'/tmp/shot-{n}.png') and os.path.getsize(f'/tmp/shot-{n}.png')>1000: return
        time.sleep(1.5)
    print('no shot',n)
for a in sys.argv[1:]:
    k,*v=a.split(':')
    t0=time.time()
    if k=='tap': sh(f'input tap {v[0]} {v[1]}')
    elif k=='hold': sh(f'input swipe {v[0]} {v[1]} {v[0]} {v[1]} 1200')
    elif k=='swipe': sh(f'input swipe {" ".join(v)}')
    elif k=='key': sh(f'input keyevent {v[0]}')
    elif k=='text': sh(f'input text {v[0]}')
    elif k=='sh': print(sh(':'.join(v)).strip())
    elif k=='start': sh('am start -n com.newexplorer.android/.MainActivity')
    elif k=='wait': time.sleep(float(v[0])); continue
    elif k=='shot': shot(v[0]); continue
    elif k=='sheet':
        from PIL import Image
        im=[Image.open(f'/tmp/shot-{i}.png').convert('RGB') for i in v[1:]]
        o=Image.new('RGB',(sum(i.width for i in im)+12*(len(im)-1),im[0].height),(90,90,90)); x=0
        for i in im: o.paste(i,(x,0)); x+=i.width+12
        o.save(f'/tmp/{v[0]}.png'); continue
    f=calm()
    print(a,'frames',f,round(time.time()-t0,1),'s',flush=True)
