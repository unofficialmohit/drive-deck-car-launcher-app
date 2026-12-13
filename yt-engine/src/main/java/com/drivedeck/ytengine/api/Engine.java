package com.drivedeck.ytengine.api;

/**
 * The YouTube plugin's view of a YouTube engine. Stable: a downloaded engine pack
 * implements this exact interface (loaded from the plugin), so never change it;
 * add a new interface and bump {@link #API} instead.
 *
 * All results are JSON text, so no other classes cross between plugin and pack:
 * <pre>
 * video   = {"id","title","channel","duration"(s),"views","uploaded","live"}
 * search  = {"items":[video…],"next":string|null}
 * details = {"video":video,"videos":[{"url","height","fps","mime","codec","videoOnly","bitrate","length","manifest"}],
 *            "audios":[{"url","bitrate","mime","codec","length","manifest","isDefault"}],"hls":string|null,
 *            "captions":[{"lang","name","url","auto"}],"related":[video…],"headers":{name:value}}
 * </pre>
 * Every call blocks (background threads only) and throws on failure.
 */
public interface Engine {
    int API = 1;

    /** E.g. "NewPipeExtractor v0.27.1". */
    String version();

    /** Once, before anything else. ISO codes, e.g. "en" and "IN". */
    void init(String language, String country) throws Exception;

    /** [page]: null for the first page, else a previous result's "next". */
    String search(String query, String page) throws Exception;

    /** JSON array of strings. */
    String suggestions(String query) throws Exception;

    String details(String videoId) throws Exception;
}
