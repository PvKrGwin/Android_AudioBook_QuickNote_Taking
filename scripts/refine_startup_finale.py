import sys
import numpy as np
import scipy.signal as sig
from scipy.io.wavfile import read, write
from pathlib import Path

def enhance_finale(source, target):
    rate, pcm = read(source)
    assert rate == 48000 and pcm.dtype == np.int16 and pcm.shape == (232800, 2)
    SR = rate
    SA = 293.6647679174
    tail = pcm[4*SR:].astype(np.float64) / 32768
    add = np.zeros_like(tail)
    def smooth(x):
        x = np.clip(x, 0, 1)
        return x*x*(3-2*x)
    def band(x, lo, hi):
        return sig.sosfilt(sig.butter(2,[lo,hi],fs=SR,btype='bandpass',output='sos'),x)
    def stereo(x,p):
        a=(p+1)*np.pi/4
        return np.column_stack((x*np.cos(a),x*np.sin(a)))
    def norm(x):
        return x/(np.max(np.abs(x))+1e-12)
    def place(x,at,gain,p):
        pos=int(round(at*SR)); length=min(len(x), len(add)-pos)
        if length>0: add[pos:pos+length] += gain*stereo(x[:length],p)
    def upper_morsing(d,seed):
        r=np.random.default_rng(seed); t=np.arange(int(d*SR))/SR
        f=SA
        phase=2*np.pi*np.cumsum(f*(1+.012*np.exp(-t/.014))*np.ones(len(t)))/SR
        center1=520+460*np.sin(np.pi*np.clip(t/(d*.85),0,1))**1.15
        center2=1550-470*np.sin(np.pi*np.clip(t/d,0,1))
        x=np.zeros(len(t))
        for k in range(1, min(44,int(11000/f))):
            fk=k*f
            a=.21/k**.40+np.exp(-.5*((fk-center1)/180)**2)+.55*np.exp(-.5*((fk-center2)/300)**2)+.19*np.exp(-.5*((fk-2850)/500)**2)
            a*=np.exp(-t/(.17/(1+.035*k)))
            x+=a*np.sin(k*phase+r.uniform(-.20,.20))
        x+=.13*band(r.normal(0,1,len(t)),1400,8000)*np.exp(-t/.004)
        return norm(band(x,85,9000)*smooth(t/.0014)*smooth((t[-1]-t)/.025))
    def ghum(d,seed):
        r=np.random.default_rng(seed); t=np.arange(int(d*SR))/SR
        # Open cavity/bass stroke; the soft low-frequency pressure release is
        # accompanied by shorter clay-shell resonances, not a second drum kit.
        f=SA/2
        phase=2*np.pi*np.cumsum(f*(1+.23*np.exp(-t/.034)))/SR
        x=1.05*np.sin(phase)*np.exp(-t/.135)
        x+=.35*np.sin(2.46*phase+.12)*np.exp(-t/.063)
        for ratio,a,dec in [(4.05,.26,.055),(6.22,.19,.037),(8.41,.10,.026),(12.37,.06,.02)]:
            x+=a*np.sin(2*np.pi*f*ratio*t+r.uniform(-.15,.15))*np.exp(-t/dec)
        x+=.12*band(r.normal(0,1,len(t)),500,4900)*np.exp(-t/.008)
        return norm(x*smooth(t/.0011)*smooth((t[-1]-t)/.035))
    for i,at in enumerate([.045,.355]):
        place(upper_morsing(.265 if i==0 else .30, 2409+i),at,.19 if i==0 else .22,.12 if i==0 else -.10)
        place(ghum(.38,2509+i),at,.34 if i==0 else .39,.07)
    # Short room reflections, keeping the final two accents clearly separated.
    wet=add.copy()
    for delay,gain in [(0.019,.10),(.036,.065),(.064,.037),(.103,.020)]:
        n=round(delay*SR)
        wet[n:]+=gain*add[:-n,::-1]
    t=np.arange(len(tail))/SR
    wet*=smooth((.85-t)/.12)[:,None]
    mixed=tail+wet
    peak=np.max(np.abs(mixed)); mixed *= min(1.,.88/max(peak,1e-12))
    revised=pcm.copy()
    revised[4*SR:]=np.round(np.clip(mixed,-1,1)*32768).astype(np.int16)
    assert np.array_equal(revised[:4*SR],pcm[:4*SR])
    write(target,SR,revised)
    print('duration',len(revised)/SR,'peak dBFS',20*np.log10(np.max(np.abs(revised.astype(float)))/32768),'first four seconds unchanged',np.array_equal(revised[:4*SR],pcm[:4*SR]))

if __name__ == '__main__':
    enhance_finale(sys.argv[1], sys.argv[2])
