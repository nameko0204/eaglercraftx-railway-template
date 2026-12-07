import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Romaji -> hiragana (local table), then optionally kanji via Google's transliterate endpoint. */
public final class Romaji {
    private static final Map<String, String> MAP = new HashMap<>();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    static {
        String[] v = {"a", "i", "u", "e", "o"};
        String[][] rows = {
            {"", "あ", "い", "う", "え", "お"},
            {"k", "か", "き", "く", "け", "こ"},
            {"s", "さ", "し", "す", "せ", "そ"},
            {"t", "た", "ち", "つ", "て", "と"},
            {"n", "な", "に", "ぬ", "ね", "の"},
            {"h", "は", "ひ", "ふ", "へ", "ほ"},
            {"m", "ま", "み", "む", "め", "も"},
            {"y", "や", null, "ゆ", null, "よ"},
            {"r", "ら", "り", "る", "れ", "ろ"},
            {"w", "わ", null, null, null, "を"},
            {"g", "が", "ぎ", "ぐ", "げ", "ご"},
            {"z", "ざ", "じ", "ず", "ぜ", "ぞ"},
            {"d", "だ", "ぢ", "づ", "で", "ど"},
            {"b", "ば", "び", "ぶ", "べ", "ぼ"},
            {"p", "ぱ", "ぴ", "ぷ", "ぺ", "ぽ"},
        };
        for (String[] r : rows) {
            for (int i = 0; i < 5; i++) {
                if (r[i + 1] != null) MAP.put(r[0] + v[i], r[i + 1]);
            }
        }
        String[] alt = {
            "si", "し", "ti", "ち", "tu", "つ", "hu", "ふ", "zi", "じ", "ji", "じ", "ju", "じゅ", "ja", "じゃ", "jo", "じょ",
            "shi", "し", "sha", "しゃ", "shu", "しゅ", "sho", "しょ", "she", "しぇ",
            "chi", "ち", "cha", "ちゃ", "chu", "ちゅ", "cho", "ちょ", "che", "ちぇ",
            "tsu", "つ", "fu", "ふ", "fa", "ふぁ", "fi", "ふぃ", "fe", "ふぇ", "fo", "ふぉ",
            "kya", "きゃ", "kyu", "きゅ", "kyo", "きょ", "gya", "ぎゃ", "gyu", "ぎゅ", "gyo", "ぎょ",
            "sya", "しゃ", "syu", "しゅ", "syo", "しょ", "zya", "じゃ", "zyu", "じゅ", "zyo", "じょ",
            "tya", "ちゃ", "tyu", "ちゅ", "tyo", "ちょ", "cya", "ちゃ", "cyu", "ちゅ", "cyo", "ちょ",
            "nya", "にゃ", "nyu", "にゅ", "nyo", "にょ", "hya", "ひゃ", "hyu", "ひゅ", "hyo", "ひょ",
            "mya", "みゃ", "myu", "みゅ", "myo", "みょ", "rya", "りゃ", "ryu", "りゅ", "ryo", "りょ",
            "bya", "びゃ", "byu", "びゅ", "byo", "びょ", "pya", "ぴゃ", "pyu", "ぴゅ", "pyo", "ぴょ",
            "dya", "ぢゃ", "dyu", "ぢゅ", "dyo", "ぢょ", "tha", "てゃ", "thi", "てぃ", "thu", "てゅ", "tho", "てょ",
            "dhi", "でぃ", "dhu", "でゅ", "wi", "うぃ", "we", "うぇ", "wo", "を",
            "va", "ゔぁ", "vi", "ゔぃ", "vu", "ゔ", "ve", "ゔぇ", "vo", "ゔぉ",
            "xa", "ぁ", "xi", "ぃ", "xu", "ぅ", "xe", "ぇ", "xo", "ぉ",
            "xya", "ゃ", "xyu", "ゅ", "xyo", "ょ",
            "xtu", "っ", "xtsu", "っ",
            "n'", "ん", "-", "ー", ",", "、", ".", "。", "?", "？", "!", "！",
        };
        for (int i = 0; i < alt.length; i += 2) MAP.put(alt[i], alt[i + 1]);
    }

    private static boolean isVowel(char c) { return "aiueo".indexOf(c) >= 0; }

    /** Returns hiragana, or null if the text is not fully convertible romaji. */
    public static String toHiragana(String input) {
        String s = input.toLowerCase().trim();
        if (s.length() < 2 || !s.matches("[a-z0-9 ,.'?!\\-]+")) return null;
        StringBuilder out = new StringBuilder();
        boolean sawKana = false;
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ') { out.append(' '); i++; continue; }
            if (Character.isDigit(c)) { out.append(c); i++; continue; }
            // double consonant -> small tsu
            if (i + 1 < s.length() && c == s.charAt(i + 1) && !isVowel(c) && c != 'n' && Character.isLetter(c)) {
                out.append('っ'); sawKana = true; i++; continue;
            }
            if (c == 'n' && i + 1 < s.length() && s.charAt(i + 1) == 'n') {
                // "nn" is ん; if a vowel or y follows, only the first n is consumed (konnichiha = ko n ni chi ha)
                boolean joins = i + 2 < s.length() && (isVowel(s.charAt(i + 2)) || s.charAt(i + 2) == 'y');
                out.append('ん'); sawKana = true; i += joins ? 1 : 2; continue;
            }
            String hit = null;
            int len = 0;
            for (int l = 4; l >= 1 && hit == null; l--) {
                if (i + l <= s.length()) {
                    String k = s.substring(i, i + l);
                    String m = MAP.get(k);
                    if (m != null) { hit = m; len = l; }
                }
            }
            if (hit == null) {
                if (c == 'n') {
                    // lone n: only valid before a consonant (not y/vowel) or at the end
                    out.append('ん'); sawKana = true; i++; continue;
                }
                return null;
            }
            out.append(hit);
            if (!hit.equals("、") && !hit.equals("。") && !hit.equals("？") && !hit.equals("！") && !hit.equals("ー")) sawKana = true;
            i += len;
        }
        return sawKana ? out.toString() : null;
    }

    /** Hiragana -> kanji/kana via Google transliterate; returns the input if the call fails. */
    public static String toKanji(String hira) {
        try {
            String url = "https://www.google.com/transliterate?langpair=ja-Hira%7Cja&text="
                + URLEncoder.encode(hira, "UTF-8");
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2)).GET().build();
            HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) return hira;
            JsonArray segs = new JsonParser().parse(res.body()).getAsJsonArray();
            StringBuilder sb = new StringBuilder();
            for (JsonElement seg : segs) {
                JsonArray pair = seg.getAsJsonArray();
                JsonArray cands = pair.get(1).getAsJsonArray();
                sb.append(cands.size() > 0 ? cands.get(0).getAsString() : pair.get(0).getAsString());
            }
            return sb.length() == 0 ? hira : sb.toString();
        } catch (Throwable t) {
            return hira;
        }
    }

    /** Full conversion for a chat message, or null if it is not romaji. */
    public static String convert(String message) {
        String hira = toHiragana(message);
        if (hira == null) return null;
        String kanji = toKanji(hira.replace(" ", ""));
        return kanji.equals(hira.replace(" ", "")) ? hira : kanji;
    }

    private Romaji() { }
}
