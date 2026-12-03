package com.epl.gateway.controllers;

import com.epl.gateway.configurations.OpenApiConfiguration;
import com.epl.gateway.configurations.TenantScoped;
import com.epl.gateway.rpc.CallMetadata;
import com.epl.gateway.rpc.ProtoJson;
import com.epl.gateway.rpc.RpcInvoker;
import com.epl.gateway.rpc.RpcRegistry;
import com.epl.integration.v1.DocumentChunk;
import com.epl.integration.v1.DocumentServiceGrpc;
import com.google.protobuf.ByteString;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Objects;

/**
 * Document intake: a supplier / shipper document as multipart, streamed to
 * epl.integration.v1.DocumentService/SubmitDocument in chunks. The other DocumentService RPCs (get, list, edit,
 * approve …) are ordinary /rpc routes.
 */
@Tag(name = "Files", description = "Report downloads and file uploads")
@RequiredArgsConstructor
@RestController
public class DocumentController {

    private static final int CHUNK_SIZE = 64 * 1024;
    private static final String BACKEND = RpcRegistry.backendOf(DocumentServiceGrpc.SERVICE_NAME);

    private final RpcInvoker invoker;

    @Operation(summary = "Submit a document (packing list, ASN …) to be read into a draft arrival",
            description = "Streamed in 64 KiB chunks to epl.integration.v1.DocumentService/SubmitDocument. "
                    + "Reading starts at once; follow it with DocumentService/GetDocument.")
    @ApiResponse(responseCode = "200", description = "The document, RECEIVED",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(ref = "#/components/schemas/epl.integration.v1.Document")))
    @ApiResponse(responseCode = "default", description = "gRPC status mapped to HTTP",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(ref = OpenApiConfiguration.API_ERROR_REF)))
    @TenantScoped
    @PostMapping(value = "/files/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<String> submit(@Parameter(description = ".csv, .xlsx or a PDF with a text layer")
                                         @RequestParam("file") MultipartFile file,
                                         @Parameter(description = "ARRIVAL", example = "ARRIVAL")
                                         @RequestParam(value = "kind", defaultValue = "ARRIVAL") String kind,
                                         HttpServletRequest request) throws IOException {
        var header = DocumentChunk.Header.newBuilder()
                .setFileName(Objects.requireNonNullElse(file.getOriginalFilename(), ""))
                .setContentType(Objects.requireNonNullElse(file.getContentType(), MediaType.APPLICATION_OCTET_STREAM_VALUE))
                .setKind(kind)
                .build();

        var result = invoker.clientStreaming(BACKEND, DocumentServiceGrpc.getSubmitDocumentMethod(), CallMetadata.from(request), chunks -> {
            chunks.onNext(DocumentChunk.newBuilder().setHeader(header).build());
            try (var in = file.getInputStream()) {
                var buffer = new byte[CHUNK_SIZE];
                int read;
                while ((read = in.readNBytes(buffer, 0, CHUNK_SIZE)) > 0) {
                    chunks.onNext(DocumentChunk.newBuilder().setData(ByteString.copyFrom(buffer, 0, read)).build());
                }
            }
        });

        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ProtoJson.print(result));
    }
}
