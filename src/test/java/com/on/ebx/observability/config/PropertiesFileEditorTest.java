package com.on.ebx.observability.config;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Properties;
import java.io.StringReader;

import static org.assertj.core.api.Assertions.assertThat;

class PropertiesFileEditorTest {

    @Test
    void replacesBlockInPlaceAndKeepsComments() {
        List<String> lines = List.of(
                "# header",
                "obs.edition=lite",
                "# rules",
                "obs.ignore[0].match.text=old",
                "obs.ignore[0].owner=me",
                "obs.mail.host=smtp");
        List<String> out = PropertiesFileEditor.replaceKeys(lines, "obs.ignore[", List.of("obs.ignore[0].match.text=new"), "Known issues");
        assertThat(out).containsExactly("# header", "obs.edition=lite", "# rules", "obs.ignore[0].match.text=new", "obs.mail.host=smtp");
    }

    @Test
    void appendsUnderHeaderWhenMissing() {
        List<String> out = PropertiesFileEditor.replaceKeys(List.of("obs.edition=lite"), "obs.checks[", List.of("obs.checks[0].table=/root/T"), "Tables");
        assertThat(out).contains("# Tables", "obs.checks[0].table=/root/T");
        assertThat(out.get(0)).isEqualTo("obs.edition=lite");
    }

    @Test
    void newKeysLandNextToTheirGroupOrReplaceTheirCommentedExample() {
        List<String> lines = List.of(
                "# web server",
                "obs.server.port=48090",
                "# HTTPS port",
                "#obs.server.https.port=8443",
                "",
                "# mail",
                "obs.mail.host=smtp",
                "",
                "obs.edition=full");
        List<String> a = PropertiesFileEditor.setValue(lines, "obs.server.https.port", "9443");
        assertThat(a.get(3)).isEqualTo("obs.server.https.port=9443");
        assertThat(a).hasSize(lines.size());

        List<String> b = PropertiesFileEditor.setValue(lines, "obs.mail.port", "587");
        assertThat(b.indexOf("obs.mail.port=587")).isEqualTo(b.indexOf("obs.mail.host=smtp") + 1);

        List<String> c = PropertiesFileEditor.setValue(lines, "obs.workers", "8");
        assertThat(c.get(c.size() - 1)).isEqualTo("obs.workers=8");
    }

    @Test
    void escapedValuesReadBackUnchanged() throws Exception {
        String value = "C:\\ebx\\home \u00e9 = regex \\d+";
        Properties p = new Properties();
        p.load(new StringReader(PropertiesFileEditor.line("k", value)));
        assertThat(p.getProperty("k")).isEqualTo(value);
    }

    @Test
    void keyOfIgnoresComments() {
        assertThat(PropertiesFileEditor.keyOf("#obs.instances[2].database.url=x")).isNull();
        assertThat(PropertiesFileEditor.keyOf("  obs.a.b = 1")).isEqualTo("obs.a.b");
    }
}
