package com.on.ebx.observability.notify;

/** Small helpers for the HTML of emails: escaping and a link drawn as a button (inline styles, as mail tools need). */
final class Html {

    private Html() {
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    static String button(String href, String label, String color) {
        if (href == null) {
            return "";
        }
        return "<a href=\"" + esc(href) + "\" style=\"display:inline-block;background:" + color
                + ";color:#fff;text-decoration:none;padding:7px 14px;border-radius:4px;font-size:13px\">" + esc(label) + "</a>";
    }
}
