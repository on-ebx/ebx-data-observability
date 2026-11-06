package com.onebx.observability.config;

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
