package ru.ytkab0bp.slicebeam.hub;

import android.net.Uri;

import java.util.Arrays;
import java.util.List;

/** The model sites shown on the SliceHub home screen. Each one is opened in the in-app browser. */
public final class HubSites {
    public static final class Site {
        public final String name;
        public final String domain;
        public final String home;
        /** Search URL with %s where the URL-encoded query goes. */
        public final String search;
        public final int color;
        public final String note;

        Site(String name, String domain, String home, String search, int color, String note) {
            this.name = name;
            this.domain = domain;
            this.home = home;
            this.search = search;
            this.color = color;
            this.note = note;
        }

        public String urlFor(String query) {
            if (query == null || query.trim().isEmpty()) return home;
            return search.replace("%s", Uri.encode(query.trim()));
        }
    }

    /** Yeggi indexes models from almost every site, so it is the "search everything" option. */
    public static final Site EVERYWHERE = new Site("All sites", "yeggi.com",
            "https://www.yeggi.com/",
            "https://www.yeggi.com/q/%s/",
            0xFF1AC5A2, "Searches Thingiverse, Printables, Cults and more at once");

    public static final List<Site> SITES = Arrays.asList(
            new Site("Thingiverse", "thingiverse.com",
                    "https://www.thingiverse.com/",
                    "https://www.thingiverse.com/search?q=%s&type=things&sort=relevant",
                    0xFF248BFB, "Free · no login to download"),
            new Site("Printables", "printables.com",
                    "https://www.printables.com/",
                    "https://www.printables.com/search/models?q=%s",
                    0xFFFA6831, "Free · by Prusa"),
            new Site("MakerWorld", "makerworld.com",
                    "https://makerworld.com/en",
                    "https://makerworld.com/en/search/models?keyword=%s",
                    0xFF00AE42, "Log in to download · by Bambu Lab"),
            new Site("Cults3D", "cults3d.com",
                    "https://cults3d.com/en",
                    "https://cults3d.com/en/search?q=%s",
                    0xFF8C4BFF, "Free & paid · log in to download"),
            new Site("MyMiniFactory", "myminifactory.com",
                    "https://www.myminifactory.com/",
                    "https://www.myminifactory.com/search/?query=%s",
                    0xFF3D7BE0, "Free & paid · log in to download"),
            new Site("Thangs", "thangs.com",
                    "https://thangs.com/",
                    "https://thangs.com/search/%s?scope=all",
                    0xFF6E56CF, "Log in to download"),
            new Site("Yeggi", "yeggi.com",
                    "https://www.yeggi.com/",
                    "https://www.yeggi.com/q/%s/",
                    0xFF1AC5A2, "Search engine for even more sites")
    );

    private HubSites() {}
}
