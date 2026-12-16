"""Extend the approved melodic Sa release by exactly 200 additional ms, before the coda.
A locally phase-aligned, stereo overlap splice repeats only the decaying
sustain (no percussion onsets). The entire coda retains its beat spacing.
"""
import sys
import hashlib
from pathlib import Path
import numpy as np
from scipy.io.wavfile import read, write

SOURCE_SHA = 'b377995531ed15b07f3ff882d75c60b257374b5ddee546455b4ad352e0240e1e'


def extend_sa(source, target):
    assert hashlib.sha256(Path(source).read_bytes()).hexdigest() == SOURCE_SHA, 'Unexpected source cue'
    sr, pcm = read(source)
    assert sr == 48000 and pcm.dtype == np.int16 and pcm.shape == (237600, 2)
    # The final rhythmic hit is at 3.36 s. Choose the smooth, pitched
    # release well after its onset, where the final Sa dominates.
    x = pcm[:round(4.1*sr)].astype(np.float64)/32768
    cut = round(3.745*sr)
    L = round(.200*sr)
    ov = round(.024*sr)
    # Match the stereo waveform at both joins; look around the late
    # sustain, not around the drum hit. Select the same source interval
    # in both channels to preserve stereo phase.
    before = x[cut-ov:cut]
    after = x[cut:cut+ov]
    w = np.sin(np.linspace(0,np.pi,ov))**2
    def similarity(a,b):
        dot = np.sum(a*b*w[:,None])
        den = np.sqrt(np.sum(a*a*w[:,None])*np.sum(b*b*w[:,None]))
        return dot/max(den,1e-12)
    best = None
    for a in range(round(3.555*sr),round(3.675*sr)):
        part = x[a:a+L+2*ov]
        if len(part) != L+2*ov:
            continue
        score = similarity(before,part[:ov])+similarity(after,part[-ov:])
        if best is None or score > best[0]: best = (score,a)
    score,a = best
    part=x[a:a+L+2*ov].copy()
    # Align endpoint energy so the short inserted sustain does not swell
    # or suddenly drop. Interpolate the gain smoothly across the insert.
    def rms(y): return np.sqrt(np.mean(y*y)+1e-20)
    g0=rms(before)/rms(part[:ov]); g1=rms(after)/rms(part[-ov:])
    gain=np.exp(np.linspace(np.log(g0),np.log(g1),len(part)))
    part*=gain[:,None]
    fade=.5-.5*np.cos(np.linspace(0,np.pi,ov))
    part[:ov]=before*(1-fade[:,None])+part[:ov]*fade[:,None]
    part[-ov:]=part[-ov:]*(1-fade[:,None])+after*fade[:,None]
    mid=np.round(part*32768).astype(np.int16)
    assert np.max(np.abs(part)) < .98
    revised=np.concatenate([pcm[:cut-ov],mid,pcm[cut+ov:]])
    assert len(revised)==len(pcm)+L
    assert np.array_equal(revised[:cut-ov],pcm[:cut-ov])
    assert np.array_equal(revised[round(4.3*sr):],pcm[round(4.1*sr):])
    assert np.max(np.abs(revised.astype(np.float64)))<32767
    assert np.max(np.abs(revised[-48:].astype(np.float64)))<328
    write(target,sr,revised)
    print('Duration',len(revised)/sr,'peak dBFS',20*np.log10(np.max(np.abs(revised.astype(float)))/32768),'alignment',round(score,3),'splice source',a/sr,'coda unchanged after shift')
    print('SHA256',hashlib.sha256(Path(target).read_bytes()).hexdigest())

if __name__=='__main__':
    extend_sa(sys.argv[1],sys.argv[2])
