package com.on.ebx.observability.setup;

import com.on.ebx.observability.collect.LocalJvmLocator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** The first start warns when the guided setup would find no EBX for the OS user of the service, and says why. */
class FirstStartCheckTest {

    private static LocalJvmLocator.LocalJvm jvm(String pid, boolean ebx, String error) {
        return new LocalJvmLocator.LocalJvm(pid, "Tomcat", ebx, null, "tomcat", null, null, null, List.of(), List.of(), "21", error);
    }

    @Test
    void noWarningWhenAnEbxOfThisUserIsFound() {
        assertThat(FirstStartCheck.warning(List.of(jvm("1", false, null), jvm("2", true, null)), "obs", Set.of("ebxfid"))).isNull();
    }

    @Test
    void warnsAndNamesTheOtherAccountsWhenNoEbxIsFound() {
        String w = FirstStartCheck.warning(List.of(jvm("1", false, null), jvm("2", false, "cannot attach: permission denied")), "obs",
                Set.of("ebxfid"));
        assertThat(w).contains("no EBX found", "OS user 'obs'", "other accounts (ebxfid)", "1 Java process(es) could not be read",
                "run EBX Observability under the account", "add the environment by hand");
        assertThat(FirstStartCheck.warning(List.of(), "obs", Set.of())).contains("no EBX found").doesNotContain("other accounts");
    }

    @Test
    void saysWhenThisJavaCannotLookAtAll() {
        String w = FirstStartCheck.warning(List.of(jvm(null, false, "Local Java processes cannot be reached: no Attach API.")), "obs", Set.of());
        assertThat(w).contains("cannot look for EBX", "no Attach API", "the environment by hand");
    }

    /** The start scripts wait for one line starting with "First start: " and show it under the setup address. */
    @Test
    void everyResultStartsAsTheStartScriptsExpect() {
        assertThat(FirstStartCheck.found("obs")).startsWith("First start: ").contains("EBX found", "'obs'");
        assertThat(FirstStartCheck.warning(List.of(), "obs", Set.of())).startsWith("First start: ");
        assertThat(FirstStartCheck.warning(List.of(jvm(null, false, "no Attach API.")), "obs", Set.of())).startsWith("First start: ");
    }
}
