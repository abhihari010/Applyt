package com.apptracker.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class R2StorageServiceTest {

    @Test
    void theUploadUrlOnlyWorksForTheSizeThatWasChecked() {
        try (S3Presigner presigner = S3Presigner.builder().region(Region.US_EAST_1)
                .endpointOverride(URI.create("https://r2.test"))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("id", "key")))
                .build()) {
            R2StorageService r2 = new R2StorageService(presigner, null);
            ReflectionTestUtils.setField(r2, "bucket", "files");
            assertThat(r2.generatePresignedUploadUrl(UUID.randomUUID(), UUID.randomUUID(), "cv.pdf",
                    "application/pdf", 1024).getUploadUrl()).contains("X-Amz-SignedHeaders=content-length%3Bhost");
        }
    }
}
