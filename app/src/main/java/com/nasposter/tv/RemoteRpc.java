package com.nasposter.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * JSON-RPC method dispatcher of the remote receiver (PROTOCOL.md §2.6). Player and UI work runs on the main thread;
 * every failure becomes a JSON-RPC error, never an exception that reaches the server thread.
 */
final class RemoteRpc {

    /** Per-connection state. */
    static final class Client {
        volatile boolean authed;
    }

    private static final long MAIN_TIMEOUT_MS = 20_000;
    private static final long OPEN_GAP_MS = 1_200;

    private final Context app;
    private final RemotePairing pairing;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final RemoteServer server;
    private long lastOpen;
    private boolean muted;

    RemoteRpc(Context app, RemotePairing pairing, RemoteServer server) {
        this.app = app;
        this.pairing = pairing;
        this.server = server;
    }

    // ------------------------------------------------------------------ envelope

    /** Handles one request text; returns the response text, or null for a notification. Never throws. */
    String handle(String text, Client client, String bearer) {
        Object id = null;
        try {
            Object parsed;
            try {
                parsed = new org.json.JSONTokener(text).nextValue();
            } catch (Throwable t) {
                return error(null, RpcParams.PARSE_ERROR, "Parse error");
            }
            if (!(parsed instanceof JSONObject)) return error(null, RpcParams.INVALID_REQUEST, "Batches are not supported");
            JSONObject req = (JSONObject) parsed;
            id = req.opt("id");
            Object method = req.opt("method");
            if (!"2.0".equals(req.opt("jsonrpc")) || !(method instanceof String)) {
                return error(id, RpcParams.INVALID_REQUEST, "Invalid request");
            }
            Object params = req.opt("params");
            JSONObject p = params instanceof JSONObject ? (JSONObject) params : new JSONObject();
            Object result = dispatch((String) method, p, client, bearer);
            if (id == null) return null;
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString();
        } catch (RpcParams.RpcException e) {
            return error(id, e.code, e.reason);
        } catch (Throwable t) {
            return error(id, RpcParams.INTERNAL_ERROR, String.valueOf(t.getMessage()));
        }
    }

    static String error(Object id, int code, String message) {
        try {
            JSONObject err = new JSONObject().put("code", code).put("message", message == null ? "" : message);
            if (message != null) err.put("data", new JSONObject().put("reason", message));
            return new JSONObject().put("jsonrpc", "2.0").put("id", id == null ? JSONObject.NULL : id).put("error", err).toString();
        } catch (Throwable t) {
            return "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32603,\"message\":\"internal\"}}";
        }
    }

    private Object dispatch(String method, final JSONObject p, Client client, String bearer) throws Exception {
        // Methods allowed without pairing.
        switch (method) {
            case "JSONRPC.Ping": return "pong";
            case "JSONRPC.Version":
                return new JSONObject().put("version", new JSONObject().put("major", 1).put("minor", 0).put("patch", 0));
            case "Silvra.GetInfo": return info(client.authed || pairing.isValid(bearer));
            case "Silvra.Pair": return pair(p);
            case "Silvra.Auth":
                if (!pairing.isValid(p.optString("token", ""))) throw new RpcParams.RpcException(RpcParams.NOT_PAIRED, "Invalid token");
                client.authed = true;
                return "OK";
            default:
                break;
        }
        if (!client.authed && !pairing.isValid(bearer)) throw new RpcParams.RpcException(RpcParams.NOT_PAIRED, "Not paired");

        switch (method) {
            case "Player.Open": return open(p);
            case "Player.GetActivePlayers":
                return onMain(new Callable<Object>() {
                    @Override public Object call() throws Exception {
                        JSONArray a = new JSONArray();
                        if (RemoteBridge.current() != null) a.put(new JSONObject().put("playerid", 1).put("type", "video"));
                        return a;
                    }
                });
            case "Application.GetProperties": return applicationProperties(p);
            case "Application.SetVolume": return setVolume(p);
            case "Application.SetMute": return setMute(p);
            default:
                break;
        }
        if ("Input.SendText".equals(method)) return sendText(p);
        if (method.startsWith("Input.")) return input(method);
        if (method.startsWith("Player.")) return player(method, p);
        throw new RpcParams.RpcException(RpcParams.METHOD_NOT_FOUND, "Method not found: " + method);
    }

    // ------------------------------------------------------------------ session / pairing

