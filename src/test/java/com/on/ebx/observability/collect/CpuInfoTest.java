package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CpuInfoTest {

    /** The processor part of a real VM.info (Java 21, Linux in a virtual machine). */
    private static final String LINUX_AMD = """
            Host: AMD EPYC 7763 64-Core Processor, 4 cores, 3G, Ubuntu 22.04.5 LTS
            jvm_args: -Dsecret.password=never-kept
            CPU: total 4 (initial active 4) (4 cores per cpu, 2 threads per core) family 25 model 1
            CPU Model and flags from /proc/cpuinfo:
            model name\t: AMD EPYC 7763 64-Core Processor
            flags\t\t: fpu vme de pse tsc msr pae mce cx8 apic sep mtrr pge mca

            Online cpus: 0-3
            Offline cpus:\s
            BIOS frequency limitation: <Not Available>
            Current governor: <Not Available>
            """;

    private static final String LINUX_INTEL_BIOS_LIMIT = """
            Host: Intel(R) Xeon(R) Gold 6338 CPU @ 2.00GHz, 32 cores, 251G, Red Hat Enterprise Linux release 8.8 (Ootpa)
            BIOS frequency limitation: 1200000
            Current governor: performance
            """;

    private static final String WINDOWS = """
            Host: Intel(R) Core(TM) i7-8650U CPU @ 1.90GHz, 8 cores, 15G,  Windows 10 , 64 bit Build 19041 (10.0.19041.3636)
            Processor Information for all 8 processors :
              Max Mhz: 2112, Current Mhz: 2112, Mhz Limit: 2112
            """;

    private static final String WINDOWS_HELD_PER_PROCESSOR = """
            Host: Intel(R) Xeon(R) Silver 4214 CPU @ 2.20GHz, 2 cores, 8G,  Windows Server 2022 , 64 bit Build 20348
            Processor Information for processor 0
              Max Mhz: 2195, Current Mhz: 1100, Mhz Limit: 1097
            Processor Information for processor 1
              Max Mhz: 2195, Current Mhz: 1200, Mhz Limit: 1097
            """;

    @Test
    void theProcessorOfLinuxWithoutASpeedInItsName() {
        Snapshot.Cpu c = CpuInfo.parse(LINUX_AMD, 5L);
        assertThat(c.model()).isEqualTo("AMD EPYC 7763 64-Core Processor");
        assertThat(c.baseGhz()).isNull();
        assertThat(c.maxMhz()).isNull();
        assertThat(c.limitMhz()).isNull();
        assertThat(c.readAt()).isEqualTo(5L);
        assertThat(c.heldBack()).isFalse();
        // nothing else of the text is kept
        assertThat(c.toString()).doesNotContain("never-kept");
    }

    @Test
    void theSpeedInTheNameAndABiosLimitBelowIt() {
        Snapshot.Cpu c = CpuInfo.parse(LINUX_INTEL_BIOS_LIMIT, 0L);
        assertThat(c.model()).isEqualTo("Intel Xeon Gold 6338 CPU @ 2.00GHz");
        assertThat(c.baseGhz()).isEqualTo(2.0);
        assertThat(c.topMhz()).isEqualTo(2000);
        assertThat(c.limitMhz()).isEqualTo(1200);
        assertThat(c.limitBy()).isEqualTo("bios");
        assertThat(c.heldBack()).isTrue();
    }

    @Test
    void windowsGivesTheMaximumCurrentAndLimit() {
        Snapshot.Cpu c = CpuInfo.parse(WINDOWS, 0L);
        assertThat(c.model()).isEqualTo("Intel Core i7-8650U CPU @ 1.90GHz");
        assertThat(c.maxMhz()).isEqualTo(2112);
        assertThat(c.currentMhz()).isEqualTo(2112);
        assertThat(c.limitMhz()).isEqualTo(2112);
        assertThat(c.limitBy()).isEqualTo("windows");
        assertThat(c.heldBack()).isFalse();

        Snapshot.Cpu held = CpuInfo.parse(WINDOWS_HELD_PER_PROCESSOR, 0L);
        assertThat(held.maxMhz()).isEqualTo(2195);
        assertThat(held.currentMhz()).isEqualTo(1100);
        assertThat(held.limitMhz()).isEqualTo(1097);
        assertThat(held.heldBack()).isTrue();
    }

    @Test
    void aSlowerSpeedNowIsNotHeldBack() {
        // power saving that speeds up under load (Windows Balanced): current low, limit at the maximum
        assertThat(new Snapshot.Cpu("x", null, 2600, 800, 2600, "windows", 0L).heldBack()).isFalse();
    }

    @Test
    void macOsAndJavaWithoutVmInfo() {
        Snapshot.Cpu mac = CpuInfo.parse("Host: MacBookPro18,3 arm64, 10 cores, 16G, Darwin 23.4.0\n", 0L);
        assertThat(mac.model()).isEqualTo("MacBookPro18,3 arm64");
        assertThat(mac.topMhz()).isNull();
        assertThat(CpuInfo.parse("nothing about the processor", 0L)).isNull();
        assertThat(CpuInfo.parse(null, 0L)).isNull();
    }

    @Test
    void readOverJmxFromARunningJava() {
        Snapshot.Cpu c = CpuInfo.read(ManagementFactory.getPlatformMBeanServer());
        assertThat(c).isNotNull();
        assertThat(c.model()).isNotBlank();
        assertThat(c.readAt()).isPositive();
    }

    @Test
    void theProcessorIsReadAgainOnlyAfterARestartOrAnHour() {
        Snapshot.Cpu old = new Snapshot.Cpu("old", null, null, null, null, null, 1_000L);
        PlatformFacts before = new PlatformFacts(null, null, null, null, null, null, null, 42L, null, null, null, old);
        var c = ManagementFactory.getPlatformMBeanServer();
        assertThat(PlatformFacts.cpu(c, before, 42L, 1_000L + 60_000)).isSameAs(old);
        assertThat(PlatformFacts.cpu(c, before, 43L, 1_000L + 60_000)).isNotSameAs(old);
        assertThat(PlatformFacts.cpu(c, before, 42L, 1_000L + PlatformFacts.CPU_AGAIN_MS)).isNotSameAs(old);
    }

    @Test
    void aHeldBackProcessorIsATipNeverAnAlert() {
        List<Snapshot.Advice> a = new ArrayList<>();
        Advisor.cpuAdvice(platform(new Snapshot.Cpu("x", null, 2600, 900, 2600, "windows", 0L)), a);
        assertThat(a).isEmpty();
        Advisor.cpuAdvice(platform(new Snapshot.Cpu("x", null, 2600, 900, 1300, "windows", 0L)), a);
        assertThat(a).singleElement().satisfies(x -> {
            assertThat(x.level()).isEqualTo("INFO");
            assertThat(x.reason()).isEqualTo("The processors are held at 1300 MHz of their 2600 MHz.");
            assertThat(x.fix()).contains("power plan");
        });
        Advisor.cpuAdvice(null, a);
        assertThat(a).hasSize(1);
    }

    private static Snapshot.Platform platform(Snapshot.Cpu cpu) {
        return new Snapshot.Platform(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, cpu);
    }
}
