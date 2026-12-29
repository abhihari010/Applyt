package com.apptracker.service;

import com.apptracker.dto.*;
import com.apptracker.exception.ResourceNotFoundException;
import com.apptracker.model.Note;
import com.apptracker.model.Activity;
import com.apptracker.repository.NoteRepository;
import com.apptracker.repository.ActivityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class NoteService {

    private final NoteRepository noteRepository;
    private final ApplicationService applicationService;
    private final ActivityRepository activityRepository;

    public NoteService(NoteRepository noteRepository,
            ApplicationService applicationService,
            ActivityRepository activityRepository) {
        this.noteRepository = noteRepository;
        this.applicationService = applicationService;
        this.activityRepository = activityRepository;
    }

    @Transactional
    public Note createNote(UUID userId, UUID appId, CreateNoteRequest request) {
        // Verify ownership
        applicationService.getApplicationEntityById(userId, appId);

        Note note = new Note();
        note.setApplicationId(appId);
        note.setContent(request.getContent());

        Note saved = noteRepository.save(note);

        // Log activity
        Activity activity = new Activity();
        activity.setApplicationId(appId);
        activity.setType(Activity.ActivityType.NOTE_ADDED);
        activity.setMessage("Note added");
        activityRepository.save(activity);

        return saved;
    }

    /** Saves an import's notes, to be listed in this order, with one line in the activity for all of them. */
    @Transactional
    public void createNotes(UUID userId, UUID appId, List<String> contents) {
        applicationService.getApplicationEntityById(userId, appId);

        OffsetDateTime now = OffsetDateTime.now();
        List<Note> notes = new ArrayList<>();
        for (String content : contents) {
            Note note = new Note();
            note.setApplicationId(appId);
            note.setContent(content);
            note.setCreatedAt(now.minus(notes.size(), ChronoUnit.MILLIS)); // The newest is listed first
            notes.add(note);
        }
        noteRepository.saveAll(notes);

        Activity activity = new Activity();
        activity.setApplicationId(appId);
        activity.setType(Activity.ActivityType.NOTE_ADDED);
        activity.setMessage(notes.size() == 1 ? "Note added" : notes.size() + " notes added");
        activityRepository.save(activity);
    }

    public List<Note> getNotes(UUID userId, UUID appId) {
        // Verify ownership
        applicationService.getApplicationEntityById(userId, appId);
        return noteRepository.findByApplicationIdOrderByCreatedAtDesc(appId);
    }

    public void deleteNote(UUID userId, UUID appId, UUID noteId) {
        // Verify ownership
        applicationService.getApplicationEntityById(userId, appId);
        Note note = noteRepository.findById(noteId)
                .orElseThrow(() -> new ResourceNotFoundException("Note not found"));
        // Verify the note belongs to this application
        if (!note.getApplicationId().equals(appId)) {
            throw new ResourceNotFoundException("Note not found");
        }
        noteRepository.delete(note);
    }
}
