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
            int timeoutMs = q.optInt("timeout_ms", 45000);
            timeoutMs = Math.max(1000, Math.min(120000, timeoutMs));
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
                if (!hasAccept) {
                    // 跟着 markdown.new / Cloudflare Markdown for Agents 的思路：优先要 text/markdown，源站支持就直接拿到整理好的 Markdown
                    if (!"raw".equals(format) && ("GET".equals(method) || "HEAD".equals(method))) {
                        conn.setRequestProperty("Accept", "text/markdown, text/html;q=0.9, */*;q=0.8");
                    } else {
                        conn.setRequestProperty("Accept", "*/*");
                    }
                }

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
            boolean isMd = ct.toLowerCase(Locale.ROOT).contains("text/markdown");
            boolean html = !isMd && (ct.toLowerCase(Locale.ROOT).contains("html") || looksHtml(text));
            String finalBody = text;
            boolean truncated = byteTruncated;
            if (html && !"raw".equals(format) && !"HEAD".equals(method)) {
                // 源站给的是 HTML：本地整理成可读 Markdown（标题/列表/链接/图片/代码/引用/表格）
                finalBody = HtmlMd.toMarkdown(text, finalUrl);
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
            o.put("format", (!"raw".equals(format) && (isMd || html)) ? "markdown" : "raw");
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

    private static String err(String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", msg);
            return o.toString();
        } catch (Exception e) { return "{\"ok\":false,\"error\":\"error\"}"; }
    }
}
