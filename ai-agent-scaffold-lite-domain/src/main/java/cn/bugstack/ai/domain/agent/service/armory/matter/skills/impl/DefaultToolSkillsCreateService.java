package cn.bugstack.ai.domain.agent.service.armory.matter.skills.impl;

import cn.bugstack.ai.domain.agent.model.valobj.AiAgentConfigTableVO;
import cn.bugstack.ai.domain.agent.service.armory.matter.skills.ToolSkillsCreateService;
import lombok.extern.slf4j.Slf4j;
import org.springaicommunity.agent.tools.SkillsTool;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Spring AI Community 构建skills <a href="https://github.com/spring-ai-community/spring-ai-agent-utils">spring-ai-agent-utils</a>
 *
 * @author xiaofuge bugstack.cn @小傅哥
 * 2026/2/6 08:04
 */
@Slf4j
@Service
public class DefaultToolSkillsCreateService implements ToolSkillsCreateService {

    @Override
    public ToolCallback[] buildToolCallback(AiAgentConfigTableVO.Module.ChatModel.ToolSkills toolSkills) throws Exception {

        String type = toolSkills.getType();
        String path = toolSkills.getPath();

        List<ToolCallback> toolCallbackList = new ArrayList<>();

        if ("directory".equals(type)){
            ToolCallback toolCallback = SkillsTool.builder()
                    .addSkillsDirectory(path)
                    .build();
            toolCallbackList.add(toolCallback);
        }

        if ("resource".equals(type)){
            ToolCallback toolCallback = SkillsTool.builder()
                    .addSkillsDirectory(resolveResourceDirectory(path))
                    .build();
            toolCallbackList.add(toolCallback);
        }

        return toolCallbackList.toArray(new ToolCallback[0]);
    }

    private String resolveResourceDirectory(String path) throws IOException, URISyntaxException {
        ClassPathResource resource = new ClassPathResource(path);
        try {
            return resource.getFile().getAbsolutePath();
        } catch (IOException ignored) {
            return extractResourceDirectory(path).toAbsolutePath().toString();
        }
    }

    private Path extractResourceDirectory(String path) throws IOException, URISyntaxException {
        String normalizedPath = path.endsWith("/") ? path : path + "/";
        Path targetDirectory = Files.createTempDirectory("ai-agent-skills-");
        boolean copied = copyFromClasspath(normalizedPath, targetDirectory);

        if (!copied) {
            URL resourceUrl = Thread.currentThread().getContextClassLoader().getResource(normalizedPath);
            if (resourceUrl != null && "file".equals(resourceUrl.getProtocol())) {
                Path sourceDirectory = Path.of(resourceUrl.toURI());
                copyDirectory(sourceDirectory, targetDirectory);
                copied = true;
            }
        }

        if (!copied) {
            throw new IOException("Failed to extract skills resource: " + path);
        }

        return targetDirectory;
    }

    private boolean copyFromClasspath(String normalizedPath, Path targetDirectory) throws IOException {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] resources = resolver.getResources("classpath*:" + normalizedPath + "**/*");
        boolean copied = false;
        for (Resource resource : resources) {
            if (!resource.isReadable()) {
                continue;
            }
            String relativeName = getRelativeResourceName(resource, normalizedPath);
            if (relativeName.isBlank() || relativeName.endsWith("/")) {
                continue;
            }
            Path outputFile = targetDirectory.resolve(relativeName).normalize();
            if (!outputFile.startsWith(targetDirectory)) {
                continue;
            }
            Files.createDirectories(outputFile.getParent());
            try (InputStream inputStream = resource.getInputStream()) {
                Files.copy(inputStream, outputFile);
                copied = true;
            }
        }
        return copied;
    }

    private String getRelativeResourceName(Resource resource, String normalizedPath) throws IOException {
        String url = resource.getURL().toString();
        int index = url.indexOf(normalizedPath);
        if (index >= 0) {
            return url.substring(index + normalizedPath.length());
        }
        return resource.getFilename() == null ? "" : resource.getFilename();
    }

    private void copyDirectory(Path sourceDirectory, Path targetDirectory) throws IOException {
        try (var stream = Files.walk(sourceDirectory)) {
            List<Path> paths = stream.sorted(Comparator.naturalOrder()).toList();
            for (Path source : paths) {
                Path relativePath = sourceDirectory.relativize(source);
                Path target = targetDirectory.resolve(relativePath).normalize();
                if (!target.startsWith(targetDirectory)) {
                    continue;
                }
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target);
                }
            }
        }
    }

}
