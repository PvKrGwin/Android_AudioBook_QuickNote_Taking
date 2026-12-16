"""Extend only the final two-octave morsing stroke's decay by 200 ms.
The source is the approved 100 ms melodic-Sa extension with the louder drum
mix. The melodic part, ghatam and mridangam tracks are not time-stretched.
Reconstruct the original reed contribution and replace only its late release.
"""
import sys, hashlib
from pathlib import Path
import numpy as np
import scipy.signal as sig
from scipy.io.wavfile import read, write

SR=48000
SA=293.6647679174
SOURCE_SHA='b377995531ed15b07f3ff882d75c60b257374b5ddee546455b4ad352e0240e1e'

def tt(d): return np.arange(int(d*SR))/SR

def smooth(x):
    x=np.clip(x,0,1); return x*x*(3-2*x)

def norm(x): return x/(np.max(np.abs(x))+1e-12)

def filt(x,lo,hi):
    return sig.sosfilt(sig.butter(2,[lo,hi],fs=SR,btype='bandpass',output='sos'),x)

def hp(x): return sig.sosfilt(sig.butter(2,45,fs=SR,btype='highpass',output='sos'),x,axis=0)

def place(bus,x,at,gain,p):
    a=(p+1)*np.pi/4
    i=int(round(at*SR)); l=min(len(x),len(bus)-i)
    if l>0: bus[i:i+l]+=gain*np.column_stack((x[:l]*np.cos(a),x[:l]*np.sin(a)))

def reed(d,seed,upper=False,extension=0.):
    r=np.random.default_rng(seed); t=tt(d+extension)
    f=SA if upper else SA/2
    phase=2*np.pi*np.cumsum(f*(1+.012*np.exp(-t/.014))*np.ones(len(t)))/SR
    # Keep the first 200 ms of the final strike identical. Slow only its
    # envelope/formant movement, NOT the oscillating pitch or onset.
    start=.20
    u=t if not extension else np.where(t<=start,t,start+(t-start)*(d-start)/(d+extension-start))
    center1=520+460*np.sin(np.pi*np.clip(u/(d*.85),0,1))**1.15
    center2=1550-470*np.sin(np.pi*np.clip(u/d,0,1))
    x=np.zeros(len(t))
    for k in range(1,min(44,int(11000/f)) if upper else 44):
        fk=k*f
        a=(.21/k**.40+1.0*np.exp(-.5*((fk-center1)/180)**2)+.55*np.exp(-.5*((fk-center2)/300)**2)+.19*np.exp(-.5*((fk-2850)/500)**2))
        a*=np.exp(-u/(.17/(1+.035*k)))
        x+=a*np.sin(k*phase+r.uniform(-.20,.20))
    x+=(.13 if upper else .20)*filt(r.normal(0,1,len(t)),1400,8000)*np.exp(-t/.004)
    x=filt(x,85,9000)*smooth(t/.0014)*smooth((t[-1]-u-(extension if extension else 0.))/(.025 if upper else .020))
    return x

def lower_room(stereo):
    # Same deterministic room model used in the original 4-second arrangement.
    r=np.random.default_rng(214); L=int(.73*SR); t=tt(.73);out=np.zeros_like(stereo)
    for ch in [0,1]:
        ir=np.zeros(L)
        for sec,amp in [(0.017,.33),(.031,.28),(.049,.23),(.073,.17),(.112,.13),(.159,.085)]:
            k=int((sec+(ch-.5)*.003)*SR);ir[k]+=amp
        diffuse=filt(r.normal(0,1,L),180,7200)*np.exp(-t/.135)*smooth(t/.028)
        diffuse*=.40/np.sqrt(np.sum(diffuse**2)+1e-10)
        ir+=diffuse
        out[:,ch]=sig.fftconvolve(stereo[:,ch],ir,mode='full')[:len(stereo)]+.18*sig.fftconvolve(stereo[:,1-ch],ir,mode='full')[:len(stereo)]
    return stereo+.12*out

def upper_room(add):
    wet=add.copy()
    for delay,gain in [(0.019,.10),(.036,.065),(.064,.037),(.103,.020)]:
        n=round(delay*SR);wet[n:]+=gain*add[:-n,::-1]
    return wet

def ghum(d,seed):
    r=np.random.default_rng(seed);t=tt(d);f=SA/2
    phase=2*np.pi*np.cumsum(f*(1+.23*np.exp(-t/.034)))/SR
    x=1.05*np.sin(phase)*np.exp(-t/.135)
    x+=.35*np.sin(2.46*phase+.12)*np.exp(-t/.063)
    for ratio,a,dec in [(4.05,.26,.055),(6.22,.19,.037),(8.41,.10,.026),(12.37,.06,.02)]:
        x+=a*np.sin(2*np.pi*f*ratio*t+r.uniform(-.15,.15))*np.exp(-t/dec)
    x+=.12*filt(r.normal(0,1,len(t)),500,4900)*np.exp(-t/.008)
    return norm(x*smooth(t/.0011)*smooth((t[-1]-t)/.035))

