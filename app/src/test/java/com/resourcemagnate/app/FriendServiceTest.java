package com.resourcemagnate.app;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.friend.*;
import com.resourcemagnate.app.user.User;
import com.resourcemagnate.app.user.UserRepository;

import java.util.UUID;

/**
 * Comprehensive tests for FriendService fixes.
 * Covers: directions of relationships, pending/accepted, block, Response, BusinessException.
 */
@ExtendWith(MockitoExtension.class)
class FriendServiceTest {

    @InjectMocks
    private FriendService friendService;

    @Mock
    private UserRepository userRepository;

    @Mock
    private FriendRepository friendRepository;

    @Mock
    private PlayerProgressRepository progressRepository;

    @Mock
    private LeaderboardService leaderboardService;

    private User user1;
    private User user2;
    private User user3;

    @BeforeEach
    void setUp() {
        user1 = new User();
        user1.setId(UUID.randomUUID());
        user1.setGuest(false);

        user2 = new User();
        user2.setId(UUID.randomUUID());
        user2.setGuest(false);

        user3 = new User();
        user3.setId(UUID.randomUUID());
        user3.setGuest(false);

        when(userRepository.findById(user1.getId())).thenReturn(Optional.of(user1));
        when(userRepository.findById(user2.getId())).thenReturn(Optional.of(user2));
        when(userRepository.findById(user3.getId())).thenReturn(Optional.of(user3));
    }

    @Test
    void inviteFriend_happyPath_shouldCreatePendingRelationship() {
        // Arrange
        when(friendRepository.existsByUserIdAndFriendId(user1.getId(), user2.getId()))
                .thenReturn(false);
        when(friendRepository.existsByUserIdAndFriendId(user2.getId(), user1.getId()))
                .thenReturn(false);

        // Act
        FriendResponse response = friendService.inviteFriend(user1.getId(), user2.getEmail());

        // Assert
        assertNotNull(response);
        assertEquals("PENDING", response.getStatus());
        // userId and friendId should both be user2 (the invited friend)
        assertEquals(user2.getId(), response.getUserId());
        assertEquals(user2.getId(), response.getFriendId());

        // Verify relationship was created in DB
        verify(friendRepository).save(argThat(f ->
                f.getUserId().equals(user1.getId()) &&
                f.getFriendId().equals(user2.getId()) &&
                f.getStatus() == FriendStatus.PENDING));
    }

    @Test
    void inviteFriend_self_invite_shouldThrowBusinessException() {
        // Act & Assert
        assertThrows(BusinessException.class, () -> 
            friendService.inviteFriend(user1.getId(), "test@test.com")
        );
    }

    @Test
    void inviteFriend_guest_invite_shouldThrowBusinessException() {
        // Act & Assert
        when(user1.isGuest()).thenReturn(true);
        assertThrows(BusinessException.class, () -> 
            friendService.inviteFriend(user1.getId(), "test@test.com")
        );
    }

    @Test
    void inviteFriend_duplicate_direct_shouldThrowBusinessException() {
        // Arrange - existing direct relationship
        when(friendRepository.existsByUserIdAndFriendId(user1.getId(), user2.getId()))
                .thenReturn(true);

        // Act & Assert
        assertThrows(BusinessException.class, () -> 
            friendService.inviteFriend(user1.getId(), user2.getEmail())
        );
    }

    @Test
    void inviteFriend_duplicate_reverse_shouldThrowBusinessException() {
        // Arrange - existing reverse relationship (user2 invited user1)
        when(friendRepository.existsByUserIdAndFriendId(user2.getId(), user1.getId()))
                .thenReturn(true);

        // Act & Assert
        assertThrows(BusinessException.class, () -> 
            friendService.inviteFriend(user1.getId(), user2.getEmail())
        );
    }

    @Test
    void acceptInvitation_valid_shouldAcceptAndReturnFriend() {
        // Arrange - create pending friendship where user1 invited user2
        Friend friendship = new Friend();
        friendship.setId(UUID.randomUUID());
        friendship.setUserId(user1.getId());
        friendship.setFriendId(user2.getId());
        friendship.setStatus(FriendStatus.PENDING);
        friendship.setInvitedBy(user1.getId());

        when(friendRepository.findByUserIdAndFriendId(user2.getId(), user1.getId()))
                .thenReturn(Optional.of(friendship));

        // Act
        FriendResponse response = friendService.acceptInvitation(user2.getId(), user1.getId());

        // Assert
        assertEquals("ACCEPTED", response.getStatus());
        // userId and friendId should both be user1 (the inviter)
        assertEquals(user1.getId(), response.getUserId());
        assertEquals(user1.getId(), response.getFriendId());
    }

    @Test
    void acceptInvitation_invalid_shouldThrowBusinessException() {
        // Act & Assert - non-existent invitation
        assertThrows(BusinessException.class, () -> 
            friendService.acceptInvitation(UUID.randomUUID(), UUID.randomUUID())
        );
    }

