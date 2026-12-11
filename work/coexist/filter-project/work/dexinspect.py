import re,sys,struct,zipfile,functools,json,os
from pathlib import Path
from struct import unpack_from as U
class Dex:
 def __init__(self,b):
  self.b=b
  for key,p in [('s',56),('t',64),('p',72),('f',80),('m',88),('c',96)]:
   n,o=U('<II',b,p);setattr(self,key+'n',n);setattr(self,key+'o',o)
  self.strings=[]
  for (p,) in struct.iter_unpack('<I',b[self.so:self.so+4*self.sn]):
   while b[p]&128:p+=1
   p+=1;self.strings.append(b[p:b.index(b'\0',p)].decode('utf8','replace'))
  self.types=[self.strings[i] for (i,) in struct.iter_unpack('<I',b[self.to:self.to+4*self.tn])]
  self.protos=[]
  for _,r,p in struct.iter_unpack('<III',b[self.po:self.po+12*self.pn]):
   self.protos.append('('+''.join(self.types[i] for i in self.tlist(p))+')'+self.types[r])
  self.fields=[self.types[c]+'->'+self.strings[s]+':'+self.types[t] for c,t,s in struct.iter_unpack('<HHI',b[self.fo:self.fo+8*self.fn])]
  self.methods=[self.types[c]+'->'+self.strings[s]+self.protos[t] for c,t,s in struct.iter_unpack('<HHI',b[self.mo:self.mo+8*self.mn])]
 def tlist(self,p):
  return U('<'+'H'*self.u(p),self.b,p+4) if p else ()
 def u(self,p):return U('<I',self.b,p)[0]
 def leb(self,p):
  v=0;s=0
  while True:
   k=self.b[p];p+=1;v|=(k&127)<<s
   if k<128:return v,p
   s+=7
 def defs(self):
  for c,acc,sup,ifs,src,annot,p,sv in struct.iter_unpack('<8I',self.b[self.co:self.co+32*self.cn]):
   fs=[];ms=[];sizes=[]
   if p:
    for _ in range(4):v,p=self.leb(p);sizes.append(v)
    for j,n in enumerate(sizes):
     i=0
     for _ in range(n):
      v,p=self.leb(p);i+=v;flags,p=self.leb(p)
      if j<2:fs.append(self.fields[i])
      else:
       code,p=self.leb(p);ms.append((i,code))
   yield self.types[c],self.types[sup] if sup!=0xffffffff else '',[self.types[i] for i in self.tlist(ifs)], self.strings[src] if src!=0xffffffff else '',fs,ms,annot
 def ops(self,off):
  if not off:return
  b=self.b; size=self.u(off+12);start=off+16;p=start;end=start+2*size
  while p<end:
   op=b[p];v=None;length=W[op]
   if op==0 and b[p+1]:
    k=b[p+1];n=U('<H',b,p+2)[0]
    if k==1:length=4+2*n
    elif k==2:length=2+4*n
    elif k==3:length=4+(n*self.u(p+4)+1)//2
   if op==0x1a:v=self.strings[U('<H',b,p+2)[0]]
   elif op==0x1b:v=self.strings[self.u(p+2)]
   elif 0x52<=op<=0x6d:v=self.fields[U('<H',b,p+2)[0]]
   elif 0x6e<=op<=0x72 or 0x74<=op<=0x78 or op in (0xfa,0xfb):v=self.methods[U('<H',b,p+2)[0]]
   elif op in (0x1c,0x1f,0x20,0x22,0x23,0x24,0x25):v=self.types[U('<H',b,p+2)[0]]
   if v is not None:yield (p-start)//2,op,v
   p+=2*length
  assert p==end,(p,end)
W=[1]*256
for a in [2,5,8,0x13,0x15,0x16,0x19,0x1a,0x1c,0x1f,0x20,0x22,0x23,0x29,0xfe,0xff,*range(0x2d,0x3e),*range(0x44,0x6e),*range(0x90,0xb0),*range(0xd0,0xe3)]:W[a]=2
for a in [3,6,9,0x14,0x17,0x1b,0x24,0x25,0x26,0x2a,0x2b,0x2c,*range(0x6e,0x73),*range(0x74,0x79),0xfc,0xfd]:W[a]=3
W[0x18]=5;W[0xfa]=W[0xfb]=4
def main():
 apk,mode,pattern=sys.argv[1:4];extra=sys.argv[4:];pat=re.compile(pattern,re.I)
 with zipfile.ZipFile(apk) as z:
  for name in z.namelist():
   if not re.fullmatch(r'classes\d*\.dex',name):continue
   if extra and name not in extra:continue
   d=Dex(z.read(name))
   if mode=='str':
    for s in d.strings:
     if pat.search(s) and len(s)<350:print(name,s)
    continue
   wanted=None
   if mode=='xref':
    wi=set(i for i,s in enumerate(d.fields) if pat.search(s)); wm=set(i for i,s in enumerate(d.methods) if pat.search(s)); ws=set(i for i,s in enumerate(d.strings) if pat.search(s) and len(s)<400);wt=set(i for i,s in enumerate(d.types) if pat.search(s))
    if not (wi or wm or ws or wt):continue
    # Filter by raw instruction candidates, then decode exactly.
    alts=[]
    for ids,ops in [(wi,range(0x52,0x6e)),(wm,[*range(0x6e,0x73),*range(0x74,0x79)]),(ws,[0x1a]),(wt,[0x1c,0x1f,0x20,0x22,0x23,0x24,0x25])]:
     if ids:alts.append(b'['+b''.join(re.escape(bytes([k])) for k in ops)+b'].[\x00-\xff]{0}(?:'+b'|'.join(re.escape(struct.pack('<H',i)) for i in ids if i<65536)+b')')
    if ws:alts.append(b'\x1b.(?:'+b'|'.join(re.escape(struct.pack('<I',i)) for i in ws)+b')')
    pre=re.compile(b'|'.join(alts),re.S)
   for c,sup,ifs,src,fs,ms,ann in d.defs():
    if mode=='class':
     if pat.search(c+' '+src):
      print(name,c,'extends',sup,'implements',ifs,'src',src)
      print(*fs,sep='\n');print(*(d.methods[i] for i,_ in ms),sep='\n')
    elif mode=='ops':
     for i,off in ms:
      if pat.search(d.methods[i]):
       print(name,d.methods[i]);print(*(f' {p:04x} {op:02x} {v}' for p,op,v in d.ops(off)),sep='\n')
    elif mode=='xref':
     for i,off in ms:
      if not off:continue
      start=off+16;end=start+2*d.u(off+12)
      if not pre.search(d.b,start,end):continue
      hits=[(p,v) for p,op,v in d.ops(off) if pat.search(v)]
      if hits:print(name,d.methods[i],json.dumps(hits,ensure_ascii=True))
if __name__=='__main__':main()

