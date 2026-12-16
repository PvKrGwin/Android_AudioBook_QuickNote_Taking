# Original Rider Notes Kadanakutuhalam arrangement, rendered offline.
# The same deterministic instrument models and timing used in the audition.
# Usage: python scripts/render_rider_startup.py app/src/main/res/raw/cue_rider_startup_kadanakutuhalam.wav
import numpy as np
import scipy.signal as sig
from scipy.io.wavfile import write
from pathlib import Path
import math
SR=48000; DUR=4.; N=int(SR*DUR); SA=293.6647679174
rng=np.random.default_rng(4137)
OUT=Path(__import__("sys").argv[1]) if len(__import__("sys").argv)>1 else Path("app/src/main/res/raw/cue_rider_startup_kadanakutuhalam.wav")
def tt(d): return np.arange(max(1, int(d*SR)))/SR
def smooth(x):
    x=np.clip(x,0,1); return x*x*(3-2*x)
def env(t,atk=.003,rel=.04):
    return smooth(t/atk)*smooth((t[-1]-t)/rel)
def rms(x): return np.sqrt(np.mean(np.asarray(x)**2)+1e-20)
def norm(x): return x/(np.max(np.abs(x))+1e-12)
def filt(x,lo=None,hi=None):
    if lo and hi: return sig.sosfilt(sig.butter(2,[lo,hi],fs=SR,btype='bandpass',output='sos'),x)
    if lo: return sig.sosfilt(sig.butter(2,lo,fs=SR,btype='highpass',output='sos'),x)
    return sig.sosfilt(sig.butter(2,hi,fs=SR,btype='lowpass',output='sos'),x)
def pan(x,p):
    a=(p+1)*np.pi/4
    return np.column_stack((x*np.cos(a),x*np.sin(a)))
def place(bus,x,at,gain=1.,p=0.):
    i=int(round(at*SR)); l=min(len(x),len(bus)-i)
    if l>0 and i>=0: bus[i:i+l]+=gain*pan(x[:l],p)
def body_color(x, freqs, amounts, q=3):
    y=x.copy()
    for f,a in zip(freqs,amounts):
        b,c=sig.iirpeak(f,q,fs=SR); y+=a*sig.lfilter(b,c,x)
    return y
# Fretted string with note-specific bends, dispersive partials and body modes.
def veena(f,d,bend=0.25,lower=False,sustain=False,seed=1):
    r=np.random.default_rng(seed); t=tt(d)
    attack=-bend*np.exp(-t/.031)
    osc=bend*.60*np.sin(2*np.pi*(6.5*t+1.4*t*t)) * (1-np.exp(-t/.018))*np.exp(-t/(.44 if sustain else .16))
    semis=attack+osc
    if sustain:
        semis+=.021*np.sin(2*np.pi*4.8*t)*(1-np.exp(-t/.15))*np.exp(-t/1.1)
    inst=f*2**(semis/12)
    phase=2*np.pi*np.cumsum(inst)/SR
    x=np.zeros(len(t)); pluck=.109+r.uniform(-.015,.018)
    for k in range(1,29):
        if k*f*1.03>SR*.44: break
        comb=abs(np.sin(np.pi*k*pluck))/max(np.sin(np.pi*pluck),.1)
        amp=comb/(k**.91)*(1+.12*np.sin(k*.8))
        decay=(.90 if sustain else .56)/(1+.095*(k-1)**1.11)
        if lower: decay*=1.1; amp*=.88
        dispersion=1+0.000022*k*k
        phase_offset=r.uniform(-.09,.09)
        x+=amp*np.exp(-t/decay)*np.sin(k*phase*dispersion+phase_offset)
    shadow=.14*np.sin(2*phase+.3*np.sin(phase))*np.exp(-t/.21)
    x+=shadow
    click=filt(r.normal(0,1,len(t)),1500,7900)*np.exp(-t/.007)*.095
    x+=click
    x=body_color(x,[360,640,1040,2120,3450],[.38,.26,.38,.32,.16],q=4)
    x=.85*x+.15*np.tanh(1.7*x)/1.7
    return norm(x*env(t,.0028,.065 if not sustain else .19))
def strings(f,d,seed=0,atk=.07,rel=.35):
    r=np.random.default_rng(seed); t=tt(d); x=np.zeros(len(t))
    for v in range(5):
        det=r.normal(0,3.4)/1200
        vib=(.10/12)*np.sin(2*np.pi*(4.7+r.uniform(-.6,.6))*t+r.uniform(0,6.28))
        pp=2*np.pi*np.cumsum(f*2**(det+vib))/SR
        for k in range(1,10):
            if k*f>11000: break
            x+=(.9/(k**1.42))*np.sin(k*pp+r.uniform(0,2*np.pi))/5
    x=body_color(x,[310,550,940,1800],[.18,.15,.28,.14],q=2.1)
    x=filt(x,65,6200)
    return norm(x*env(t,atk,rel))
