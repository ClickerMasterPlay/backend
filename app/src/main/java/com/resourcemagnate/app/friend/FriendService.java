package com.resourcemagnate.app.friend;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.friend.dto.FriendLeaderboardResponse;
import com.resourcemagnate.app.friend.dto.FriendResponse;
import com.resourcemagnate.app.leaderboard.LeaderboardService;
import com.resourcemagnate.app.leaderboard.dto.LeaderboardEntry;
import com.resourcemagnate.app.leaderboard.dto.LeaderboardResponse;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.User;
import com.resourcemagnate.app.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class FriendService {

    private final FriendRepository friendRepository;
    private final UserRepository userRepository;
    private final PlayerProgressRepository progressRepository;
    private final LeaderboardService leaderboardService;

    // Error codes for friend service
    private static final String FRIEND_NOT_FOUND = "FRIEND_NOT_FOUND";
    private static final String INVITATION_NOT_FOUND = "INVITATION_NOT_FOUND";
    private static final String ALREADY_FRIENDS = "ALREADY_FRIENDS";
    private static final String CANNOT_INVITE_SELF = "CANNOT_INVITE_SELF";
    private static final String CANNOT_INVITE_GUEST = "CANNOT_INVITE_GUEST";
    private static final String FRIEND_RELATIONSHIP_EXISTS = "FRIEND_RELATIONSHIP_EXISTS";
    private static final String FRIEND_BLOCKED = "FRIEND_BLOCKED";

    @Transactional
    public FriendResponse inviteFriend(UUID inviterId, String email) {
        User inviter = userRepository.findById(inviterId)
                .orElseThrow(() -> new BusinessException(FRIEND_NOT_FOUND, "User not found"));

        User invitee = userRepository.findByEmail(email)
                .orElseThrow(() -> new BusinessException(FRIEND_NOT_FOUND, "User not found"));

        if (invitee.isGuest()) {
            throw new BusinessException(CANNOT_INVITE_GUEST, "Cannot invite guest user");
        }

        if (inviterId.equals(invitee.getId())) {
            throw new BusinessException(CANNOT_INVITE_SELF, "Cannot invite yourself");
        }

        // Check if relationship exists in either direction
        boolean existsDirect = friendRepository.existsByUserIdAndFriendId(inviterId, invitee.getId());
        boolean existsReverse = friendRepository.existsByUserIdAndFriendId(invitee.getId(), inviterId);
        if (existsDirect || existsReverse) {
            throw new BusinessException(FRIEND_RELATIONSHIP_EXISTS, "Friend relationship already exists");
        }

        Friend friend = Friend.builder()
                .id(UUID.randomUUID())
                .userId(inviterId)
                .friendId(invitee.getId())
                .status(FriendStatus.PENDING)
                .invitedBy(inviterId)
                .build();

        Friend saved = friendRepository.save(friend);

        return toFriendResponse(saved, invitee, inviterId);
    }

    @Transactional
    public FriendResponse acceptInvitation(UUID inviteeId, UUID friendId) {
        // Find the friendship where invitee is the friend and friendId is the user
        // This means: userId = friendId (the person accepting), friendId = inviteeId (the inviter)
        // Actually, let's search both directions
        Friend friend = friendRepository.findByUserIdAndFriendId(inviteeId, friendId)
                .orElseGet(() -> friendRepository.findByFriendIdAndUserId(inviteeId, friendId)
                        .orElseThrow(() -> new BusinessException(INVITATION_NOT_FOUND, "Invitation not found")));

        if (friend.getStatus() != FriendStatus.PENDING) {
            throw new BusinessException(INVITATION_NOT_FOUND, "Invitation is not pending");
        }

        friend.setStatus(FriendStatus.ACCEPTED);
        Friend saved = friendRepository.save(friend);

        // The "other user" is the inviter - who has the id that is not the current user
        UUID otherUserId = (friend.getUserId().equals(inviteeId)) ? friend.getFriendId() : friend.getUserId();
        User otherUser = userRepository.findById(otherUserId).orElse(null);

        return toFriendResponse(saved, otherUser, inviteeId);
    }

    @Transactional
    public void blockFriend(UUID userId, UUID friendId) {
        // First, try to find existing friendship in either direction
        Friend friend = friendRepository.findByUserIdAndFriendId(userId, friendId)
                .orElseGet(() -> friendRepository.findByFriendIdAndUserId(friendId, userId)
                        .orElseGet(() -> {
                            // Create new blocked relationship
                            Friend f = Friend.builder()
                                    .id(UUID.randomUUID())
                                    .userId(userId)
                                    .friendId(friendId)
                                    .status(FriendStatus.BLOCKED)
                                    .build();
                            return friendRepository.save(f);
                        }));

        // Block the found friendship
        friend.setStatus(FriendStatus.BLOCKED);
        // Also block the reverse direction if it exists
        friendRepository.findByUserIdAndFriendId(friendId, userId)
                .ifPresent(f -> {
                    f.setStatus(FriendStatus.BLOCKED);
                    friendRepository.save(f);
                });

        friendRepository.save(friend);
    }

    @Transactional(readOnly = true)
    public List<FriendResponse> getAcceptedFriends(UUID userId) {
        // Find accepted friendships in both directions:
        // 1. userId is the inviter, friendId is the friend
        // 2. userId is the friend, friendId is the inviter
        List<Friend> friendsDirect = friendRepository.findByUserIdAndStatus(userId, FriendStatus.ACCEPTED);
        List<Friend> friendsReverse = friendRepository.findByFriendIdAndStatus(userId, FriendStatus.ACCEPTED);

        // Collect all "other user" IDs from both directions
        Set<UUID> otherUserIds = new HashSet<>();
        for (Friend f : friendsDirect) {
            // userId = current user, friendId = the friend
            otherUserIds.add(f.getFriendId());
        }
        for (Friend f : friendsReverse) {
            // friendId = current user, userId = the other user who invited
            otherUserIds.add(f.getUserId());
        }

        Map<UUID, User> userMap = userRepository.findAllById(otherUserIds.stream().toList())
                .stream().collect(Collectors.toMap(User::getId, u -> u));

        List<FriendResponse> result = new ArrayList<>();
        for (Friend f : friendsDirect) {
            UUID otherUserId = f.getFriendId();
            User u = userMap.get(otherUserId);
            if (u != null) {
                result.add(toFriendResponse(f, u, userId));
            }
        }
        for (Friend f : friendsReverse) {
            UUID otherUserId = f.getUserId();
            User u = userMap.get(otherUserId);
            if (u != null) {
                result.add(toFriendResponse(f, u, userId));
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public List<FriendResponse> getPendingInvitations(UUID userId) {
        // Find pending invitations where userId is the friend (i.e., incoming invitations)
        List<Friend> pending = friendRepository.findByFriendIdAndStatus(userId, FriendStatus.PENDING);

        // Collect inviter user IDs
        Set<UUID> inviterIds = pending.stream()
                .map(Friend::getUserId)
                .collect(Collectors.toSet());

        Map<UUID, User> userMap = userRepository.findAllById(inviterIds.stream().toList())
                .stream().collect(Collectors.toMap(User::getId, u -> u));

        List<FriendResponse> result = new ArrayList<>();
        for (Friend f : pending) {
            UUID inviterId = f.getUserId();
            User u = userMap.get(inviterId);
            if (u != null) {
                result.add(toFriendResponse(f, u, userId));
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public FriendLeaderboardResponse getFriendLeaderboard(UUID userId, UUID friendId) {
        List<FriendResponse> friends = getAcceptedFriends(userId);
        Set<UUID> friendUserIds = new HashSet<>();
        friendUserIds.add(userId);
        // Add the actual friend IDs (the other users in the relationships)
        for (FriendResponse fr : friends) {
            // fr.getFriendId() gives the other user ID
            friendUserIds.add(fr.getFriendId());
        }

        // Also add the friend parameter if provided
        if (friendId != null) {
            friendUserIds.add(friendId);
        }

        LeaderboardResponse global = leaderboardService.getLeaderboard(userId, 1000);

        List<LeaderboardEntry> filtered = global.getTop().stream()
                .filter(e -> friendUserIds.contains(e.getUserId()))
                .toList();

        int rank = 1;
        for (LeaderboardEntry e : filtered) {
            e.setRank(rank++);
        }

        return FriendLeaderboardResponse.builder()
                .top(filtered)
                .me(global.getMe())
                .totalPlayers((long) filtered.size())
                .friendCount((long) friends.size())
                .build();
    }

    private FriendResponse toFriendResponse(Friend friend, User otherUser, UUID currentUserId) {
        Long score = null;
        Integer rank = null;

        // Compute the "other user" ID properly:
        // If friend.userId == currentUserId, then the other user is friend.friendId
        // Otherwise, the other user is friend.userId
        UUID actualOtherUserId;
        if (friend.getUserId().equals(currentUserId)) {
            actualOtherUserId = friend.getFriendId();
        } else {
            actualOtherUserId = friend.getUserId();
        }

        if (otherUser != null && otherUser.getId().equals(actualOtherUserId)) {
            PlayerProgress progress = progressRepository.findByUserId(actualOtherUserId).orElse(null);
            if (progress != null) {
                score = progress.getCredits();
            }
        }

        return FriendResponse.builder()
                .id(friend.getId())
                // userId = the other user in the relationship (not current user, not always friendId)
                .userId(actualOtherUserId)
                // friendId = the other user in the relationship (same as userId in the response)
                .friendId(actualOtherUserId)
                .status(friend.getStatus().name())
                .displayName(otherUser != null ? otherUser.getDisplayName() : null)
                .email(otherUser != null ? otherUser.getEmail() : null)
                .score(score)
                .rank(rank)
                .build();
    }
}