    private JSONObject info(boolean paired) throws Exception {
        JSONObject f = new JSONObject()
                .put("alist", Features.isOn(app, Features.ALIST))
                .put("ffmpegAudio", Features.isOn(app, Features.FFMPEG_AUDIO))
                .put("softwareVideo", Features.isOn(app, Features.SOFTWARE_VIDEO))
                .put("passthrough", false)
                .put("readDirectoryConfig", Features.isOn(app, Features.READ_DIR_CONFIG));
        JSONObject o = new JSONObject()
                .put("app", "tv-legacy")
                .put("appName", app.getString(R.string.app_name))
                .put("version", BuildConfig.VERSION_NAME)
                .put("deviceId", pairing.deviceId())
                .put("deviceName", RemoteService.deviceName(app))
                .put("proto", 1)
                .put("paired", paired)
                .put("features", f);
        if (volumeFixed()) o.put("fixedVolume", true);
        return o;
    }

    private JSONObject pair(JSONObject p) throws Exception {
        String clientId = p.optString("clientId", "");
        String clientName = p.optString("clientName", "");
        if (clientId.isEmpty() || clientId.length() > 128) throw new RpcParams.RpcException(RpcParams.INVALID_PARAMS, "clientId is required");
        String code = p.optString("code", "");
        try {
            if (code.isEmpty()) {
                final String shown = pairing.startPairing(clientId);
                final String name = clientName.length() > 64 ? clientName.substring(0, 64) : clientName;
                main.post(new Runnable() {
                    @Override public void run() { PairCodeActivity.show(app, shown, name); }
                });
                server.broadcast("Silvra.OnPairingRequest", new JSONObject().put("clientName", name));
                return new JSONObject().put("status", "code_required");
            }
            String token = pairing.finishPairing(clientId, clientName, code);
            main.post(new Runnable() {
                @Override public void run() { PairCodeActivity.dismiss(); }
            });
            return new JSONObject().put("status", "paired").put("token", token);
        } catch (RemotePairing.PairingException e) {
            throw new RpcParams.RpcException(e.code, e.getMessage());
        }
    }

    // ------------------------------------------------------------------ playback launch

