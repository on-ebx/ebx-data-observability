package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * The applications of the Server card: ps on macOS and Linux, tasklist on Windows (in any language), grouped by
 * application, with EBX and this service marked and always listed.
 */
class ProcessTableTest {

    private static final String MAC_PS = String.join("\n",
            "  101  204800   0:12.34 /Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
            "  102  102400   0:01.00 /Applications/Google Chrome.app/Contents/Frameworks/Google Chrome Framework.framework/Versions/131/"
                    + "Helpers/Google Chrome Helper (Renderer).app/Contents/MacOS/Google Chrome Helper (Renderer)",
            "  200 1048576  10:00.00 /Library/Java/JavaVirtualMachines/jdk-26.jdk/Contents/Home/bin/java",
            "  201  524288   1:00.00 /Library/Java/JavaVirtualMachines/jdk-26.jdk/Contents/Home/bin/java",
            "  300   51200   0:00.50 /usr/sbin/mDNSResponder",
            "not a process line");

    @Test
    void readsPsOfMacOsWithSpacesInPaths() {
        List<ProcessTable.Proc> p = ProcessTable.parsePs(MAC_PS);
        assertThat(p).hasSize(5);
        assertThat(p.get(1).command()).endsWith("Google Chrome Helper (Renderer)");
        assertThat(p.get(0).cpuSeconds()).isEqualTo(12.34);
        assertThat(p.get(2).rssKb()).isEqualTo(1048576);
    }

    @Test
    void readsPsOfLinuxWithoutKernelThreads() {
        List<ProcessTable.Proc> p = ProcessTable.parsePs("    2       0 00:00:00 kthreadd\n  400   20480 1-02:03:04 postgres\n");
        assertThat(p).singleElement().satisfies(x -> {
            assertThat(x.command()).isEqualTo("postgres");
            assertThat(x.cpuSeconds()).isEqualTo(86400 + 2 * 3600 + 3 * 60 + 4.0);
        });
    }

    @Test
    void readsTasklistWhateverTheThousandsSeparator() {
        String out = "\"chrome.exe\",\"1234\",\"Console\",\"1\",\"123,456 K\"\r\n"
                + "\"java.exe\",\"88\",\"Services\",\"0\",\"1\u00a0048\u00a0576 Ko\"\r\n"
                + "INFO: no other line\r\n";
        List<ProcessTable.Proc> p = ProcessTable.parseTasklist(out);
        assertThat(p).extracting(ProcessTable.Proc::rssKb).containsExactly(123456L, 1048576L);
        assertThat(p).extracting(ProcessTable.Proc::cpuSeconds).containsOnlyNulls();
        assertThat(ProcessTable.appName(p.get(0).command())).isEqualTo("chrome");
    }

    @Test
    void namesTheApplicationOfAProgram() {
        assertThat(ProcessTable.appName("/Applications/Google Chrome.app/Contents/Frameworks/x/Helpers/Google Chrome Helper.app/Contents/MacOS/h"))
                .isEqualTo("Google Chrome");
        assertThat(ProcessTable.appName("/usr/lib/postgresql/16/bin/postgres")).isEqualTo("postgres");
        assertThat(ProcessTable.appName("C:\\Program Files\\Java\\bin\\javaw.exe")).isEqualTo("javaw");
        assertThat(ProcessTable.appName("kworker/0:1")).isEqualTo("kworker/0:1");
    }

    @Test
    void macOsServicesGetAName() {
        assertThat(ProcessTable.appName("/System/Library/Frameworks/WebKit.framework/Versions/A/XPCServices/"
                + "com.apple.WebKit.WebContent.xpc/Contents/MacOS/com.apple.WebKit.WebContent")).isEqualTo("WebKit (web pages inside apps)");
        assertThat(ProcessTable.appName("/System/Library/Frameworks/Virtualization.framework/Versions/A/XPCServices/"
                + "com.apple.Virtualization.VirtualMachine.xpc/Contents/MacOS/com.apple.Virtualization.VirtualMachine"))
                .isEqualTo("Virtual machines (macOS Virtualization)");
        assertThat(ProcessTable.readable("com.apple.CloudDocs.MobileDocumentsFileProvider")).isEqualTo("CloudDocs MobileDocumentsFileProvider");
        assertThat(ProcessTable.readable("python3.12")).isEqualTo("python3.12");
        assertThat(ProcessTable.readable("java")).isEqualTo("java");
    }

    @Test
    void cpuTimeOfPs() {
        assertThat(ProcessTable.cpuSeconds("12:34.56")).isCloseTo(754.56, within(1e-9));
        assertThat(ProcessTable.cpuSeconds("02:03:04")).isEqualTo(7384.0);
        assertThat(ProcessTable.cpuSeconds("??")).isNull();
    }

    @Test
    void groupsByApplicationAndMarksEbxAndThisService() {
        List<HostInfo.App> apps = ProcessTable.group(ProcessTable.parsePs(MAC_PS), Map.of(101L, 2.0, 102L, 1.5),
                Map.of(200L, List.of("dev", "rc")), 201L, 8);
        assertThat(apps).extracting(HostInfo.App::name).containsExactly("EBX dev, rc", "EBX Observability", "Google Chrome", "mDNSResponder");
        HostInfo.App chrome = apps.get(2);
        assertThat(chrome.processes()).isEqualTo(2);
        assertThat(chrome.memoryMb()).isEqualTo(300);
        assertThat(chrome.cpuPercent()).isEqualTo(3.5);
        assertThat(apps.get(0).kind()).isEqualTo("ebx");
        assertThat(apps.get(0).environments()).containsExactly("dev", "rc");
        assertThat(apps.get(1).kind()).isEqualTo("self");
        assertThat(apps.get(3).cpuPercent()).isNull();
    }

    @Test
    void theRestIsOneOtherLineButEbxIsAlwaysListed() {
        List<HostInfo.App> apps = ProcessTable.group(ProcessTable.parsePs(MAC_PS), Map.of(), Map.of(300L, List.of("small")), 0L, 1);
        // the largest application (java), then the small EBX that would not make the top 1, then the rest
        assertThat(apps).extracting(HostInfo.App::name).containsExactly("java", "EBX small", "Other");
        assertThat(apps.get(2).processes()).isEqualTo(2);
        assertThat(apps.get(2).kind()).isEqualTo("rest");
    }
}
