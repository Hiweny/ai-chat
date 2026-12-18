package com.hiweny.dswebapi;

import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 Java 的 HTML → 可读 Markdown 转换（本地实现）。
 * 思路参考 markdown.new / Cloudflare "Markdown for Agents"：
 * 优先请求源站直接给 text/markdown（由 HttpTool 带 Accept 头负责），源站给的是 HTML 时在本地整理成 Markdown：
 * 标题 / 列表 / 链接 / 图片 / 强调 / 行内代码 / 代码块 / 引用 / 表格 / 分隔线，并去掉脚本样式。
 */
public final class HtmlMd {
    private HtmlMd() {}

    public static String toMarkdown(String html, String baseUrl) {
        if (html == null) return "";
        String s = html;
        String title = "";
        try {
            Matcher tm = Pattern.compile("(?is)<title[^>]*>([\\s\\S]*?)</title>").matcher(s);
            if (tm.find()) title = cleanSpace(decode(tm.group(1)));
        } catch (Exception ignored) { }

        s = dropBlock(s, "head");
        s = s.replaceAll("(?is)<!--[\\s\\S]*?-->", " ");
        String[] kill = {"script", "style", "noscript", "svg", "template", "iframe", "canvas", "select", "textarea"};
        for (String k : kill) s = dropBlock(s, k);

        // 代码块 <pre>：保留原始文本（只去标签 + 解实体）
        try {
            Matcher pm = Pattern.compile("(?is)<pre\\b[^>]*>([\\s\\S]*?)</pre>").matcher(s);
            StringBuffer pb = new StringBuffer();
            while (pm.find()) {
                String code = decode(pm.group(1).replaceAll("(?is)<[^>]+>", ""));
                code = code.replace('\u00A0', ' ').replace("\r", "").trim();
                String rep = "\n\n```\n" + code + "\n```\n\n";
                pm.appendReplacement(pb, Matcher.quoteReplacement(rep));
            }
            pm.appendTail(pb);
            s = pb.toString();
        } catch (Exception ignored) { }

        // 行内代码
        s = replaceAllQuiet(s, "(?is)<code\\b[^>]*>([\\s\\S]*?)</code>", "`$1`");

        // 图片：![alt](绝对地址)
        try {
            Matcher im = Pattern.compile("(?is)<img\\b[^>]*>").matcher(s);
            StringBuffer sb = new StringBuffer();
            while (im.find()) {
                String tag = im.group();
                String src = firstAttr(tag, "src", "data-src", "data-original", "data-lazy-src");
                String alt = firstAttr(tag, "alt", "title");
                String rep = "";
                if (src != null && !src.isEmpty()) {
                    String abs = absolute(src, baseUrl);
                    if (abs != null && !abs.isEmpty()) {
                        String a = decode(alt == null ? "" : alt).replace("[", "").replace("]", "").trim();
                        rep = "![" + a + "](" + abs + ")";
                    }
                }
                im.appendReplacement(sb, Matcher.quoteReplacement(rep.isEmpty() ? " " : rep));
            }
            im.appendTail(sb);
            s = sb.toString();
        } catch (Exception ignored) { }

        // 链接：[文本](绝对地址)
        try {
            Matcher am = Pattern.compile("(?is)<a\\b([^>]*)>([\\s\\S]*?)</a>").matcher(s);
            StringBuffer sb = new StringBuffer();
            while (am.find()) {
                String attrs = am.group(1);
                String inner = am.group(2).replaceAll("(?is)<[^>]+>", "").trim();
                String href = firstAttr(attrs, "href");
                String rep;
                if (href == null || href.isEmpty() || href.startsWith("#") || href.toLowerCase().startsWith("javascript:")) {
                    rep = inner;
                } else {
                    String abs = absolute(href, baseUrl);
                    rep = "[" + (inner.isEmpty() ? abs : inner) + "](" + abs + ")";
                }
                am.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            am.appendTail(sb);
            s = sb.toString();
        } catch (Exception ignored) { }

        // 标题
        s = s.replaceAll("(?is)<h1\\b[^>]*>", "\n\n# ");
        s = s.replaceAll("(?is)<h2\\b[^>]*>", "\n\n## ");
        s = s.replaceAll("(?is)<h3\\b[^>]*>", "\n\n### ");
        s = s.replaceAll("(?is)<h4\\b[^>]*>", "\n\n#### ");
        s = s.replaceAll("(?is)<h5\\b[^>]*>", "\n\n##### ");
        s = s.replaceAll("(?is)<h6\\b[^>]*>", "\n\n###### ");
        s = s.replaceAll("(?is)</h[1-6]>", "\n\n");

        // 列表
        s = s.replaceAll("(?is)<li\\b[^>]*>", "\n- ");
        s = s.replaceAll("(?is)</li>", "\n");
        s = s.replaceAll("(?is)</?(ul|ol)\\b[^>]*>", "\n");

        // 引用 / 分隔线
        s = s.replaceAll("(?is)<blockquote\\b[^>]*>", "\n\n> ");
        s = s.replaceAll("(?is)</blockquote>", "\n\n");
        s = s.replaceAll("(?is)<hr\\b[^>]*>", "\n\n---\n\n");

        // 表格单元格
        s = s.replaceAll("(?is)<tr\\b[^>]*>", "\n| ");
        s = s.replaceAll("(?is)</t[dh]>", " | ");
        s = s.replaceAll("(?is)</?(table|thead|tbody|tfoot)\\b[^>]*>", "\n");

        // 强调
        s = s.replaceAll("(?is)</?(strong|b)\\b[^>]*>", "**");
        s = s.replaceAll("(?is)</?(em|i)\\b[^>]*>", "*");

        // 段落与块级换行
        s = s.replaceAll("(?is)<br\\s*/?>", "\n");
        s = s.replaceAll("(?is)</?(p|div|section|article|main|header|footer|aside|nav|figure|figcaption|dl|dt|dd)\\b[^>]*>", "\n\n");
        s = s.replaceAll("(?is)</?(body|html)\\b[^>]*>", "\n\n");

        // 剩下的标签全去掉
        s = s.replaceAll("(?is)<[^>]+>", " ");

        s = decode(s);
        s = s.replace('\u00A0', ' ');
        s = cleanSpace(s);
        if (!title.isEmpty()) s = "# " + title + (s.isEmpty() ? "" : "\n\n" + s);
        return s;
    }

    private static String dropBlock(String s, String tag) {
        try {
            return s.replaceAll("(?is)<" + tag + "\\b[^>]*>[\\s\\S]*?</" + tag + ">", " ");
        } catch (Exception e) { return s; }
    }

    private static String replaceAllQuiet(String s, String re, String rep) {
        try { return s.replaceAll(re, rep); } catch (Exception e) { return s; }
    }

    private static String firstAttr(String tag, String... names) {
        for (String n : names) {
            String v = attr(tag, n);
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
    }

    private static String attr(String tag, String name) {
        try {
            Matcher m = Pattern.compile("(?is)(?:\\s|^)" + Pattern.quote(name) + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))").matcher(tag);
            if (m.find()) {
                String v = m.group(2) != null ? m.group(2) : (m.group(3) != null ? m.group(3) : m.group(4));
                return v == null ? "" : decode(v).trim();
            }
        } catch (Exception ignored) { }
        return "";
    }

    private static String absolute(String u, String baseUrl) {
        try {
            String s0 = u == null ? "" : u.trim();
            if (s0.isEmpty()) return "";
            String low = s0.toLowerCase();
            if (low.startsWith("mailto:") || low.startsWith("tel:") || low.startsWith("#")) return s0;
            if (low.startsWith("javascript:")) return "";
            if (low.startsWith("data:")) return s0.length() > 300 ? "" : s0;
            if (low.startsWith("//")) s0 = "https:" + s0;
            if (baseUrl != null && !baseUrl.isEmpty()) {
                URL b = new URL(baseUrl);
                if (low.startsWith("http://") || low.startsWith("https://")) {
                    return new URL(s0).toString();
                }
                return new URL(b, s0).toString();
            }
            return s0;
        } catch (Exception e) { return u == null ? "" : u.trim(); }
    }

    private static String decode(String s) {
        if (s == null) return "";
        String r = s;
        r = r.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'");
        try {
            Matcher m = Pattern.compile("&(#x?[0-9a-fA-F]+);").matcher(r);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                String code = m.group(1);
                int cp;
                if (code.startsWith("#x") || code.startsWith("#X")) cp = Integer.parseInt(code.substring(2), 16);
                else cp = Integer.parseInt(code.substring(1), 10);
                String rep;
                try { rep = new String(Character.toChars(cp)); } catch (Exception e) { rep = " "; }
                m.appendReplacement(sb, Matcher.quoteReplacement(rep));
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
        r = r.replaceAll(" *\\n *", "\n");
        r = r.replaceAll("\\n{3,}", "\n\n");
        // 链接/强调标记外层多余的空白清一下
        r = r.replaceAll("\\[ ", "[").replaceAll(" \\]\\(", "](");
        return r.trim();
    }
}
