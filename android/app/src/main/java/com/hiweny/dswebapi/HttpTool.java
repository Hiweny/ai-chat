package com.hiweny.dswebapi;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * 全局 HTTP 工具（原生实现，供前端 /api/http 调用）。
 * 参考 Operit StandardHttpTools 的最小安全子集：url / method / headers / body / body_type / timeout_ms / max_chars。
 * 与 OpenAiProxy 不同：这里允许任意公开 http/https 地址，但默认拦截本机与内网地址（防 SSRF），
 * 手动跟随重定向并逐跳校验，不记录敏感头，限制返回大小。
 */
public class HttpTool {
    private static final int MAX_REDIRECTS = 4;
    private static final int HARD_MAX_BYTES = 2 * 1024 * 1024;

    public static void handle(HttpBridgeServer.Request req, HttpBridgeServer.Response res) throws Exception {
        try {
            if (!"POST".equals(req.method)) { res.sendJson(405, err("Method not allowed")); return; }
            JSONObject q;
            try { q = new JSONObject(req.body == null ? "{}" : req.body); }
            catch (Exception e) { res.sendJson(400, err("Bad JSON: " + e.getMessage())); return; }

            String rawUrl = q.optString("url", "").trim();
            if (rawUrl.isEmpty()) { res.sendJson(200, err("url 不能为空")); return; }
            String method = q.optString("method", "GET").trim().toUpperCase(Locale.ROOT);
            if (!allowedMethod(method)) { res.sendJson(200, err("不支持的请求方法: " + method)); return; }

            JSONObject headers = q.optJSONObject("headers");
            String body = q.optString("body", "");
            String bodyType = q.optString("body_type", "json").trim().toLowerCase(Locale.ROOT);
            int timeoutMs = q.optInt("timeout_ms", 20000);
            timeoutMs = Math.max(1000, Math.min(60000, timeoutMs));
            int maxChars = q.optInt("max_chars", 12000);
            maxChars = Math.max(500, Math.min(50000, maxChars));
            String format = q.optString("format", "auto").trim().toLowerCase(Locale.ROOT);
            boolean followRedirects = q.optBoolean("follow_redirects", true);

            URL current;
            try { current = new URL(rawUrl); }
            catch (Exception e) { res.sendJson(200, err("URL 格式不正确")); return; }

            int redirects = 0;
            HttpURLConnection conn = null;
            int status = 0;
            String finalUrl = current.toString();
            while (true) {
                String bad = checkUrl(current);
                if (bad != null) { res.sendJson(200, err(bad)); return; }

                conn = (HttpURLConnection) current.openConnection();
                conn.setRequestMethod(method);
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(Math.min(timeoutMs, 20000));
                conn.setReadTimeout(timeoutMs);
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AIChat/1.0");
                boolean hasAccept = false, hasCT = false;
                if (headers != null) {
                    Iterator<String> it = headers.keys();
                    int count = 0;
                    while (it.hasNext() && count < 30) {
                        String k = it.next();
                        String v = headers.optString(k, "");
                        if (k == null) continue;
                        k = k.trim();
                        v = v == null ? "" : v.replace("\r", "").replace("\n", "");
                        if (k.isEmpty() || k.length() > 80 || v.length() > 4096) continue;
                        String kl = k.toLowerCase(Locale.ROOT);
                        if (kl.equals("host") || kl.equals("content-length") || kl.equals("connection")
                                || kl.equals("transfer-encoding") || kl.equals("upgrade") || kl.equals("proxy-connection")
                                || kl.equals("te") || kl.equals("trailer")) continue;
                        if (kl.equals("accept")) hasAccept = true;
                        if (kl.equals("content-type")) hasCT = true;
                        try { conn.setRequestProperty(k, v); count++; } catch (Exception ignored) { }
                    }
                }
                if (!hasAccept) conn.setRequestProperty("Accept", "*/*");

                boolean hasBody = !("GET".equals(method) || "HEAD".equals(method)) && !body.isEmpty();
                if (hasBody) {
                    if (!hasCT) {
                        if ("form".equals(bodyType)) conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
                        else if ("text".equals(bodyType)) conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
                        else conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    }
                    conn.setDoOutput(true);
                    byte[] out = body.getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(out.length);
                    OutputStream os = conn.getOutputStream();
                    os.write(out);
                    os.flush();
                    os.close();
                } else if (!"GET".equals(method) && !"HEAD".equals(method)) {
                    conn.setDoOutput(true);
                    conn.setFixedLengthStreamingMode(0);
                }

                status = conn.getResponseCode();
                if (followRedirects && isRedirect(status)) {
                    String loc = conn.getHeaderField("Location");
                    try { if (conn != null) conn.disconnect(); } catch (Exception ignored) { }
                    if (loc == null || loc.trim().isEmpty()) { break; }
                    if (++redirects > MAX_REDIRECTS) { res.sendJson(200, err("重定向次数过多")); return; }
                    URL next;
                    try { next = new URL(current, loc); }
                    catch (Exception e) { res.sendJson(200, err("重定向地址无效")); return; }
                    if (status == 301 || status == 302 || status == 303) {
                        method = ("HEAD".equals(method)) ? "HEAD" : "GET";
                        body = "";
                    }
                    current = next;
                    finalUrl = current.toString();
                    continue;
                }
                break;
            }

            String ct = conn.getContentType();
            if (ct == null) ct = "";
            String statusText = conn.getResponseMessage() == null ? "" : conn.getResponseMessage();

            InputStream in = null;
            try { in = (status >= 200 && status < 400) ? conn.getInputStream() : conn.getErrorStream(); } catch (Exception ignored) { }
            int byteCap = Math.min(HARD_MAX_BYTES, Math.max(4096, maxChars * 4));
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            boolean byteTruncated = false;
            if (in != null) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    int room = byteCap - bo.size();
                    if (n > room) {
                        bo.write(buf, 0, Math.max(0, room));
                        byteTruncated = true;
                        break;
                    }
                    bo.write(buf, 0, n);
                }
                try { in.close(); } catch (Exception ignored) { }
            }
            try { if (conn != null) conn.disconnect(); } catch (Exception ignored) { }

