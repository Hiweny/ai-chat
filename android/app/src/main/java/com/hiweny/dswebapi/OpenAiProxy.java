package com.hiweny.dswebapi;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 通用 OpenAI 兼容接口原生代理：
 * 浏览器/WebView 直接 fetch 第三方接口会被 CORS 拦截（很多中转/聚合站不返回 Access-Control-Allow-Origin、
 * 也不响应 OPTIONS 预检，表现为「连接中断」）。这里由本机服务在原生层代为请求并原样透传结果，
 * 流式 SSE 逐行转发。只服务「其它 OpenAI 兼容接口」，不改动本机 WebAPI / 公益接口的调用链。
 */
public class OpenAiProxy {

    public static void handle(HttpBridgeServer.Request req, HttpBridgeServer.Response res) throws Exception {
        try {
            if (!"POST".equals(req.method)) {
                res.sendJson(405, err("Method not allowed", "invalid_request_error"));
                return;
            }
            JSONObject q;
            try { q = new JSONObject(req.body == null ? "{}" : req.body); }
            catch (Exception e) { res.sendJson(400, err("Bad JSON: " + e.getMessage(), "invalid_request_error")); return; }

            String target = q.optString("url", "").trim();
            if (target.isEmpty()) { res.sendJson(400, err("缺少 url", "invalid_request_error")); return; }
            if (!(target.startsWith("https://") || target.startsWith("http://"))) {
                res.sendJson(400, err("只允许 http/https 地址", "invalid_request_error")); return;
            }
            String key = q.optString("apiKey", "").trim();
            String method = q.optString("method", "POST").trim().toUpperCase();
            String payload = q.optString("payload", "");

            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(target).openConnection();
                conn.setRequestMethod(method);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(600000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("Accept", "text/event-stream, application/json");
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AIChat/1.0");
                if (!key.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + key);
                if ("POST".equals(method) || "PUT".equals(method)) {
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    byte[] out = payload.getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(out.length);
                    OutputStream os = conn.getOutputStream();
                    os.write(out);
                    os.flush();
                    os.close();
                }

                int code = conn.getResponseCode();
                String ct = conn.getContentType();
                if (ct == null) ct = "";
                InputStream in = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();

                if ("text/event-stream".equalsIgnoreCase(ct.toLowerCase().split(";")[0].trim())) {
                    res.setStatus(code, code == 200 ? "OK" : "Upstream");
                    res.startSse();
                    if (in != null) {
                        BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (res.isClosed()) break;
                            res.sseLine(line);
                        }
                        br.close();
                    }
                    try { res.endChunked(); } catch (Exception ignored) {}
                    try { res.close(); } catch (Exception ignored) {}
                    return;
                }

                byte[] data = readAll(in);
                try { if (in != null) in.close(); } catch (Exception ignored) {}
                res.sendBytes(code, ct.isEmpty() ? "application/json; charset=utf-8" : ct, data, false);
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                Util.log("OpenAI 代理失败: " + msg);
                try { res.sendJson(502, err("代理请求失败: " + msg, "proxy_error")); } catch (Exception ignored) {}
            } finally {
                try { if (conn != null) conn.disconnect(); } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            try { res.sendJson(500, err(String.valueOf(e.getMessage()), "server_error")); } catch (Exception ignored) {}
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        if (in == null) return new byte[0];
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    private static String err(String msg, String type) {
        try {
            JSONObject e = new JSONObject();
            e.put("message", msg);
            e.put("type", type);
            JSONObject o = new JSONObject();
            o.put("error", e);
            return o.toString();
        } catch (Exception ex) { return "{\"error\":{\"message\":" + JSONObject.quote(msg) + "}}"; }
    }
}
