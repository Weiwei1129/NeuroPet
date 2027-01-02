package com.group_finity.mascot.neuro;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.logging.Logger;

/**
 * A model of a company on the internet instead of the small one on this PC (setting LlmSource = api), with the user's own key.
 * What is sent: the instructions of the pets, what the user has typed to them and the last few answers. The names of windows only when "ApiTitles" is on; pictures of the screen never.
 * The key is kept encrypted for this Windows account (conf/api_key.dat), one for each address, and is never written anywhere else, not into the log either.
 */
final class Online {
    private static final Logger log = Logger.getLogger(Online.class.getName());
    private Online() {}

    /** id, name, address, what makes it answer at once instead of thinking for long (left out when the service does not know it). */
    static final String[][] SERVICES = {
        {"deepseek", "DeepSeek", "https://api.deepseek.com", "\"thinking\":{\"type\":\"disabled\"}"},
        {"qwen", "通義千問（阿里雲百煉）", "https://dashscope.aliyuncs.com/compatible-mode/v1", "\"enable_thinking\":false"},
        {"siliconflow", "矽基流動 SiliconFlow", "https://api.siliconflow.cn/v1", "\"enable_thinking\":false"},
        {"kimi", "Kimi（月之暗面）", "https://api.moonshot.cn/v1", ""},
        {"glm", "智譜 GLM", "https://open.bigmodel.cn/api/paas/v4", "\"thinking\":{\"type\":\"disabled\"}"},
        {"openai", "OpenAI", "https://api.openai.com/v1", "\"reasoning_effort\":\"low\""},
        {"gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "\"reasoning_effort\":\"low\""},
        {"claude", "Claude", "https://api.anthropic.com/v1", "\"output_config\":{\"effort\":\"low\"}"},
        {"groq", "Groq", "https://api.groq.com/openai/v1", ""},
        {"openrouter", "OpenRouter", "https://openrouter.ai/api/v1", ""},
        {"aiapi-network", "AI API (aiapi.network)", "https://api.aiapi.network/v1", "\"reasoning_effort\":\"none\""},
        {"other", "其他（自己填網址）", "", ""}};
    static String[] column(int c) { String[] r = new String[SERVICES.length]; for (int i = 0; i < r.length; i++) r[i] = SERVICES[i][c]; return r; }

    static boolean on() { return "api".equals(NeuroCfg.get("LlmSource")); }
    /** Whether the names of windows may be sent. (The small model on this PC may always know them.) */
    static boolean titles() { return !on() || NeuroCfg.on("ApiTitles"); }
    /** Whether they may use it for what they say by themselves, not only for answers. */
    static boolean self() { return !on() || NeuroCfg.on("ApiSelf"); }

    /** Where to ask and as whom. */
    static final class To {
        final String url, model, key, extra; final boolean claude;
        To(String service, String own, String model, String key) {
            String[] s = SERVICES[SERVICES.length - 1];
            for (String[] x : SERVICES) if (x[0].equals(service)) s = x;
            url = address(service, own);
            extra = s[3]; claude = host(url).equals("api.anthropic.com");
            this.model = model.trim(); this.key = key;
        }
        /** For the tests. */
        To(String url, String model, String key, String extra, boolean claude) { this.url = url; this.model = model; this.key = key; this.extra = extra; this.claude = claude; }
        private String id() { return url + " " + model; }
    }
    static String address(String service, String own) {
        for (String[] x : SERVICES) if (x[0].equals(service) && !x[2].isEmpty()) return x[2];
        return own.trim().replaceAll("/+$", "").replaceAll("/chat/completions$", "");
    }
    static String host(String url) { try { return new URL(url).getHost().toLowerCase(Locale.ROOT); } catch (Exception e) { return ""; } }
    private static boolean here(String url) { return host(url).matches("localhost|127\\.0\\.0\\.1|\\[::1\\]"); }

    private static volatile To now;
    private static To to() {
        To t = now;
        if (t == null) { String s = NeuroCfg.get("ApiService"), o = NeuroCfg.get("ApiUrl"); now = t = new To(s, o, NeuroCfg.get("ApiModel"), key(address(s, o))); }
        return t;
    }

    // ------------------------------------------------------------ the key

