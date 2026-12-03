package com.nasposter.tv;

import android.app.Activity;
import android.content.Intent;
import android.os.AsyncTask;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The poster wall: every movie and series on the NAS (and on the AList server when that toggle is on), with live
 * search, type filter and sort. Posters are only ever read from the library folders; nothing is written there.
 */
public final class MainActivity extends Activity {

    private static final int REQ_SETUP = 1;
    private static final int FILTER_ALL = 0, FILTER_MOVIES = 1, FILTER_SERIES = 2;

    private final List<MediaItem> all = new ArrayList<>();
    private final List<MediaItem> shown = new ArrayList<>();
    private GridView grid;
    private EditText search;
    private TextView status;
    private TextView empty;
    private Button fAll, fMovies, fSeries, sortBtn;
    private PosterAdapter adapter;
    private int filter = FILTER_ALL;
    private boolean sortByTitle;
    private int posterWidthPx;
    private ScanTask scanTask;
    private MetaTask metaTask;
    private View selectedCard;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        grid = (GridView) findViewById(R.id.grid);
        search = (EditText) findViewById(R.id.search);
        status = (TextView) findViewById(R.id.status);
        empty = (TextView) findViewById(R.id.empty);
        fAll = (Button) findViewById(R.id.f_all);
        fMovies = (Button) findViewById(R.id.f_movies);
        fSeries = (Button) findViewById(R.id.f_series);
        sortBtn = (Button) findViewById(R.id.sort);

        setupGrid();
        setupToolbar();

        all.addAll(LibraryStore.load(this));
        applyFilter();

