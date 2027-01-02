# two add-ons that answer like the real ones, with films made on the spot
import http.server,json,os,random,subprocess as s,sys,urllib.parse as q
os.makedirs('f',exist_ok=True); L=720; R=random.Random(5); t=4; C=[]
while t<L-6: d=1.2+R.random()*2; C.append((t,t+d)); t+=d+.4+R.random()*5
def ts(x): return '%02d:%02d:%02d,%03d'%(x//3600,x//60%60,x%60,x*1000%1000)
def srt(f,by,say): open(f,'w',encoding='windows-1255' if by else 'utf-8').write(''.join(f'{i+1}\n{ts(max(0,a+by))} --> {ts(b+by)}\n{say(i)}\n\n' for i,(a,b) in enumerate(C)))
srt('f/en.srt',0,lambda i:f'English line {i+1}'); srt('f/he.srt',-7,lambda i:f'?שורה בעברית מספר {i+1}\n- כן, בדיוק.' if i%2 else f'.זאת שורה {i+1}, באמת')
B='ffmpeg -v error -y -stream_loop -1 -t %d -i slides.mp4 '
s.run(((B+'-f lavfi -i sine=300:d=%d -f lavfi -i sine=700:d=%d -i f/en.srt -map 0:v -map 1:a -map 2:a -map 3:s -c:v libx264 -preset ultrafast -crf 34 -g 48 -r 24 -c:a:0 aac -c:a:1 dca -strict -2 -ac 2 -c:s srt -metadata:s:a:0 language=rus -metadata:s:a:1 language=eng -metadata:s:s:0 language=eng f/film.mkv')%(L,L,L)).split(),check=True)
s.run(((B+'-c:v libx264 -preset ultrafast -crf 40 f/note.mp4')%15).split(),check=True)
U='http://10.0.2.2:8099'
def st(n,d,f,file,size=0,**h): return dict(name=n,description=d,url=f'{U}/f/{f}',behaviorHints=dict(filename=file,videoSize=size or 3_000_000_000,**h))
class H(http.server.SimpleHTTPRequestHandler):
    def do_GET(self):
        p=q.unquote(self.path); o=None
        if p.endswith('manifest.json'): o=dict(id='com.aiostreams.viren' if '/aio' in p else 'org.streamgram',name='AIO' if '/aio' in p else 'StreamGram',version='1',types=['movie','series'],idPrefixes=['tt'],resources=['stream']+(['subtitles'] if '/aio' in p else []))
        elif '/subtitles/' in p: o=dict(subtitles=[dict(id='1',url=U+'/f/he.srt',lang='heb',label='עברית של בדיקה'),dict(id='2',url=U+'/f/en.srt',lang='eng')])
        elif '/stream/' in p and '/aio' in p:
            import time; time.sleep(float(os.path.exists('slow') and 4))
            n=p.split('/')[-1]; e='.S01E%02d'%int(n.split(':')[2].split('.')[0]) if n.count(':')==2 else '.2024'
            o=dict(streams=[st('AIO 4K','⏳ 4K','note.mp4',f'Test{e}.2160p.DV.HEVC.mkv',9_000_000_000),st('AIO 1080p','1080p message','note.mp4',f'Test{e}.1080p.x264.mkv'),st('AIO 1080p ⚡','WEB-DL 2160p DV Atmos 🇬🇧','film.mkv',f'Test{e}.2160p.WEB-DL.DV.Atmos.x264-POP.mkv',32_500_000_000,bingeGroup='g1'),st('AIO 720p','720p','film.mkv',f'Test{e}.720p.x264.mkv',900_000_000)])
        elif '/stream/' in p: o=dict(streams=[st('Telegram','חולית חלק 2 מדובב 1080p','film.mkv','חולית.חלק.2.2024.מדובב.1080p.mkv',2_000_000_000)])
        if o is None:
            f='.'+p.split('?')[0]
            if not os.path.isfile(f): return self.send_error(404)
            if os.path.exists('slow') and 'film' in f:
                import time; time.sleep(1.2)
            n=os.path.getsize(f); r=self.headers.get('Range'); a,b=0,n-1
            if r: x=r.split('=')[1].split('-'); a=int(x[0]); b=int(x[1]) if x[1] else n-1
            self.send_response(206 if r else 200); self.send_header('Accept-Ranges','bytes'); self.send_header('Content-Length',str(b-a+1)); self.send_header('Content-Range',f'bytes {a}-{b}/{n}'); self.end_headers()
            with open(f,'rb') as h:
                h.seek(a); left=b-a+1
                while left>0:
                    d=h.read(min(65536,left)); left-=len(d)
                    try: self.wfile.write(d)
                    except OSError: return
            return
        d=json.dumps(o).encode(); self.send_response(200); self.send_header('Content-Type','application/json'); self.send_header('Content-Length',str(len(d))); self.end_headers(); self.wfile.write(d)
    def log_message(self,*a): open('fake.log','a').write(self.path[:120]+' '+str(self.headers.get('Range'))+'\n')
print('ready',flush=True); http.server.ThreadingHTTPServer(('0.0.0.0',8099),H).serve_forever()
