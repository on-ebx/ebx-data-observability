package com.on.ebx.observability.notify;

import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

/**
 * The words of alert messages in English, French and Spanish (src/main/resources/notify/texts*.properties): labels,
 * "What to do" and "Why it matters" per rule (falling back to its kind), digest and summary texts. Alert titles and
 * details come from the checks and stay as written. {0}, {1}... are replaced by values (no MessageFormat, so an
 * apostrophe is just an apostrophe).
 */
public final class Texts {

    /** The languages of messages. */
    public static final List<String> LANGUAGES = List.of("en", "fr", "es");

    private final String lang;
    private final ResourceBundle bundle;
    private final ResourceBundle english;

    private Texts(String lang) {
        this.lang = lang;
        this.bundle = bundle(lang);
        this.english = bundle("en");
    }

    /** The texts of this language (unknown or blank: English). */
    public static Texts of(String language) {
        return new Texts(lang(language));
    }

    /** The language code of this text (fr, FR, fr-CA, French... are fr); English for anything else. */
    public static String lang(String language) {
        if (language == null || language.isBlank()) {
            return "en";
        }
        String l = language.trim().toLowerCase(Locale.ROOT);
        for (String k : LANGUAGES) {
            if (l.startsWith(k)) {
                return k;
            }
        }
        return "en";
    }

    public String language() {
        return lang;
    }

    /** The text of this key with its values; the English one when this language has none; the key when none has. */
    public String t(String key, Object... args) {
        String v = find(bundle, key);
        if (v == null) {
            v = find(english, key);
        }
        if (v == null) {
            return key;
        }
        for (int i = 0; i < args.length; i++) {
            v = v.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return v;
    }

    /** Whether this key has a text (in this language or in English). */
    public boolean has(String key) {
        return find(bundle, key) != null || find(english, key) != null;
    }

    /** What to do about an alert of this rule: its own text, else the text of its kind. */
    public String whatToDo(String ruleKey) {
        String base = AlertKinds.base(ruleKey);
        return has("do." + base) ? t("do." + base) : t("do.kind." + AlertKinds.of(ruleKey));
    }

    /** Why an alert of this rule matters: its own text, else the text of its kind. */
    public String whyItMatters(String ruleKey) {
        String base = AlertKinds.base(ruleKey);
        return has("why." + base) ? t("why." + base) : t("why.kind." + AlertKinds.of(ruleKey));
    }

    private static String find(ResourceBundle b, String key) {
        try {
            return b == null ? null : b.getString(key);
        } catch (MissingResourceException e) {
            return null;
        }
    }

    private static ResourceBundle bundle(String lang) {
        // the JDK keeps loaded bundles; no fallback to the machine's language (English is the base file)
        return ResourceBundle.getBundle("notify.texts", "en".equals(lang) ? Locale.ROOT : Locale.forLanguageTag(lang),
                ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
    }
}
