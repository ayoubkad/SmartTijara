package com.smarttijara.product;

import com.smarttijara.security.AuthenticatedSeller;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.MediaType;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;
    private final ProductMediaService productMediaService;
    private final com.smarttijara.storage.ImageStorageService imageStorageService;

    @PostMapping(value = "/media/signature", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ProductDTOs.MediaUploadSignatureResponse signMediaUpload(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @Valid @RequestBody ProductDTOs.MediaUploadSignatureRequest request) {
        var signed = productMediaService.sign(requireSellerId(authenticatedSeller), request.mediaType());
        return toSignatureResponse(signed);
    }

    @PostMapping(value = "/media/signatures", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ProductDTOs.BatchMediaUploadSignatureResponse signMediaUploads(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @Valid @RequestBody ProductDTOs.BatchMediaUploadSignatureRequest request) {
        List<String> mediaTypes = request.items().stream()
                .map(ProductDTOs.MediaUploadSignatureRequest::mediaType)
                .toList();
        var signatures = productMediaService.signBatch(requireSellerId(authenticatedSeller), mediaTypes).stream()
                .map(ProductController::toSignatureResponse)
                .toList();
        return new ProductDTOs.BatchMediaUploadSignatureResponse(signatures);
    }

    private static ProductDTOs.MediaUploadSignatureResponse toSignatureResponse(
            com.smarttijara.storage.CloudinaryMedia.SignedUpload signed) {
        return new ProductDTOs.MediaUploadSignatureResponse(signed.cloudName(), signed.apiKey(), signed.timestamp(),
                signed.signature(), signed.folder(), signed.publicId(), signed.resourceType(), signed.allowedFormats(),
                signed.eager(), signed.maxFileSizeBytes(), signed.maxDurationSeconds());
    }

    @DeleteMapping("/media/staged")
    public ResponseEntity<Void> discardStagedMedia(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @RequestParam("publicId") String publicId) {
        productMediaService.discardStaged(requireSellerId(authenticatedSeller), publicId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ProductDTOs.ProductResponse> createProductJson(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @Valid @RequestBody ProductDTOs.CreateProductRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(productService.createProduct(requireSellerId(authenticatedSeller), request, null));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ProductDTOs.ProductResponse> createProduct(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @Valid @RequestPart("product") ProductDTOs.CreateProductRequest request,
            @RequestPart(value = "image", required = false) MultipartFile image
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        String imageUrl = uploadLegacyImage(sellerId, request.media(), image);
        try {
            ProductDTOs.ProductResponse response = productService.createProduct(sellerId, request, imageUrl);
            return ResponseEntity.status(HttpStatus.CREATED).body(response);
        } catch (RuntimeException failure) {
            discardLegacyUpload(sellerId, imageUrl);
            throw failure;
        }
    }

    @GetMapping
    public Page<ProductDTOs.ProductResponse> getProducts(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return productService.getProducts(sellerId, pageable);
    }

    @PutMapping(value = "/{productId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ProductDTOs.ProductResponse> updateProductJson(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @org.springframework.web.bind.annotation.PathVariable UUID productId,
            @Valid @RequestBody ProductDTOs.UpdateProductRequest request) {
        return ResponseEntity.ok(productService.updateProduct(requireSellerId(authenticatedSeller), productId, request, null));
    }

    @PutMapping(value = "/{productId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ProductDTOs.ProductResponse> updateProduct(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @org.springframework.web.bind.annotation.PathVariable UUID productId,
            @Valid @RequestPart("product") ProductDTOs.UpdateProductRequest request,
            @RequestPart(value = "image", required = false) MultipartFile image
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        String imageUrl = uploadLegacyImage(sellerId, request.media(), image);
        try {
            return ResponseEntity.ok(productService.updateProduct(sellerId, productId, request, imageUrl));
        } catch (RuntimeException failure) {
            discardLegacyUpload(sellerId, imageUrl);
            throw failure;
        }
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/{productId}")
    public ResponseEntity<Void> deleteProduct(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @org.springframework.web.bind.annotation.PathVariable UUID productId
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        productService.deleteProduct(sellerId, productId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/bulk-import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ProductCsvImportDTOs.ImportResponse> bulkImportProducts(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @RequestPart("file") MultipartFile file,
            @RequestPart(value = "options", required = false) ProductCsvImportDTOs.ImportOptions options
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        ProductCsvImportDTOs.ImportResponse response = productService.bulkImportProducts(sellerId, file, options);
        return ResponseEntity.ok(response);
    }

    @GetMapping(value = "/import/template", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> importTemplate(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        requireSellerId(authenticatedSeller);
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=smarttijara-produits.csv")
                .header("Cache-Control", "no-store")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(ProductCsvImportAnalyzer.officialTemplateContent());
    }

    @PostMapping(value = "/import/analyze", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ProductCsvImportDTOs.AnalysisResponse> analyzeProductImport(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @RequestPart("file") MultipartFile file,
            @RequestPart(value = "options", required = false) ProductCsvImportDTOs.ImportOptions options
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return ResponseEntity.ok(productService.analyzeProductImport(sellerId, file, options));
    }

    @ExceptionHandler(ProductCsvImportException.class)
    public ResponseEntity<ProductCsvImportDTOs.ImportResponse> handleImportException(ProductCsvImportException exception) {
        return ResponseEntity.status(exception.status()).body(exception.response());
    }

    private String uploadLegacyImage(UUID sellerId, java.util.List<ProductDTOs.ProductMediaInput> media, MultipartFile image) {
        if (media != null) {
            return null;
        }
        if (image == null || image.isEmpty()) {
            return null;
        }
        return imageStorageService.uploadImage(sellerId, image);
    }

    private void discardLegacyUpload(UUID sellerId, String imageUrl) {
        if (imageUrl != null) {
            imageStorageService.deleteImageByUrl(sellerId, imageUrl);
        }
    }

    private static UUID requireSellerId(AuthenticatedSeller authenticatedSeller) {
        if (authenticatedSeller == null || authenticatedSeller.sellerId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required.");
        }
        return authenticatedSeller.sellerId();
    }
}
