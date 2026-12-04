package com.on.ebx.observability.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** Sizes: DuckDB's own size texts, and the store's files on disk. */
class ObsStoreSizeTest {

    @Test
    void duckDbSizesAreReadAsBytes() {
        assertThat(ObsStore.parseSize("488.2 MiB")).isEqualTo(Math.round(488.2 * 1048576));
        assertThat(ObsStore.parseSize("2.0 GiB")).isEqualTo(2L << 30);
        assertThat(ObsStore.parseSize("512 KB")).isEqualTo(512_000);
        assertThat(ObsStore.parseSize("1024 bytes")).isEqualTo(1024);
        assertThat(ObsStore.parseSize("1.5GB")).isEqualTo(1_500_000_000L);
        assertThat(ObsStore.parseSize("unlimited")).isEqualTo(-1);
        assertThat(ObsStore.parseSize(null)).isEqualTo(-1);
    }

    /** A file's size is read from its attributes, without opening it (DuckDB holds its file open), and 0 when missing. */
    @Test
    void fileSizesAreReadWithoutOpeningTheFile(@TempDir Path dir) throws Exception {
        Path f = Files.write(dir.resolve("observability.duckdb"), new byte[4096]);
        assertThat(ObsStore.sizeOf(f)).isEqualTo(4096);
        assertThat(ObsStore.sizeOf(dir.resolve("observability.duckdb.wal"))).isZero();
    }
}
