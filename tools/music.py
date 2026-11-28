import numpy as np, wave, subprocess
from scipy.signal import butter, sosfilt
SR=44100; L=64.0; N=int(SR*L)
rng=np.random.default_rng(7)
f=lambda m:440*2**((m-69)/12)

def lp(x,fc,o=2): return sosfilt(butter(o,fc,'low',fs=SR,output='sos'),x)

def place(buf,sig,start):
    # 環狀放置：超過結尾的部分接回開頭，循環才無縫
    i=int(start*SR)%N; n=len(sig)
    while n>0:
        k=min(n,N-i); buf[i:i+k]+=sig[len(sig)-n:len(sig)-n+k]; n-=k; i=0

def reverb(st,secs=3.5,wet=0.35,pre=0.025):
    out=[]
    for ch in range(2):
        n=int(SR*secs); t=np.arange(n)/SR
        ir=rng.standard_normal(n)*np.exp(-t*6.9/secs)
        ir=lp(ir,4500); ir=np.concatenate([np.zeros(int(SR*pre)),ir]); ir/=np.sqrt((ir**2).sum())
        x=st[ch]; X=np.fft.rfft(x); I=np.fft.rfft(ir,len(x))
        w=np.fft.irfft(X*I,len(x))  # 環狀摺積 → 無縫
        out.append((1-wet)*x+wet*w*0.9)
    return np.array(out)

def piano(m,dur=6.0,vel=0.5):
    t=np.arange(int(SR*dur))/SR; f0=f(m); s=np.zeros_like(t)
    for n in range(1,8):
        fn=f0*n*np.sqrt(1+0.0004*n*n)
        if fn>9000: break
        s+=(1/n**1.6)*np.exp(-t*(0.9+0.7*n))*np.sin(2*np.pi*fn*t)
    s*=np.minimum(1,t/0.006)*vel
    return lp(s,2500+vel*2000)

def pad_layer(chords,seg,vol):
    st=np.zeros((2,N))
    for i,ch in enumerate(chords):
        d=seg+5; t=np.arange(int(SR*d))/SR
        env=np.minimum(1,t/4.5)*np.minimum(1,(d-t)/4.5); env=env**1.5
        for j,m in enumerate(ch):
            s=(np.sin(2*np.pi*f(m)*t)+0.18*np.sin(2*np.pi*2*f(m)*t)+0.05*np.sin(2*np.pi*3*f(m)*t))*env
            pan=0.3+0.4*(j/max(1,len(ch)-1))
            place(st[0],s*(1-pan)*vol,i*seg); place(st[1],s*pan*vol,i*seg)
    clp=lambda x: lp(np.concatenate([x,x]),1800)[N:]  # 環狀濾波，避免接縫爆音
    return np.array([clp(st[0]),clp(st[1])])

def save(name,st,peak=0.5):
    st=st-st.mean(axis=1,keepdims=True); st=st/np.abs(st).max()*peak
    pcm=(np.clip(st.T,-1,1)*32767).astype(np.int16)
    w=wave.open(name+'.wav','wb'); w.setnchannels(2); w.setsampwidth(2); w.setframerate(SR); w.writeframes(pcm.tobytes()); w.close()
    subprocess.run(['ffmpeg','-loglevel','error','-y','-i',name+'.wav','-c:a','libvorbis','-q:a','4',name+'.ogg'],check=True)
    print(name, 'rms', round(float(np.sqrt((st**2).mean())),3))

chords=[[48,55,62,64,71],[45,52,59,60,67],[41,48,55,57,64],[43,50,57,59,62]]  # Cmaj9 Am9 Fmaj9 G6sus

# 1. 柔和鋼琴：暖墊音＋稀疏五聲音階鋼琴
st=pad_layer(chords,16,0.10)
penta=[60,62,64,67,69,72,74,76,79]
t=0.5; idx=4
while t<L-0.1:
    idx=int(np.clip(idx+rng.choice([-2,-1,-1,0,1,1,2]),0,len(penta)-1))
    vel=rng.uniform(0.28,0.45); s=piano(penta[idx],6,vel); pan=rng.uniform(0.35,0.65)
    place(st[0],s*(1-pan),t); place(st[1],s*pan,t)
    if rng.random()<0.25:
        s2=piano(penta[idx]-12,6,vel*0.6); place(st[0],s2*0.5,t); place(st[1],s2*0.5,t)
    t+=rng.choice([2.0,2.0,3.0,4.0])
save('rest_piano',reverb(st,4.0,0.4))

# 2. 海浪：環狀塑形的低頻噪音＋一波一波的起伏＋很輕的墊音
def shaped_noise(fc,slope):
    X=np.fft.rfft(rng.standard_normal(N)); fr=np.fft.rfftfreq(N,1/SR); fr[0]=1
    X*= (1/fr**slope)/(1+(fr/fc)**4); return np.fft.irfft(X,N)
tt=np.arange(N)/SR
st=np.zeros((2,N))
for ch in range(2):
    dark=shaped_noise(500,0.5); bright=shaped_noise(2500,0.3)
    dark/=dark.std(); bright/=bright.std()
    env=np.zeros(N)
    for k in range(8):  # 每 8 秒一波
        c=k*8+ (0.6 if ch else 0)
        ph=((tt-c)%L)
        e=np.where(ph<3,np.sin(np.pi/2*ph/3)**2,np.exp(-(ph-3)/2.2)); env=np.maximum(env,e)
    env=0.18+0.82*env
    st[ch]=dark*env*0.7+bright*env**2.5*0.35
st+=pad_layer(chords,16,0.12)*1.0
save('rest_waves',st,0.45)

# 3. 頌缽：非整數倍泛音、長餘韻
def bowl(f0,dur=14):
    t=np.arange(int(SR*dur))/SR; s=np.zeros_like(t)
    for r,a,dec in [(1,1,0.35),(2.76,0.45,0.6),(5.40,0.2,1.0),(8.93,0.08,1.6)]:
        s+=a*np.exp(-t*dec)*np.sin(2*np.pi*f0*r*t)*(1+0.15*np.sin(2*np.pi*1.3*r*t))
    return lp(s*np.minimum(1,t/0.01),5000)*0.5
st=pad_layer([[36,43,48],[36,43,50],[36,41,48],[36,43,48]],16,0.07)
for k,f0 in enumerate([196,262,220,294,196,247,220,262]):
    s=bowl(f0); pan=0.4 if k%2 else 0.6
    place(st[0],s*(1-pan),k*8+0.3); place(st[1],s*pan,k*8+0.3)
save('rest_bowl',reverb(st,5.0,0.45))
