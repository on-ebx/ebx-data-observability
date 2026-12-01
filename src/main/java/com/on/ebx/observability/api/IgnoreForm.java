package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ObsConfig;

import static com.on.ebx.observability.api.Forms.trim;

/** One known-issue rule as the Known issues screen sends it. */
public record IgnoreForm(String scope, String text, String type, String source, String action, String owner,
                         String reason, String expires) {

    public ObsConfig.IgnoreRule toRule() {
        ObsConfig.IgnoreRule r = new ObsConfig.IgnoreRule();
        r.setScope(trim(scope) == null ? "*" : trim(scope));
        r.getMatch().setText(text == null ? null : text.trim());
        r.getMatch().setType(trim(type) == null ? "contains" : trim(type));
        r.setSource(trim(source));
        r.setAction(trim(action) == null ? "ignore" : trim(action));
        r.setOwner(trim(owner));
        r.setReason(trim(reason));
        r.setExpires(trim(expires));
        return r;
    }
}
