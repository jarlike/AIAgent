package cn.bugstack.ai.domain.agent.service.armory.matter.mcp.server;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import lombok.Data;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Service
public class WorkspaceMcpService {

    private static final int DEFAULT_MAX_READ_CHARS = 60000;
    private static final int MAX_READ_CHARS = 200000;
    private static final int MAX_SEARCH_FILE_BYTES = 1024 * 1024;
    private static final Set<String> IGNORED_DIRECTORIES = new HashSet<>(Arrays.asList(
            ".git", ".idea", ".vscode", "target", "node_modules", "dist", "build", ".mvn"
    ));
    private static final List<String> DEFAULT_SEARCH_EXTENSIONS = Arrays.asList(
            ".java", ".xml", ".yml", ".yaml", ".properties", ".md", ".html", ".css",
            ".js", ".ts", ".json", ".sql", ".txt", ".sh", ".bat", ".cmd"
    );

    @Value("${ai.agent.workspace.root:}")
    private String workspaceRoot;

    @Value("${ai.agent.workspace.output-dir:data/outputs}")
    private String outputDirectory;

    @Tool(description = "List files under the configured workspace root. Use this before reading code to understand project structure.")
    public ListFilesResponse listWorkspaceFiles(ListFilesRequest request) throws IOException {
        ListFilesRequest safeRequest = request == null ? new ListFilesRequest() : request;
        Path start = resolveWorkspacePath(StringUtils.defaultString(safeRequest.getPath()));
        int maxDepth = clamp(safeRequest.getMaxDepth() == null ? 3 : safeRequest.getMaxDepth(), 1, 8);
        int maxEntries = clamp(safeRequest.getMaxEntries() == null ? 300 : safeRequest.getMaxEntries(), 1, 2000);
        boolean includeDirectories = safeRequest.getIncludeDirectories() == null || safeRequest.getIncludeDirectories();

        List<FileEntry> entries = new ArrayList<>();
        Files.walkFileTree(start, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), maxDepth, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (!dir.equals(start) && isIgnoredDirectory(dir)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                if (!dir.equals(start) && includeDirectories) {
                    entries.add(toFileEntry(dir, attrs, "directory"));
                }
                return entries.size() >= maxEntries ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isDirectory() && isIgnoredDirectory(file)) {
                    return FileVisitResult.CONTINUE;
                }
                entries.add(toFileEntry(file, attrs, attrs.isDirectory() ? "directory" : "file"));
                return entries.size() >= maxEntries ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }
        });

        ListFilesResponse response = new ListFilesResponse();
        response.setWorkspaceRoot(getWorkspaceRootPath().toString());
        response.setPath(toRelativePath(start));
        response.setEntries(entries);
        response.setTruncated(entries.size() >= maxEntries);
        response.setTree(renderTree(entries));
        return response;
    }

    @Tool(description = "Read a UTF-8 text/code file from the configured workspace root.")
    public ReadFileResponse readWorkspaceFile(ReadFileRequest request) throws IOException {
        requireRequest(request, "path is required");
        Path file = resolveWorkspacePath(request.getPath());
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("path is not a file: " + request.getPath());
        }
        int maxChars = clamp(request.getMaxChars() == null ? DEFAULT_MAX_READ_CHARS : request.getMaxChars(), 1, MAX_READ_CHARS);
        byte[] bytes = readLimitedBytes(file, maxChars * 4 + 4);
        String content = new String(bytes, StandardCharsets.UTF_8);
        boolean truncated = content.length() > maxChars || Files.size(file) > bytes.length;
        if (content.length() > maxChars) {
            content = content.substring(0, maxChars);
        }

        ReadFileResponse response = new ReadFileResponse();
        response.setPath(toRelativePath(file));
        response.setAbsolutePath(file.toString());
        response.setContent(content);
        response.setSize(Files.size(file));
        response.setTruncated(truncated);
        response.setLastModified(Files.getLastModifiedTime(file).toInstant().toString());
        return response;
    }

    @Tool(description = "Search code/text files in the configured workspace root by plain keyword.")
    public SearchCodeResponse searchWorkspaceCode(SearchCodeRequest request) throws IOException {
        requireRequest(request, "keyword is required");
        if (StringUtils.isBlank(request.getKeyword())) {
            throw new IllegalArgumentException("keyword is required");
        }
        Path start = resolveWorkspacePath(StringUtils.defaultString(request.getPath()));
        int maxResults = clamp(request.getMaxResults() == null ? 100 : request.getMaxResults(), 1, 1000);
        boolean caseSensitive = request.getCaseSensitive() != null && request.getCaseSensitive();
        List<String> extensions = normalizeExtensions(request.getExtensions());

        String needle = caseSensitive ? request.getKeyword() : request.getKeyword().toLowerCase(Locale.ROOT);
        List<SearchMatch> matches = new ArrayList<>();

        Files.walkFileTree(start, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (!dir.equals(start) && isIgnoredDirectory(dir)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return matches.size() >= maxResults ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (matches.size() >= maxResults) {
                    return FileVisitResult.TERMINATE;
                }
                if (!Files.isRegularFile(file) || Files.size(file) > MAX_SEARCH_FILE_BYTES || !hasAllowedExtension(file, extensions)) {
                    return FileVisitResult.CONTINUE;
                }
                searchFile(file, needle, caseSensitive, maxResults, matches);
                return matches.size() >= maxResults ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }
        });

        SearchCodeResponse response = new SearchCodeResponse();
        response.setKeyword(request.getKeyword());
        response.setMatches(matches);
        response.setCount(matches.size());
        response.setTruncated(matches.size() >= maxResults);
        return response;
    }

    @Tool(description = "Write or overwrite a UTF-8 file inside the configured workspace root.")
    public WriteFileResponse writeWorkspaceFile(WriteFileRequest request) throws IOException {
        requireRequest(request, "path is required");
        Path file = resolveWorkspacePath(request.getPath());
        if (Files.exists(file) && !(request.getOverwrite() == null || request.getOverwrite())) {
            throw new IllegalArgumentException("file already exists and overwrite is false: " + request.getPath());
        }
        if (request.getCreateParents() == null || request.getCreateParents()) {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        }
        byte[] bytes = StringUtils.defaultString(request.getContent()).getBytes(StandardCharsets.UTF_8);
        Files.write(file, bytes);

        WriteFileResponse response = new WriteFileResponse();
        response.setPath(toRelativePath(file));
        response.setAbsolutePath(file.toString());
        response.setBytes((long) bytes.length);
        response.setMessage("written");
        return response;
    }

    @Tool(description = "Replace text inside a UTF-8 file under the configured workspace root. Use for precise code edits.")
    public ReplaceTextResponse replaceWorkspaceText(ReplaceTextRequest request) throws IOException {
        requireRequest(request, "path and search are required");
        if (StringUtils.isEmpty(request.getSearch())) {
            throw new IllegalArgumentException("search is required");
        }
        Path file = resolveWorkspacePath(request.getPath());
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("path is not a file: " + request.getPath());
        }
        String content = Files.readString(file, StandardCharsets.UTF_8);
        String replacement = StringUtils.defaultString(request.getReplacement());
        int replacements = countOccurrences(content, request.getSearch());
        if (replacements == 0) {
            ReplaceTextResponse response = new ReplaceTextResponse();
            response.setPath(toRelativePath(file));
            response.setReplacements(0);
            response.setMessage("search text not found");
            return response;
        }
        boolean replaceAll = request.getReplaceAll() == null || request.getReplaceAll();
        String updated = replaceAll
                ? content.replace(request.getSearch(), replacement)
                : replaceFirstLiteral(content, request.getSearch(), replacement);
        Files.writeString(file, updated, StandardCharsets.UTF_8);

        ReplaceTextResponse response = new ReplaceTextResponse();
        response.setPath(toRelativePath(file));
        response.setAbsolutePath(file.toString());
        response.setReplacements(replaceAll ? replacements : 1);
        response.setMessage("updated");
        return response;
    }

    @Tool(description = "Generate a Word .docx document from plain text or Markdown-like content.")
    public DocumentResponse createWordDocument(DocumentRequest request) throws IOException {
        DocumentRequest safeRequest = request == null ? new DocumentRequest() : request;
        String fileName = normalizeOutputFileName(safeRequest.getFileName(), ".docx");
        Path file1 = getOutputDirectoryPath().resolve(fileName).normalize();
        ensureInsideWorkspace(file1);
        Files.createDirectories(file1.getParent());
        writeDocx(file1, StringUtils.defaultIfBlank(safeRequest.getTitle(), "Document"), StringUtils.defaultString(safeRequest.getContent()));
        return toDocumentResponse("docx", file1);
    }

    @Tool(description = "Generate a PDF document from plain text or Markdown-like content.")
    public DocumentResponse createPdfDocument(DocumentRequest request) throws IOException {
        DocumentRequest safeRequest = request == null ? new DocumentRequest() : request;
        String fileName = normalizeOutputFileName(safeRequest.getFileName(), ".pdf");
        Path file = getOutputDirectoryPath().resolve(fileName).normalize();
        ensureInsideWorkspace(file);
        Files.createDirectories(file.getParent());
        Files.write(file, buildPdf(StringUtils.defaultIfBlank(safeRequest.getTitle(), "Document"), StringUtils.defaultString(safeRequest.getContent())));
        return toDocumentResponse("pdf", file);
    }

    public DownloadFile openDownloadFile(String path) throws IOException {
        Path file = resolveWorkspacePath(path);
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("download path is not a file: " + path);
        }
        DownloadFile downloadFile = new DownloadFile();
        downloadFile.setFile(file);
        downloadFile.setFileName(file.getFileName().toString());
        downloadFile.setContentType(detectContentType(file));
        downloadFile.setSize(Files.size(file));
        return downloadFile;
    }

    private void searchFile(Path file, String needle, boolean caseSensitive, int maxResults, List<SearchMatch> matches) {
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size() && matches.size() < maxResults; i++) {
                String line = lines.get(i);
                String haystack = caseSensitive ? line : line.toLowerCase(Locale.ROOT);
                if (haystack.contains(needle)) {
                    SearchMatch match = new SearchMatch();
                    match.setPath(toRelativePath(file));
                    match.setLineNumber(i + 1);
                    match.setLine(line);
                    matches.add(match);
                }
            }
        } catch (Exception ignored) {
            // Skip non UTF-8 or unreadable files during broad code search.
        }
    }

    private Path getWorkspaceRootPath() {
        String root = StringUtils.defaultIfBlank(workspaceRoot, System.getProperty("user.dir"));
        return Paths.get(root).toAbsolutePath().normalize();
    }

    private Path getOutputDirectoryPath() {
        Path root = getWorkspaceRootPath();
        Path output = Paths.get(StringUtils.defaultIfBlank(outputDirectory, "data/outputs"));
        Path resolved = output.isAbsolute() ? output.toAbsolutePath().normalize() : root.resolve(output).normalize();
        ensureInsideWorkspace(resolved);
        return resolved;
    }

    private Path resolveWorkspacePath(String rawPath) {
        Path root = getWorkspaceRootPath();
        String cleanPath = StringUtils.defaultString(rawPath).trim();
        Path requested = StringUtils.isBlank(cleanPath) ? root : Paths.get(cleanPath);
        Path resolved = requested.isAbsolute() ? requested.toAbsolutePath().normalize() : root.resolve(requested).normalize();
        ensureInsideWorkspace(resolved);
        return resolved;
    }

    private void ensureInsideWorkspace(Path path) {
        Path root = getWorkspaceRootPath();
        if (!path.normalize().startsWith(root)) {
            throw new IllegalArgumentException("path is outside workspace root: " + path);
        }
    }

    private FileEntry toFileEntry(Path path, BasicFileAttributes attrs, String type) {
        FileEntry entry = new FileEntry();
        entry.setPath(toRelativePath(path));
        entry.setName(path.getFileName() == null ? "" : path.getFileName().toString());
        entry.setType(type);
        entry.setSize(attrs.isDirectory() ? 0L : attrs.size());
        entry.setLastModified(attrs.lastModifiedTime().toInstant().toString());
        return entry;
    }

    private String toRelativePath(Path path) {
        Path root = getWorkspaceRootPath();
        if (path.equals(root)) {
            return "";
        }
        return root.relativize(path).toString().replace('\\', '/');
    }

    private boolean isIgnoredDirectory(Path dir) {
        Path fileName = dir.getFileName();
        return fileName != null && IGNORED_DIRECTORIES.contains(fileName.toString());
    }

    private String renderTree(List<FileEntry> entries) {
        StringBuilder builder = new StringBuilder();
        for (FileEntry entry : entries) {
            int depth = StringUtils.isBlank(entry.getPath()) ? 0 : entry.getPath().split("/").length - 1;
            builder.append("  ".repeat(Math.max(0, depth)));
            builder.append("directory".equals(entry.getType()) ? "[D] " : "[F] ");
            builder.append(entry.getPath()).append('\n');
        }
        return builder.toString();
    }

    private byte[] readLimitedBytes(Path file, int limit) throws IOException {
        try (InputStream inputStream = Files.newInputStream(file);
             ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = inputStream.read(buffer)) >= 0 && total < limit) {
                int allowed = Math.min(read, limit - total);
                outputStream.write(buffer, 0, allowed);
                total += allowed;
            }
            return outputStream.toByteArray();
        }
    }

    private List<String> normalizeExtensions(List<String> extensions) {
        if (extensions == null || extensions.isEmpty()) {
            return DEFAULT_SEARCH_EXTENSIONS;
        }
        List<String> result = new ArrayList<>();
        for (String extension : extensions) {
            if (StringUtils.isBlank(extension)) {
                continue;
            }
            String value = extension.trim().toLowerCase(Locale.ROOT);
            result.add(value.startsWith(".") ? value : "." + value);
        }
        return result.isEmpty() ? DEFAULT_SEARCH_EXTENSIONS : result;
    }

    private boolean hasAllowedExtension(Path file, List<String> extensions) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String extension : extensions) {
            if (name.endsWith(extension)) {
                return true;
            }
        }
        return false;
    }

    private int countOccurrences(String content, String search) {
        int count = 0;
        int index = 0;
        while ((index = content.indexOf(search, index)) >= 0) {
            count++;
            index += search.length();
        }
        return count;
    }

    private String replaceFirstLiteral(String content, String search, String replacement) {
        int index = content.indexOf(search);
        if (index < 0) {
            return content;
        }
        return content.substring(0, index) + replacement + content.substring(index + search.length());
    }

    private String normalizeOutputFileName(String rawName, String extension) {
        String fallback = "document-" + Instant.now().toEpochMilli() + extension;
        String name = StringUtils.defaultIfBlank(rawName, fallback).trim();
        name = name.replace('\\', '-').replace('/', '-').replace(':', '-');
        if (!name.toLowerCase(Locale.ROOT).endsWith(extension)) {
            name += extension;
        }
        return name;
    }

    private DocumentResponse toDocumentResponse(String format, Path file) throws IOException {
        String relativePath = toRelativePath(file);
        DocumentResponse response = new DocumentResponse();
        response.setFormat(format);
        response.setFileName(file.getFileName().toString());
        response.setPath(relativePath);
        response.setAbsolutePath(file.toString());
        response.setBytes(Files.size(file));
        response.setDownloadUrl("/api/v1/workspace/download?path=" + URLEncoder.encode(relativePath, StandardCharsets.UTF_8));
        return response;
    }

    private String detectContentType(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".pdf")) {
            return "application/pdf";
        }
        if (name.endsWith(".docx")) {
            return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        }
        if (name.endsWith(".html")) {
            return "text/html; charset=UTF-8";
        }
        return "application/octet-stream";
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private void requireRequest(Object request, String message) {
        if (request == null) {
            throw new IllegalArgumentException(message);
        }
    }

    private void writeDocx(Path file, String title, String content) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file), StandardCharsets.UTF_8)) {
            addZipEntry(zip, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                      <Default Extension="xml" ContentType="application/xml"/>
                      <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                      <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
                    </Types>
                    """);
            addZipEntry(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                    </Relationships>
                    """);
            addZipEntry(zip, "word/styles.xml", buildDocxStyles());
            addZipEntry(zip, "word/document.xml", buildDocxDocument(title, content));
        }
    }

    private void addZipEntry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private String buildDocxDocument(String title, String content) {
        StringBuilder body = new StringBuilder();
        appendDocxParagraph(body, title, "Title");
        String[] lines = StringUtils.defaultString(content).split("\\R", -1);
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("## ")) {
                appendDocxParagraph(body, trimmed.substring(3).trim(), "Heading2");
            } else if (trimmed.startsWith("# ")) {
                appendDocxParagraph(body, trimmed.substring(2).trim(), "Heading1");
            } else if (trimmed.startsWith("- ")) {
                appendDocxParagraph(body, "- " + trimmed.substring(2).trim(), "Normal");
            } else {
                appendDocxParagraph(body, line, "Normal");
            }
        }
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                """ + body + """
                    <w:sectPr>
                      <w:pgSz w:w="11906" w:h="16838"/>
                      <w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="708" w:footer="708" w:gutter="0"/>
                    </w:sectPr>
                  </w:body>
                </w:document>
                """;
    }

    private String buildDocxStyles() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
                    <w:name w:val="Normal"/>
                    <w:rPr><w:rFonts w:ascii="Calibri" w:eastAsia="Microsoft YaHei"/><w:sz w:val="22"/></w:rPr>
                  </w:style>
                  <w:style w:type="paragraph" w:styleId="Title">
                    <w:name w:val="Title"/>
                    <w:rPr><w:b/><w:rFonts w:ascii="Calibri" w:eastAsia="Microsoft YaHei"/><w:sz w:val="36"/></w:rPr>
                    <w:pPr><w:spacing w:after="240"/></w:pPr>
                  </w:style>
                  <w:style w:type="paragraph" w:styleId="Heading1">
                    <w:name w:val="heading 1"/>
                    <w:rPr><w:b/><w:rFonts w:ascii="Calibri" w:eastAsia="Microsoft YaHei"/><w:sz w:val="30"/></w:rPr>
                    <w:pPr><w:spacing w:before="240" w:after="120"/></w:pPr>
                  </w:style>
                  <w:style w:type="paragraph" w:styleId="Heading2">
                    <w:name w:val="heading 2"/>
                    <w:rPr><w:b/><w:rFonts w:ascii="Calibri" w:eastAsia="Microsoft YaHei"/><w:sz w:val="26"/></w:rPr>
                    <w:pPr><w:spacing w:before="180" w:after="100"/></w:pPr>
                  </w:style>
                </w:styles>
                """;
    }

    private void appendDocxParagraph(StringBuilder body, String text, String styleId) {
        body.append("<w:p><w:pPr><w:pStyle w:val=\"").append(styleId).append("\"/></w:pPr><w:r><w:t xml:space=\"preserve\">")
                .append(xmlEscape(StringUtils.defaultString(text)))
                .append("</w:t></w:r></w:p>\n");
    }

    private String xmlEscape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    private byte[] buildPdf(String title, String content) throws IOException {
        List<PdfTextLine> lines = buildPdfLines(title, content);
        List<List<PdfTextLine>> pages = paginatePdfLines(lines);
        int pageCount = Math.max(1, pages.size());
        int maxObjectId = 5 + pageCount * 2;
        byte[][] objects = new byte[maxObjectId + 1][];

        objects[1] = "<< /Type /Catalog /Pages 2 0 R >>".getBytes(StandardCharsets.ISO_8859_1);
        objects[3] = "<< /Type /Font /Subtype /Type0 /BaseFont /STSong-Light /Encoding /UniGB-UCS2-H /DescendantFonts [4 0 R] >>".getBytes(StandardCharsets.ISO_8859_1);
        objects[4] = "<< /Type /Font /Subtype /CIDFontType0 /BaseFont /STSong-Light /CIDSystemInfo << /Registry (Adobe) /Ordering (GB1) /Supplement 2 >> /FontDescriptor 5 0 R >>".getBytes(StandardCharsets.ISO_8859_1);
        objects[5] = "<< /Type /FontDescriptor /FontName /STSong-Light /Flags 6 /FontBBox [0 -120 1000 880] /ItalicAngle 0 /Ascent 880 /Descent -120 /CapHeight 880 /StemV 80 >>".getBytes(StandardCharsets.ISO_8859_1);

        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pageCount; i++) {
            int pageObjectId = 6 + i * 2;
            int contentObjectId = pageObjectId + 1;
            kids.append(pageObjectId).append(" 0 R ");
            objects[pageObjectId] = ("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> /Contents " + contentObjectId + " 0 R >>").getBytes(StandardCharsets.ISO_8859_1);
            byte[] stream = buildPdfPageStream(pages.get(i)).getBytes(StandardCharsets.ISO_8859_1);
            objects[contentObjectId] = concat(
                    ("<< /Length " + stream.length + " >>\nstream\n").getBytes(StandardCharsets.ISO_8859_1),
                    stream,
                    "\nendstream".getBytes(StandardCharsets.ISO_8859_1)
            );
        }
        objects[2] = ("<< /Type /Pages /Kids [" + kids + "] /Count " + pageCount + " >>").getBytes(StandardCharsets.ISO_8859_1);

        ByteArrayOutputStream pdf = new ByteArrayOutputStream();
        pdf.write("%PDF-1.4\n".getBytes(StandardCharsets.ISO_8859_1));
        pdf.write(new byte[]{'%', (byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3, '\n'});
        long[] offsets = new long[maxObjectId + 1];
        for (int objectId = 1; objectId <= maxObjectId; objectId++) {
            offsets[objectId] = pdf.size();
            pdf.write((objectId + " 0 obj\n").getBytes(StandardCharsets.ISO_8859_1));
            pdf.write(objects[objectId]);
            pdf.write("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        }
        long xrefOffset = pdf.size();
        pdf.write(("xref\n0 " + (maxObjectId + 1) + "\n").getBytes(StandardCharsets.ISO_8859_1));
        pdf.write("0000000000 65535 f \n".getBytes(StandardCharsets.ISO_8859_1));
        for (int objectId = 1; objectId <= maxObjectId; objectId++) {
            pdf.write(String.format(Locale.ROOT, "%010d 00000 n \n", offsets[objectId]).getBytes(StandardCharsets.ISO_8859_1));
        }
        pdf.write(("trailer\n<< /Size " + (maxObjectId + 1) + " /Root 1 0 R >>\nstartxref\n" + xrefOffset + "\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1));
        return pdf.toByteArray();
    }

    private List<PdfTextLine> buildPdfLines(String title, String content) {
        List<PdfTextLine> lines = new ArrayList<>();
        for (String line : wrapPdfText(StringUtils.defaultIfBlank(title, "Document"), 50)) {
            lines.add(new PdfTextLine(line, 18));
        }
        lines.add(new PdfTextLine("", 12));
        for (String rawLine : StringUtils.defaultString(content).split("\\R", -1)) {
            String line = rawLine.trim();
            int fontSize = 12;
            if (line.startsWith("## ")) {
                line = line.substring(3).trim();
                fontSize = 15;
            } else if (line.startsWith("# ")) {
                line = line.substring(2).trim();
                fontSize = 16;
            }
            if (StringUtils.isBlank(line)) {
                lines.add(new PdfTextLine("", fontSize));
                continue;
            }
            int maxUnits = fontSize >= 16 ? 58 : 82;
            for (String wrapped : wrapPdfText(line, maxUnits)) {
                lines.add(new PdfTextLine(wrapped, fontSize));
            }
        }
        return lines;
    }

    private List<List<PdfTextLine>> paginatePdfLines(List<PdfTextLine> lines) {
        List<List<PdfTextLine>> pages = new ArrayList<>();
        List<PdfTextLine> page = new ArrayList<>();
        int cursorY = 792;
        for (PdfTextLine line : lines) {
            int leading = line.fontSize + 5;
            if (cursorY < 56) {
                pages.add(page);
                page = new ArrayList<>();
                cursorY = 792;
            }
            line.y = cursorY;
            page.add(line);
            cursorY -= leading;
        }
        if (!page.isEmpty()) {
            pages.add(page);
        }
        if (pages.isEmpty()) {
            pages.add(new ArrayList<>());
        }
        return pages;
    }

    private String buildPdfPageStream(List<PdfTextLine> lines) {
        StringBuilder stream = new StringBuilder();
        for (PdfTextLine line : lines) {
            if (StringUtils.isBlank(line.text)) {
                continue;
            }
            stream.append("BT /F1 ").append(line.fontSize).append(" Tf 1 0 0 1 50 ")
                    .append(line.y).append(" Tm <").append(toUtf16Hex(line.text)).append("> Tj ET\n");
        }
        return stream.toString();
    }

    private List<String> wrapPdfText(String text, int maxUnits) {
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int units = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            int charUnits = ch <= 0x007F ? 1 : 2;
            if (units + charUnits > maxUnits && current.length() > 0) {
                lines.add(current.toString());
                current.setLength(0);
                units = 0;
            }
            current.append(ch);
            units += charUnits;
        }
        if (current.length() > 0) {
            lines.add(current.toString());
        }
        return lines.isEmpty() ? List.of("") : lines;
    }

    private String toUtf16Hex(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_16BE);
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            hex.append(String.format(Locale.ROOT, "%02X", value & 0xFF));
        }
        return hex.toString();
    }

    private byte[] concat(byte[]... parts) throws IOException {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            outputStream.write(part);
        }
        return outputStream.toByteArray();
    }

    private static class PdfTextLine {
        private final String text;
        private final int fontSize;
        private int y;

        private PdfTextLine(String text, int fontSize) {
            this.text = text;
            this.fontSize = fontSize;
        }
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ListFilesRequest {
        @JsonProperty(value = "path")
        @JsonPropertyDescription("Workspace-relative directory path. Empty means workspace root.")
        private String path;
        @JsonProperty(value = "maxDepth")
        @JsonPropertyDescription("Maximum directory depth, 1-8.")
        private Integer maxDepth;
        @JsonProperty(value = "maxEntries")
        @JsonPropertyDescription("Maximum entries to return.")
        private Integer maxEntries;
        @JsonProperty(value = "includeDirectories")
        @JsonPropertyDescription("Whether directory entries should be included.")
        private Boolean includeDirectories;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ListFilesResponse {
        private String workspaceRoot;
        private String path;
        private List<FileEntry> entries;
        private String tree;
        private Boolean truncated;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class FileEntry {
        private String path;
        private String name;
        private String type;
        private Long size;
        private String lastModified;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ReadFileRequest {
        @JsonProperty(required = true, value = "path")
        @JsonPropertyDescription("Workspace-relative file path.")
        private String path;
        @JsonProperty(value = "maxChars")
        @JsonPropertyDescription("Maximum characters to return.")
        private Integer maxChars;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ReadFileResponse {
        private String path;
        private String absolutePath;
        private String content;
        private Long size;
        private Boolean truncated;
        private String lastModified;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SearchCodeRequest {
        @JsonProperty(value = "path")
        @JsonPropertyDescription("Workspace-relative directory path. Empty means workspace root.")
        private String path;
        @JsonProperty(required = true, value = "keyword")
        @JsonPropertyDescription("Plain keyword to search for.")
        private String keyword;
        @JsonProperty(value = "maxResults")
        @JsonPropertyDescription("Maximum match count.")
        private Integer maxResults;
        @JsonProperty(value = "caseSensitive")
        @JsonPropertyDescription("Whether search should be case sensitive.")
        private Boolean caseSensitive;
        @JsonProperty(value = "extensions")
        @JsonPropertyDescription("Optional file extensions, for example java,yml,html.")
        private List<String> extensions;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SearchCodeResponse {
        private String keyword;
        private Integer count;
        private Boolean truncated;
        private List<SearchMatch> matches;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class SearchMatch {
        private String path;
        private Integer lineNumber;
        private String line;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WriteFileRequest {
        @JsonProperty(required = true, value = "path")
        @JsonPropertyDescription("Workspace-relative output file path.")
        private String path;
        @JsonProperty(value = "content")
        @JsonPropertyDescription("UTF-8 text content.")
        private String content;
        @JsonProperty(value = "overwrite")
        @JsonPropertyDescription("Whether existing file can be overwritten. Defaults to true.")
        private Boolean overwrite;
        @JsonProperty(value = "createParents")
        @JsonPropertyDescription("Whether parent directories should be created. Defaults to true.")
        private Boolean createParents;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class WriteFileResponse {
        private String path;
        private String absolutePath;
        private Long bytes;
        private String message;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ReplaceTextRequest {
        @JsonProperty(required = true, value = "path")
        @JsonPropertyDescription("Workspace-relative file path.")
        private String path;
        @JsonProperty(required = true, value = "search")
        @JsonPropertyDescription("Literal text to find.")
        private String search;
        @JsonProperty(value = "replacement")
        @JsonPropertyDescription("Literal replacement text.")
        private String replacement;
        @JsonProperty(value = "replaceAll")
        @JsonPropertyDescription("Replace all occurrences. Defaults to true.")
        private Boolean replaceAll;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ReplaceTextResponse {
        private String path;
        private String absolutePath;
        private Integer replacements;
        private String message;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DocumentRequest {
        @JsonProperty(value = "title")
        @JsonPropertyDescription("Document title.")
        private String title;
        @JsonProperty(value = "fileName")
        @JsonPropertyDescription("Output file name. The expected extension is added when missing.")
        private String fileName;
        @JsonProperty(value = "content")
        @JsonPropertyDescription("Plain text or Markdown-like document content.")
        private String content;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DocumentResponse {
        private String format;
        private String fileName;
        private String path;
        private String absolutePath;
        private Long bytes;
        private String downloadUrl;
    }

    @Data
    public static class DownloadFile {
        private Path file;
        private String fileName;
        private String contentType;
        private Long size;
    }

}