def make_delta():
    length=.85; new_length=1.05
    N=round(length*SR); NN=round(new_length*SR)
    orig_lower=np.zeros((N,2)); orig_last=np.zeros_like(orig_lower)
    new_last=np.zeros((NN,2))
    for i,at in enumerate([.045,.355]):
        dur=.265 if i==0 else .30
        x=reed(dur,1809+i); peak=np.max(np.abs(x))+1e-12
        place(orig_lower,x/peak,at,.88 if i==0 else 1.,-.08 if i==0 else .08)
        if i==1:
            place(orig_last,x/peak,at,1.,.08)
            place(new_last,reed(dur,1810,extension=.2)/peak,at,1.,.08)
    # Match original reverb FFT sizing (padded to four seconds), then apply
    # the original normalization constant to BOTH the old and extended stem.
    def low_process(x,d):
        padded=np.zeros((4*SR,2));padded[:len(x)]=x
        wet=hp(lower_room(padded)[:len(x)])
        return wet*smooth((d-tt(d))/.16)[:,None]
    lower=low_process(orig_lower,length)
    gain=.58/(np.max(np.abs(lower))+1e-12)
    lower*=gain
    old_low=low_process(orig_last,length)*gain
    new_low=low_process(new_last,new_length)*gain
    # Match original Ghatam-finale mix, including its shared peak protection.
    add=np.zeros((N,2)); upper_old=np.zeros_like(add); upper_new=np.zeros((NN,2))
    for i,at in enumerate([.045,.355]):
        dur=.265 if i==0 else .30
        x=reed(dur,2409+i,upper=True); peak=np.max(np.abs(x))+1e-12
        g=.19 if i==0 else .22; p=.12 if i==0 else -.10
        place(add,x/peak,at,g,p)
        place(add,ghum(.38,2509+i),at,.34 if i==0 else .39,.07)
        if i==1:
            place(upper_old,x/peak,at,g,p)
            place(upper_new,reed(dur,2410,upper=True,extension=.2)/peak,at,g,p)
    def up_process(x,d): return upper_room(x)*smooth((d-tt(d))/.12)[:,None]
    # Original renderer quantized the lower reed before adding Ghatam/upper reed.
    quant_lower=np.round(lower*32767).astype(np.int16).astype(np.float64)/32768
    prev_mix=quant_lower+up_process(add,length)
    mix_gain=min(1.,.88/max(np.max(np.abs(prev_mix)),1e-12))
    old=(old_low*32767/32768+up_process(upper_old,length))*mix_gain
    new=(new_low*32767/32768+up_process(upper_new,new_length))*mix_gain
    delta=new-np.pad(old,((0,NN-N),(0,0)))
    # No changes to the first two attacks. Begin the correction just after
    # the unchanged first 200 ms of the final stroke; smoothly join.
    delta*=smooth((tt(new_length)-(.355+.20))/.025)[:,None]
    return delta, quant_lower, np.round(prev_mix*mix_gain*32768).astype(np.int16)

def extend(source,target):
    assert hashlib.sha256(Path(source).read_bytes()).hexdigest()==SOURCE_SHA, 'Unexpected source cue'
    sr,pcm=read(source)
    assert sr==SR and pcm.dtype==np.int16 and pcm.shape==(237600,2)
    delta,_,_=make_delta()
    start=round(4.1*SR)
    tail=np.pad(pcm[start:].astype(np.float64)/32768,((0,9600),(0,0)))
    assert delta.shape==tail.shape
    # Apply only the new reed delta. Preserve the existing ghatam/drum
    # waveforms, with no change in timing or overall level.
    nonzero=np.abs(delta)>1e-10
    bound=np.where(delta>0,.97-tail,.97+tail)
    scale=min(1.,np.min(bound[nonzero]/np.abs(delta[nonzero])))
    mixed=tail+delta*scale
    revised=np.concatenate([pcm[:start],np.round(mixed*32768).astype(np.int16)])
    assert revised.shape==(247200,2)
    assert np.array_equal(revised[:start+round(.555*SR)],pcm[:start+round(.555*SR)])
    assert np.max(np.abs(revised.astype(float)))<32767
    assert np.max(np.abs(revised[-48:].astype(float)))<328
    write(target,sr,revised)
    print('Duration',len(revised)/sr,'peak dBFS',20*np.log10(np.max(np.abs(revised.astype(float)))/32768),'reed delta gain',scale,'unchanged tonal and percussion onsets')
    print('SHA256',hashlib.sha256(Path(target).read_bytes()).hexdigest())

if __name__=='__main__': extend(sys.argv[1],sys.argv[2])
