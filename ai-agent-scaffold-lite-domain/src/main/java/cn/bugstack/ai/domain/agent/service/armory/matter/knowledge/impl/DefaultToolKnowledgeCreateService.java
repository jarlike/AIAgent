package cn.bugstack.ai.domain.agent.service.armory.matter.knowledge.impl;

import cn.bugstack.ai.domain.agent.model.valobj.AiAgentConfigTableVO;
import cn.bugstack.ai.domain.agent.service.armory.matter.knowledge.KnowledgeBaseSearchTool;
import cn.bugstack.ai.domain.agent.service.armory.matter.knowledge.ToolKnowledgeCreateService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.reader.TextReader;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 默认知识库工具实现：基于 Spring AI SimpleVectorStore 的本地 RAG。
 *
 * 流程：复用调用方传入的 OpenAiApi -> 构建 OpenAiEmbeddingModel -> 加载或重建 SimpleVectorStore
 *      -> 切分文档（TokenTextSplitter）-> 暴露 KnowledgeBaseSearchTool 为 ToolCallback[]
 *
 * @author xiaofuge bugstack.cn @小傅哥
 * 2026/5/28
 */
@Slf4j
@Service
public class DefaultToolKnowledgeCreateService implements ToolKnowledgeCreateService {

    @Override
    public ToolCallback[] buildToolCallback(AiAgentConfigTableVO.Module.ChatModel.ToolKnowledge cfg,
                                            OpenAiApi openAiApi) throws Exception {

        EmbeddingModel embeddingModel = new OpenAiEmbeddingModel(
                openAiApi,
                MetadataMode.EMBED,
                OpenAiEmbeddingOptions.builder().model(cfg.getEmbeddingModel()).build());

        SimpleVectorStore vectorStore = SimpleVectorStore.builder(embeddingModel).build();

        Path storePath = resolveStorePath(cfg);

        boolean loaded = false;
        if (storePath != null && Files.exists(storePath)) {
            try {
                vectorStore.load(new FileSystemResource(storePath.toFile()));
                loaded = true;
                log.info("KnowledgeBase[{}] chunks loaded from disk: {}", cfg.getName(), storePath);
            } catch (Exception e) {
                log.warn("KnowledgeBase[{}] failed to load existing store at {}, will rebuild", cfg.getName(), storePath, e);
            }
        }

        if (!loaded) {
            List<Document> documents = readAllSources(cfg);
            if (documents.isEmpty()) {
                log.warn("KnowledgeBase[{}] no documents found in sources, vector store is empty", cfg.getName());
            } else {
                // TokenTextSplitter 在 Spring AI 1.1.x 中无显式 overlap 参数；
                // 第二参数 minChunkSizeChars 控制最小切片字符数，与 cfg.chunkOverlap 含义不同——这里用一个安全默认值。
                List<Document> chunks = new TokenTextSplitter(
                        cfg.getChunkSize(), 350, 5, 10000, true).apply(documents);
                vectorStore.add(chunks);
                if (storePath != null) {
                    Files.createDirectories(storePath.getParent());
                    vectorStore.save(storePath.toFile());
                    log.info("KnowledgeBase[{}] build success, chunks={}, persisted to {}", cfg.getName(), chunks.size(), storePath);
                } else {
                    log.info("KnowledgeBase[{}] build success in-memory, chunks={}", cfg.getName(), chunks.size());
                }
            }
        }

        KnowledgeBaseSearchTool tool = new KnowledgeBaseSearchTool(
                cfg.getName(), vectorStore, cfg.getTopK());

        return MethodToolCallbackProvider.builder().toolObjects(tool).build().getToolCallbacks();
    }

    private Path resolveStorePath(AiAgentConfigTableVO.Module.ChatModel.ToolKnowledge cfg) {
        if (cfg.getStorePath() == null || cfg.getStorePath().isBlank()) return null;
        Path p = Paths.get(cfg.getStorePath());
        return p.isAbsolute() ? p : Paths.get(System.getProperty("user.dir")).resolve(p);
    }

    private List<Document> readAllSources(AiAgentConfigTableVO.Module.ChatModel.ToolKnowledge cfg) throws IOException {
        List<Document> all = new ArrayList<>();
        if (cfg.getSources() == null) return all;

        for (AiAgentConfigTableVO.Module.ChatModel.ToolKnowledge.Source src : cfg.getSources()) {
            String type = src.getType() == null ? "directory" : src.getType().toLowerCase();
            Path base = resolveSourcePath(src.getPath());
            if (!Files.exists(base)) {
                log.warn("KnowledgeBase[{}] source path missing, skip: {}", cfg.getName(), base);
                continue;
            }
            switch (type) {
                case "file" -> all.addAll(readFile(base));
                case "directory" -> {
                    try (Stream<Path> walk = Files.walk(base)) {
                        walk.filter(Files::isRegularFile)
                                .filter(this::isSupported)
                                .forEach(p -> {
                                    try { all.addAll(readFile(p)); }
                                    catch (Exception e) { log.warn("KnowledgeBase[{}] read failed: {}", cfg.getName(), p, e); }
                                });
                    }
                }
                default -> log.warn("KnowledgeBase[{}] unsupported source.type={}, skip", cfg.getName(), type);
            }
        }
        return all;
    }

    private Path resolveSourcePath(String raw) {
        if (raw == null || raw.isBlank()) return Paths.get(".");
        Path p = Paths.get(raw);
        return p.isAbsolute() ? p : Paths.get(System.getProperty("user.dir")).resolve(p);
    }

    private boolean isSupported(Path p) {
        String n = p.getFileName().toString().toLowerCase();
        return n.endsWith(".md") || n.endsWith(".txt") || n.endsWith(".markdown");
    }

    private List<Document> readFile(Path file) {
        TextReader reader = new TextReader(new FileSystemResource(file.toFile()));
        Map<String, Object> meta = new HashMap<>();
        meta.put("source", file.toString());
        reader.getCustomMetadata().putAll(meta);
        return reader.get();
    }

}