    private static File file() { return new File("./conf/api_key.dat"); }
    private static synchronized Map<String, String> stored() {
        Map<String, String> m = new LinkedHashMap<String, String>();
        try { if (file().isFile()) for (String l : Files.readAllLines(file().toPath(), StandardCharsets.US_ASCII)) { String[] p = l.split("\t"); if (p.length == 2) m.put(p[0], p[1]); } } catch (IOException e) { log.warning("api key file: " + e.getClass().getSimpleName()); }
        return m;
    }
    /** The key for this address, or null. A key is only ever sent to the address it was entered for. */
    static String key(String url) {
        String v = stored().get(host(url));
        if (v == null) return null;
        try { return new String(com.sun.jna.platform.win32.Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(v)), StandardCharsets.US_ASCII); }
        catch (Throwable t) { log.warning("api key cannot be read (another Windows account?)"); return null; }
    }
    static boolean hasKey(String url) { return !host(url).isEmpty() && stored().containsKey(host(url)); }
    /** Null or empty: takes it away. */
    static synchronized boolean keep(String url, String key) {
        String h = host(url);
        if (h.isEmpty()) return false;
        Map<String, String> m = stored();
        try {
            if (key == null || key.isEmpty()) m.remove(h);
            else m.put(h, Base64.getEncoder().encodeToString(com.sun.jna.platform.win32.Crypt32Util.cryptProtectData(key.getBytes(StandardCharsets.US_ASCII))));
            if (m.isEmpty()) Files.deleteIfExists(file().toPath());
            else {
                List<String> l = new ArrayList<String>();
                for (Map.Entry<String, String> e : m.entrySet()) l.add(e.getKey() + "\t" + e.getValue());
                Files.write(file().toPath(), l, StandardCharsets.US_ASCII);
            }
            return true;
        } catch (Throwable t) { log.warning("api key not stored: " + t.getClass().getSimpleName()); return false; }
        finally { now = null; }
    }
    static String clean(String key) { return key == null ? "" : key.replaceAll("[^\\x21-\\x7e]", ""); }

    // ------------------------------------------------------------ is it there?

    private static volatile String trouble = null;
    private static volatile long until = 0;
    static void renew() { now = null; trouble = null; until = 0; fits.clear(); }

    /** Something is missing: what (for the settings), or null. */
    static String missing(To t) {
        if (host(t.url).isEmpty()) return "還沒填網址";
        if (!t.url.startsWith("https://") && !here(t.url)) return "網址要用 https:// 開頭，不然金鑰會被別人看到";
        if (t.key == null && !here(t.url)) return "還沒填金鑰";
        return t.model.isEmpty() ? "還沒選模型" : null;
    }
    static boolean available() { return missing(to()) == null && System.currentTimeMillis() >= until; }
    static String status() {
        String m = missing(to());
        return m != null ? m + "，先用台詞庫" : trouble != null ? trouble : "準備好了";
    }

    /** What went wrong, in plain words. */
    static final class Refused extends IOException {
        final boolean stays;                                           // the same again would not help until something is changed
        Refused(String s, boolean stays) { super(s); this.stays = stays; }
    }
    private static Refused refused(int code, String body) {
        String b = body.toLowerCase(Locale.ROOT);
        if (code == 402 || b.contains("insufficient") || b.contains("credit balance") || b.contains("arrearage") || b.contains("quota") && code != 401) return new Refused("額度或餘額不夠了，要到那家公司的網站儲值", true);
        if (code == 401) return new Refused("金鑰不對，或已經失效", true);
        if (code == 403) return new Refused("這把金鑰不能用這個模型，或你的地區不能用", true);
        if (code == 404) return new Refused("找不到這個模型，按「查模型」選一個", true);
        if (code == 429) return new Refused("問得太快了，等一下再試", false);
        if (code >= 500) return new Refused("對方的伺服器現在有問題", false);
        return new Refused(b.contains("model") ? "這個模型不能這樣用，換一個試試" : "對方不接受（代碼 " + code + "）", true);
    }

    // ------------------------------------------------------------ asking

    private static final class Resp { int code; String text; }
    private static Resp send(To t, String path, String json, int limit) throws IOException {
        IOException first = null;
        for (boolean windows : new boolean[]{true, false}) {
            java.net.HttpURLConnection c = Net.open(t.url + path, windows);
            try {
                c.setInstanceFollowRedirects(false);                   // the key goes nowhere else
                c.setConnectTimeout(8000); c.setReadTimeout(limit);
                if (t.key != null) { if (t.claude) c.setRequestProperty("x-api-key", t.key); else c.setRequestProperty("Authorization", "Bearer " + t.key); }
                if (t.claude) c.setRequestProperty("anthropic-version", "2026-10-21");
                if (json != null) {
                    c.setRequestMethod("POST"); c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json");
                    c.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
                }
                Resp r = new Resp();
                r.code = c.getResponseCode();
                InputStream in = r.code < 400 ? c.getInputStream() : c.getErrorStream();
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                if (in != null) { byte[] p = new byte[8192]; for (int n; (n = in.read(p)) > 0 && b.size() < 8000000; ) b.write(p, 0, n); }
                r.text = new String(b.toByteArray(), StandardCharsets.UTF_8);
                return r;
            } catch (javax.net.ssl.SSLException e) { if (first == null) first = e; }      // the other list of certificates may know it
            finally { c.disconnect(); }
        }
        throw first;
    }

    /** What a model does not take: found out once, then left away. {temperature, max_tokens by its old name, the extra} */
    private static final Map<String, boolean[]> fits = Collections.synchronizedMap(new HashMap<String, boolean[]>());

    static String ask(To t, String system, List<String[]> past, String user, double temperature) throws IOException {
        String m = missing(t);
        if (m != null) throw new Refused(m, true);
        boolean[] fit = fits.get(t.id());
        if (fit == null) fits.put(t.id(), fit = new boolean[]{!t.claude, t.claude || !t.url.contains("api.openai.com"), !t.extra.isEmpty()});
        for (int i = 0; ; i++) {
            StringBuilder b = new StringBuilder("{\"model\":").append(Http.q(t.model));
            if (t.claude) b.append(",\"system\":").append(Http.q(system));
            b.append(",\"messages\":[");
            if (!t.claude) b.append("{\"role\":\"system\",\"content\":").append(Http.q(system)).append("},");
            for (String[] p : past) b.append("{\"role\":\"user\",\"content\":").append(Http.q(p[0])).append("},{\"role\":\"assistant\",\"content\":").append(Http.q(p[1])).append("},");
            b.append("{\"role\":\"user\",\"content\":").append(Http.q(user)).append("}]");
            b.append(fit[1] ? ",\"max_tokens\":" : ",\"max_completion_tokens\":").append(1500);      // some think first, and that counts too; how long the answer gets is said in the instructions
            if (fit[0]) b.append(",\"temperature\":").append(temperature);
            if (fit[2]) b.append(",").append(t.extra);
            Resp r = send(t, t.claude ? "/messages" : "/chat/completions", b.append("}").toString(), 25000);
            if (r.code == 200) return answer(t, r.text);
            log.info("online model: answer " + r.code);                // never the text: some repeat a part of the key in it
            if ((r.code == 400 || r.code == 422) && i < 4) {
                String e = r.text.toLowerCase(Locale.ROOT);
                if (fit[0] && e.contains("temperature")) { fit[0] = false; continue; }
                if (fit[1] && !t.claude && e.contains("max_completion_tokens")) { fit[1] = false; continue; }
                if (!fit[1] && e.contains("max_completion_tokens")) { fit[1] = true; continue; }
                if (fit[2]) { fit[2] = false; continue; }
            }
            throw refused(r.code, r.text);
        }
    }

    private static String answer(To t, String json) throws IOException {
        Map<String, Object> m = Json.map(Json.read(json));
        StringBuilder b = new StringBuilder();
        if (t.claude) { for (Object o : Json.list(m.get("content"))) { Map<String, Object> c = Json.map(o); if ("text".equals(c.get("type"))) b.append(c.get("text")); } }
        else {
            List<Object> l = Json.list(m.get("choices"));
            Object c = l.isEmpty() ? null : Json.map(Json.map(l.get(0)).get("message")).get("content");
            if (c instanceof String) b.append(c);
        }
        return b.toString().replaceAll("(?s)<think>.*?</think>", "").trim();
    }

    /** The models of this service that can chat. */
    static List<String> models(To t) throws IOException {
        To any = new To("other", t.url, "x", t.key);
        String no = missing(any);
        if (no != null) throw new Refused(no, true);
        Resp r = send(any, "/models" + (any.claude ? "?limit=100" : host(t.url).endsWith("siliconflow.cn") ? "?sub_type=chat" : ""), null, 15000);
        if (r.code != 200) throw refused(r.code, r.text);
        TreeSet<String> s = new TreeSet<String>();
        for (Object o : Json.list(Json.map(Json.read(r.text)).get("data"))) {
            Object id = Json.map(o).get("id");
            if (id instanceof String && !((String) id).toLowerCase(Locale.ROOT).matches(".*(embed|whisper|tts|audio|realtime|transcri|image|dall-e|moderation|rerank|sora|video|imagen|veo|speech|ocr|guard|aqa).*")) s.add(((String) id).replaceFirst("^models/", ""));
        }
        return new ArrayList<String>(s);
    }

    /** The same as Ollama.chat: null on any problem. */
    static String chat(String system, List<String[]> past, String user, double temperature) {
        if (!titles()) {
            if (hidden(user) || hidden(system)) return null;
            List<String[]> ok = new ArrayList<String[]>();
            for (String[] p : past) if (!hidden(p[0]) && !hidden(p[1])) ok.add(p);
            past = ok;
        }
        if (!available()) return null;
        try {
            String s = ask(to(), system, past, user, temperature);
            trouble = null;
            return s.isEmpty() ? null : s;
        } catch (Refused e) { failed(e.getMessage(), e.stays ? 10 * 60000L : 60000L); }
        catch (Throwable t) { failed("連不上，檢查一下網路", 30000L); }
        return null;
    }
    private static void failed(String why, long pause) { trouble = why + "，先用台詞庫"; until = System.currentTimeMillis() + pause; log.info("online model: " + why); }

    // ------------------------------------------------------------ what must not be sent

    private static final List<String> kept = new ArrayList<String>();
    /** They have said something with the name of a window in it: not to be repeated to the model as "what was said before". */
    static void hide(String s) {
        if (s == null || s.trim().length() < 2) return;
        synchronized (kept) { kept.remove(s.trim()); kept.add(s.trim()); if (kept.size() > 60) kept.remove(0); }
    }
    private static boolean hidden(String s) { synchronized (kept) { for (String k : kept) if (s.contains(k)) return true; } return false; }
}