def tanpura(f,d,seed):
    t=tt(d); r=np.random.default_rng(seed)
    p=2*np.pi*f*t; x=np.zeros(len(t))
    for h in range(1,13):
        a=(.7 if h==1 else 1/h**.9)*(1+.22*np.cos(h*1.5))
        x+=a*np.sin(h*p+(.15+0.14*np.exp(-t/.22))*np.sin(p)+r.uniform(0,.3))*np.exp(-t/(.85/(1+.075*h)))
    x=body_color(x,[280,500,980,2400],[.2,.25,.25,.16],q=3)
    return norm(x*env(t,.008,.22))
# Loaded right membrane and pressure-bent bass membrane.
def mridangam(kind,seed=0):
    r=np.random.default_rng(seed); d=.48 if kind in ('dhin','thom','dheem','final') else .24
    t=tt(d); x=np.zeros(len(t)); noise=r.normal(0,1,len(t))
    def right(amps,decays,f=SA):
        y=np.zeros(len(t))
        ratios=[1,2.003,2.99,4.018,5.08,6.17,7.44,8.65,10.1]
        for rat,a,dec in zip(ratios,amps,decays):
            f0=f*rat*(1+r.uniform(-.003,.003)); ph=2*np.pi*f0*t
            y+=a*np.exp(-t/dec)*np.sin(ph+.10*np.sin(2*np.pi*190*t)*np.exp(-t/.015))
        return y
    def left(bent=True):
        f=SA/4*(1+(.43*np.exp(-t/.041) if bent else .08*np.exp(-t/.06)))
        ph=2*np.pi*np.cumsum(f)/SR
        return (1.2*np.sin(ph)*np.exp(-t/.15)+.43*np.sin(2.05*ph+.1)*np.exp(-t/.085)+.22*np.sin(3.43*ph+.2)*np.exp(-t/.046)+.14*np.sin(5.1*ph)*np.exp(-t/.024))
    if kind=='tha':
        x=right([.07,.23,.55,.42,.31,.22,.21,.15,.08],[.022,.028,.021,.014,.013,.01,.009,.007,.006])
        x+=.31*filt(noise,800,8600)*np.exp(-t/.012)
    elif kind=='ki':
        x=right([.045,.24,.17,.42,.36,.19,.32,.13,.06],[.013,.028,.026,.024,.016,.011,.014,.009,.008],SA*1.007)
        x+=.21*filt(noise,1500,10000)*np.exp(-t/.009)
    elif kind=='nam':
        x=right([.57,.79,.52,.33,.15,.12,.07,.07,.02],[.13,.098,.077,.051,.035,.021,.018,.012,.007])
        x+=.22*filt(noise,1200,8200)*np.exp(-t/.008)
    elif kind=='dhin':
        x=right([.84,.77,.50,.33,.20,.14,.08,.05,.025],[.18,.15,.115,.07,.049,.035,.024,.018,.012])+ .38*left(False)
        x+=.26*filt(noise,950,7400)*np.exp(-t/.011)
    elif kind=='thom':
        x=left(True)+.24*right([.2,.4,.7,.25,.1,.06,.04,.03,.02],[.08,.04,.024,.02,.015,.01,.009,.008,.006])
        x+=.22*filt(noise,250,4600)*np.exp(-t/.013)
    else:
        x=left(True)+right([.95,.85,.58,.34,.23,.14,.08,.06,.025],[.22,.16,.13,.09,.06,.036,.027,.02,.012])
        x+=.30*filt(noise,700,7800)*np.exp(-t/.012)
    x=body_color(x,[170,370,870,1450,2700],[.32,.15,.21,.18,.18],q=4)
    x+=.11*np.tanh(2*x)
    return norm(x*env(t,.0009,.025))
