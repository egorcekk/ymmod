package com.egorcek.ymmod.dl;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.egorcek.ymmod.Config;
import com.egorcek.ymmod.Log;
import com.egorcek.ymmod.api.Api;

/** Скачивание треков/альбомов/плейлистов/артистов в Music/YandexMod. */
public final class Downloader {

    public static final String FOLDER = "Music/YandexMod";

    public interface Progress {
        void on(String status, int percent);
    }

    private Downloader() {
    }

    public static void run(Context ctx, String rawLink, boolean flac, Progress cb) {
        String auth = Config.token;
        try {
            if (rawLink == null || rawLink.trim().isEmpty()) {
                cb.on("Вставь ссылку на трек, альбом, плейлист или артиста", -1);
                return;
            }
            if (auth == null) {
                cb.on("Нет токена: открой любой экран музыки и повтори", -1);
                return;
            }

            JSONArray ids = resolveIds(rawLink.trim(), auth);
            if (ids == null || ids.length() == 0) {
                cb.on("Ничего не нашлось по ссылке", -1);
                return;
            }

            Map<String, JSONObject> metas = fetchMetas(ids, auth);
            String quality = Api.Q_LOSSLESS;
            String codecs = flac ? Api.CODECS_FLAC : Api.CODECS_MP3;

            int done = 0;
            for (int i = 0; i < ids.length(); i++) {
                String id = ids.optString(i);
                if (id == null || id.isEmpty()) continue;

                JSONObject meta = metas.get(id);
                String label = label(meta, id);
                cb.on("Скачиваю " + (done + 1) + " / " + ids.length() + ": " + label,
                        (int) ((done * 100.0) / ids.length()));

                if (meta != null && meta.has("available") && !meta.optBoolean("available", true)) {
                    done++;
                    continue;
                }

                JSONObject di = Api.fileInfo(id, quality, codecs, auth);
                if (di == null && flac) {
                    di = Api.fileInfo(id, quality, Api.CODECS_ALL, auth);
                }
                if (di == null) {
                    Log.d("no download info for " + id);
                    done++;
                    continue;
                }

                byte[] data = Api.downloadAudio(di.optString("url"));
                byte[] audio = decrypt(data, di.optString("key"));
                boolean isFlac = di.optString("codec", "").contains("flac") || flac;

                byte[] cover = loadCover(meta, auth);
                Tagger.Meta tag = toTags(meta);
                byte[] tagged = Tagger.tag(audio, isFlac, tag, cover);

                String name = sanitize((tag.artists.isEmpty() ? "" : tag.artists + " - ") + tag.title
                        + (tag.version.isEmpty() ? "" : " " + tag.version));
                if (name.isEmpty()) name = id.replace(':', '_');

                String ext = isFlac ? "flac" : "mp3";
                String mime = isFlac ? "audio/flac" : "audio/mpeg";
                save(ctx, name + "." + ext, tagged, mime, tag);

                done++;
                cb.on("Скачано " + done + " / " + ids.length(), (int) ((done * 100.0) / ids.length()));
                Api.sleep(300);
            }
            cb.on("Готово: " + done + " трек(ов) в " + FOLDER, 100);
        } catch (Throwable t) {
            Log.e("download", t);
            cb.on("Ошибка: " + t.getMessage(), -1);
        }
    }

    // ------------------------------------------------------------------ links

    private static JSONArray resolveIds(String link, String auth) {
        String s = link;
        int q = s.indexOf('?');
        String query = q < 0 ? "" : s.substring(q + 1);
        if (q >= 0) s = s.substring(0, q);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);

        if (!s.contains("/")) {
            return new JSONArray().put(s);
        }

        if (s.contains("/album/")) {
            String tail = s.substring(s.indexOf("/album/") + 7);
            String[] parts = tail.split("/");
            String albumId = parts.length > 0 ? parts[0] : "";
            if (parts.length >= 3 && parts[1].equals("track")) {
                return new JSONArray().put(albumId + ":" + parts[2]);
            }
            JSONArray a = Api.albumTracks(albumId, auth);
            return a != null ? a : new JSONArray().put(albumId);
        }

        if (s.contains("/track/")) {
            String tail = s.substring(s.indexOf("/track/") + 7);
            return new JSONArray().put(tail);
        }

        if (s.contains("/artist/")) {
            String tail = s.substring(s.indexOf("/artist/") + 8);
            String[] parts = tail.split("/");
            String artistId = parts.length > 0 ? parts[0] : "";
            return Api.artistTracks(artistId, auth);
        }

        if (s.contains("/playlists/")) {
            String tail = s.substring(s.indexOf("/users/") + 7);
            String[] parts = tail.split("/");
            if (parts.length >= 3) {
                return Api.playlistTracks(parts[0], parts[2], auth);
            }
        }

        String uuid = com.egorcek.ymmod.net.Rewriter.getParam(query, "playlistUuid");
        if (uuid != null) {
            return Api.playlistTracks(uuid, "", auth);
        }

