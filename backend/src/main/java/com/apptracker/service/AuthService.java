package com.apptracker.service;

import com.apptracker.billing.StripeGateway;
import org.springframework.jdbc.core.simple.JdbcClient;
import java.util.Optional;
import com.apptracker.dto.RegisterResponse;
import com.apptracker.dto.UserDTO;
import com.apptracker.exception.UnverifiedEmailException;
import com.apptracker.model.Attachment;
import com.apptracker.model.EmailVerificationToken;
import com.apptracker.model.User;
import com.apptracker.repository.AttachmentRepository;
import com.apptracker.repository.UserRepository;
import com.apptracker.repository.VerifyEmailTokenRepository;
import com.apptracker.util.TokenUtils;
import com.apptracker.util.AppLogger;
import com.apptracker.util.ValidationUtils;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
@Transactional
public class AuthService {

    private final UserRepository userRepo;
    private final AttachmentRepository attachmentRepo;
    private final EmailService emailService;
    private final R2StorageService r2StorageService;
    private final VerifyEmailTokenRepository emailVerificationTokenRepository;
    private final JdbcClient jdbc;
    private final StripeGateway stripe;
    private final FileCleanup fileCleanup;
    private final String frontendUrl;
    private final BCryptPasswordEncoder pwEncoder = new BCryptPasswordEncoder();

    public AuthService(UserRepository userRepo, AttachmentRepository attachmentRepo,
            EmailService emailService, R2StorageService r2StorageService,
            VerifyEmailTokenRepository emailVerificationTokenRepository,
            JdbcClient jdbc, StripeGateway stripe, FileCleanup fileCleanup,
            @Value("${app.frontend-url}") String frontendUrl) {
        this.userRepo = userRepo;
        this.attachmentRepo = attachmentRepo;
        this.emailService = emailService;
        this.r2StorageService = r2StorageService;
        this.emailVerificationTokenRepository = emailVerificationTokenRepository;
        this.jdbc = jdbc;
        this.stripe = stripe;
        this.fileCleanup = fileCleanup;
        this.frontendUrl = frontendUrl;
    }

    /**
     * Register a new user and send verification email
     */
    public RegisterResponse register(String name, String email, String password) {
        // Validate name for reserved names and malicious content
        ValidationUtils.validateName(name);

        // Additional password strength validation
        ValidationUtils.validatePasswordStrength(password);

        // Sanitize name to prevent XSS
        String sanitizedName = ValidationUtils.sanitizeString(name);

        if (userRepo.findByEmail(email).isPresent()) {
            throw new IllegalArgumentException("Email already taken");
        }

        User user = new User();
        user.setName(sanitizedName);
        user.setEmail(email);
        user.setPasswordHash(pwEncoder.encode(password));
        user.setEmailVerified(false);
        User saved = userRepo.save(user);

        issueVerificationToken(saved.getId(), saved.getEmail(), sanitizedName);

        return new RegisterResponse("Registration successful. Please check your email to verify your account.");

    }

    /**
     * Authenticate user by email and password.
     * The unverified-email exception must not roll back the replacement token whose link was just emailed.
     */
    @Transactional(noRollbackFor = UnverifiedEmailException.class)
    public UserDTO login(String email, String password) {
        User user = userRepo.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("Invalid credentials"));

        if (!pwEncoder.matches(password, user.getPasswordHash())) {
            throw new IllegalArgumentException("Invalid credentials");
        }

        if (!user.isEmailVerified()) {
            // Auto-resend verification token when user tries to login
            try {
                generateNewVerificationToken(email);
            } catch (Exception e) {
                // Log error but don't fail - let the exception be thrown
                AppLogger.error("Failed to auto-resend verification email", e);
            }
            throw new UnverifiedEmailException(
                    "Email not verified. A new verification link has been sent to your email.",
                    email);
        }

