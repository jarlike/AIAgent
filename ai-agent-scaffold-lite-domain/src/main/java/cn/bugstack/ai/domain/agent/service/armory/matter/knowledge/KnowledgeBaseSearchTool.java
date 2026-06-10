package cn.bugstack.ai.domain.agent.service.armory.matter.knowledge;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 知识库检索工具（每个 ToolKnowledge 配置实例化一份，绑定独立的 VectorStore）。
 *
 * @author xiaofuge bugstack.cn @小傅哥
 * 2026/5/28
 */
@Slf4j
public class KnowledgeBaseSearchTool {

    private final String kbName;
    private final VectorStore vectorStore;
    private final int topK;

    public KnowledgeBaseSearchTool(String kbName, VectorStore vectorStore, int topK) {
        this.kbName = kbName;
        this.vectorStore = vectorStore;
        this.topK = topK;
    }

    @Tool(name = "kb_search", description = "Search the configured knowledge base for context relevant to the user's question. Call this BEFORE answering domain questions where private documents may have the answer. Returns the most relevant text snippets with their source.")
    public KbSearchResponse search(KbSearchRequest request) {
        String query = request == null ? null : request.getQuery();
        if (query == null || query.isBlank()) {
            KbSearchResponse empty = new KbSearchResponse();
            empty.setContent("");
            return empty;
        }

        int k = request.getTopK() != null && request.getTopK() > 0 ? request.getTopK() : topK;

        List<Document> results = vectorStore.similaritySearch(
                SearchRequest.builder().query(query).topK(k).build());

        log.info("kb_search kb={} query={} hits={}", kbName, query, results == null ? 0 : results.size());

        if (results == null || results.isEmpty()) {
            KbSearchResponse response = new KbSearchResponse();
            response.setContent("");
            return response;
        }

        String content = results.stream()
                .map(doc -> {
                    String source = Objects.toString(doc.getMetadata().get("source"), "unknown");
                    return "### Source: " + source + "\n" + doc.getText();
                })
                .collect(Collectors.joining("\n\n---\n\n"));

        KbSearchResponse response = new KbSearchResponse();
        response.setContent(content);
        return response;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class KbSearchRequest {
        @JsonProperty(required = true, value = "query")
        @JsonPropertyDescription("Natural language question to look up in the knowledge base.")
        private String query;

        @JsonProperty(value = "topK")
        @JsonPropertyDescription("Optional: number of top documents to return. Defaults to the value configured on the agent.")
        private Integer topK;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class KbSearchResponse {
        @JsonProperty(required = true, value = "content")
        @JsonPropertyDescription("Concatenated knowledge base snippets relevant to the query, with source labels.")
        private String content;
    }

}
