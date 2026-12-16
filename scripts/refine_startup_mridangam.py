"""Overlay one compact ta-ri-ki-ta-tom on the approved final two pulses."""
import sys
import hashlib
import numpy as np
import scipy.signal as sig
from scipy.ndimage import minimum_filter1d, uniform_filter1d
from scipy.io.wavfile import read, write
from pathlib import Path

SOURCE_SHA = 'f158f7b1c97251ccad1f8251ad9f2ea681582b45b5a281fdbcde3d779f9944e4'


def enhance(source, target):
    assert hashlib.sha256(Path(source).read_bytes()).hexdigest() == SOURCE_SHA, 'Unexpected base audio'
    sr, pcm = read(source)
    assert sr == 48000 and pcm.dtype == np.int16 and pcm.shape == (232800, 2)
    sa = 293.6647679174
    tail = pcm[4*sr:].astype(np.float64) / 32768
    add = np.zeros_like(tail)

    def smooth(x):
        x = np.clip(x, 0, 1)
        return x*x*(3-2*x)

    def stroke(kind, seed):
        r = np.random.default_rng(seed)
        d = {'ta': .10, 'ri': .12, 'ki': .085, 'tom': .43}[kind]
        t = np.arange(int(d*sr))/sr
        # Loaded right membrane with near-harmonic resonances on the same Sa.
        ratios = [1,2.003,2.99,4.018,5.08,6.17,7.44,8.65,10.1]
        params = {
            'ta': ([.07,.23,.55,.42,.31,.22,.21,.15,.08],[.022,.028,.021,.014,.013,.010,.009,.007,.006],.30),
            'ri': ([.57,.79,.52,.33,.15,.12,.07,.07,.02],[.088,.065,.052,.041,.028,.019,.016,.010,.007],.20),
            'ki': ([.045,.24,.17,.42,.36,.19,.32,.13,.06],[.013,.028,.026,.024,.016,.011,.014,.009,.008],.22),
            'tom':([.95,.85,.58,.34,.23,.14,.08,.06,.025],[.22,.16,.13,.09,.06,.036,.027,.02,.012],.20)
        }
        amps, decays, noise = params[kind]
        x = np.zeros(len(t))
        for rat, a, dec in zip(ratios,amps,decays):
            phase=2*np.pi*sa*rat*t*(1+r.uniform(-.002,.002))
            x+=a*np.exp(-t/dec)*np.sin(phase+.10*np.sin(2*np.pi*190*t)*np.exp(-t/.015))
        if kind=='tom':
            # Bass membrane bends down toward Sa two octaves below the lead.
            f=sa/4*(1+.43*np.exp(-t/.041))
            ph=2*np.pi*np.cumsum(f)/sr
            x+=1.2*np.sin(ph)*np.exp(-t/.15)+.43*np.sin(2.05*ph+.1)*np.exp(-t/.085)+.22*np.sin(3.43*ph+.2)*np.exp(-t/.046)
        x+=noise*sig.sosfilt(sig.butter(2,[900,8400],fs=sr,btype='bandpass',output='sos'),r.normal(0,1,len(t)))*np.exp(-t/.009)
        for f,a in [(170,.25),(370,.12),(870,.18),(1450,.15),(2700,.14)]:
            b,c=sig.iirpeak(f,4,fs=sr)
            x+=a*sig.lfilter(b,c,x)
        x*=smooth(t/.0009)*smooth((t[-1]-t)/.023)
        return x/(np.max(np.abs(x))+1e-12)

    # The first original Ghum/Morsing pulse is at 4.045; the second is 310 ms later.
    # Four subdivisions bridge them, with the final Tom exactly on pulse two.
    for i,(kind,at,gain) in enumerate([
        ('ta',.045,.64),('ri',.1225,.608),('ki',.200,.576),('ta',.2775,.672),('tom',.355,.96)
    ]):
        x=stroke(kind,2701+i)
        pos=round(at*sr); size=min(len(x),len(add)-pos)
        p=-.18
        angle=(1+p)*np.pi/4
        add[pos:pos+size]+=gain*np.column_stack((x[:size]*np.cos(angle),x[:size]*np.sin(angle)))
    wet=add.copy()
    for delay,gain in [(.019,.09),(.036,.055),(.064,.025),(.103,.015)]:
        n=round(delay*sr); wet[n:]+=gain*add[:-n,::-1]
    t=np.arange(len(tail))/sr
    wet*=smooth((.85-t)/.11)[:,None]
    # Preserve the approved morsing/ghatam amplitudes. If necessary attenuate
    # ONLY the new drum layer, never the existing music, to avoid clipping.
    nonzero=np.abs(wet)>1e-10
    bound=np.where(wet>0,.96-tail,.96+tail)
    cap=np.ones_like(wet)
    cap[nonzero]=np.clip(bound[nonzero]/np.abs(wet[nonzero]),0,1)
    # Stereo-linked short lookahead limiting on the added layer only. A 6-ms
    # minimum window and 3-ms averaging keep gain below every sample's cap,
    # so isolated peaks don't reduce the entire rhythmic phrase.
    cap=np.min(cap,axis=1)
    scale=uniform_filter1d(minimum_filter1d(cap,size=289,mode='nearest'),size=145,mode='nearest')
    scale=np.clip(scale,0,1)
    mixed=tail+scale[:,None]*wet
    revised=pcm.copy()
    revised[4*sr:]=np.round(mixed*32768).astype(np.int16)
    assert np.array_equal(revised[:4*sr],pcm[:4*sr])
    assert np.max(np.abs(revised.astype(float)))<32767
    assert np.max(np.abs(revised[-48:].astype(float)))<328
    write(target,sr,revised)
    print('duration',len(revised)/sr,'peak dBFS',20*np.log10(np.max(np.abs(revised.astype(float)))/32768),'minimum drum gain',float(scale.min()),'effective drum gain vs previous',float(2*np.linalg.norm(scale[:,None]*wet)/np.linalg.norm(wet)),'first 4 s unchanged',np.array_equal(revised[:4*sr],pcm[:4*sr]))
    print('SHA256',hashlib.sha256(Path(target).read_bytes()).hexdigest())

if __name__=='__main__':
    enhance(sys.argv[1],sys.argv[2])
