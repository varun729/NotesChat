import math,random,glob,os,sys
from PIL import Image,ImageDraw,ImageFont
random.seed(4); R=(224,0,32); W=(255,255,255)
exp=[l.split('|') for l in open('imgc/exp.txt').read().strip().split('\n')]; out=[]
font=sys.argv[1]
def path(d,pts,w,c):
    d.line(pts,fill=c,width=w,joint='curve')
    for p in (pts[0],pts[-1]): d.ellipse([p[0]-w/2,p[1]-w/2,p[0]+w/2,p[1]+w/2],fill=c)
for i,(n,t) in enumerate(exp):
    im=Image.open(f'imgc/{n}.jpg').convert('RGB'); w,h=im.size; d=ImageDraw.Draw(im); lw=max(2,round(.006*max(w,h)))
    ph=random.random()
    path(d,[(w*(.5+(.47+.012*math.sin(5*a+ph))*math.cos(a)),h*(.5+(.46+.012*math.cos(4*a+ph))*math.sin(a))) for a in [k*6.5/80 for k in range(81)]],lw,R)
    path(d,[(w*(.15+.7*k/30),h*(.93+.008*math.sin(k/3))) for k in range(31)],lw,W if i%2 else R)
    path(d,[(w*.97,h*.08),(w*.86,h*.2)],lw,R); path(d,[(w*.92,h*.19),(w*.86,h*.2),(w*.87,h*.14)],lw,R)
    im.save(f'imga/{n}.jpg',quality=90); out.append(f'{n}|{t}')
    if n in('en1','hi1','de1','mx2'):
        im=Image.open(f'imgc/{n}.jpg').convert('RGB'); pad=round(h*.3); im2=Image.new('RGB',(w,h+pad),(120,95,70)); im2.paste(im,(0,0)); d=ImageDraw.Draw(im2)
        d.text((w*.1,h+pad*.1),'Ask Anil 6 pm',font=ImageFont.truetype(font,round(pad*.65)),fill=W if n=='hi1' else R,stroke_width=1,stroke_fill=W if n=='hi1' else R)
        im2.save(f'imga/{n}w.jpg',quality=90); out.append(f'{n}w|{t}/Ask Anil 6 pm')
open('imga/exp.txt','w').write('\n'.join(out)+'\n')