# Ghatam cavity/shell resonances.
def ghatam(kind,seed=0):
    r=np.random.default_rng(seed); d=.3 if kind=='open' else .17; t=tt(d)
    x=np.zeros(len(t)); f=SA/2
    ratios=[1.0,2.46,4.05,6.22,8.41,12.37,16.51,20.13,27.2]
    if kind=='open': amps=[.87,.42,.38,.55,.42,.32,.16,.12,.04]; dec=[.10,.058,.045,.037,.026,.020,.013,.01,.007]
    else: amps=[.12,.25,.57,.45,.67,.40,.22,.19,.08]; dec=[.035,.035,.023,.022,.017,.014,.010,.008,.006]
    for a,dd,ra in zip(amps,dec,ratios):
        x+=a*np.sin(2*np.pi*f*ra*(1+r.uniform(-.01,.01))*t+r.uniform(-.2,.2))*np.exp(-t/dd)
    x+=.24*filt(r.normal(0,1,len(t)),1250,10600)*np.exp(-t/.006)
    x=body_color(x,[680,1630,2550,4400],[.10,.20,.24,.15],q=5)
    return norm(x*env(t,.0007,.017))
# Fixed lower Sa reed with dynamic mouth resonances.
def morsing(d,seed,accent=False):
    r=np.random.default_rng(seed);t=tt(d);f=SA/2; phase=2*np.pi*np.cumsum(f*(1+.012*np.exp(-t/.014))*np.ones(len(t)))/SR
    center1=520+(460 if accent else 290)*np.sin(np.pi*np.clip(t/(d*.85),0,1))**1.15
    center2=1550-470*np.sin(np.pi*np.clip(t/d,0,1))
    x=np.zeros(len(t))
    for k in range(1,44):
        fk=k*f
        a=(.21/k**.40 + 1.0*np.exp(-.5*((fk-center1)/180)**2)+.55*np.exp(-.5*((fk-center2)/300)**2)+.19*np.exp(-.5*((fk-2850)/500)**2))
        a*=np.exp(-t/(.17/(1+.035*k)))
        x+=a*np.sin(k*phase+r.uniform(-.20,.20))
    x+=.20*filt(r.normal(0,1,len(t)),1400,8000)*np.exp(-t/.004)
    return norm(filt(x,85,9000)*env(t,.0014,.020))
def reverb(stereo,wet=.20,seed=17):
    r=np.random.default_rng(seed); L=int(.73*SR); t=tt(.73);out=np.zeros_like(stereo)
    for ch in [0,1]:
        ir=np.zeros(L)
        for sec,amp in [(0.017,.33),(.031,.28),(.049,.23),(.073,.17),(.112,.13),(.159,.085)]:
            k=int((sec+(ch-.5)*.003)*SR);ir[k]+=amp
        diffuse=filt(r.normal(0,1,L),180,7200)*np.exp(-t/.135)*smooth(t/.028)
        diffuse*=.40/np.sqrt(np.sum(diffuse**2)+1e-10)
        ir+=diffuse
        out[:,ch]=sig.fftconvolve(stereo[:,ch],ir,mode='full')[:N]+.18*sig.fftconvolve(stereo[:,1-ch],ir,mode='full')[:N]
    return stereo+wet*out
