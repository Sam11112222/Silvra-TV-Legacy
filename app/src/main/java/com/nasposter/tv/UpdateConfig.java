package com.nasposter.tv;

/**
 * Where Silvra TV Legacy looks for updates: the latest GitHub Release of its own repository, whose {@code .apk}
 * asset is downloaded and installed in place. Change the values here when the repository moves.
 */
public final class UpdateConfig {

    public static final String GITHUB_OWNER = "Sam11112222";
    public static final String GITHUB_REPO = "Silvra-TV-Legacy";

    /** Optional API mirror replacing {@code https://api.github.com} (empty = official GitHub API). */
    public static final String API_MIRROR = "";

    /** Optional prefix put in front of the APK download URL, e.g. {@code https://mirror.example/} (empty = direct). */
    public static final String DOWNLOAD_MIRROR = "";

    private UpdateConfig() {}

    static String latestUrl() {
        String base = API_MIRROR.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        if (base.isEmpty()) base = "https://api.github.com";
        return base + "/repos/" + GITHUB_OWNER + "/" + GITHUB_REPO + "/releases/latest";
    }

    static String downloadUrl(String assetUrl) {
        String m = DOWNLOAD_MIRROR.trim();
        return m.isEmpty() ? assetUrl : m + assetUrl;
    }
}
