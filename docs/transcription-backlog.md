# Transcription backlog

Android Home shows the transcription backlog in the Scrib card. The counts use
all saved audio recordings, including recordings retained only in Topics and
recordings whose audio is currently stored only in the cloud. A recording is
counted once.

| Count | Meaning |
| --- | --- |
| Failed | A failed or timed-out transcription |
| Pending from PC | A Windows PC recording with pending, queued or transcribing status |
| Other pending | The same unfinished statuses for recordings from other devices |
| Queued / Transcribing | Progress within the pending counts, rather than additional recordings |
| Scrib setup needed | Scrib has not been enabled or its model needs setup |
| No speech detected | The previous attempt returned no usable transcript |
| Waiting for audio download | Unfinished recordings whose original audio is not currently local |

**Automatically retry failed transcriptions** is enabled by default, but Scrib
must already have been approved through **Enable Scrib transcription**. The app
collects eligible jobs when Home opens, after note refresh/sync, and after queue
status changes. Automatic failure retries wait 1, 5 and 30 minutes and stop
after three attempts. These checks run while the app is open; reopening resumes
from persisted note status and retry information.

Turning this option off preserves ordinary recovery of locally available pending
recordings. It disables automatic failure retries and automatic audio downloads.

**Process failed and pending now** collects the backlog immediately, including
setup-blocked and no-speech recordings after their underlying issue is fixed.
It bypasses automatic retry delays for that request and does not restart a job
that is already active or queued. Completed recordings, typed notes, and
transcriptions explicitly stopped by the user are excluded. The individual
note's Retry transcription action remains available.

Scrib processes one recording at a time. Cloud-only audio is restored to its
original recording path before admission, using the existing connection,
storage and integrity checks. Failed downloads also use bounded retry delays.
Cloud review or an in-progress restore defers the queue. Before replacing or
importing a snapshot, the app cancels old transcription callbacks and waits for
old backlog downloads to finish; it then reads the installed snapshot afresh.