            String text = new String(bo.toByteArray(), charsetOf(ct));
            boolean html = ct.toLowerCase(Locale.ROOT).contains("html") || looksHtml(text);
            String finalBody = text;
            boolean truncated = byteTruncated;
            if (html && !"raw".equals(format) && !"HEAD".equals(method)) {
                finalBody = htmlToText(text);
            }
            if (finalBody.length() > maxChars) {
                finalBody = finalBody.substring(0, maxChars);
                truncated = true;
            }

            JSONObject o = new JSONObject();
            o.put("ok", status >= 200 && status < 400);
            o.put("status", status);
            o.put("status_text", statusText);
            o.put("url", finalUrl);
            o.put("content_type", ct);
            o.put("format", html && !"raw".equals(format) ? "text" : "raw");
            o.put("body", finalBody);
            o.put("truncated", truncated);
            o.put("length", finalBody.length());
            res.sendJson(200, o.toString());
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            Util.log("HTTP 工具请求失败: " + msg);
            try { res.sendJson(200, err("请求失败: " + msg)); } catch (Exception ignored) { }
        }
    }

    private static boolean allowedMethod(String m) {
        return "GET".equals(m) || "POST".equals(m) || "PUT".equals(m) || "PATCH".equals(m) || "DELETE".equals(m) || "HEAD".equals(m);
    }

    private static boolean isRedirect(int s) {
        return s == 301 || s == 302 || s == 303 || s == 307 || s == 308;
    }

    /** 只允许公开 http/https 地址：拦截本机、内网、链路本地、组播等（解析所有 IP 都必须通过）。 */
    private static String checkUrl(URL u) {
        try {
            String proto = u.getProtocol() == null ? "" : u.getProtocol().toLowerCase(Locale.ROOT);
            if (!proto.equals("http") && !proto.equals("https")) return "只允许 http/https 地址";
            String host = u.getHost();
            if (host == null || host.trim().isEmpty()) return "URL 缺少主机名";
            host = host.trim().toLowerCase(Locale.ROOT);
            if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")) return "禁止访问本机/局域网地址";
            int port = u.getPort();
            if (port < 0) port = proto.equals("https") ? 443 : 80;
            if (port == 0) return "端口不合法";
            InetAddress[] addrs = InetAddress.getAllByName(host);
            if (addrs == null || addrs.length == 0) return "无法解析主机";
            for (InetAddress a : addrs) {
                if (blocked(a)) return "禁止访问本机/内网地址: " + host;
            }
            return null;
        } catch (Exception e) {
            return "无法解析主机: " + (e.getMessage() == null ? u.getHost() : e.getMessage());
        }
    }

    private static boolean blocked(InetAddress a) {
        if (a == null) return true;
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) return true;
        byte[] b = a.getAddress();
        if (b == null) return true;
        if (b.length == 4) {
            int f = b[0] & 0xff, s = b[1] & 0xff;
            if (f == 0 || f == 10 || f == 127) return true;
            if (f == 169 && s == 254) return true;
            if (f == 192 && s == 168) return true;
            if (f == 172 && s >= 16 && s <= 31) return true;
            if (f == 100 && s >= 64 && s <= 127) return true;
            if (f >= 224) return true;
        } else if (b.length == 16) {
            int f = b[0] & 0xff;
            if ((f & 0xfe) == 0xfc) return true;          // fc00::/7
            if (f == 0xfe && (b[1] & 0xc0) == 0x80) return true; // fe80::/10
            if (f == 0xff) return true;
            if (a.isLoopbackAddress()) return true;
        }
        return false;
    }

    private static Charset charsetOf(String contentType) {
        try {
            if (contentType != null) {
                String[] parts = contentType.split(";");
                for (String p : parts) {
                    String t = p.trim();
                    if (t.toLowerCase(Locale.ROOT).startsWith("charset=")) {
                        String cs = t.substring(8).trim().replace("\"", "").replace("'", "");
                        if (!cs.isEmpty()) return Charset.forName(cs);
                    }
                }
            }
        } catch (Exception ignored) { }
        return StandardCharsets.UTF_8;
    }

    private static boolean looksHtml(String s) {
        String t = s.length() > 400 ? s.substring(0, 400) : s;
        t = t.toLowerCase(Locale.ROOT).trim();
        return t.startsWith("<!doctype html") || t.startsWith("<html") || t.contains("<body");
    }

    /** 把 HTML 转成可读文本：保留标题，图片转成 [图片: alt](src)，其余去标签、去脚本样式、解实体。 */
    private static String htmlToText(String html) {
        String s = html;
        String title = "";
        try {
            java.util.regex.Matcher tm = java.util.regex.Pattern.compile("(?is)<title[^>]*>([\\s\\S]*?)</title>").matcher(s);
            if (tm.find()) title = cleanSpace(decodeEntities(tm.group(1)));
        } catch (Exception ignored) { }
        s = s.replaceAll("(?is)<script\\b[^>]*>[\\s\\S]*?</script>", " ");
        s = s.replaceAll("(?is)<style\\b[^>]*>[\\s\\S]*?</style>", " ");
        s = s.replaceAll("(?is)<noscript\\b[^>]*>[\\s\\S]*?</noscript>", " ");
        s = s.replaceAll("(?is)<svg\\b[^>]*>[\\s\\S]*?</svg>", " ");
        // 图片：转成带 alt 与 src 的文本行，方便技能按关键词找图
        try {
            java.util.regex.Matcher im = java.util.regex.Pattern.compile("(?is)<img\\b[^>]*>").matcher(s);
            StringBuffer sb = new StringBuffer();
            while (im.find()) {
                String tag = im.group();
                String src = attr(tag, "src");
                String alt = attr(tag, "alt");
                if (src != null && !src.isEmpty()) {
                    if (src.startsWith("//")) src = "https:" + src;
                    String rep = "\\n[图片" + (alt == null || alt.isEmpty() ? "" : ": " + decodeEntities(alt)) + "](" + src + ")\\n";
                    im.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(rep));
                } else {
                    im.appendReplacement(sb, " ");
                }
            }
            im.appendTail(sb);
            s = sb.toString();
        } catch (Exception ignored) { }
        s = s.replaceAll("(?is)<(p|div|br|li|tr|h[1-6]|section|article|header|footer|blockquote|pre)\\b[^>]*>", "\\n");
        s = s.replaceAll("(?is)</(p|div|li|tr|h[1-6]|section|article|blockquote|pre)>", "\\n");
        s = s.replaceAll("(?is)<[^>]+>", " ");
        s = decodeEntities(s);
        s = s.replace((char) 0x00A0, ' ');
        s = cleanSpace(s);
        if (!title.isEmpty()) return "标题：" + title + "\\n\\n" + s;
        return s;
    }

    private static String attr(String tag, String name) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?is)\\b" + name + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))").matcher(tag);
            if (m.find()) {
                String v = m.group(2) != null ? m.group(2) : (m.group(3) != null ? m.group(3) : m.group(4));
                return v == null ? "" : v.trim();
            }
        } catch (Exception ignored) { }
        return "";
    }

    private static String decodeEntities(String s) {
        if (s == null) return "";
        String r = s;
        r = r.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'");
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("&(#x?[0-9a-fA-F]+);").matcher(r);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                String code = m.group(1);
                int cp;
                if (code.startsWith("#x") || code.startsWith("#X")) cp = Integer.parseInt(code.substring(2), 16);
                else cp = Integer.parseInt(code.substring(1), 10);
                String rep;
                try { rep = new String(Character.toChars(cp)); } catch (Exception e) { rep = " "; }
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(rep));
            }
            m.appendTail(sb);
            r = sb.toString();
        } catch (Exception ignored) { }
        return r;
    }

    private static String cleanSpace(String s) {
        if (s == null) return "";
        String r = s.replace("\r", "");
        r = r.replaceAll("[ \\t\\x0B\\f]+", " ");
        r = r.replaceAll(" *\\n *", "\\n");
        r = r.replaceAll("\\n{3,}", "\\n\\n");
        return r.trim();
    }

    private static String err(String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", msg);
            return o.toString();
        } catch (Exception e) { return "{\"ok\":false,\"error\":\"error\"}"; }
    }
}