        if (roots().isEmpty()) {
            startActivityForResult(new Intent(this, SetupActivity.class), REQ_SETUP);
        } else {
            startScan();   // every start: show the cached wall at once, then refresh it from the NAS
        }
        Updater.checkOnStartup(this);   // one silent check per session; a dialog only when a newer release exists
    }

    /** Library roots to scan: the NAS share (v1), plus the AList folder when the AList toggle is on. */
    private List<String> roots() {
        List<String> r = new ArrayList<>();
        NasConfig cfg = NasConfig.load(this);
        if (cfg.isComplete()) r.add(cfg.rootUrl());
        if (Features.isOn(this, Features.ALIST)) {
            AListConfig a = AListConfig.load(this);
            if (a.isComplete()) r.add(a.rootUrl());
        }
        return r;
    }

    @Override protected void onResume() {
        super.onResume();
        UpdateDialog.onResume(this);   // back from "install unknown apps"
        adapter.notifyDataSetChanged();   // a re-match on the detail screen may have changed a poster
    }

    private void setupGrid() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float density = dm.density;
        int usable = dm.widthPixels - Math.round(96 * density);   // activity + grid side padding
        int spacing = Math.round(14 * density);
        int columns = Math.max(4, Math.min(8, Math.round(usable / (150 * density))));
        posterWidthPx = (usable - spacing * (columns - 1)) / columns;
        grid.setNumColumns(columns);
        adapter = new PosterAdapter();
        grid.setAdapter(adapter);

        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                openItem(shown.get(pos));
            }
        });
        grid.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                highlight(v);
            }
            @Override public void onNothingSelected(AdapterView<?> p) {
                highlight(null);
            }
        });
        grid.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) {
                highlight(has ? grid.getSelectedView() : null);
            }
        });
    }

    /** Grows the focused poster slightly, the usual TV focus cue. */
    private void highlight(View card) {
        if (selectedCard != null && selectedCard != card) {
            selectedCard.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
        }
        selectedCard = card;
        if (card != null && grid.hasFocus()) {
            // No bringToFront(): AdapterView children must keep their order. The spacing leaves room for the 8% growth.
            card.animate().scaleX(1.08f).scaleY(1.08f).setDuration(140).start();
        }
    }

    private void setupToolbar() {
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { applyFilter(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        search.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) {
                if (!has) hideKeyboard();
            }
        });
        search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int action, KeyEvent e) {
                if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE
                        || (e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    hideKeyboard();
                    if (!shown.isEmpty()) grid.requestFocus();
                    return true;
                }
                return false;
            }
        });
        View.OnClickListener filters = new View.OnClickListener() {
            @Override public void onClick(View v) {
                filter = v == fMovies ? FILTER_MOVIES : v == fSeries ? FILTER_SERIES : FILTER_ALL;
                applyFilter();
            }
        };
        fAll.setOnClickListener(filters);
        fMovies.setOnClickListener(filters);
        fSeries.setOnClickListener(filters);
        sortBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sortByTitle = !sortByTitle;
                sortBtn.setText(sortByTitle ? R.string.sort_title : R.string.sort_recent);
                applyFilter();
            }
        });
        findViewById(R.id.rescan).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startScan(); }
        });
        findViewById(R.id.device).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, DeviceInfoActivity.class));
            }
        });
        findViewById(R.id.settings).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivityForResult(new Intent(MainActivity.this, SetupActivity.class), REQ_SETUP);
            }
        });
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SETUP) {
            if (res == RESULT_OK) {
                ImageLoader.get(this).clear();
                LibraryStore.clear(this);
                all.clear();
                applyFilter();
                startScan();
            } else if (!NasConfig.load(this).isComplete()) {
                showEmpty(getString(R.string.empty_not_configured));
            }
        }
    }

    // ------------------------------------------------------------------ filtering

    private void applyFilter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        String[] words = q.isEmpty() ? new String[0] : q.split("\\s+");
        shown.clear();
        for (MediaItem m : all) {
            if (filter == FILTER_MOVIES && m.type != MediaItem.TYPE_MOVIE) continue;
            if (filter == FILTER_SERIES && m.type != MediaItem.TYPE_SERIES) continue;
            if (words.length > 0) {
                String hay = m.searchText();
                boolean ok = true;
                for (String w : words) {
                    if (!hay.contains(w)) { ok = false; break; }
                }
                if (!ok) continue;
            }
            shown.add(m);
        }
        final Collator collator = Collator.getInstance(Locale.getDefault());
        Collections.sort(shown, new Comparator<MediaItem>() {
            @Override public int compare(MediaItem a, MediaItem b) {
                if (!sortByTitle && a.addedAt != b.addedAt) return a.addedAt > b.addedAt ? -1 : 1;
                return collator.compare(a.title, b.title);
            }
        });
        fAll.setSelected(filter == FILTER_ALL);
        fMovies.setSelected(filter == FILTER_MOVIES);
        fSeries.setSelected(filter == FILTER_SERIES);
        adapter.notifyDataSetChanged();

        if (scanTask == null && metaTask == null) {
            int movies = 0, series = 0;
            for (MediaItem m : all) {
                if (m.type == MediaItem.TYPE_SERIES) series++;
                else movies++;
            }
            status.setText(getString(R.string.status_counts, movies, series)
                    + (q.isEmpty() ? "" : "  ·  " + getString(R.string.status_matches, shown.size())));
        }
        if (all.isEmpty()) {
            showEmpty(scanTask != null ? getString(R.string.empty_scanning)
                    : !roots().isEmpty() ? getString(R.string.empty_no_videos) : getString(R.string.empty_not_configured));
        } else if (shown.isEmpty()) {
            showEmpty(getString(R.string.empty_no_match));
        } else {
            empty.setVisibility(View.GONE);
        }
    }

    private void showEmpty(String text) {
        empty.setText(text);
        empty.setVisibility(View.VISIBLE);
    }

    private void openItem(MediaItem m) {
        // Always via the detail screen: it shows the info and offers "Fix info" for a wrong match.
        Intent i = new Intent(this, DetailActivity.class);
        i.putExtra(DetailActivity.EXTRA_ID, m.id);
        startActivity(i);
    }

    static MediaItem findById(List<MediaItem> items, String id) {
        for (MediaItem m : items) if (m.id.equals(id)) return m;
        return null;
    }

    // ------------------------------------------------------------------ scanning

    private void startScan() {
        if (scanTask != null) return;
        if (metaTask != null) {
            metaTask.cancel(false);
            metaTask = null;
        }
        List<String> roots = roots();
        if (roots.isEmpty()) {
            startActivityForResult(new Intent(this, SetupActivity.class), REQ_SETUP);
            return;
        }
        scanTask = new ScanTask(roots, Features.isOn(this, Features.READ_DIR_CONFIG), Features.isOn(this, Features.ALIST));
        scanTask.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
        status.setText(R.string.scan_starting);
        if (all.isEmpty()) showEmpty(getString(R.string.empty_scanning));
    }

    /** Directory configs read during the last scan, by library root (only with "Read directory config" on). */
    private final Map<String, DirConfig> dirConfigs = new HashMap<>();

    private final class ScanTask extends AsyncTask<Void, String, List<MediaItem>> {
        private final List<String> roots;
        private final boolean readConfig;
        private final boolean alist;
        private final Map<String, DirConfig> configs = new HashMap<>();
        private String error;

        ScanTask(List<String> roots, boolean readConfig, boolean alist) {
            this.roots = roots;
            this.readConfig = readConfig;
            this.alist = alist;
        }

        @Override protected List<MediaItem> doInBackground(Void... v) {
            List<MediaItem> result = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            for (String root : roots) {
                if (isCancelled()) return null;
                try {
                    if (Sources.isAList(root)) {
                        if (!alist) continue;
                        AListSource.configure(MainActivity.this);
                    } else if (!SmbSource.isConfigured()) {
                        SmbSource.configure(NasConfig.load(MainActivity.this));
                    }
                    List<MediaItem> items = new LibraryScanner(new LibraryScanner.Progress() {
                        @Override public void onProgress(int folders, int items, String current) {
                            publishProgress(getString(R.string.scan_progress, folders, items, current));
                        }
                        @Override public boolean isCancelled() { return ScanTask.this.isCancelled(); }
                    }).scan(root);
                    // Movie info already stored (v1 .nasposter index, read only, and this TV's own text info).
                    MetadataStore store = MetadataStore.forRoot(MainActivity.this, root);
                    store.load();
                    MetadataFetcher.applyStored(store, items);
                    if (readConfig) {
                        // silvra-library.json from the phone; missing or broken files just keep the scan result.
                        DirConfig cfg = DirConfig.load(root);
                        if (cfg != null) {
                            items = cfg.apply(items, root);
                            configs.put(root, cfg);
                        }
                    }
                    result.addAll(items);
                } catch (Throwable e) {
                    errors.add(Sources.isAList(root) ? AListException.friendly(MainActivity.this, e)
                            : e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
            }
            if (!errors.isEmpty()) error = android.text.TextUtils.join("  ·  ", errors);
            if (result.isEmpty() && error != null) return null;
            try {
                LibraryStore.save(MainActivity.this, result);
            } catch (Throwable e) {
                // The wall still works; only the instant start next time is lost.
            }
            return result;
        }

        @Override protected void onProgressUpdate(String... s) {
            status.setText(s[0]);
        }

        @Override protected void onPostExecute(List<MediaItem> items) {
            scanTask = null;
            if (items != null) {
                all.clear();
                all.addAll(items);
                dirConfigs.clear();
                dirConfigs.putAll(configs);
                try { StreamProxy.get().clearCache(); } catch (Throwable ignored) { }
                applyFilter();
                if (error != null) status.setText(getString(R.string.scan_failed, error));
                startMetadata(roots);
            } else {
                applyFilter();
                status.setText(getString(R.string.scan_failed, error));
                if (all.isEmpty()) showEmpty(getString(R.string.scan_failed, error));
            }
        }

        @Override protected void onCancelled(List<MediaItem> items) {
            scanTask = null;
        }
    }

    // ------------------------------------------------------------------ movie info and posters

    /** Online movie info (text only) runs only when the poster-API toggle is on. */
    private void startMetadata(List<String> roots) {
        if (!Features.isOn(this, Features.POSTER_API) || all.isEmpty()) return;
        NasConfig cfg = NasConfig.load(this);
        metaTask = new MetaTask(roots, cfg.tmdbKey, new ArrayList<>(all), new HashMap<>(dirConfigs));
        metaTask.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private final class MetaTask extends AsyncTask<Void, Object, MetadataFetcher.Result> {
        private final List<String> roots;
        private final String configuredKey;
        private final List<MediaItem> items;
        private final Map<String, DirConfig> configs;
        private boolean noKey;
        private int changedSinceRefresh;

        MetaTask(List<String> roots, String key, List<MediaItem> items, Map<String, DirConfig> configs) {
            this.roots = roots;
            this.configuredKey = key;
            this.items = items;
            this.configs = configs;
        }

        @Override protected MetadataFetcher.Result doInBackground(Void... v) {
            Net.init(getApplicationContext());
            MetadataFetcher.Result total = null;
            noKey = true;
            for (String root : roots) {
                if (isCancelled()) break;
                final MetadataStore store = MetadataStore.forRoot(getApplicationContext(), root);
                String key = configuredKey != null && !configuredKey.trim().isEmpty() ? configuredKey : store.readKeyFile();
                DirConfig cfg = configs.get(root);
                if (key == null && cfg != null) key = cfg.posterApiKey;
                if (key == null) continue;
                noKey = false;
                List<MediaItem> mine = new ArrayList<>();
                for (MediaItem m : items) if (m.id.startsWith(root)) mine.add(m);
                String language = cfg != null && cfg.posterLanguage != null ? cfg.posterLanguage : Tmdb.languageFor(Locale.getDefault());
                MetadataFetcher.Result r = MetadataFetcher.fetchMissing(store, new Tmdb(key, language), mine, new MetadataFetcher.Listener() {
                    @Override public void onProgress(int done, int count, String title) {
                        publishProgress(getString(R.string.meta_progress, done + 1, count, title));
                    }
                    @Override public void onEntry(MediaItem item, org.json.JSONObject entry) {
                        publishProgress(item, entry, store);
                    }
                    @Override public boolean isCancelled() { return MetaTask.this.isCancelled(); }
                });
                if (total == null) {
                    total = r;
                } else {
                    total.matched += r.matched;
                    total.notFound += r.notFound;
                    total.failed += r.failed;
                    total.authFailed |= r.authFailed;
                    total.offline |= r.offline;
                    if (r.error != null) total.error = r.error;
                }
            }
            return total;
        }

        @Override protected void onProgressUpdate(Object... p) {
            if (p.length == 1) {
                status.setText((String) p[0]);
                return;
            }
            // Applied on the UI thread, so the adapter never sees a half-updated item.
            if (MetadataFetcher.apply((MediaItem) p[0], (org.json.JSONObject) p[1], (MetadataStore) p[2])) {
                if (++changedSinceRefresh >= 3) {
                    changedSinceRefresh = 0;
                    adapter.notifyDataSetChanged();
                }
            }
        }

        @Override protected void onPostExecute(MetadataFetcher.Result r) {
            metaTask = null;
            applyFilter();   // re-sorts with the downloaded titles and refreshes the counts
            if (noKey) {
                if (needsPosters()) status.setText(R.string.meta_no_key);
                return;
            }
            if (r == null) return;
            if (r.authFailed) {
                status.setText(R.string.meta_bad_key);
            } else if (r.offline) {
                status.setText(getString(R.string.meta_offline, r.error));
            } else if (r.matched + r.notFound + r.failed > 0) {
                String s = getString(R.string.meta_done, r.matched, r.notFound);
                if (r.failed > 0) s += "  ·  " + getString(R.string.meta_failed, r.failed);
                status.setText(s);
            }
            final List<MediaItem> snapshot = new ArrayList<>(all);
            final android.content.Context app = getApplicationContext();
            new Thread(new Runnable() {
                @Override public void run() {
                    try { LibraryStore.save(app, snapshot); } catch (Throwable ignored) { }
                }
            }, "save-library").start();
        }
    }

    private boolean needsPosters() {
        for (MediaItem m : all) if (m.posterUrl == null) return true;
        return false;
    }

    @Override protected void onDestroy() {
        if (scanTask != null) scanTask.cancel(false);
        if (metaTask != null) metaTask.cancel(false);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ adapter

    private final class PosterAdapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int p) { return shown.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override public View getView(int pos, View v, ViewGroup parent) {
            if (v == null) {
                v = LayoutInflater.from(MainActivity.this).inflate(R.layout.item_poster, parent, false);
                v.setLayoutParams(new GridView.LayoutParams(posterWidthPx, posterWidthPx * 3 / 2));
            }
            v.setScaleX(1f);
            v.setScaleY(1f);
            MediaItem m = shown.get(pos);
            ((TextView) v.findViewById(R.id.title)).setText(m.title);
            // Shown behind the poster image, so it remains visible when a poster is missing or unreadable.
            ((TextView) v.findViewById(R.id.placeholder_title)).setText(m.title);
            StringBuilder sub = new StringBuilder();
            if (m.year > 0) sub.append(m.year);
            if (m.genres != null) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(m.genres);
            }
            ((TextView) v.findViewById(R.id.subtitle)).setText(sub.toString());
            TextView badge = (TextView) v.findViewById(R.id.badge);
            if (m.type == MediaItem.TYPE_SERIES) {
                badge.setText(getString(R.string.badge_episodes, m.files.size()));
                badge.setVisibility(View.VISIBLE);
            } else if (m.rating > 0) {
                badge.setText(String.format(Locale.ROOT, "%.1f", m.rating));
                badge.setVisibility(View.VISIBLE);
            } else {
                badge.setVisibility(View.GONE);
            }
            ImageView poster = (ImageView) v.findViewById(R.id.poster);
            ImageLoader.get(MainActivity.this).load(m.posterUrl, poster, posterWidthPx, android.R.color.transparent);
            return v;
        }
    }
}
