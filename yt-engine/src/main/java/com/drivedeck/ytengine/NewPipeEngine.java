package com.drivedeck.ytengine;

import android.util.Base64;

import com.drivedeck.ytengine.api.Engine;

import org.json.JSONArray;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.services.youtube.ItagItem;
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper;
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeOtfDashManifestCreator;
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator;
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.AudioTrackType;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.SubtitlesStream;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** {@link Engine} on NewPipeExtractor. Also the class a downloaded engine pack names. */
public final class NewPipeEngine implements Engine {
    /** NewPipeExtractor version this was built with (a compile-time constant, inlined). */
    private static final String NEWPIPE = BuildConfig.NEWPIPE;

    private StreamingService yt;

    @Override
    public String version() {
        return "NewPipeExtractor " + NEWPIPE;
    }

    @Override
    public synchronized void init(String language, String country) throws Exception {
        if (yt != null) return;
        Localization loc = language == null || language.isEmpty() ? Localization.DEFAULT
                : new Localization(language, country == null || country.isEmpty() ? null : country);
        if (country != null && !country.isEmpty()) NewPipe.init(HttpDownloader.INSTANCE, loc, new ContentCountry(country));
        else NewPipe.init(HttpDownloader.INSTANCE, loc);
        yt = ServiceList.YouTube;
    }

    private StreamingService yt() throws Exception {
        if (yt == null) init(null, null);
        return yt;
    }

    // ------------------------------------------------------------------ search

    @Override
    public String search(String query, String page) throws Exception {
        StreamingService s = yt();
        SearchQueryHandler q = s.getSearchQHFactory().fromQuery(query,
                Collections.singletonList(YoutubeSearchQueryHandlerFactory.VIDEOS), "");
        List<? extends InfoItem> items;
        Page next;
        if (page == null) {
            SearchInfo info = SearchInfo.getInfo(s, q);
            items = info.getRelatedItems();
            next = info.hasNextPage() ? info.getNextPage() : null;
        } else {
            ListExtractor.InfoItemsPage<InfoItem> more = SearchInfo.getMoreItems(s, q, pageFrom(page));
            items = more.getItems();
            next = more.hasNextPage() ? more.getNextPage() : null;
        }
        JSONObject out = new JSONObject();
        out.put("items", videos(items));
        out.put("next", next == null ? JSONObject.NULL : pageJson(next));
        return out.toString();
    }

    @Override
    public String suggestions(String query) throws Exception {
        return new JSONArray(yt().getSuggestionExtractor().suggestionList(query)).toString();
    }

    // ------------------------------------------------------------------ details

    @Override
    public String details(String videoId) throws Exception {
        StreamingService s = yt();
        String url = "https://www.youtube.com/watch?v=" + videoId;
        StreamInfo info = StreamInfo.getInfo(s, url);
        long duration = info.getDuration();

        JSONObject v = new JSONObject();
        v.put("id", videoId);
        v.put("title", info.getName());
        v.put("channel", nz(info.getUploaderName()));
        v.put("duration", duration);
        v.put("views", info.getViewCount());
        v.put("uploaded", nz(info.getTextualUploadDate()));
        v.put("live", info.getStreamType() == StreamType.LIVE_STREAM);

        JSONArray videos = new JSONArray();
        String firstUrl = null;
        for (VideoStream vs : concat(info.getVideoStreams(), info.getVideoOnlyStreams())) {
            String content = vs.getContent();
            if (content == null || !vs.isUrl()) continue;
            String manifest = manifest(vs, duration);
            if (vs.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP && manifest == null) continue;
            if (firstUrl == null) firstUrl = content;
            ItagItem it = vs.getItagItem();
            JSONObject o = new JSONObject();
            o.put("url", content);
            o.put("height", vs.getHeight() > 0 ? vs.getHeight() : parseHeight(vs.getResolution()));
            o.put("fps", vs.getFps());
            o.put("mime", mime(vs.getFormat(), "video/mp4"));
            o.put("codec", nz(vs.getCodec()));
            o.put("videoOnly", vs.isVideoOnly());
            o.put("bitrate", vs.getBitrate());
            o.put("length", it != null ? it.getContentLength() : -1);
            o.put("manifest", manifest == null ? JSONObject.NULL : manifest);
            videos.put(o);
        }

        JSONArray audios = new JSONArray();
        for (AudioStream as : info.getAudioStreams()) {
            String content = as.getContent();
            if (content == null || !as.isUrl()) continue;
            String manifest = manifest(as, duration);
            if (as.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP && manifest == null) continue;
            if (firstUrl == null) firstUrl = content;
            ItagItem it = as.getItagItem();
            AudioTrackType type = as.getAudioTrackType();
            JSONObject o = new JSONObject();
            o.put("url", content);
            o.put("bitrate", as.getAverageBitrate() > 0 ? as.getAverageBitrate() * 1000 : as.getBitrate());
            o.put("mime", mime(as.getFormat(), "audio/mp4"));
            o.put("codec", nz(as.getCodec()));
            o.put("length", it != null ? it.getContentLength() : -1);
            o.put("manifest", manifest == null ? JSONObject.NULL : manifest);
            o.put("isDefault", type == null || type == AudioTrackType.ORIGINAL);
            audios.put(o);
        }

        JSONArray captions = new JSONArray();
        for (SubtitlesStream ss : info.getSubtitles()) {
            if (ss.getFormat() != MediaFormat.VTT || ss.getContent() == null) continue;
            JSONObject o = new JSONObject();
            o.put("lang", nz(ss.getLanguageTag()));
            o.put("name", nz(ss.getDisplayLanguageName()));
            o.put("url", ss.getContent());
            o.put("auto", ss.isAutoGenerated());
            captions.put(o);
        }

        JSONObject out = new JSONObject();
        out.put("video", v);
        out.put("videos", videos);
        out.put("audios", audios);
        String hls = info.getHlsUrl();
        out.put("hls", hls == null || hls.isEmpty() ? JSONObject.NULL : hls);
        out.put("captions", captions);
        out.put("related", videos(info.getRelatedItems()));
        out.put("headers", new JSONObject(headersFor(firstUrl)));
        return out.toString();
    }

