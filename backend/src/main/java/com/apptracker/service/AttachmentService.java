package com.apptracker.service;

import com.apptracker.dto.*;
import com.apptracker.exception.BadRequestException;
import com.apptracker.exception.ResourceNotFoundException;
import com.apptracker.model.*;
import com.apptracker.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class AttachmentService {

    private final AttachmentRepository attachmentRepository;
    private final ApplicationService applicationService;
    private final ActivityRepository activityRepository;
    private final R2StorageService r2StorageService;
    private final FileCleanup fileCleanup;

    public AttachmentService(AttachmentRepository attachmentRepository,
            ApplicationService applicationService,
            ActivityRepository activityRepository,
            R2StorageService r2StorageService,
            FileCleanup fileCleanup) {
        this.attachmentRepository = attachmentRepository;
        this.applicationService = applicationService;
        this.activityRepository = activityRepository;
        this.r2StorageService = r2StorageService;
        this.fileCleanup = fileCleanup;
    }

    @Transactional
    public PresignResponse generatePresignedUrl(UUID userId, UUID appId, PresignRequest request) {
        // Verify ownership
        applicationService.getApplicationEntityById(userId, appId);

        // Validate file
        if (!R2StorageService.isAllowedContentType(request.getContentType())) {
            throw new BadRequestException("File type not allowed. Allowed types: PDF, DOC, DOCX, TXT, images");
        }

        if (request.getSizeBytes() == null || request.getSizeBytes() < 0) {
            throw new BadRequestException("File size is required");
        }

        if (request.getSizeBytes() > R2StorageService.MAX_FILE_SIZE) {
            throw new BadRequestException("File too large. Maximum size is 10MB");
        }
        checkRoomForOneMore(appId);

        R2StorageService.PresignedUploadUrl presigned = r2StorageService.generatePresignedUploadUrl(
                userId, appId, request.getFileName(), request.getContentType(),
                request.getSizeBytes());
        fileCleanup.uploadStarted(presigned.getObjectKey());

        return new PresignResponse(presigned.getUploadUrl(), presigned.getObjectKey(), presigned.getExpiresAt());
    }

    @Transactional
    public Attachment confirmAttachment(UUID userId, UUID appId, ConfirmAttachmentRequest request) {
        // Verify ownership
        applicationService.getApplicationEntityById(userId, appId);

        // Only accept keys from this application's folder, as issued by the presign step. Otherwise a
        // client could attach another user's file, then download or delete it.
        String key = request.getObjectKey();
        String expectedPrefix = String.format("users/%s/apps/%s/", userId, appId);
        if (key == null || !key.startsWith(expectedPrefix) || key.contains("..")) {
            throw new BadRequestException("Invalid object key");
        }

        if (!fileCleanup.keep(key)) {
            throw new BadRequestException("The file didn't finish uploading. Please try again");
        }
        long size = r2StorageService.uploadedSize(key);
        if (size > R2StorageService.MAX_FILE_SIZE) {
            r2StorageService.deleteObject(key);
            throw new BadRequestException("File too large. Maximum size is 10MB");
        }

        // Locked so uploads finishing at the same moment can't pass the limit together.
        attachmentRepository.lockApplication(appId);
        checkRoomForOneMore(appId);

        Attachment attachment = new Attachment();
        attachment.setApplicationId(appId);
        attachment.setObjectKey(request.getObjectKey());
        attachment.setFileName(request.getFileName());
        attachment.setContentType(request.getContentType());
        attachment.setSizeBytes(size);

        Attachment saved = attachmentRepository.save(attachment);

        // Log activity
        Activity activity = new Activity();
        activity.setApplicationId(appId);
        activity.setType(Activity.ActivityType.FILE_UPLOADED);
        activity.setMessage("File uploaded: " + request.getFileName());
        activityRepository.save(activity);

        return saved;
    }

    private void checkRoomForOneMore(UUID appId) {
        if (attachmentRepository.countByApplicationId(appId) >= R2StorageService.MAX_FILES_PER_APPLICATION) {
            throw new BadRequestException("An application can have up to "
                    + R2StorageService.MAX_FILES_PER_APPLICATION + " files. Delete one to add another");
        }
    }

    public List<Attachment> getAttachments(UUID userId, UUID appId) {
        // Verify ownership
        applicationService.getApplicationEntityById(userId, appId);
        return attachmentRepository.findByApplicationIdOrderByUploadedAtDesc(appId);
    }

    public String getDownloadUrl(UUID userId, UUID attachmentId) {
        Attachment attachment = attachmentRepository.findById(attachmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Attachment not found"));

        // Verify ownership
        applicationService.getApplicationEntityById(userId, attachment.getApplicationId());

        return r2StorageService.generatePresignedDownloadUrl(attachment.getObjectKey());
    }

    public void deleteAttachment(UUID userId, UUID appId, UUID attachmentId) {
        // Verify ownership
        applicationService.getApplicationEntityById(userId, appId);
        Attachment attachment = attachmentRepository.findById(attachmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Attachment not found"));

        // Verify the attachment belongs to this application
        if (!attachment.getApplicationId().equals(appId)) {
            throw new ResourceNotFoundException("Attachment not found");
        }

        // Delete from R2 first
        r2StorageService.deleteObject(attachment.getObjectKey());

        // Then delete from database
        attachmentRepository.delete(attachment);

        // Log activity
        Activity activity = new Activity();
        activity.setApplicationId(appId);
        activity.setType(Activity.ActivityType.FILE_DELETED);
        activity.setMessage("File deleted: " + attachment.getFileName());
        activityRepository.save(activity);
    }
}