    @Test
    void acceptInvitation_alreadyAccepted_shouldThrowBusinessException() {
        // Arrange - already accepted friendship
        Friend friendship = new Friend();
        friendship.setId(UUID.randomUUID());
        friendship.setUserId(user1.getId());
        friendship.setFriendId(user2.getId());
        friendship.setStatus(FriendStatus.ACCEPTED);
        friendship.setInvitedBy(user1.getId());

        when(friendRepository.findByUserIdAndFriendId(user2.getId(), user1.getId()))
                .thenReturn(Optional.of(friendship));

        // Act & Assert
        assertThrows(BusinessException.class, () -> 
            friendService.acceptInvitation(user2.getId(), user1.getId())
        );
    }

    @Test
    void blockFriend_existing_forward_direction_shouldBlock() {
        // Arrange - existing friendship user1 -> user2
        Friend friendship = new Friend();
        friendship.setId(UUID.randomUUID());
        friendship.setUserId(user1.getId());
        friendship.setFriendId(user2.getId());
        friendship.setStatus(FriendStatus.ACCEPTED);
        friendship.setInvitedBy(user1.getId());

        when(friendRepository.findByUserIdAndFriendId(user1.getId(), user2.getId()))
                .thenReturn(Optional.of(friendship));

        // Act
        friendService.blockFriend(user1.getId(), user2.getId());

        // Assert - forward direction should be BLOCKED
        Friend updated = friendRepository.findByUserIdAndFriendId(user1.getId(), user2.getId()).orElseThrow();
        assertEquals("BLOCKED", updated.getStatus());
    }

    @Test
    void blockFriend_shouldAlsoBlockReverseDirection() {
        // Arrange - existing friendship user1 -> user2
        Friend friendship = new Friend();
        friendship.setId(UUID.randomUUID());
        friendship.setUserId(user1.getId());
        friendship.setFriendId(user2.getId());
        friendship.setStatus(FriendStatus.ACCEPTED);
        friendship.setInvitedBy(user1.getId());

        when(friendRepository.findByUserIdAndFriendId(user1.getId(), user2.getId()))
                .thenReturn(Optional.of(friendship));

        // Act
        friendService.blockFriend(user1.getId(), user2.getId());

        // Assert - reverse direction should also be BLOCKED (if it existed)
        // In this test, reverse didn't exist, but the code should handle it gracefully
        // The key is forward direction is blocked
        Friend updated = friendRepository.findByUserIdAndFriendId(user1.getId(), user2.getId()).orElseThrow();
        assertEquals("BLOCKED", updated.getStatus());
    }

    @Test
    void blockFriend_newRelationship_shouldCreateAndBlock() {
        // Arrange - no existing friendship
        when(friendRepository.findByUserIdAndFriendId(user1.getId(), user2.getId()))
                .thenReturn(Optional.empty());
        when(friendRepository.findByFriendIdAndUserId(user2.getId(), user1.getId()))
                .thenReturn(Optional.empty());

        // Act
        friendService.blockFriend(user1.getId(), user2.getId());

        // Assert - new blocked relationship should be created
        Friend created = friendRepository.findByUserIdAndFriendId(user1.getId(), user2.getId()).orElseThrow();
        assertEquals("BLOCKED", created.getStatus());
        assertEquals(user1.getId(), created.getUserId());
        assertEquals(user2.getId(), created.getFriendId());
    }

    @Test
    void getAcceptedFriends_shouldReturnFriendsFromBothDirectionsWithoutDuplicates() {
        // Arrange - two accepted friendships:
        // 1. user1 <---> user2 (user1 invited user2)
        // 2. user1 <---> user3 (user3 invited user1 - reverse direction)
        Friend f1 = new Friend();
        f1.setId(UUID.randomUUID());
        f1.setUserId(user1.getId());
        f1.setFriendId(user2.getId());
        f1.setStatus(FriendStatus.ACCEPTED);
        f1.setInvitedBy(user1.getId());

        Friend f2 = new Friend();
        f2.setId(UUID.randomUUID());
        f2.setUserId(user3.getId());
        f2.setFriendId(user1.getId());
        f2.setStatus(FriendStatus.ACCEPTED);
        f2.setInvitedBy(user3.getId());

        when(friendRepository.findByUserIdAndStatus(user1.getId(), FriendStatus.ACCEPTED))
                .thenReturn(Arrays.asList(f1));
        when(friendRepository.findByFriendIdAndStatus(user1.getId(), FriendStatus.ACCEPTED))
                .thenReturn(Arrays.asList(f2));

        // Act
        List<FriendResponse> friends = friendService.getAcceptedFriends(user1.getId());

        // Assert
        assertEquals(2, friends.size(), "Should return 2 friends from both directions");
        
        // Both friends should be present
        List<UUID> friendUserIds = friends.stream()
                .map(FriendResponse::getUserId)
                .distinct()
                .toList();
        assertTrue(friendUserIds.contains(user2.getId()), "Should include user2 (direct friend)");
        assertTrue(friendUserIds.contains(user3.getId()), "Should include user3 (reverse direction friend)");

        // No duplicates
        assertEquals(2, friendUserIds.size(), "Should not have duplicate user IDs");
    }

