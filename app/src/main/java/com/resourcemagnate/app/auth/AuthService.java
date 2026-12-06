package com.resourcemagnate.app.auth;

import com.resourcemagnate.app.auth.dto.AuthResponse;
import com.resourcemagnate.app.auth.dto.RegisterRequest;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.MachineCollectionService;
import com.resourcemagnate.app.economy.dto.MachineCollectionResponse;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.User;
import com.resourcemagnate.app.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.UUID;
import java.time.Clock;
import java.time.Instant;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PlayerProgressRepository progressRepository;
    private final PasswordEncoder passwordEncoder;
    private final MachineCollectionService machineCollectionService;
    private final Clock clock;
    private final JwtService jwtService;
    private final RefreshTokenService refreshTokenService;
    private final AuthRateLimiter authRateLimiter;

    @Transactional
    public AuthResponse createGuest() {
        UUID userId = UUID.randomUUID();

        User user = User.builder()
                .id(userId)
                .guest(true)
                .build();
        userRepository.save(user);

        PlayerProgress progress = PlayerProgress.builder()
                .userId(userId)
                .credits(java.math.BigDecimal.ZERO)
                .clickPower(1.0)
                .diamonds(0L)
                .version(0L)
                .build();
        progressRepository.save(progress);

        return buildResponse(user, progress, 0L, 0L);
    }

    @Transactional
    public AuthResponse register(UUID guestUserId, RegisterRequest request) {
        User user = userRepository.findById(guestUserId)
                .orElseThrow(() -> new BusinessException("USER_NOT_FOUND", "User not found"));

        if (!user.isGuest()) {
            throw new BusinessException("USER_NOT_GUEST", "User is not a guest");
        }

        String email = normalizeEmail(request.getEmail());
        if (userRepository.findByEmail(email).isPresent()) {
            throw new BusinessException("EMAIL_ALREADY_EXISTS", "Email already registered");
        }

        user.setGuest(false);
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        user.setDisplayName(request.getDisplayName());
        userRepository.save(user);

        PlayerProgress progress = progressRepository.findByUserId(guestUserId)
                .orElseThrow(() -> new BusinessException("PROGRESS_NOT_FOUND", "Progress not found"));

        refreshTokenService.revokeAllForUser(guestUserId);
        return buildResponse(user, progress, 0L, 0L);
    }

    @Transactional
    public AuthResponse login(String email, String password) {
        authRateLimiter.check("login:" + normalizeEmail(email));

        User user = userRepository.findByEmail(normalizeEmail(email))
                .orElseThrow(() -> new BusinessException("INVALID_CREDENTIALS", "Invalid email or password"));

        if (user.isGuest()) {
            throw new BusinessException("INVALID_CREDENTIALS", "Invalid email or password");
        }

        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new BusinessException("INVALID_CREDENTIALS", "Invalid email or password");
        }
        authRateLimiter.reset("login:" + normalizeEmail(email));

        Instant now = clock.instant();
        user.setLastLoginAt(now);
        userRepository.save(user);

        PlayerProgress progress = progressRepository.findByUserId(user.getId())
                .orElseThrow(() -> new BusinessException("PROGRESS_NOT_FOUND", "Progress not found"));
        progress.setLastSeenAt(now);

        MachineCollectionResponse offlineCollection =
                machineCollectionService.collect(user.getId());

        return buildResponse(user, progress,
                offlineCollection.collectedDiamonds(), offlineCollection.collectedCredits());
    }

    /** Rotates the refresh token and issues a fresh access token. */
    public AuthResponse refresh(String rawRefreshToken) {
        authRateLimiter.check("refresh:" + RefreshTokenService.sha256(
                rawRefreshToken == null ? "" : rawRefreshToken));
        RefreshTokenService.Rotation rotation = refreshTokenService.rotate(rawRefreshToken);

        User user = userRepository.findById(rotation.userId())
                .orElseThrow(() -> new BusinessException("USER_NOT_FOUND", "User not found"));

        PlayerProgress progress = progressRepository.findByUserId(user.getId())
                .orElseThrow(() -> new BusinessException("PROGRESS_NOT_FOUND", "Progress not found"));

        return buildResponse(user, progress, 0L, 0L, rotation.next().rawToken());
    }

    /** Revokes the presented refresh session family; idempotent. */
    public void logout(String rawRefreshToken) {
        refreshTokenService.revoke(rawRefreshToken);
    }

    public static String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }

    private AuthResponse buildResponse(User user,
                                       PlayerProgress progress,
                                       Long offlineDiamonds,
                                       Long offlineCredits) {
        return buildResponse(user, progress, offlineDiamonds, offlineCredits, null);
    }

    private AuthResponse buildResponse(User user,
                                       PlayerProgress progress,
                                       Long offlineDiamonds,
                                       Long offlineCredits,
                                       String existingRefreshToken) {
        String refreshToken = existingRefreshToken != null
                ? existingRefreshToken
                : refreshTokenService.issue(user.getId()).rawToken();

        return AuthResponse.builder()
                .userId(user.getId())
                .isGuest(user.isGuest())
                .displayName(user.getDisplayName())
                .credits(progress.getCredits())
                .diamonds(progress.getDiamonds())
                .clickPower(progress.getClickPower())
                .offlineDiamonds(offlineDiamonds)
                .offlineCredits(offlineCredits)
                .accessToken(jwtService.createAccessToken(user.getId(), user.isGuest()))
                .refreshToken(refreshToken)
                .tokenType("Bearer")
                .expiresIn(jwtService.accessTokenTtlSeconds())
                .build();
    }
}
