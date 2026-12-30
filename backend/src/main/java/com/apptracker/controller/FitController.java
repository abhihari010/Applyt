package com.apptracker.controller;

import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.apptracker.fit.CheckedFit;
import com.apptracker.fit.CheckedPrep;
import com.apptracker.fit.FitService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api")
public class FitController {

    public record PastedText(
            @NotBlank(message = "Paste some text first")
            @Size(max = 20000, message = "That's too long. The limit is 20,000 characters") String content) {
    }

    private final FitService fits;

    public FitController(FitService fits) {
        this.fits = fits;
    }

    @GetMapping("/resume")
    public ResponseEntity<PastedText> resume(@AuthenticationPrincipal UUID userId) {
        return ResponseEntity.ok(new PastedText(fits.resume(userId)));
    }

    @PutMapping("/resume")
    public ResponseEntity<Void> saveResume(@AuthenticationPrincipal UUID userId, @Valid @RequestBody PastedText text) {
        fits.saveResume(userId, text.content());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/resume")
    public ResponseEntity<Void> deleteResume(@AuthenticationPrincipal UUID userId) {
        fits.deleteResume(userId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/apps/{id}/fit")
    public ResponseEntity<FitService.JobCheck<CheckedFit>> fit(@AuthenticationPrincipal UUID userId, @PathVariable UUID id) {
        return ResponseEntity.ok(fits.fit(userId, id));
    }

    @PutMapping("/apps/{id}/job-description")
    public ResponseEntity<Void> saveJobDescription(@AuthenticationPrincipal UUID userId, @PathVariable UUID id,
            @Valid @RequestBody PastedText text) {
        fits.saveJobDescription(userId, id, text.content());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/apps/{id}/fit")
    public ResponseEntity<FitService.JobCheck<CheckedFit>> check(@AuthenticationPrincipal UUID userId, @PathVariable UUID id) {
        return ResponseEntity.ok(fits.checkFit(userId, id));
    }

    @GetMapping("/apps/{id}/prep")
    public ResponseEntity<FitService.JobCheck<CheckedPrep>> prep(@AuthenticationPrincipal UUID userId,
            @PathVariable UUID id) {
        return ResponseEntity.ok(fits.prep(userId, id));
    }

    @PostMapping("/apps/{id}/prep")
    public ResponseEntity<FitService.JobCheck<CheckedPrep>> writePrep(@AuthenticationPrincipal UUID userId,
            @PathVariable UUID id) {
        return ResponseEntity.ok(fits.writePrep(userId, id));
    }
}
