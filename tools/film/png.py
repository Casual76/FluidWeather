"""Legge e scrive PNG a 8 bit senza librerie: basta per comporre le immagini del film."""
import zlib,struct,sys
def read(p):
    b=open(p,'rb').read(); i=8; z=b''
    while i<len(b):
        n,t=struct.unpack('>I4s',b[i:i+8]); d=b[i+8:i+8+n]; i+=12+n
        if t==b'IHDR': w,h,bd,ct=struct.unpack('>IIBB',d[:10])
        if t==b'IDAT': z+=d
    c={2:3,6:4,0:1}[ct]; r=zlib.decompress(z); s=w*c; o=[]; pr=bytearray(s)
    for y in range(h):
        f=r[y*(s+1)]; l=bytearray(r[y*(s+1)+1:(y+1)*(s+1)])
        for x in range(s):
            a=l[x-c] if x>=c else 0; u=pr[x]; q=pr[x-c] if x>=c else 0
            if f==1: l[x]=(l[x]+a)&255
            elif f==2: l[x]=(l[x]+u)&255
            elif f==3: l[x]=(l[x]+(a+u)//2)&255
            elif f==4:
                e=a+u-q; pa,pb,pc=abs(e-a),abs(e-u),abs(e-q)
                l[x]=(l[x]+(a if pa<=pb and pa<=pc else u if pb<=pc else q))&255
        o.append(bytes(v for x in range(w) for v in l[x*c:x*c+3]) if c>=3 else bytes(v for v in l for _ in 'rgb')); pr=l
    return w,h,o
def write(p,w,rows):
    raw=b''.join(b'\0'+r for r in rows)
    k=lambda t,d: struct.pack('>I',len(d))+t+d+struct.pack('>I',zlib.crc32(t+d))
    open(p,'wb').write(b'\x89PNG\r\n\x1a\n'+k(b'IHDR',struct.pack('>IIBBBBB',w,len(rows),8,2,0,0,0))+k(b'IDAT',zlib.compress(raw))+k(b'IEND',b''))