        return buildUserDTO(user);
    }

    /**
     * Get current user details
     */
    public UserDTO getCurrentUser(UUID userId) {
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));
        return buildUserDTO(user);
    }

    /**
     * Update user profile (name and email)
     */
    public UserDTO updateProfile(UUID userId, String name, String email) {
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        ValidationUtils.validateName(name);

        // Check if email is being changed to one that already exists
        if (!user.getEmail().equals(email)) {
            if (userRepo.findByEmail(email).isPresent()) {
                throw new IllegalArgumentException("Email already taken");
            }
        }

        user.setName(ValidationUtils.sanitizeString(name));
        user.setEmail(email);
        user.setUpdatedAt(OffsetDateTime.now());
        User updated = userRepo.save(user);

        return buildUserDTO(updated);
    }

    /**
     * Change password for authenticated user
     */
    public void changePassword(UUID userId, String currentPassword, String newPassword) {
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        if (!pwEncoder.matches(currentPassword, user.getPasswordHash())) {
            throw new IllegalArgumentException("Current password is incorrect");
        }

        ValidationUtils.validatePasswordStrength(newPassword);

        if (pwEncoder.matches(newPassword, user.getPasswordHash())) {
            throw new IllegalArgumentException("New password must be different from current password");
        }

        user.setPasswordHash(pwEncoder.encode(newPassword));
        user.setUpdatedAt(OffsetDateTime.now());
        userRepo.save(user);
    }

    /**
     * Set password for OAuth users
     */
    public void setPassword(UUID userId, String newPassword) {
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        // Replacing an existing password has to go through change-password, which checks the current one.
        if (user.getPasswordHash() != null) {
            throw new IllegalArgumentException("Password is already set");
        }

        ValidationUtils.validatePasswordStrength(newPassword);

        user.setPasswordHash(pwEncoder.encode(newPassword));
        user.setUpdatedAt(OffsetDateTime.now());
        userRepo.save(user);
    }

    /**
     * Update user preferences
     */
    public UserDTO updatePreferences(UUID userId, Boolean emailNotifications,
            Boolean autoArchiveOldApps, Boolean showArchivedApps) {
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        if (emailNotifications != null) {
            user.setEmailNotifications(emailNotifications);
        }
        if (autoArchiveOldApps != null) {
            user.setAutoArchiveOldApps(autoArchiveOldApps);
        }
        if (showArchivedApps != null) {
            user.setShowArchivedApps(showArchivedApps);
        }

        user.setUpdatedAt(OffsetDateTime.now());
        User updated = userRepo.save(user);
        return buildUserDTO(updated);
    }

    /**
     * Delete user account and all associated files, and stop their subscription
     */
    public void deleteAccount(UUID userId) {
        if (!userRepo.existsById(userId)) {
            throw new RuntimeException("User not found");
        }

        // Get all attachments for this user's applications
        List<Attachment> attachments = attachmentRepo.findAllByUserId(userId);

        // Locked, so a checkout can't save a Stripe customer in the meantime.
        Optional<String> stripeCustomer = jdbc.sql("""
                SELECT stripe_customer_id FROM users WHERE id = :id FOR UPDATE
                """).param("id", userId).query(String.class).optional();

        // Delete user (cascades will handle database cleanup)
        userRepo.deleteById(userId);
        userRepo.flush();

        // Rolls the deletion back if it fails: a deleted account must not keep being charged.
        if (stripeCustomer.isPresent()) {
            try {
                stripe.deleteCustomer(stripeCustomer.get());
            } catch (IllegalStateException e) {
                AppLogger.error("Failed to delete a Stripe customer", e);
                throw new IllegalStateException(
                        "We couldn't cancel your subscription, so your account wasn't deleted. Please try again.", e);
            }
        }

        // Delete all files from R2
        for (Attachment attachment : attachments) {
            try {
                r2StorageService.deleteObject(attachment.getObjectKey());
            } catch (Exception e) {
                AppLogger.error("Failed to delete R2 object: " + attachment.getObjectKey(), e);
                fileCleanup.deleteLater(attachment.getObjectKey());
            }
        }
    }

    /**
     * Verify email using token. The exception for an expired token must not roll back deleting that token.
     */
    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public void verifyEmail(String token) {
        EmailVerificationToken verificationToken = emailVerificationTokenRepository.findByTokenHash(TokenUtils.sha256Hex(token));
        if (verificationToken == null) {
            throw new IllegalArgumentException("Invalid verification token");
        }

        // Check if token has expired
        if (OffsetDateTime.now().isAfter(verificationToken.getExpiresAt())) {
            emailVerificationTokenRepository.delete(verificationToken);
            throw new IllegalArgumentException("Verification token has expired");
        }

        User user = userRepo.findById(verificationToken.getUserId())
                .orElseThrow(() -> {
                    return new RuntimeException("User not found");
                });

        user.setEmailVerified(true);
        user.setUpdatedAt(OffsetDateTime.now());
        userRepo.save(user);

        // Mark token as verified for audit trail
        verificationToken.setVerifiedAt(OffsetDateTime.now());
        emailVerificationTokenRepository.save(verificationToken);

    }

    /**
     * Send a fresh verification link, replacing any earlier one. Only the token's hash is stored,
     * so an earlier link can't be resent.
     */
    public void generateNewVerificationToken(String email) {
        User user = userRepo.findByEmail(email)
                .orElseThrow(() -> new RuntimeException("User not found"));

        if (user.isEmailVerified()) {
            throw new IllegalArgumentException("Email is already verified");
        }

        EmailVerificationToken existingToken = emailVerificationTokenRepository.findByUserId(user.getId());
        if (existingToken != null) {
            emailVerificationTokenRepository.delete(existingToken);
        }
        issueVerificationToken(user.getId(), user.getEmail(), user.getName());
    }

    /** Store a 15-minute verification token as a hash and email the raw token. */
    private void issueVerificationToken(UUID userId, String email, String name) {
        String token = TokenUtils.randomToken();
        EmailVerificationToken verificationToken = new EmailVerificationToken();
        verificationToken.setId(UUID.randomUUID());
        verificationToken.setTokenHash(TokenUtils.sha256Hex(token));
        verificationToken.setUserId(userId);
        verificationToken.setCreatedAt(OffsetDateTime.now());
        verificationToken.setExpiresAt(OffsetDateTime.now().plus(15, java.time.temporal.ChronoUnit.MINUTES));
        emailVerificationTokenRepository.save(verificationToken);
        sendVerificationEmail(email, token, name);
    }

    /**
     * Helper method to send verification email
     */
    private void sendVerificationEmail(String email, String token, String name) {
        String verificationUrl = frontendUrl + "/verify-email?token=" + token;

        emailService.sendEmail(
                email,
                "Verify Your Email",
                String.format(
                        """
                                <!DOCTYPE html>
                                <html>
                                <head>
                                    <meta charset="UTF-8">
                                    <style>
                                        body { font-family: Arial, sans-serif; line-height: 1.6; color: #333; }
                                        .container { max-width: 600px; margin: 0 auto; padding: 20px; }
                                        .header { background-color: #2563eb; color: white; padding: 20px; text-align: center; border-radius: 5px 5px 0 0; }
                                        .content { background-color: #f9fafb; padding: 20px; border-radius: 0 0 5px 5px; }
                                        .button { display: inline-block; background-color: #2563eb; color: white; padding: 12px 30px; text-decoration: none; border-radius: 5px; margin: 20px 0; }
                                        .footer { margin-top: 30px; font-size: 12px; color: #666; text-align: center; }
                                        .warning { background-color: #fef3c7; padding: 10px; border-left: 4px solid #f59e0b; margin: 20px 0; border-radius: 3px; }
                                    </style>
                                </head>
                                <body>
                                    <div class="container">
                                        <div class="header">
                                            <h1>Email Verification</h1>
                                        </div>
                                        <div class="content">
                                            <p>Hi %s,</p>
                                            <p>We received a request to verify your email address. If you didn't make this request, you can ignore this email.</p>
                                            <p>Click the button below to verify your email:</p>
                                            <div style="text-align: center;">
                                                <a href="%s" style="display: inline-block; background-color: #2563eb; color: white; padding: 12px 30px; text-decoration: none; border-radius: 5px; margin: 20px 0; font-weight: bold;">Verify Email</a>                                            </div>
                                            <p>Or copy and paste this link in your browser:</p>
                                            <p style="word-break: break-all; font-size: 12px; color: #666;">%s</p>
                                            <div class="warning">
                                                <strong>This link expires in 15 minutes.</strong> After that, you'll need to request a new email verification.
                                            </div>
                                            <div class="footer">
                                                <p>If you have any questions, please contact our support team.</p>
                                                <p>&copy; 2024 AppTracker. All rights reserved.</p>
                                            </div>
                                        </div>
                                    </div>
                                </body>
                                </html>
                                """,
                        HtmlUtils.htmlEscape(name), verificationUrl, verificationUrl));

    }

    /**
     * Helper method to build UserDTO from User entity
     */
    private UserDTO buildUserDTO(User user) {
        return new UserDTO(
                user.getId(),
                user.getName(),
                user.getEmail(),
                user.isEmailNotifications(),
                user.isAutoArchiveOldApps(),
                user.isShowArchivedApps(),
                user.getPasswordHash() != null,
                user.getOauthProvider());
    }
}
