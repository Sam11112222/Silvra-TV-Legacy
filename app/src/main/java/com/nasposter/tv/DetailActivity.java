package com.nasposter.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.List;
import java.util.Locale;

/**
 * Poster, metadata and file / episode list for one item. With the poster-API toggle on, "Fix info" picks the right
 * TMDB match (text info only, stored on this TV; nothing is downloaded into or written to the library folder).
 */
public final class DetailActivity extends Activity {

    public static final String EXTRA_ID = "id";

    private MediaItem item;
    private Button play;
    private Button restart;
    private FileAdapter adapter;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        item = MainActivity.findById(LibraryStore.load(this), getIntent().getStringExtra(EXTRA_ID));
        if (item == null || item.files.isEmpty()) {
            finish();
            return;
        }
        setContentView(R.layout.activity_detail);
        bindInfo();

        play = (Button) findViewById(R.id.play);
        restart = (Button) findViewById(R.id.restart);
        play.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { PlayLauncher.play(DetailActivity.this, item, nextFile()); }
        });
        restart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                MediaItem.VideoFile f = nextFile();
                Positions.clear(DetailActivity.this, f.url);
                PlayLauncher.play(DetailActivity.this, item, f);
            }
        });
        View rematch = findViewById(R.id.rematch);
        if (Features.isOn(this, Features.POSTER_API)) {
            rematch.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { askQuery(); }
            });
        } else {
            rematch.setVisibility(View.GONE);
        }

        ((TextView) findViewById(R.id.files_label)).setText(item.type == MediaItem.TYPE_SERIES
                ? getString(R.string.episodes_label) : getString(R.string.files_label));
        ListView list = (ListView) findViewById(R.id.files);
        adapter = new FileAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                PlayLauncher.play(DetailActivity.this, item, item.files.get(pos));
            }
        });
        play.requestFocus();
    }

    private void bindInfo() {
        ((TextView) findViewById(R.id.title)).setText(item.title);
        ((TextView) findViewById(R.id.poster_placeholder)).setText(item.title);
        StringBuilder meta = new StringBuilder();
        if (item.originalTitle != null) meta.append(item.originalTitle);
        if (item.year > 0) append(meta, String.valueOf(item.year));
        if (item.genres != null) append(meta, item.genres);
        if (item.rating > 0) append(meta, String.format(Locale.ROOT, "★ %.1f", item.rating));
        append(meta, item.type == MediaItem.TYPE_SERIES ? getString(R.string.badge_episodes, item.files.size()) : getString(R.string.filter_movies_one));
        ((TextView) findViewById(R.id.meta)).setText(meta.toString());
        TextView plot = (TextView) findViewById(R.id.plot);
        if (item.plot != null) {
            plot.setText(item.plot);
            plot.setVisibility(View.VISIBLE);
        } else {
            plot.setVisibility(View.GONE);
        }
        int w = Math.round(220 * getResources().getDisplayMetrics().density);
        ImageLoader.get(this).load(item.posterUrl, (ImageView) findViewById(R.id.poster), w, android.R.color.transparent);
    }

    @Override protected void onResume() {
        super.onResume();
        if (item == null) return;
        MediaItem.VideoFile f = nextFile();
        long pos = Positions.get(this, f.url);
        String which = item.type == MediaItem.TYPE_SERIES ? " " + f.label() : "";
        if (pos > 0) {
            play.setText(getString(R.string.resume_at, which.trim(), Positions.format(pos)).trim());
            restart.setVisibility(View.VISIBLE);
        } else {
            play.setText((getString(R.string.play) + which));
            restart.setVisibility(View.GONE);
        }
        adapter.notifyDataSetChanged();
    }

    /** The episode in progress, else the first unwatched one after the last played, else the first file. */
    private MediaItem.VideoFile nextFile() {
        for (MediaItem.VideoFile f : item.files) {
            if (Positions.get(this, f.url) > 0) return f;
        }
        String last = getSharedPreferences("last_played", MODE_PRIVATE).getString(item.id, null);
        if (last != null) {
            for (int i = 0; i < item.files.size() - 1; i++) {
                if (item.files.get(i).url.equals(last)) return item.files.get(i + 1);
            }
        }
        return item.files.get(0);
    }

    // ------------------------------------------------------------------ fix info (manual TMDB match)

    private void askQuery() {
        final EditText q = new EditText(this);
        q.setSingleLine(true);
        q.setText(item.title);
        q.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this)
                .setTitle(R.string.rematch_title)
                .setMessage(R.string.rematch_hint)
                .setView(q)
                .setPositiveButton(R.string.rematch_search, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String text = q.getText().toString().trim();
                        if (!text.isEmpty()) search(text);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * The TMDB key from settings, else tmdb_key.txt in the library's .nasposter folder, else (with "Read directory
     * config" on) the poster key in silvra-library.json. All read only. Worker thread only.
     */
    static String resolveKey(Activity a, MetadataStore store, String rootUrl) {
        String k = NasConfig.load(a).tmdbKey;
        if (k != null && !k.trim().isEmpty()) return k;
        k = store.readKeyFile();
        if (k != null) return k;
        if (Features.isOn(a, Features.READ_DIR_CONFIG)) {
            DirConfig cfg = DirConfig.load(rootUrl);
            if (cfg != null) return cfg.posterApiKey;
        }
        return null;
    }

    /** Library root this item belongs to (NAS share or AList folder). */
    private String rootOf(MediaItem m) {
        if (Sources.isAList(m.id)) return AListConfig.load(this).rootUrl();
        return NasConfig.load(this).rootUrl();
    }

    private void search(final String query) {
        final ProgressDialog pd = ProgressDialog.show(this, null, getString(R.string.rematch_searching), true, true);
        new AsyncTask<Void, Void, List<Tmdb.Match>>() {
            private String error;
            private Tmdb tmdb;
            private MetadataStore store;

            @Override protected List<Tmdb.Match> doInBackground(Void... v) {
                try {
                    Net.init(getApplicationContext());
                    String root = rootOf(item);
                    store = MetadataStore.forRoot(getApplicationContext(), root);
                    String key = resolveKey(DetailActivity.this, store, root);
                    if (key == null) {
                        error = getString(R.string.meta_no_key);
                        return null;
                    }
                    tmdb = new Tmdb(key, Tmdb.languageFor(Locale.getDefault()));
                    return tmdb.search(query, 0, item.type == MediaItem.TYPE_SERIES);
                } catch (Tmdb.AuthException e) {
                    error = getString(R.string.meta_bad_key);
                } catch (Throwable e) {
                    error = getString(R.string.meta_offline, String.valueOf(e.getMessage()));
                }
                return null;
            }

            @Override protected void onPostExecute(final List<Tmdb.Match> results) {
                if (isFinishing() || !pd.isShowing()) return;
                pd.dismiss();
                if (results == null) {
                    Toast.makeText(DetailActivity.this, error, Toast.LENGTH_LONG).show();
                    return;
                }
                if (results.isEmpty()) {
                    Toast.makeText(DetailActivity.this, getString(R.string.rematch_none, query), Toast.LENGTH_LONG).show();
                    return;
                }
                int n = Math.min(results.size(), 12);
                String[] labels = new String[n];
                for (int i = 0; i < n; i++) labels[i] = results.get(i).label();
                new AlertDialog.Builder(DetailActivity.this)
                        .setTitle(R.string.rematch_pick)
                        .setItems(labels, new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                choose(tmdb, store, results.get(which));
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void choose(final Tmdb tmdb, final MetadataStore store, final Tmdb.Match match) {
        final ProgressDialog pd = ProgressDialog.show(this, null, getString(R.string.rematch_saving), true, true);
        new AsyncTask<Void, Void, JSONObject>() {
            private String error;

            @Override protected JSONObject doInBackground(Void... v) {
                try {
                    JSONObject entry = MetadataFetcher.describeMatch(tmdb, match, true);
                    store.put(item, entry);
                    store.save();          // app storage only
                    return entry;
                } catch (Throwable e) {
                    error = String.valueOf(e.getMessage());
                    return null;
                }
            }

            @Override protected void onPostExecute(JSONObject entry) {
                if (isFinishing()) return;
                boolean cancelled = !pd.isShowing();   // BACK pressed: the work finished, but stay quiet
                if (!cancelled) pd.dismiss();
                if (entry == null) {
                    Toast.makeText(DetailActivity.this, getString(R.string.meta_offline, error), Toast.LENGTH_LONG).show();
                    return;
                }
                // A hand-picked match replaces info from the file name (but never a local .nfo or poster).
                MetadataFetcher.apply(item, entry, store);
                bindInfo();
                final List<MediaItem> all = LibraryStore.load(DetailActivity.this);
                final android.content.Context app = getApplicationContext();
                for (int i = 0; i < all.size(); i++) {
                    if (all.get(i).id.equals(item.id)) all.set(i, item);   // keep the new info in the cached wall
                }
                new Thread(new Runnable() {
                    @Override public void run() {
                        try { LibraryStore.save(app, all); } catch (Throwable ignored) { }
                    }
                }, "save-library").start();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    // ------------------------------------------------------------------ helpers

    private static void append(StringBuilder b, String s) {
        if (b.length() > 0) b.append("  ·  ");
        b.append(s);
    }

    static String sizeText(long bytes) {
        if (bytes <= 0) return "";
        double gb = bytes / 1073741824.0;
        return gb >= 1 ? String.format(Locale.ROOT, "%.1f GB", gb) : String.format(Locale.ROOT, "%d MB", bytes / 1048576);
    }

    private final class FileAdapter extends BaseAdapter {
        @Override public int getCount() { return item.files.size(); }
        @Override public Object getItem(int p) { return item.files.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override public View getView(int pos, View v, ViewGroup parent) {
            if (v == null) v = LayoutInflater.from(DetailActivity.this).inflate(R.layout.item_file, parent, false);
            MediaItem.VideoFile f = item.files.get(pos);
            boolean episode = f.hasEpisodeLabel();
            ((TextView) v.findViewById(R.id.label)).setText(episode ? f.label() : String.valueOf(pos + 1));
            // Raw file name whenever no episode details are known.
            ((TextView) v.findViewById(R.id.name)).setText(episode ? f.listName() : f.name);
            long p = Positions.get(DetailActivity.this, f.url);
            String info = sizeText(f.size);
            if (p > 0) info = getString(R.string.watched_to, Positions.format(p)) + "   " + info;
            ((TextView) v.findViewById(R.id.info)).setText(info);
            return v;
        }
    }
}
