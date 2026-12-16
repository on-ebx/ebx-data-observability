package com.on.ebx.observability.ai;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The model list read from each kind of provider: chat models only, newest first, free and recommended ones marked. */
class ModelCatalogTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private List<ModelCatalog.Model> parse(String provider, String host, String json) {
        return ModelCatalog.parse(provider, host, mapper.readTree(json));
    }

    @Test
    void openRouterMarksTheModelsWithoutAPriceAsFree() {
        List<ModelCatalog.Model> m = parse("openai-compatible", "openrouter.ai", """
                {"data": [
                  {"id": "acme/big-model", "created": 1700000000, "context_length": 200000, "pricing": {"prompt": "0.000003", "completion": "0.000015"}},
                  {"id": "acme/small-model:free", "created": 1800000000, "context_length": 32000, "pricing": {"prompt": "0", "completion": "0"}},
                  {"id": "acme/text-embed-3", "created": 1900000000}
                ]}""");
        assertThat(m).extracting(ModelCatalog.Model::id).containsExactly("acme/small-model:free", "acme/big-model");
        assertThat(m.get(0).free()).isTrue();
        assertThat(m.get(0).recommended()).isTrue();
        assertThat(m.get(0).contextTokens()).isEqualTo(32000L);
        assertThat(m.get(1).free()).isFalse();
    }

    @Test
    void geminiAndGroqAreFreeTiersAndGeminiLosesItsPrefix() {
        List<ModelCatalog.Model> g = parse("openai-compatible", "generativelanguage.googleapis.com",
                "{\"data\": [{\"id\": \"models/gemini-x-flash\"}, {\"id\": \"models/gemini-x-pro\"}]}");
        assertThat(g).extracting(ModelCatalog.Model::id).containsExactly("gemini-x-flash", "gemini-x-pro");
        assertThat(g).allMatch(ModelCatalog.Model::free);
        assertThat(g.get(0).recommended()).isTrue();
        assertThat(parse("openai-compatible", "api.groq.com", "{\"data\": [{\"id\": \"llama-x-8b-instant\", \"context_window\": 131072}]}"))
                .singleElement().satisfies(x -> {
                    assertThat(x.free()).isTrue();
                    assertThat(x.contextTokens()).isEqualTo(131072L);
                });
        // a paid service or a company gateway: not marked free
        assertThat(parse("openai", "api.openai.com", "{\"data\": [{\"id\": \"gpt-x\", \"created\": 1}]}")).singleElement()
                .extracting(ModelCatalog.Model::free).isEqualTo(false);
    }

    @Test
    void anthropicAndOllamaListsAreReadToo() {
        assertThat(parse("anthropic", "api.anthropic.com", """
                {"data": [{"id": "claude-old", "created_at": "2024-01-01T00:00:00Z"}, {"id": "claude-new-haiku", "created_at": "2026-01-01T00:00:00Z"}]}"""))
                .extracting(ModelCatalog.Model::id).containsExactly("claude-new-haiku", "claude-old");
        assertThat(parse("ollama", "localhost", "{\"models\": [{\"name\": \"llama3.1:8b\", \"modified_at\": \"2026-05-01T10:00:00.5+02:00\"}]}"))
                .singleElement().satisfies(x -> {
                    assertThat(x.id()).isEqualTo("llama3.1:8b");
                    assertThat(x.free()).isTrue();
                    assertThat(x.created()).isNotNull();
                });
        assertThat(parse("openai", "api.openai.com", "{}")).isEmpty();
    }

    /** Only models that write text and read enough are offered; the best few are marked and put first, the first picked. */
    @Test
    void speechAndSmallModelsAreLeftOutAndTheBestComeFirst() {
        List<ModelCatalog.Model> m = parse("openai-compatible", "api.groq.com", """
                {"data": [
                  {"id": "qwen/qwen3-27b", "created": 1900000000, "context_window": 131072},
                  {"id": "canopylabs/orpheus-v1-english", "created": 1890000000, "context_window": 4000},
                  {"id": "allam-2-7b", "created": 1880000000, "context_window": 4096},
                  {"id": "openai/gpt-oss-120b", "created": 1870000000, "context_window": 131072},
                  {"id": "openai/gpt-oss-20b", "created": 1860000000, "context_window": 131072},
                  {"id": "llama-3.1-8b-instant", "created": 1850000000, "context_window": 131072},
                  {"id": "some-model-preview", "created": 1950000000, "context_window": 131072},
                  {"id": "old-model", "created": 1800000000, "context_window": 131072, "active": false}
                ]}""");
        assertThat(m).extracting(ModelCatalog.Model::id).doesNotContain("canopylabs/orpheus-v1-english", "allam-2-7b", "old-model");
        assertThat(m).filteredOn(ModelCatalog.Model::recommended).extracting(ModelCatalog.Model::id)
                .containsExactly("openai/gpt-oss-120b", "openai/gpt-oss-20b", "llama-3.1-8b-instant");
        assertThat(m.get(0).id()).isEqualTo("openai/gpt-oss-120b");
        // after the recommended ones, the others newest first; a preview is never recommended
        assertThat(m.subList(3, m.size())).extracting(ModelCatalog.Model::id).containsExactly("some-model-preview", "qwen/qwen3-27b");
    }

    @Test
    void openRouterSaysWhatAModelWritesAndGeminiIsNotTakenForAMiniModel() {
        assertThat(parse("openai-compatible", "openrouter.ai", """
                {"data": [{"id": "acme/painter", "architecture": {"output_modalities": ["image"]}},
                          {"id": "acme/writer", "architecture": {"output_modalities": ["text"]}}]}"""))
                .extracting(ModelCatalog.Model::id).containsExactly("acme/writer");
        assertThat(ModelCatalog.score(new ModelCatalog.Model("gemini-x-pro", null, null, true, false))).isZero();
        assertThat(ModelCatalog.score(new ModelCatalog.Model("gemini-flash-latest", null, null, true, false))).isEqualTo(3);
    }
}
