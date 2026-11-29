package ru.ytkab0bp.slicebeam.hub;

import android.net.Uri;

import java.util.Arrays;
import java.util.List;

/** The model sites shown on the SliceHub home screen. Each one is opened in the in-app browser. */
public final class HubSites {
    public static final class Site {
        public final String key;
        public final String name;
        public final String domain;
        public final String home;
        /** Search URL with %s where the URL-encoded query goes. */
        public final String search;
        public final int color;
        public final int color2;
        public final String note;
        /** Where "Sign in" on the Accounts tab goes; null = no account needed. */
        public final String signIn;

        Site(String key, String name, String domain, String home, String search, int color, int color2, String note, String signIn) {
            this.key = key;
            this.name = name;
            this.domain = domain;
            this.home = home;
            this.search = search;
            this.color = color;
            this.color2 = color2;
            this.note = note;
            this.signIn = signIn;
        }

        public String urlFor(String query) {
            if (query == null || query.trim().isEmpty()) return home;
            return search.replace("%s", Uri.encode(query.trim()));
        }
    }

    /** Yeggi indexes models from almost every site. */
    public static final Site EVERYWHERE = new Site("yeggi", "Yeggi", "yeggi.com",
            "https://www.yeggi.com/",
            "https://www.yeggi.com/q/%s/",
            0xFF2EE6C3, 0xFF0FA98B, "Search engine for more sites", null);

    public static final List<Site> SITES = Arrays.asList(
            new Site("makerworld", "MakerWorld", "makerworld.com",
                    "https://makerworld.com/en",
                    "https://makerworld.com/en/search/models?keyword=%s",
                    0xFF2FD36B, 0xFF00873A, "Bambu Lab · log in to download",
                    "https://makerworld.com/en"),
            new Site("printables", "Printables", "printables.com",
                    "https://www.printables.com/",
                    "https://www.printables.com/search/models?q=%s",
                    0xFFFF8A4C, 0xFFE2481C, "Prusa · free models",
                    "https://www.printables.com/"),
            new Site("thingiverse", "Thingiverse", "thingiverse.com",
                    "https://www.thingiverse.com/",
                    "https://www.thingiverse.com/search?q=%s&type=things&sort=relevant",
                    0xFF4AA3FF, 0xFF1764D8, "Free · no login needed",
                    "https://www.thingiverse.com/")
    );

    public static Site byKey(String key) {
        for (Site s : SITES) if (s.key.equals(key)) return s;
        return null;
    }

    private HubSites() {}
}