def arrange(name, notes, times, bends, seed):
    buses={k:np.zeros((N,2)) for k in ['veena','strings','drone','mridangam','ghatam','morsing']}
    for j,(s,at,b) in enumerate(zip(notes,times,bends)):
        f=SA*2**(s/12); last=j==len(notes)-1
        dur=(3.95-at) if last else (.18 * (2 if j==3 else 1) + (.035 if j in (0,3,5) else 0))
        place(buses['veena'],veena(f,dur,b,False,last,seed+j),at,.75 if last else .64,-.12)
        place(buses['veena'],veena(f/2,dur,b*.72,True,last,seed+100+j),at+.008,.29 if last else .255,.22)
        if last:
            place(buses['strings'],strings(f,3.95-at,seed+404,.085,.68),at,.28,-.32)
    if name.startswith('Reet'):
        chords=[(0,[0,5,12],.89),(.86,[0,5,10],.94),(1.60,[0,5,12,17],2.35)]
    else:
        chords=[(0,[0,7,12],.86),(.84,[0,7,14],.90),(1.66,[0,7,12,16],2.29)]
    for j,(at,tones,dur) in enumerate(chords):
        for k,note in enumerate(tones):
            f=SA/2*2**(note/12)
            place(buses['strings'],strings(f,dur,seed+500+j*11+k,.055 if j<2 else .12,.25 if j<2 else .7),at,.092 if j<2 else .095,(-.57 if k%2==0 else .58))
    for j,(at,f) in enumerate([(0,SA/2),(.46,SA),(1.02,SA/2),(1.65,SA),(2.28,SA/2)]):
        place(buses['drone'],tanpura(f,min(1.6,4-at),seed+800+j),at,.095 if j!=3 else .12,(-.44 if j%2==0 else .42))
    base=[(0,'dheem','open',1.0),(.27,'nam','rim',.73),(.49,'thom','open',.87),(.72,'ki','rim',.70),(.91,'dhin','rim',.92),(1.17,'tha','rim',.73),(1.37,'nam','rim',.84),(1.62,'dheem','open',1.0)]
    ending=[]
    for i,start in enumerate([1.98,2.43,2.88]):
        for j,k in enumerate(['tha','ki','nam']):
            ending.append((start+j*.13,k,'rim' if j<2 else 'open',.80+.08*i+.04*j))
    ending.append((3.36,'final','open',1.12))
    for j,(at,kind,g,vel) in enumerate(base+ending):
        place(buses['mridangam'],mridangam(kind,seed+1000+j),at,.55*vel,-.20)
        place(buses['ghatam'],ghatam(g,seed+1100+j),at+(.011 if j%3!=0 else .002),.43*vel,.53)
        if j==len(base+ending)-1: m_at=at+.004
        else: m_at=at+(.042 if j%2==0 else .019)
        place(buses['morsing'],morsing(.19 if j<len(base) else .135,seed+1200+j,j%3==0),m_at,.31*vel,-.53)
    for j,at in enumerate([.135,.38,.61,1.06,1.48,1.82]):
        place(buses['ghatam'],ghatam('rim',seed+1300+j),at,.25,.51)
        place(buses['morsing'],morsing(.15,seed+1400+j),at+.018,.23,-.55)
    mix=reverb(buses['veena'],.22,seed)+reverb(buses['strings'],.27,seed+1)+reverb(buses['drone'],.19,seed+2)
    mix+=reverb(buses['mridangam'],.105,seed+3)+reverb(buses['ghatam'],.12,seed+4)+reverb(buses['morsing'],.09,seed+5)
    mix=sig.sosfilt(sig.butter(2,45,fs=SR,btype='highpass',output='sos'),mix,axis=0)
    peak=np.max(np.abs(mix),axis=1); win=int(.025*SR)
    powenv=np.sqrt(sig.fftconvolve(np.mean(mix**2,axis=1),np.ones(win)/win,mode='same').clip(1e-12))
    threshold=.25
    desired=np.minimum(1,(threshold/np.maximum(powenv,threshold))**.35)
    sm=sig.sosfilt(sig.butter(1,15,fs=SR,output='sos'),desired,zi=sig.sosfilt_zi(sig.butter(1,15,fs=SR,output='sos'))*desired[0])[0]
    mix*=sm[:,None]
    mix=np.tanh(mix*1.08)/1.08
    t=tt(DUR); mix*=smooth(t/.006)[:,None]*smooth((DUR-t)/.37)[:,None]
    mix*=.93/(np.max(np.abs(mix))+1e-12)
    tail_dur=.85
    tail=np.zeros((int(tail_dur*SR),2))
    for i,at in enumerate([.045,.355]):
        place(tail,morsing(.265 if i==0 else .30,seed+1600+i,True),at,.88 if i==0 else 1.,-.08 if i==0 else .08)
    tail_pad=np.zeros((N,2)); tail_pad[:len(tail)]=tail
    tail=reverb(tail_pad,.12,seed+5)[:len(tail)]
    tail=sig.sosfilt(sig.butter(2,45,fs=SR,btype='highpass',output='sos'),tail,axis=0)
    tail*=smooth((tail_dur-tt(tail_dur))/.16)[:,None]
    tail*=.58/(np.max(np.abs(tail))+1e-12)
    mix=np.concatenate([mix,tail])
    fname=OUT
    fname.parent.mkdir(parents=True,exist_ok=True)
    write(fname,SR,np.round(mix*32767).astype(np.int16))
    print(fname.name, 'duration',len(mix)/SR,'peak',round(20*np.log10(np.max(np.abs(mix))),2),'RMS',round(20*np.log10(rms(mix)),2),'stems rms dB', {k:round(20*np.log10(rms(v)),1) for k,v in buses.items()})
    for a,b in [(0,1.65),(1.98,3.48),(3.48,4.0)]:
        frag=mix[int(a*SR):int(b*SR)];print(a,b,round(20*np.log10(rms(frag)),1))
# 180 ms akshara. Silence at lead-only slots 2, 4, 8 and 11.
# Dha starts at slot 5 and occupies slots 5 and 6.
arrange('Kadanakutuhalam',[0,2,5,9,11,4,7,12],[.012+.18*i for i in [0,1,3,5,7,9,10,12]],[.05,.17,.12,.18,.20,.22,.10,.13],209)