    /** A DASH manifest for YouTube's progressive and OTF streams (smooth seeking in ExoPlayer). */
    private static String manifest(Stream st, long duration) {
        ItagItem it = st.getItagItem();
        if (it == null || duration <= 0) return null;
        try {
            if (st.getDeliveryMethod() == DeliveryMethod.PROGRESSIVE_HTTP) {
                if (it.getIndexEnd() <= 0 || it.getInitEnd() <= 0) return null;
                return YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(st.getContent(), it, duration);
            }
            if (st.getDeliveryMethod() == DeliveryMethod.DASH) {
                return YoutubeOtfDashManifestCreator.fromOtfStreamingUrl(st.getContent(), it, duration);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Stream links only work with the User-Agent of the YouTube client that made them. */
    private static Map<String, String> headersFor(String url) {
        Map<String, String> h = new HashMap<>();
        String c = url == null ? "" : url;
        if (c.contains("c=VISIONOS")) {
            h.put("User-Agent", YoutubeParsingHelper.getVisionOsUserAgent(NewPipe.getPreferredLocalization()));
        } else {
            h.put("User-Agent", HttpDownloader.USER_AGENT);
            if (c.contains("c=WEB")) {
                h.put("Origin", "https://www.youtube.com");
                h.put("Referer", "https://www.youtube.com/");
            }
        }
        return h;
    }

    // ------------------------------------------------------------------ helpers

    private JSONArray videos(List<? extends InfoItem> items) throws Exception {
        JSONArray a = new JSONArray();
        if (items == null) return a;
        for (InfoItem i : items) {
            if (!(i instanceof StreamInfoItem)) continue;
            StreamInfoItem s = (StreamInfoItem) i;
            String id;
            try {
                id = yt.getStreamLHFactory().getId(s.getUrl());
            } catch (Exception e) {
                continue;
            }
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("title", s.getName());
            o.put("channel", nz(s.getUploaderName()));
            o.put("duration", s.getDuration());
            o.put("views", s.getViewCount());
            o.put("uploaded", nz(s.getTextualUploadDate()));
            o.put("live", s.getStreamType() == StreamType.LIVE_STREAM);
            o.put("short", s.isShortFormContent());
            a.put(o);
        }
        return a;
    }

    private static String pageJson(Page p) throws Exception {
        JSONObject o = new JSONObject();
        o.put("url", p.getUrl() == null ? JSONObject.NULL : p.getUrl());
        o.put("id", p.getId() == null ? JSONObject.NULL : p.getId());
        if (p.getIds() != null) o.put("ids", new JSONArray(p.getIds()));
        if (p.getCookies() != null) o.put("cookies", new JSONObject(p.getCookies()));
        if (p.getBody() != null) o.put("body", Base64.encodeToString(p.getBody(), Base64.NO_WRAP));
        return o.toString();
    }

    private static Page pageFrom(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        String url = o.isNull("url") ? null : o.getString("url");
        String id = o.isNull("id") ? null : o.getString("id");
        List<String> ids = null;
        JSONArray a = o.optJSONArray("ids");
        if (a != null) {
            ids = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) ids.add(a.getString(i));
        }
        Map<String, String> cookies = null;
        JSONObject c = o.optJSONObject("cookies");
        if (c != null) {
            cookies = new HashMap<>();
            for (java.util.Iterator<String> k = c.keys(); k.hasNext(); ) {
                String key = k.next();
                cookies.put(key, c.getString(key));
            }
        }
        byte[] body = o.has("body") ? Base64.decode(o.getString("body"), Base64.NO_WRAP) : null;
        return new Page(url, id, ids, cookies, body);
    }

    private static <T> List<T> concat(List<? extends T> a, List<? extends T> b) {
        List<T> out = new ArrayList<>();
        if (a != null) out.addAll(a);
        if (b != null) out.addAll(b);
        return out;
    }

    private static String mime(MediaFormat f, String fallback) {
        if (f == null) return fallback;
        String m = f.getMimeType();
        return m == null ? fallback : m;
    }

    private static int parseHeight(String res) {
        if (res == null) return 0;
        StringBuilder b = new StringBuilder();
        for (char ch : res.toCharArray()) {
            if (Character.isDigit(ch)) b.append(ch);
            else if (b.length() > 0) break;
        }
        try {
            return b.length() == 0 ? 0 : Integer.parseInt(b.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
