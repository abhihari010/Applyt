package com.apptracker.service;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Deletes files from storage that no attachment points to: uploads never finished, and files of deleted applications. */
@Service
public class FileCleanup {

    private static final Logger logger = LoggerFactory.getLogger(FileCleanup.class);

    private final JdbcClient jdbc;
    private final R2StorageService storage;
    private final TransactionTemplate transaction;

    public FileCleanup(JdbcClient jdbc, R2StorageService storage, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.transaction = transaction;
    }

    /** An hour, because the link to upload with works for 15 minutes. */
    public void uploadStarted(String objectKey) {
        jdbc.sql("INSERT INTO files_to_delete VALUES (:key, now() + interval '1 hour')")
                .param("key", objectKey).update();
    }

    /** False if the file was already kept, already deleted, or never started. */
    public boolean keep(String objectKey) {
        return jdbc.sql("DELETE FROM files_to_delete WHERE object_key = :key").param("key", objectKey).update() == 1;
    }

    public void deleteLater(String objectKey) {
        jdbc.sql("INSERT INTO files_to_delete VALUES (:key, now()) ON CONFLICT DO NOTHING")
                .param("key", objectKey).update();
    }

    /** Call before deleting the application, in the same transaction. */
    public void deleteFilesOf(UUID applicationId) {
        jdbc.sql("""
                INSERT INTO files_to_delete SELECT object_key, now() FROM attachments WHERE application_id = :id
                ON CONFLICT DO NOTHING
                """).param("id", applicationId).update();
    }

    @Scheduled(cron = "0 15 * * * *")
    public void deleteDue() {
        List<String> due = jdbc.sql("SELECT object_key FROM files_to_delete WHERE delete_after <= now()")
                .query(String.class).list();
        for (String key : due) {
            try {
                // The row goes first, so an upload being confirmed right now either keeps its file or is refused.
                // If storage fails, the row comes back and the next run tries again.
                transaction.executeWithoutResult(status -> {
                    if (keep(key)) {
                        storage.deleteObject(key);
                    }
                });
            } catch (RuntimeException e) {
                logger.warn("Couldn't delete a file from storage, will retry: {}", e.getClass().getSimpleName());
            }
        }
    }
}
