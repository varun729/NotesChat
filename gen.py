import subprocess,os,json,cv2,numpy as np,glob,random
random.seed(4); np.random.seed(4)
F={os.path.basename(p):os.path.abspath(p) for p in glob.glob('x/*/package/files/*.woff2')}
faces=''.join(f"@font-face{{font-family:'{n}';src:url('file://{F[f]}')}}" for n,f in [('KD','kalam-devanagari-400-normal.woff2'),('KL','kalam-latin-400-normal.woff2'),('CV','caveat-latin-400-normal.woff2'),('RB','reenie-beanie-latin-400-normal.woff2'),('GH','gochi-hand-latin-400-normal.woff2')])
T=[('en1','CV',"Call plumber\nMon 4:30 pm\n98450 71263"),('en2','GH',"Buy: milk 2 L, eggs 12,\nbread, curd"),('en3','RB',"Electricity bill Rs 2,847\ndue 14 Jan"),('en4','KL',"WiFi password\nmango-4471-Tree"),
('de1','KD',"दूध 2 लीटर\nआटा 5 किलो\nचीनी"),('de2','KD',"डॉक्टर शर्मा\nमंगलवार शाम 5 बजे"),('de3','KD',"बिजली का बिल 14 जनवरी\nतक भरना है"),('de4','KD',"राजू को फोन करो\n98860 12345"),
('hi1','GH',"kal subah doodh lana hai\naur bank jaana hai"),('hi2','CV',"Ravi ko 1500 rupaye\ndene hain Friday tak"),('hi3','KL',"gas cylinder book karna\n29 Dec"),
('mx1','KD',"दवाई after dinner\nCrocin 650 mg\nरात 9 बजे"),('mx2','KD',"Meeting कल 11 बजे\nRoom 4217"),('no1','CV',"")]
os.makedirs('img',exist_ok=True); exp={}
W,H=1536,2048
for i,(k,f,t) in enumerate(T):
    h=f"<style>{faces}body{{margin:0;background:{random.choice(['#ffef7a','#ffd1dc','#c9f0c0','#bfe3ff'])};width:560px;height:560px}}div{{padding:55px 34px;font:{44 if f not in('RB','CV') else 58}px/1.45 '{f}','KL','KD';color:{random.choice(['#1c2a5a','#222','#103a7a'])};white-space:pre;transform:rotate(-1.5deg)}}</style><div>{t}</div>"
    open('n.html','w').write('<meta charset=utf-8>'+h)
    subprocess.run(['google-chrome','--headless','--no-sandbox','--hide-scrollbars','--allow-file-access-from-files','--virtual-time-budget=3000','--window-size=560,560','--screenshot=n.png','file://'+os.path.abspath('n.html')],capture_output=True)
    n=cv2.imread('n.png')[:560,:560]
    bg=np.zeros((H,W,3),np.float32)+np.array([random.randint(60,190) for _ in range(3)],np.float32)
    grain=cv2.resize(np.random.normal(0,16,(H//2,24)).astype(np.float32),(W,H)); bg+=grain[...,None]
    cv2.rectangle(bg,(900,120),(1450,600),(210,205,200),-1); cv2.circle(bg,(250,1750),190,(70,60,150),-1)
    s=random.uniform(.95,1.2); x,y=random.randint(200,650),random.randint(650,1000); w=560*s; j=lambda:random.uniform(-32,32)
    q=np.float32([[x+j(),y+j()],[x+w+j(),y+j()],[x+w+j(),y+w+j()],[x+j(),y+w+j()]]); M=cv2.getPerspectiveTransform(np.float32([[0,0],[560,0],[560,560],[0,560]]),q)
    m=cv2.warpPerspective(np.full((560,560),255,np.uint8),M,(W,H)); nn=cv2.warpPerspective(n,M,(W,H),flags=cv2.INTER_CUBIC)
    bg=np.where(m[...,None]>0,nn,bg).astype(np.float32); bg*=np.linspace(.7,1.08,W)[None,:,None]
    im=cv2.GaussianBlur(bg,(0,0),1.1); im+=cv2.resize(np.random.normal(0,4,(H,W)).astype(np.float32),(W,H))[...,None]
    cv2.imwrite(f'img/{k}.jpg',np.clip(im,0,255).astype(np.uint8),[cv2.IMWRITE_JPEG_QUALITY,72]); exp[k]=t; c=im[max(0,int(y)-70):int(y+w)+70,max(0,int(x)-70):int(x+w)+70]; cv2.imwrite(f'imgc/{k}.jpg',np.clip(c,0,255).astype(np.uint8),[cv2.IMWRITE_JPEG_QUALITY,85])
json.dump(exp,open('img/exp.json','w'),ensure_ascii=False)
open('img/exp.txt','w').write('\n'.join(k+'|'+t.replace('\n','/') for k,t in exp.items()))
S=[cv2.resize(cv2.imread(f'img/{k[0]}.jpg'),(300,400)) for k in T]; cv2.imwrite('sheet.jpg',np.vstack([np.hstack(S[:7]),np.hstack(S[7:])]))
