package com.nasposter.tv;

import android.media.MediaPlayer;
import android.net.Uri;
import android.view.View;
import android.widget.VideoView;

import java.util.ArrayList;
import java.util.List;

/**
 * The v1 baseline player: the TV's own hardware decoders through {@code VideoView}/{@code MediaPlayer}.
 * Remote keys, overlay, resume and next episode are in {@link BasePlayerActivity}.
 */
public final class PlayerActivity extends BasePlayerActivity {

    private VideoView video;
    private MediaPlayer player;

    @Override protected int layoutRes() {
        return R.layout.activity_player;
    }

    @Override protected void bindEngine() {
        video = (VideoView) findViewById(R.id.video);
        video.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override public void onPrepared(MediaPlayer mp) {
                player = mp;
                mp.setOnSeekCompleteListener(new MediaPlayer.OnSeekCompleteListener() {
                    @Override public void onSeekComplete(MediaPlayer m) { loading.setVisibility(View.GONE); }
                });
                onEnginePrepared();
            }
        });
        video.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override public boolean onError(MediaPlayer mp, int what, int extra) {
                showError(what, extra);
                return true;
            }
        });
        video.setOnInfoListener(new MediaPlayer.OnInfoListener() {
            @Override public boolean onInfo(MediaPlayer mp, int what, int extra) {
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) loading.setVisibility(View.VISIBLE);
                else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) loading.setVisibility(View.GONE);
                return false;
            }
        });
        video.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override public void onCompletion(MediaPlayer mp) { onFinished(); }
        });
    }

    @Override protected void engineOpen(String url) {
        video.setVideoURI(Uri.parse(url));
        video.start();
    }

    @Override protected boolean engineIsPlaying() {
        return video.isPlaying();
    }

    @Override protected void enginePlay() {
        video.start();
    }

    @Override protected void enginePause() {
        video.pause();
    }

    @Override protected long enginePosition() {
        return video.getCurrentPosition();
    }

    @Override protected long engineDuration() {
        return video.getDuration();
    }

    @Override protected void engineSeek(long ms) {
        video.seekTo((int) ms);
    }

    @Override protected int engineBufferPercent() {
        return video.getBufferPercentage();
    }

    @Override protected void engineStop() {
        video.stopPlayback();
        player = null;
    }

    @Override protected String engineVideoSize() {
        try {
            if (player != null && player.getVideoWidth() > 0) return player.getVideoWidth() + "x" + player.getVideoHeight();
        } catch (RuntimeException ignored) {
            // player already released
        }
        return "";
    }

    // ------------------------------------------------------------------ audio tracks

    @Override public List<RemoteBridge.Track> audioTracks() {
        List<RemoteBridge.Track> out = new ArrayList<>();
        if (player == null) return out;
        try {
            MediaPlayer.TrackInfo[] ti = player.getTrackInfo();
            int n = 0;
            for (int i = 0; i < ti.length; i++) {
                if (ti[i].getTrackType() != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) continue;
                n++;
                String lang = ti[i].getLanguage();
                String label = getString(R.string.audio_track_n, n);
                if (lang != null && !lang.isEmpty() && !"und".equals(lang)) label += " (" + lang + ")";
                out.add(new RemoteBridge.Track(i, label, lang, false));
            }
        } catch (RuntimeException ignored) {
            // Some vendor players do not implement track info.
        }
        return out;
    }

    /** MediaPlayer on 4.4 cannot report the selected track; the first one plays until the user switches. */
    private int selectedAudio = -1;

    @Override public int currentAudio() {
        if (selectedAudio >= 0) return selectedAudio;
        List<RemoteBridge.Track> t = audioTracks();
        return t.isEmpty() ? -1 : t.get(0).index;
    }

    @Override protected boolean engineSelectAudio(int index) {
        if (player == null) return false;
        try {
            player.selectTrack(index);
            selectedAudio = index;
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void showError(int what, int extra) {
        int msg;
        switch (extra) {
            case -1010: msg = R.string.err_unsupported; break;     // MEDIA_ERROR_UNSUPPORTED
            case -1007: msg = R.string.err_malformed; break;       // MEDIA_ERROR_MALFORMED
            case -1004: msg = R.string.err_io; break;              // MEDIA_ERROR_IO
            case -110: msg = R.string.err_timeout; break;          // MEDIA_ERROR_TIMED_OUT
            default: msg = what == MediaPlayer.MEDIA_ERROR_SERVER_DIED ? R.string.err_server_died : R.string.err_generic;
        }
        showErrorMessage(getString(msg) + "\n\n(" + what + ", " + extra + ")");
    }
}
