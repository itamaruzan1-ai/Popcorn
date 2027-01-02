# what the iPhone does, in Python: python3 phone.py pair 123456 | play … | sync | take
import socket,struct,json,sys,base64,os,hashlib
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives import serialization as S
def rd(c):
    def n(k):
        b=b''
        while len(b)<k:
            x=c.recv(k-len(b)); assert x,'closed'; b+=x
        return b
    return n(struct.unpack('>I',n(4))[0])
def ask(o,code=None,key=None):
    c=socket.create_connection(('127.0.0.1',47815),20); c.settimeout(60); h=json.loads(rd(c)); hi=base64.b64decode(h['hi'])
    if code:
        if not h['pub']: return 'closed',h
        k=ec.generate_private_key(ec.SECP256R1()); sh=k.exchange(ec.ECDH(),S.load_der_public_key(base64.b64decode(h['pub']))); key=hashlib.sha256(sh+b'popcorn'+code.encode()).digest()
        p=k.public_key().public_bytes(S.Encoding.DER,S.PublicFormat.SubjectPublicKeyInfo); head=b'p'+struct.pack('>H',len(p))+p
    else: head=b't'
    iv=os.urandom(12); m=head+iv+AESGCM(key).encrypt(iv,json.dumps(o).encode(),hi+b'\1'); c.sendall(struct.pack('>I',len(m))+m)
    a=rd(c)
    try: return json.loads(AESGCM(key).decrypt(a[:12],a[12:],hi+b'\2'))
    except Exception: return a.decode()
T='token.bin'; w=sys.argv[1]
if w=='pair':
    t=os.urandom(32); r=ask(dict(token=base64.b64encode(t).decode(),phone='האייפון של גבריאל',addons=[dict(address='http://10.0.2.2:8099/aio/manifest.json',on=True),dict(address='http://10.0.2.2:8099/tg/manifest.json',on=True)],prefs=dict(subtitleLanguage='he',jump=10)),code=sys.argv[2]); print('pair',r)
    if 'ok' in str(r): open(T,'wb').write(t)
elif w=='stranger': print('stranger',ask(dict(op='take'),key=os.urandom(32)))
else:
    o=dict(op=w)
    if w=='play': o.update(t=dict(id=693134,k='movie',n='חולית: חלק שני',y=2024,p='/x.jpg',b='',l='en',orig='Dune: Part Two'),at=100)
    if w=='show': o.update(op='play',t=dict(id=100088,k='series',n='האחרונים מבינינו',y=2023,p='/x.jpg',b='',l='en',orig='The Last of Us'),s=1,e=3,at=200)
    if w=='sync': o.update(since=0,spots=[dict(t=dict(id=603,k='movie',n='המטריקס',y=1999,p='/dXNAPwY7VrqMAo51EKhhCJfaGb5.jpg'),s=0,e=0,at=1500,l=8000,d=1700000000000)])
    r=ask(o,key=open(T,'rb').read()); print(w,json.dumps(r,ensure_ascii=False)[:900])
if w=='do': print('do',sys.argv[2:],ask(dict(op='do',act=sys.argv[2] if len(sys.argv)>2 else ''),key=open(T,'rb').read()))
