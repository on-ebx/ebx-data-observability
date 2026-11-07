package com.on.ebx.observability.ebx;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EbxCatalogTest {

    @Test
    void nextPageLinksBecomeRelative() {
        assertThat(EbxCatalog.relative("http://localhost:8080/ebx-dataservices/rest/data/v1/?pageRecordFilter=x"))
                .isEqualTo("/ebx-dataservices/rest/data/v1/?pageRecordFilter=x");
        assertThat(EbxCatalog.relative("http://elsewhere/other")).isNull();
    }
}