    private Object open(JSONObject p) throws Exception {
        final RemoteSession s = RpcParams.parseOpen(p);
        for (RemoteSession.Item it : s.queue) {
            try {
                RemotePlayback.validate(app, it);
            } catch (RemotePlayback.SourceNotConfiguredException e) {
                throw new RpcParams.RpcException(RpcParams.SOURCE_NOT_CONFIGURED, e.getMessage());
            } catch (RemotePlayback.UnsupportedUrlException e) {
                throw new RpcParams.RpcException(RpcParams.UNSUPPORTED_URL, e.getMessage());
            }
        }
        synchronized (this) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastOpen < OPEN_GAP_MS) throw new RpcParams.RpcException(RpcParams.BUSY, "Still opening the previous video");
            lastOpen = now;
        }
        return onMain(new Callable<Object>() {
            @Override public Object call() {
                RemoteBridge.Player current = RemoteBridge.current();
                if (current != null) current.stopPlayback();    // frees the decoder before the next player starts
                RemoteSession.setCurrent(s);
                RemotePlayback.startRemote(app);
                return "OK";
            }
        });
    }

    // ------------------------------------------------------------------ player commands

    private Object player(final String method, final JSONObject p) throws Exception {
        return onMain(new Callable<Object>() {
            @Override public Object call() throws Exception {
                RemoteBridge.Player pl = RemoteBridge.current();
                if (pl == null) throw new RpcParams.RpcException(RpcParams.NO_ACTIVE_PLAYER, "Nothing is playing");
                switch (method) {
                    case "Player.PlayPause": {
                        Object play = p.opt("play");
                        boolean target = play instanceof Boolean ? (Boolean) play : !pl.isPlaying();
                        pl.setPlaying(target);
                        return new JSONObject().put("speed", target ? 1 : 0);
                    }
                    case "Player.Stop":
                        pl.stopPlayback();
                        return "OK";
                    case "Player.Seek": {
                        if (!pl.isPrepared()) throw new RpcParams.RpcException(RpcParams.BUSY, "Still loading");
                        long target = RpcParams.seekTarget(p.opt("value"), pl.position(), pl.duration());
                        pl.seekTo(target);
                        long dur = pl.duration();
                        return new JSONObject().put("time", RpcParams.time(target)).put("totaltime", RpcParams.time(dur))
                                .put("percentage", dur > 0 ? target * 100.0 / dur : 0);
                    }
                    case "Player.GoTo": {
                        int idx = RpcParams.resolveIndex(p.opt("to"), pl.queuePosition(), pl.queueLength(), "queue entry");
                        if (!pl.goTo(idx)) throw new RpcParams.RpcException(RpcParams.INVALID_PARAMS, "No such queue entry");
                        return "OK";
                    }
                    case "Player.GetItem": return itemJson(pl);
                    case "Player.GetProperties": return properties(pl, p.optJSONArray("properties"));
                    case "Player.SetAudioStream": {
                        List<RemoteBridge.Track> tracks = pl.audioTracks();
                        int cur = indexOf(tracks, pl.currentAudio());
                        Object stream = p.opt("stream");
                        int pos = stream instanceof Number ? indexOf(tracks, ((Number) stream).intValue())
                                : RpcParams.resolveIndex(stream, Math.max(cur, 0), tracks.size(), "audio stream");
                        if (pos < 0 || !pl.selectAudio(tracks.get(pos).index)) {
                            throw new RpcParams.RpcException(RpcParams.INVALID_PARAMS, "No such audio stream");
                        }
                        return "OK";
                    }
                    case "Player.SetSubtitle": return setSubtitle(pl, p);
                    case "Player.AddSubtitle": {
                        JSONObject s = p.optJSONObject("subtitle");
                        RemoteSession.Subtitle sub = s == null ? null : RpcParams.parseSubtitle(s);
                        if (sub == null) throw new RpcParams.RpcException(RpcParams.INVALID_PARAMS, "subtitle needs url or data");
                        return new JSONObject().put("index", pl.addSubtitle(sub, p.optBoolean("select", true)));
                    }
                    case "Player.SetSubtitleDelay":
                        pl.setSubtitleDelay(p.optLong("delay", 0));
                        server.broadcast("Player.OnPropertyChanged",
                                new JSONObject().put("property", new JSONObject().put("subtitledelay", pl.subtitleDelay())));
                        return "OK";
                    default:
                        throw new RpcParams.RpcException(RpcParams.METHOD_NOT_FOUND, "Method not found: " + method);
                }
            }
        });
    }

    private static int indexOf(List<RemoteBridge.Track> tracks, int trackIndex) {
        for (int i = 0; i < tracks.size(); i++) if (tracks.get(i).index == trackIndex) return i;
        return -1;
    }

    private Object setSubtitle(RemoteBridge.Player pl, JSONObject p) throws Exception {
        Object s = p.opt("subtitle");
        if (s == null && p.has("enable")) {                     // {"enable": bool} alone toggles subtitles
            pl.setSubtitlesEnabled(p.optBoolean("enable", true));
            return "OK";
        }
        if ("off".equals(s)) {
            pl.setSubtitlesEnabled(false);
            return "OK";
        }
        if ("on".equals(s)) {
            pl.setSubtitlesEnabled(true);
            return "OK";
        }
        List<RemoteBridge.Track> tracks = pl.subtitleTracks();
        if (tracks.isEmpty()) throw new RpcParams.RpcException(RpcParams.INVALID_PARAMS, "No subtitles");
        int pos;
        if (s instanceof Number) {
            pos = indexOf(tracks, ((Number) s).intValue());
            if (pos < 0) throw new RpcParams.RpcException(RpcParams.INVALID_PARAMS, "No such subtitle");
        } else {
            pos = RpcParams.resolveIndex(s, Math.max(indexOf(tracks, pl.currentSubtitle()), 0), tracks.size(), "subtitle");
        }
        if (!pl.selectSubtitle(tracks.get(pos).index)) throw new RpcParams.RpcException(RpcParams.INVALID_PARAMS, "No such subtitle");
        if (p.has("enable")) pl.setSubtitlesEnabled(p.optBoolean("enable", true));
        return "OK";
    }

    static JSONObject itemJson(RemoteBridge.Player pl) throws Exception {
        String title = pl.title();
        String label = pl.episodeLabel();
        JSONObject art = new JSONObject();
        if (pl.posterUrl() != null) art.put("poster", pl.posterUrl());
        JSONObject item = new JSONObject()
                .put("type", pl.isEpisode() ? "episode" : "movie")
                .put("label", label == null ? String.valueOf(title) : title + " · " + label)
                .put("title", title == null ? "" : title)
                .put("art", art)
                .put("silvra", new JSONObject()
                        .put("episodeLabel", label == null ? JSONObject.NULL : label)
                        .put("position", pl.queuePosition())
                        .put("queueLength", pl.queueLength()));
        return new JSONObject().put("item", item);
    }

    static JSONObject properties(RemoteBridge.Player pl, JSONArray wanted) throws Exception {
        JSONObject o = new JSONObject();
        if (wanted == null) return o;
        long pos = pl.position(), dur = pl.duration();
        for (int i = 0; i < wanted.length(); i++) {
            String k = wanted.optString(i);
            switch (k) {
                case "time": o.put(k, RpcParams.time(pos)); break;
                case "totaltime": o.put(k, RpcParams.time(dur)); break;
                case "percentage": o.put(k, dur > 0 ? pos * 100.0 / dur : 0); break;
                case "speed": o.put(k, pl.isPlaying() ? 1 : 0); break;
                case "canseek": o.put(k, pl.isPrepared() && dur > 0); break;
                case "position": o.put(k, pl.queuePosition()); break;
                case "audiostreams": o.put(k, tracksJson(pl.audioTracks(), false)); break;
                case "currentaudiostream": o.put(k, currentTrack(pl.audioTracks(), pl.currentAudio(), false)); break;
                case "subtitles": o.put(k, tracksJson(pl.subtitleTracks(), true)); break;
                case "currentsubtitle": o.put(k, currentTrack(pl.subtitleTracks(), pl.currentSubtitle(), true)); break;
                case "subtitleenabled": o.put(k, pl.subtitlesEnabled()); break;
                case "subtitledelay": o.put(k, pl.subtitleDelay()); break;
                default: break;   // unknown keys are ignored
            }
        }
        return o;
    }

    private static JSONArray tracksJson(List<RemoteBridge.Track> tracks, boolean subtitle) throws Exception {
        JSONArray a = new JSONArray();
        for (RemoteBridge.Track t : tracks) a.put(trackJson(t, subtitle));
        return a;
    }

    private static Object currentTrack(List<RemoteBridge.Track> tracks, int index, boolean subtitle) throws Exception {
        for (RemoteBridge.Track t : tracks) if (t.index == index) return trackJson(t, subtitle);
        return new JSONObject();
    }

    private static JSONObject trackJson(RemoteBridge.Track t, boolean subtitle) throws Exception {
        JSONObject o = new JSONObject().put("index", t.index).put("name", t.name == null ? "" : t.name)
                .put("language", t.language == null ? "" : t.language);
        if (subtitle) o.put("external", t.external);
        return o;
    }

    // ------------------------------------------------------------------ volume

    private AudioManager audio() {
        return (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
    }

    private boolean volumeFixed() {
        try {
            return Build.VERSION.SDK_INT >= 21 && audio().isVolumeFixed();
        } catch (Throwable t) {
            return false;
        }
    }

    private int volumePercent() {
        AudioManager am = audio();
        int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        return Math.round(am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max);
    }

    private Object applicationProperties(JSONObject p) throws Exception {
        JSONArray wanted = p.optJSONArray("properties");
        JSONObject o = new JSONObject();
        if (wanted == null) return o;
        for (int i = 0; i < wanted.length(); i++) {
            String k = wanted.optString(i);
            switch (k) {
                case "volume": o.put(k, volumePercent()); break;
                case "muted": o.put(k, muted); break;
                case "name": o.put(k, app.getString(R.string.app_name)); break;
                case "version": o.put(k, BuildConfig.VERSION_NAME); break;
                default: break;
            }
        }
        return o;
    }

    private Object setVolume(JSONObject p) throws Exception {
        AudioManager am = audio();
        int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        Object v = p.opt("volume");
        int target;
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        if ("increment".equals(v)) target = Math.min(max, cur + 1);
        else if ("decrement".equals(v)) target = Math.max(0, cur - 1);
        else if (v instanceof Number) target = Math.round(Math.max(0, Math.min(100, ((Number) v).intValue())) * max / 100f);
        else throw new RpcParams.RpcException(RpcParams.INVALID_PARAMS, "volume must be 0-100, increment or decrement");
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI);
        int now = volumePercent();
        server.broadcast("Application.OnVolumeChanged", new JSONObject().put("volume", now).put("muted", muted));
        return now;
    }

    @SuppressWarnings("deprecation")
    private Object setMute(JSONObject p) throws Exception {
        Object m = p.opt("mute");
        boolean target = m instanceof Boolean ? (Boolean) m : !muted;
        audio().setStreamMute(AudioManager.STREAM_MUSIC, target);
        muted = target;
        server.broadcast("Application.OnVolumeChanged", new JSONObject().put("volume", volumePercent()).put("muted", muted));
        return muted;
    }

    // ------------------------------------------------------------------ text from the phone keyboard

    /**
     * Input.SendText: writes the phone's text into the TvEditText that has focus (browse or edit state, no OK needed)
     * and commits it. Result {@code {"filled": true, "saved": bool, "field": "<hint>"}}; -32010 when no field has focus.
     */
    private Object sendText(JSONObject p) throws Exception {
        if (!p.has("text")) throw new RpcParams.RpcException(RpcParams.INVALID_PARAMS, "text is required");
        String raw = p.optString("text", "");
        int end = raw.length();
        while (end > 0 && (raw.charAt(end - 1) == '\n' || raw.charAt(end - 1) == '\r')) end--;
        final String text = raw.substring(0, end);
        if (text.length() > RpcParams.MAX_SEND_TEXT) throw new RpcParams.RpcException(RpcParams.INVALID_PARAMS, "text is too long");
        return onMain(new Callable<Object>() {
            @Override public Object call() throws Exception {
                if (RemoteForeground.get() == null) {
                    throw new RpcParams.RpcException(RpcParams.APP_NOT_FOREGROUND, "Silvra TV Legacy is not on screen");
                }
                TvEditText field = TvEditText.focusedField();
                if (field == null) {
                    android.widget.Toast.makeText(app, R.string.input_no_focus, android.widget.Toast.LENGTH_SHORT).show();
                    throw new RpcParams.RpcException(RpcParams.NO_INPUT_FOCUSED, "No text field has focus");
                }
                boolean saved = field.fillFromRemote(text);
                android.widget.Toast.makeText(app, saved ? R.string.input_filled_saved : R.string.input_filled, android.widget.Toast.LENGTH_SHORT).show();
                CharSequence hint = field.getHint();
                return new JSONObject().put("filled", true).put("saved", saved).put("field", hint != null ? hint.toString() : "");
            }
        });
    }

    // ------------------------------------------------------------------ directional navigation

    private Object input(final String method) throws Exception {
        final int key;
        switch (method) {
            case "Input.Up": key = KeyEvent.KEYCODE_DPAD_UP; break;
            case "Input.Down": key = KeyEvent.KEYCODE_DPAD_DOWN; break;
            case "Input.Left": key = KeyEvent.KEYCODE_DPAD_LEFT; break;
            case "Input.Right": key = KeyEvent.KEYCODE_DPAD_RIGHT; break;
            case "Input.Select": key = KeyEvent.KEYCODE_DPAD_CENTER; break;
            case "Input.Back": key = KeyEvent.KEYCODE_BACK; break;
            case "Input.ContextMenu": key = KeyEvent.KEYCODE_MENU; break;
            case "Input.Info": key = KeyEvent.KEYCODE_INFO; break;
            case "Input.Home": key = -1; break;
            default: throw new RpcParams.RpcException(RpcParams.METHOD_NOT_FOUND, "Method not found: " + method);
        }
        return onMain(new Callable<Object>() {
            @Override public Object call() throws Exception {
                if (key == -1) {
                    Intent i = new Intent(app, MainActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    app.startActivity(i);
                    return "OK";
                }
                Activity a = RemoteForeground.get();
                if (a == null) {
                    throw new RpcParams.RpcException(RpcParams.APP_NOT_FOREGROUND, "Silvra TV Legacy is not on screen");
                }
                long t = SystemClock.uptimeMillis();
                a.dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, key, 0));
                a.dispatchKeyEvent(new KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, key, 0));
                return "OK";
            }
        });
    }

    // ------------------------------------------------------------------ main thread

    private Object onMain(Callable<Object> work) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return work.call();
        FutureTask<Object> task = new FutureTask<>(work);
        main.post(task);
        try {
            return task.get(MAIN_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(false);
            throw new RpcParams.RpcException(RpcParams.STREAM_FAILED, "The TV did not respond in time");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof RpcParams.RpcException) throw (RpcParams.RpcException) c;
            if (c instanceof Exception) throw (Exception) c;
            throw new RpcParams.RpcException(RpcParams.INTERNAL_ERROR, String.valueOf(c));
        }
    }
}
