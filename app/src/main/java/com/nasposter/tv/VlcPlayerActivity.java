package com.nasposter.tv;

import android.net.Uri;
import android.view.View;

import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.interfaces.IMedia;
import org.videolan.libvlc.util.VLCVideoLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Player using the LibVLC software engine: FFmpeg audio decoding (DTS, DTS-HD MA, TrueHD, AC3, E-AC3, MLP, FLAC,
 * Opus…) to PCM, hardware video first unless "Forced software video decoding" is on, live audio/subtitle switching.
 * Remote keys, overlay, resume and next episode are shared with the v1 player in {@link BasePlayerActivity}.
 */
public final class VlcPlayerActivity extends BasePlayerActivity {

    private VLCVideoLayout videoLayout;
    private MediaPlayer mp;
    private boolean viewsAttached;
    private float buffering = 100f;
    private boolean ended;

    @Override protected int layoutRes() {
        return R.layout.activity_player_vlc;
    }

    @Override protected void bindEngine() {
        videoLayout = (VLCVideoLayout) findViewById(R.id.vlc_video);
        try {
            mp = new MediaPlayer(VlcEngine.get(this));
        } catch (Throwable t) {
            mp = null;
            return;
        }
        mp.setEventListener(new MediaPlayer.EventListener() {
            @Override public void onEvent(final MediaPlayer.Event e) {
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) handle(e);
                else h.post(new Runnable() {
                    @Override public void run() { handle(e); }
                });
            }
        });
        attachViews();
    }

    private void attachViews() {
        if (mp == null || viewsAttached) return;
        try {
            mp.attachViews(videoLayout, null, true, false);
            viewsAttached = true;
        } catch (Throwable ignored) {
            viewsAttached = false;
        }
    }

    private void handle(MediaPlayer.Event e) {
        if (isFinishing() || mp == null) return;
        switch (e.type) {
            case MediaPlayer.Event.Playing:
                if (!prepared) onEnginePrepared();
                loading.setVisibility(View.GONE);
                break;
            case MediaPlayer.Event.Buffering:
                buffering = e.getBuffering();
                loading.setVisibility(buffering < 100f ? View.VISIBLE : View.GONE);
                break;
            case MediaPlayer.Event.EndReached:
                if (!ended) {
                    ended = true;
                    onFinished();
                }
                break;
            case MediaPlayer.Event.EncounteredError:
                showErrorMessage(getString(R.string.err_vlc));
                break;
            case MediaPlayer.Event.ESAdded:
            case MediaPlayer.Event.ESDeleted:
            case MediaPlayer.Event.ESSelected:
                if (prepared) {
                    audioLabel = currentAudioName();
                    updateInfo();
                    RemoteBridge.avChange();
                }
                break;
            default:
                break;
        }
    }

    @Override protected void engineOpen(String url) {
        if (mp == null) {
            showErrorMessage(getString(R.string.err_vlc_load));
            return;
        }
        try {
            Media media = new Media(VlcEngine.get(this), Uri.parse(url));
            boolean forceSoftware = Features.isOn(this, Features.SOFTWARE_VIDEO);
            media.setHWDecoderEnabled(!forceSoftware, false);
            media.addOption(":network-caching=1500");
            mp.setMedia(media);
            media.release();
            mp.setEqualizer(VlcEngine.dialogueEqualizer());
            mp.play();
        } catch (Throwable t) {
            showErrorMessage(getString(R.string.err_vlc_load));
        }
    }

    @Override protected boolean engineIsPlaying() {
        return mp != null && !mp.isReleased() && mp.isPlaying();
    }

    @Override protected void enginePlay() {
        if (mp != null && !mp.isReleased()) mp.play();
    }

    @Override protected void enginePause() {
        if (mp != null && !mp.isReleased() && mp.isPlaying()) mp.pause();
    }

    @Override protected long enginePosition() {
        return mp == null || mp.isReleased() ? 0 : Math.max(0, mp.getTime());
    }

    @Override protected long engineDuration() {
        return mp == null || mp.isReleased() ? 0 : Math.max(0, mp.getLength());
    }

    @Override protected void engineSeek(long ms) {
        if (mp != null && !mp.isReleased()) mp.setTime(ms);
    }

    @Override protected int engineBufferPercent() {
        return (int) Math.max(0, Math.min(100, buffering));
    }

    @Override protected void engineStop() {
        if (mp == null || mp.isReleased()) return;
        mp.stop();
        if (viewsAttached) {
            mp.detachViews();
            viewsAttached = false;
        }
    }

    @Override protected String engineVideoSize() {
        try {
            IMedia.VideoTrack v = mp == null || mp.isReleased() ? null : mp.getCurrentVideoTrack();
            if (v != null && v.width > 0) return v.width + "x" + v.height;
        } catch (Throwable ignored) {
            // no video yet
        }
        return "";
    }

    @Override protected void onStart() {
        super.onStart();
        attachViews();
    }

    @Override protected void onStop() {
        super.onStop();
        if (mp != null && !mp.isReleased() && viewsAttached) {
            mp.detachViews();
            viewsAttached = false;
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (mp != null && !mp.isReleased()) {
            mp.setEventListener(null);
            mp.release();
        }
        mp = null;
    }

    // ------------------------------------------------------------------ audio tracks

    @Override public List<RemoteBridge.Track> audioTracks() {
        List<RemoteBridge.Track> out = new ArrayList<>();
        try {
            MediaPlayer.TrackDescription[] t = mp == null || mp.isReleased() ? null : mp.getAudioTracks();
            if (t != null) for (MediaPlayer.TrackDescription d : t) {
                if (d.id < 0) continue;                      // "Disable"
                out.add(new RemoteBridge.Track(d.id, d.name, languageOf(d.name), false));
            }
        } catch (Throwable ignored) {
            // no tracks yet
        }
        return out;
    }

    @Override public int currentAudio() {
        try {
            return mp == null || mp.isReleased() ? -1 : mp.getAudioTrack();
        } catch (Throwable t) {
            return -1;
        }
    }

    @Override protected boolean engineSelectAudio(int index) {
        try {
            return mp != null && !mp.isReleased() && mp.setAudioTrack(index);
        } catch (Throwable t) {
            return false;
        }
    }

    private String currentAudioName() {
        int cur = currentAudio();
        for (RemoteBridge.Track t : audioTracks()) if (t.index == cur) return t.name;
        return "";
    }

    /** "Track 1 - [English]" → "en". Unknown names give the bracket text, which still helps prefix matching. */
    static String languageOf(String name) {
        if (name == null) return null;
        int a = name.lastIndexOf('['), b = name.lastIndexOf(']');
        String l = (a >= 0 && b > a ? name.substring(a + 1, b) : name).trim().toLowerCase(Locale.ROOT);
        if (l.startsWith("chinese") || l.contains("中文") || l.startsWith("mandarin") || l.startsWith("chi") || l.startsWith("zho")) return "zh";
        if (l.startsWith("cantonese")) return "yue";
        if (l.startsWith("english") || l.equals("eng")) return "en";
        if (l.startsWith("japanese") || l.equals("jpn")) return "ja";
        if (l.startsWith("korean") || l.equals("kor")) return "ko";
        if (l.startsWith("french") || l.equals("fre") || l.equals("fra")) return "fr";
        if (l.startsWith("german") || l.equals("ger") || l.equals("deu")) return "de";
        if (l.startsWith("spanish") || l.equals("spa")) return "es";
        if (l.startsWith("russian") || l.equals("rus")) return "ru";
        return l;
    }

    // ------------------------------------------------------------------ subtitles (rendered by LibVLC, ASS styling kept)

    @Override protected void loadExternalSubtitles() {
        // LibVLC renders subtitles itself (with ASS styling); they are added as files once playback starts.
    }

    @Override protected void onEnginePrepared() {
        super.onEnginePrepared();
        loadExternal();
    }

    private void loadExternal() {
        final List<RemoteSession.Subtitle> subs = new ArrayList<>(externalSubtitles());
        if (subs.isEmpty()) return;
        final int wanted = requestedSubtitle();
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                for (int i = 0; i < subs.size(); i++) {
                    final int idx = i;
                    final File f;
                    try {
                        f = SubtitleLoader.toCacheFile(app, subs.get(i), i);
                    } catch (Throwable t) {
                        continue;
                    }
                    h.post(new Runnable() {
                        @Override public void run() { addSlave(f, idx == wanted); }
                    });
                }
            }
        }, "subtitle-load").start();
    }

    private void addSlave(File f, boolean select) {
        try {
            if (mp != null && !mp.isReleased()) mp.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(f), select);
        } catch (Throwable ignored) {
            // the subtitle is simply not offered
        }
    }

    @Override public List<RemoteBridge.Track> subtitleTracks() {
        List<RemoteBridge.Track> out = new ArrayList<>();
        try {
            MediaPlayer.TrackDescription[] t = mp == null || mp.isReleased() ? null : mp.getSpuTracks();
            if (t != null) for (MediaPlayer.TrackDescription d : t) {
                if (d.id < 0) continue;
                out.add(new RemoteBridge.Track(d.id, d.name, languageOf(d.name), false));
            }
        } catch (Throwable ignored) {
            // none
        }
        return out;
    }

    @Override public int currentSubtitle() {
        try {
            return mp == null || mp.isReleased() ? -1 : mp.getSpuTrack();
        } catch (Throwable t) {
            return -1;
        }
    }

    @Override public boolean subtitlesEnabled() {
        return currentSubtitle() >= 0;
    }

    @Override public boolean selectSubtitle(int index) {
        try {
            boolean ok = mp != null && !mp.isReleased() && mp.setSpuTrack(index);
            if (ok) RemoteBridge.avChange();
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override public void setSubtitlesEnabled(boolean on) {
        if (!on) {
            selectSubtitle(-1);
            return;
        }
        if (currentSubtitle() >= 0) return;
        List<RemoteBridge.Track> t = subtitleTracks();
        if (!t.isEmpty()) selectSubtitle(t.get(0).index);
    }

    /** Adds the subtitle as a file; its track id is only known once LibVLC reports it, so -1 is returned. */
    @Override public int addSubtitle(final RemoteSession.Subtitle s, final boolean select) {
        final android.content.Context app = getApplicationContext();
        final int n = (int) (System.currentTimeMillis() % 100000);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final File f = SubtitleLoader.toCacheFile(app, s, 1000 + n);
                    h.post(new Runnable() {
                        @Override public void run() { addSlave(f, select); }
                    });
                } catch (Throwable ignored) {
                    // not offered
                }
            }
        }, "subtitle-add").start();
        return -1;
    }

    @Override public long subtitleDelay() {
        return subDelay;
    }

    @Override public void setSubtitleDelay(long ms) {
        super.setSubtitleDelay(ms);
        try {
            if (mp != null && !mp.isReleased()) mp.setSpuDelay(subDelay * 1000L);   // microseconds
        } catch (Throwable ignored) {
            // unsupported
        }
    }
}