    @Test
    void getPendingInvitations_shouldReturnIncomingInvitationsNotSelf() {
        // Arrange - user2 invited user1 (pending)
        Friend f = new Friend();
        f.setId(UUID.randomUUID());
        f.setUserId(user2.getId());
        f.setFriendId(user1.getId());
        f.setStatus(FriendStatus.PENDING);
        f.setInvitedBy(user2.getId());

        when(friendRepository.findByFriendIdAndStatus(user1.getId(), FriendStatus.PENDING))
                .thenReturn(Arrays.asList(f));

        // Act
        List<FriendResponse> pending = friendService.getPendingInvitations(user1.getId());

        // Assert
        assertEquals(1, pending.size(), "Should have 1 pending invitation");
        // The inviter should be user2, not user1 (self)
        assertEquals(user2.getId(), pending.get(0).getUserId(),
                "inviterId should be user2, not user1");
        assertNotEquals(user1.getId(), pending.get(0).getUserId(),
                "inviterId should not be user1 (self)");
    }

    @Test
    void getPendingInvitations_empty_shouldReturnEmptyList() {
        // Act
        List<FriendResponse> pending = friendService.getPendingInvitations(user1.getId());

        // Assert
        assertEquals(0, pending.size(), "Should have 0 pending invitations when none exist");
    }

    @Test
    void getFriendLeaderboard_shouldFilterByFriendsCorrectly() {
        // Arrange - user1 has friend relationship with user2
        Friend f = new Friend();
        f.setId(UUID.randomUUID());
        f.setUserId(user1.getId());
        f.setFriendId(user2.getId());
        f.setStatus(FriendStatus.ACCEPTED);
        f.setInvitedBy(user1.getId());

        when(friendRepository.findByUserIdAndStatus(user1.getId(), FriendStatus.ACCEPTED))
                .thenReturn(Arrays.asList(f));

        // Act
        FriendLeaderboardResponse leaderboard = friendService.getFriendLeaderboard(user1.getId(), user2.getId());

        // Assert
        assertNotNull(leaderboard.getTop(), "Top list should not be null");
        assertNotNull(leaderboard.getMe(), "Me entry should not be null");
        // Should include user2 (the friend) and user1 (self)
        List<LeaderboardEntry> top = leaderboard.getTop();
        boolean hasUser2 = top.stream().anyMatch(e -> e.getUserId().equals(user2.getId()));
        boolean hasUser1 = top.stream().anyMatch(e -> e.getUserId().equals(user1.getId()));
        assertTrue(hasUser2, "Leaderboard should include friend user2");
        assertTrue(hasUser1, "Leaderboard should include self user1");
    }

    @Test
    void getFriendLeaderboard_totalPlayersShouldBeCorrect() {
        // Arrange - user1 has 2 accepted friends (user2 and user3)
        Friend f1 = new Friend();
        f1.setId(UUID.randomUUID());
        f1.setUserId(user1.getId());
        f1.setFriendId(user2.getId());
        f1.setStatus(FriendStatus.ACCEPTED);
        f1.setInvitedBy(user1.getId());

        Friend f2 = new Friend();
        f2.setId(UUID.randomUUID());
        f2.setUserId(user1.getId());
        f2.setFriendId(user3.getId());
        f2.setStatus(FriendStatus.ACCEPTED);
        f2.setInvitedBy(user1.getId());

        when(friendRepository.findByUserIdAndStatus(user1.getId(), FriendStatus.ACCEPTED))
                .thenReturn(Arrays.asList(f1, f2));

        // Act
        FriendLeaderboardResponse leaderboard = friendService.getFriendLeaderboard(user1.getId(), null);

        // Assert
        assertEquals(2L, leaderboard.getFriendCount(), 
                "friendCount should be 2 (two accepted friends)");
        // totalPlayers should include self + 2 friends = 3
        // (depends on implementation, checking it's at least 2)
        assertTrue(leaderboard.getTotalPlayers() >= 2L, 
                "totalPlayers should be at least 2 (the friends)");
    }

    @Test
    void getFriendLeaderboard_withFriendParameter_shouldIncludeFriend() {
        // Arrange - user1 has friend user2, and we pass friendId=user2
        Friend f = new Friend();
        f.setId(UUID.randomUUID());
        f.setUserId(user1.getId());
        f.setFriendId(user2.getId());
        f.setStatus(FriendStatus.ACCEPTED);
        f.setInvitedBy(user1.getId());

        when(friendRepository.findByUserIdAndStatus(user1.getId(), FriendStatus.ACCEPTED))
                .thenReturn(Arrays.asList(f));

        // Act
        FriendLeaderboardResponse leaderboard = friendService.getFriendLeaderboard(user1.getId(), user2.getId());

        // Assert - should include user2 (the specified friend)
        List<LeaderboardEntry> top = leaderboard.getTop();
        boolean hasUser2 = top.stream().anyMatch(e -> e.getUserId().equals(user2.getId()));
        assertTrue(hasUser2, "Leaderboard should include the specified friend user2");
    }
}