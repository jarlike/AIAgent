package cn.bugstack.ai.trigger.http;

import cn.bugstack.ai.api.response.Response;
import cn.bugstack.ai.domain.agent.service.armory.matter.mcp.server.WorkspaceMcpService;
import cn.bugstack.ai.types.enums.ResponseCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.io.IOException;
import java.nio.file.Files;

@Slf4j
@RestController
@RequestMapping("/api/v1/workspace/")
@CrossOrigin(origins = "*")
public class WorkspaceController {

    @Resource
    private WorkspaceMcpService workspaceMcpService;

    @PostMapping("files")
    public Response<WorkspaceMcpService.ListFilesResponse> listFiles(@RequestBody(required = false) WorkspaceMcpService.ListFilesRequest request) {
        try {
            return success(workspaceMcpService.listWorkspaceFiles(request));
        } catch (Exception e) {
            log.error("list workspace files failed", e);
            return fail(e);
        }
    }

    @PostMapping("read")
    public Response<WorkspaceMcpService.ReadFileResponse> readFile(@RequestBody WorkspaceMcpService.ReadFileRequest request) {
        try {
            return success(workspaceMcpService.readWorkspaceFile(request));
        } catch (Exception e) {
            log.error("read workspace file failed", e);
            return fail(e);
        }
    }

    @PostMapping("search")
    public Response<WorkspaceMcpService.SearchCodeResponse> searchCode(@RequestBody WorkspaceMcpService.SearchCodeRequest request) {
        try {
            return success(workspaceMcpService.searchWorkspaceCode(request));
        } catch (Exception e) {
            log.error("search workspace code failed", e);
            return fail(e);
        }
    }

    @PostMapping("write")
    public Response<WorkspaceMcpService.WriteFileResponse> writeFile(@RequestBody WorkspaceMcpService.WriteFileRequest request) {
        try {
            return success(workspaceMcpService.writeWorkspaceFile(request));
        } catch (Exception e) {
            log.error("write workspace file failed", e);
            return fail(e);
        }
    }

    @PostMapping("replace")
    public Response<WorkspaceMcpService.ReplaceTextResponse> replaceText(@RequestBody WorkspaceMcpService.ReplaceTextRequest request) {
        try {
            return success(workspaceMcpService.replaceWorkspaceText(request));
        } catch (Exception e) {
            log.error("replace workspace text failed", e);
            return fail(e);
        }
    }

    @PostMapping("document/pdf")
    public Response<WorkspaceMcpService.DocumentResponse> createPdf(@RequestBody WorkspaceMcpService.DocumentRequest request) {
        try {
            return success(workspaceMcpService.createPdfDocument(request));
        } catch (Exception e) {
            log.error("create pdf failed", e);
            return fail(e);
        }
    }

    @PostMapping("document/docx")
    public Response<WorkspaceMcpService.DocumentResponse> createDocx(@RequestBody WorkspaceMcpService.DocumentRequest request) {
        try {
            return success(workspaceMcpService.createWordDocument(request));
        } catch (Exception e) {
            log.error("create docx failed", e);
            return fail(e);
        }
    }

    @GetMapping("download")
    public ResponseEntity<InputStreamResource> download(@RequestParam("path") String path) throws IOException {
        WorkspaceMcpService.DownloadFile downloadFile = workspaceMcpService.openDownloadFile(path);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(downloadFile.getContentType()));
        headers.setContentLength(downloadFile.getSize());
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(downloadFile.getFileName(), java.nio.charset.StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok()
                .headers(headers)
                .body(new InputStreamResource(Files.newInputStream(downloadFile.getFile())));
    }

    private <T> Response<T> success(T data) {
        return Response.<T>builder()
                .code(ResponseCode.SUCCESS.getCode())
                .info(ResponseCode.SUCCESS.getInfo())
                .data(data)
                .build();
    }

    private <T> Response<T> fail(Exception e) {
        return Response.<T>builder()
                .code(ResponseCode.UN_ERROR.getCode())
                .info(e.getMessage() == null ? ResponseCode.UN_ERROR.getInfo() : e.getMessage())
                .build();
    }

}