        // последний шанс: считаем, что это id трека/плейлиста "owner:kind"
        return new JSONArray().put(s.substring(s.lastIndexOf('/') + 1));
    }

    private static Map<String, JSONObject> fetchMetas(JSONArray ids, String auth) {
        Map<String, JSONObject> map = new HashMap<>();
        try {
            List<String> chunk = new ArrayList<>();
            for (int i = 0; i < ids.length(); i++) {
                chunk.add(ids.optString(i));
                if (chunk.size() == 50 || i == ids.length() - 1) {
                    StringBuilder sb = new StringBuilder();
                    for (String c : chunk) {
                        if (sb.length() > 0) sb.append(',');
                        sb.append(c);
                    }
                    JSONArray arr = Api.tracks(sb.toString(), auth);
                    if (arr != null) {
                        for (int k = 0; k < arr.length(); k++) {
                            JSONObject o = arr.optJSONObject(k);
                            if (o == null) continue;
                            String id = o.optString("id", null);
                            if (id == null) id = o.optString("trackId", null);
                            if (id != null) map.put(id, o);
                        }
                    }
                    chunk.clear();
                    Api.sleep(300);
                }
            }
        } catch (Throwable t) {
            Log.e("metas", t);
        }
        return map;
    }

    private static String label(JSONObject meta, String fallback) {
        if (meta == null) return fallback;
        String artists = artists(meta);
        String title = meta.optString("title", fallback);
        return (artists.isEmpty() ? "" : artists + " - ") + title;
    }

    private static String artists(JSONObject meta) {
        try {
            JSONArray a = meta.optJSONArray("artists");
            if (a == null) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                if (sb.length() > 0) sb.append(", ");
                sb.append(o.optString("name", ""));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static Tagger.Meta toTags(JSONObject meta) {
        Tagger.Meta m = new Tagger.Meta();
        if (meta == null) return m;
        m.title = meta.optString("title", "");
        m.version = meta.optString("version", "");
        m.artists = artists(meta);
        try {
            JSONArray albums = meta.optJSONArray("albums");
            JSONObject album = albums == null ? null : albums.optJSONObject(0);
            if (album != null) {
                m.album = album.optString("title", "");
                m.genre = album.optString("genre", "");
                if (m.year.isEmpty()) {
                    int year = album.optInt("year", 0);
                    if (year > 0) m.year = String.valueOf(year);
                }
                JSONObject pos = album.optJSONObject("trackPosition");
                if (pos != null) {
                    int idx = pos.optInt("index", 0);
                    if (idx > 0) m.trackNo = String.valueOf(idx);
                }
            }
        } catch (Throwable ignored) {
        }
        return m;
    }

    private static byte[] loadCover(JSONObject meta, String auth) {
        try {
            if (meta == null) return null;
            String uri = meta.optString("coverUri", "");
            if (uri.isEmpty()) return null;
            String url = "https://" + uri.replace("%%", "orig");
            return Api.downloadAudio(url);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------- decoding

    private static byte[] decrypt(byte[] data, String keyHex) {
        try {
            if (keyHex == null || keyHex.length() < 32) return data;
            byte[] key = hex(keyHex);
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
            return c.doFinal(data);
        } catch (Throwable t) {
            Log.e("decrypt", t);
            return data;
        }
    }

    private static byte[] hex(String s) {
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    // ------------------------------------------------------------------ save

    private static void save(Context ctx, String fileName, byte[] data, String mime, Tagger.Meta meta) {
        String safe = sanitize(fileName);
        if (safe.isEmpty()) safe = "track";

        try {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.Audio.Media.DISPLAY_NAME, safe);
            v.put(MediaStore.Audio.Media.MIME_TYPE, mime);
            v.put(MediaStore.Audio.Media.RELATIVE_PATH, FOLDER);
            v.put(MediaStore.Audio.Media.IS_PENDING, 1);
            v.put(MediaStore.Audio.Media.TITLE, meta.title);
            v.put(MediaStore.Audio.Media.ARTIST, meta.artists);
            if (!meta.album.isEmpty()) v.put(MediaStore.Audio.Media.ALBUM, meta.album);
            Uri uri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
            if (uri != null) {
                OutputStream os = cr.openOutputStream(uri);
                if (os != null) {
                    os.write(data);
                    os.close();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Audio.Media.IS_PENDING, 0);
                cr.update(uri, done, null, null);
                return;
            }
        } catch (Throwable t) {
            Log.e("mediastore save", t);
        }

        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "YandexMod");
            if (!dir.exists() && !dir.mkdirs()) {
                dir = new File(ctx.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "YandexMod");
                dir.mkdirs();
            }
            File out = new File(dir, safe);
            FileOutputStream fos = new FileOutputStream(out);
            fos.write(data);
            fos.close();
        } catch (Throwable t) {
            Log.e("file save", t);
        }
    }

    // --------------------------------------------------------------- helpers

    private static String sanitize(String name) {
        if (name == null) return "";
        String s = name.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        if (s.length() > 200) s = s.substring(0, 200);
        return s;
    }

    public static String qualityLabel(boolean flac) {
        return flac ? "FLAC (lossless)" : ("MP3 " + 320 + " kbps");
    }

    static {
        Locale.setDefault(Locale.getDefault());
    }
}
