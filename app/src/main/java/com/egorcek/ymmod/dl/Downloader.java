package com.egorcek.ymmod.dl;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.egorcek.ymmod.Config;
import com.egorcek.ymmod.Log;
import com.egorcek.ymmod.api.Api;

/**
 * Скачивание треков/альбомов/плейлистов/артистов в Music/YandexMod.
 *
 * Файлы не держим в памяти: качаем в кеш, расшифровываем потоком во второй файл,
 * тегируем потоком в третий и только потом отдаём в MediaStore.
 */
public final class Downloader {

    public static final String FOLDER = "Music/YandexMod";

    public interface Progress {
        void on(String status, int percent);
    }

    private static final int MAX_TEXT = 300;

    private Downloader() {
    }

    public static void run(Context ctx, String rawLink, boolean flac, Progress cb) {
        String auth = Config.token;
        File work = new File(ctx.getCacheDir(), "ymmod");
        // noinspection ResultOfMethodCallIgnored
        work.mkdirs();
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
            String codecs = flac ? Api.CODECS_FLAC : Api.CODECS_MP3;

            int ok = 0;
            int failed = 0;
            StringBuilder errors = new StringBuilder();
            List<String> failLines = new ArrayList<>();

            for (int i = 0; i < ids.length(); i++) {
                String id = ids.optString(i, "");
                if (id.isEmpty()) continue;

                JSONObject meta = metaFor(metas, id);
                String label = label(meta, id);
                cb.on("Скачиваю " + (i + 1) + " / " + ids.length() + ": " + label,
                        (int) ((i * 100.0) / ids.length()));

                String error = one(ctx, work, id, meta, auth, codecs, flac, cb, i, ids.length());
                if (error == null) {
                    ok++;
                } else {
                    failed++;
                    Log.d("skip " + id + ": " + error);
                    String line = label + " — " + error;
                    if (errors.length() + line.length() < MAX_TEXT) {
                        if (errors.length() > 0) errors.append('\n');
                        errors.append(line);
                    }
                    failLines.add(line);
                }
                Api.sleep(300);
            }

            if (ok == 0) {
                cb.on("Не скачалось ни одного трека (" + failed + " с ошибкой)\n" + errors, -1);
                return;
            }
            if (failed == 0) {
                cb.on("Готово: " + ok + " из " + ids.length() + " в " + FOLDER, 100);
            } else {
                cb.on("Готово: " + ok + " из " + ids.length() + ", с ошибкой " + failed + "\n"
                        + errors, -1);
            }
        } catch (Throwable t) {
            Log.e("download", t);
            cb.on("Ошибка: " + t.getMessage(), -1);
        } finally {
            wipe(work);
        }
    }

    /** null — успех, иначе текст причины. */
    private static String one(Context ctx, File work, String id, JSONObject meta, String auth,
                              String codecs, boolean flac, Progress cb, int index, int total) {
        File cipher = new File(work, "c-" + index + ".bin");
        File plain = new File(work, "p-" + index + ".bin");
        File tagged = new File(work, "t-" + index + ".bin");
        try {
            JSONObject di = fileInfoFor(id, codecs, auth);
            if (di == null) return "нет downloadInfo (трек недоступен или нужен Plus)";
            String url = di.optString("url", "");
            if (url.isEmpty()) return "downloadInfo без url";

            String dlErr = Api.downloadTo(url, cipher, p -> cb.on("Загрузка " + (index + 1)
                    + " / " + total, p));
            if (dlErr != null) return "загрузка: " + dlErr;

            String key = di.optString("key", "");
            if (!decryptTo(cipher, plain, key)) return "не расшифровалось (ключ " + key.length() + " симв.)";

            String kind = sniff(plain);
            if (kind == null) return "неизвестный формат файла после расшифровки";
            boolean isFlac = kind.equals("flac");

            byte[] cover = loadCover(meta, auth);
            Tagger.Meta tag = toTags(meta);
            if (!Tagger.tagFile(plain, tagged, isFlac, tag, cover)) return "не удалось проставить теги";

            String name = sanitize((tag.artists.isEmpty() ? "" : tag.artists + " - ") + tag.title
                    + (tag.version.isEmpty() ? "" : " " + tag.version));
            if (name.isEmpty()) name = sanitize(id.replace(':', '_'));

            String ext = isFlac ? "flac" : (kind.equals("m4a") ? "m4a" : "mp3");
            String mime = isFlac ? "audio/flac" : (kind.equals("m4a") ? "audio/mp4" : "audio/mpeg");

            String saveErr = save(ctx, name + "." + ext, tagged, mime, tag);
            if (saveErr != null) return "запись: " + saveErr;
            return null;
        } catch (Throwable t) {
            Log.e("track " + id, t);
            return String.valueOf(t.getMessage());
        } finally {
            // noinspection ResultOfMethodCallIgnored
            cipher.delete();
            // noinspection ResultOfMethodCallIgnored
            plain.delete();
            // noinspection ResultOfMethodCallIgnored
            tagged.delete();
        }
    }

    private static JSONObject fileInfoFor(String id, String codecs, String auth) {
        JSONObject di = Api.fileInfo(id, Api.Q_LOSSLESS, codecs, auth);
        if (di == null) di = Api.fileInfo(id, Api.Q_LOSSLESS, Api.CODECS_ALL, auth);
        if (di == null && id.contains(":")) {
            // ссылка /album/{a}/track/{t}: API чаще ждёт голый id
            String bare = id.substring(id.indexOf(':') + 1);
            di = Api.fileInfo(bare, Api.Q_LOSSLESS, codecs, auth);
            if (di == null) di = Api.fileInfo(bare, Api.Q_LOSSLESS, Api.CODECS_ALL, auth);
        }
        if (di == null) di = Api.fileInfo(id, Api.Q_NQ, Api.CODECS_ALL, auth);
        return di;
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
            JSONArray a = Api.artistTracks(artistId, auth);
            return a != null ? a : new JSONArray();
        }

        // music.yandex.ru/playlists/<uuid> и /users/<owner>/playlists/<kind>
        if (s.contains("/playlists/")) {
            int at = s.indexOf("/users/");
            if (at >= 0) {
                String tail = s.substring(at + 7);
                String[] parts = tail.split("/");
                if (parts.length >= 3 && parts[1].equals("playlists")) {
                    JSONArray a = Api.playlistTracks(parts[0], parts[2], auth);
                    if (a != null) return a;
                }
            } else {
                String uuid = s.substring(s.indexOf("/playlists/") + 11);
                int slash = uuid.indexOf('/');
                if (slash >= 0) uuid = uuid.substring(0, slash);
                JSONArray a = Api.playlistUuidTracks(uuid, auth);
                if (a != null) return a;
            }
        }

        String uuid = com.egorcek.ymmod.net.Rewriter.getParam(query, "playlistUuid");
        if (uuid != null) {
            JSONArray a = Api.playlistUuidTracks(uuid, auth);
            if (a != null) return a;
        }

        // последний шанс: считаем, что это id трека/плейлиста "owner:kind"
        return new JSONArray().put(s.substring(s.lastIndexOf('/') + 1));
    }

    private static Map<String, JSONObject> fetchMetas(JSONArray ids, String auth) {
        Map<String, JSONObject> map = new HashMap<>();
        try {
            List<String> chunk = new ArrayList<>();
            for (int i = 0; i < ids.length(); i++) {
                String raw = ids.optString(i, "");
                if (raw.isEmpty()) continue;
                chunk.add(bare(raw));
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
                            if (id == null || id.isEmpty()) id = o.optString("trackId", null);
                            if (id != null && !id.isEmpty()) map.put(bare(id), o);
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

    /** id вида "albumId:trackId" ищется и целиком, и по хвосту. */
    private static JSONObject metaFor(Map<String, JSONObject> map, String id) {
        JSONObject m = map.get(id);
        if (m == null) m = map.get(bare(id));
        return m;
    }

    private static String bare(String id) {
        int c = id.indexOf(':');
        return c < 0 ? id : id.substring(c + 1);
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
            byte[] b = Api.getBytes(url, auth);
            return b.length > 32 ? b : null;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------- decoding

    /** Потоково копирует cipher->plain с AES/CTR. Без валидного ключа — просто копия. */
    private static boolean decryptTo(File in, File out, String keyHex) {
        try (FileOutputStream fos = new FileOutputStream(out)) {
            byte[] key = aesKey(keyHex);
            if (key == null) {
                copy(new FileInputStream(in), fos);
                return out.length() > 0;
            }
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
            try (CipherInputStream cis = new CipherInputStream(new FileInputStream(in), c)) {
                copy(cis, fos);
            }
            return out.length() > 0;
        } catch (Throwable t) {
            Log.e("decrypt", t);
            return false;
        }
    }

    /** 16 или 32 байта из hex; иначе null (ключ не тот — не портим данные). */
    private static byte[] aesKey(String keyHex) {
        if (keyHex == null) return null;
        String s = keyHex.trim();
        int len = s.length();
        if (len != 32 && len != 64) return null;
        byte[] out = new byte[len / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /** fLaC / ID3 / MP3-фрейм / ftyp / OggS — иначе не тот формат. */
    private static String sniff(File f) {
        byte[] b = new byte[12];
        try (FileInputStream in = new FileInputStream(f)) {
            int n = in.read(b);
            if (n < 4) return null;
        } catch (Throwable t) {
            return null;
        }
        if (b[0] == 'f' && b[1] == 'L' && b[2] == 'a' && b[3] == 'C') return "flac";
        if (b[0] == 'I' && b[1] == 'D' && b[2] == '3') return "mp3";
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0) return "mp3";
        if (b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') return "m4a";
        if (b[0] == 'O' && b[1] == 'g' && b[2] == 'g' && b[3] == 'S') return "ogg";
        return null;
    }

    // ------------------------------------------------------------------ save

    /** null — записано, иначе причина. */
    private static String save(Context ctx, String fileName, File src, String mime, Tagger.Meta meta) {
        String safe = sanitize(fileName);
        if (safe.isEmpty()) safe = "track";

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // WRITE_EXTERNAL_STORAGE модуля хост-процессу Музыки не выдаётся,
            // а MediaStore на 8.0–8.1 без него писать не даст.
            return "нужен Android 10+ (на 8.0–8.1 нет доступа к " + FOLDER + ")";
        }

        Uri uri = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.Audio.Media.DISPLAY_NAME, safe);
            v.put(MediaStore.Audio.Media.MIME_TYPE, mime);
            v.put(MediaStore.Audio.Media.RELATIVE_PATH, FOLDER + "/");
            v.put(MediaStore.Audio.Media.IS_PENDING, 1);
            v.put(MediaStore.Audio.Media.TITLE, meta.title);
            v.put(MediaStore.Audio.Media.ARTIST, meta.artists);
            if (!meta.album.isEmpty()) v.put(MediaStore.Audio.Media.ALBUM, meta.album);
            uri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return "MediaStore отказал (нет тома)";

            try (OutputStream os = cr.openOutputStream(uri);
                 FileInputStream in = new FileInputStream(src)) {
                if (os == null) return "MediaStore не открыл поток";
                copy(in, os);
            }

            ContentValues done = new ContentValues();
            done.put(MediaStore.Audio.Media.IS_PENDING, 0);
            cr.update(uri, done, null, null);
            return null;
        } catch (Throwable t) {
            Log.e("mediastore save", t);
            if (uri != null) {
                try {
                    ctx.getContentResolver().delete(uri, null, null);
                } catch (Throwable ignored) {
                }
            }
            return String.valueOf(t.getMessage());
        }
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[64 * 1024];
        int r;
        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
        out.flush();
    }

    private static void wipe(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            // noinspection ResultOfMethodCallIgnored
            f.delete();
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
}
