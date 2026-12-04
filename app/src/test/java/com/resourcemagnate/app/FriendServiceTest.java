package com.resourcemagnate.app;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.friend.Friend;
import com.resourcemagnate.app.friend.FriendRepository;
import com.resourcemagnate.app.friend.FriendService;
import com.resourcemagnate.app.friend.FriendStatus;
import com.resourcemagnate.app.leaderboard.LeaderboardService;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.User;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FriendServiceTest {
    @Mock FriendRepository friends;
    @Mock UserRepository users;
    @Mock PlayerProgressRepository progress;
    @Mock LeaderboardService leaderboard;
    @InjectMocks FriendService service;

    User inviter;
    User invitee;

    @BeforeEach
    void setUp() {
        inviter = user("inviter@example.com");
        invitee = user("invitee@example.com");
    }

    private User user(String email) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(email);
        user.setGuest(false);
        return user;
    }

    private Friend invitation() {
        return Friend.builder().id(UUID.randomUUID())
                .userId(inviter.getId()).friendId(invitee.getId())
                .status(FriendStatus.PENDING).invitedBy(inviter.getId()).build();
    }

    private void stubInviteUsers() {
        when(users.findById(inviter.getId())).thenReturn(Optional.of(inviter));
        when(users.findByEmail(invitee.getEmail())).thenReturn(Optional.of(invitee));
    }

    private BusinessException error(Runnable action, String code) {
        BusinessException exception = assertThrows(BusinessException.class, action::run);
        assertEquals(code, exception.getErrorCode());
        return exception;
    }

    @Test
    void inviteCreatesDirectedPendingRelationship() {
        stubInviteUsers();
        when(friends.insertPendingInvitation(any(UUID.class), eq(inviter.getId()), eq(invitee.getId())))
                .thenReturn(1);
        var response = service.inviteFriend(inviter.getId(), invitee.getEmail());
        assertEquals("PENDING", response.getStatus());
        assertEquals(invitee.getId(), response.getFriendId());
        assertEquals(invitee.getId(), response.getUserId());
        verify(friends).insertPendingInvitation(any(UUID.class), eq(inviter.getId()), eq(invitee.getId()));
    }

    @Test
    void duplicateOutgoingInvitationHasSpecificError() {
        stubInviteUsers();
        when(friends.findByUserIdAndFriendId(inviter.getId(), invitee.getId()))
                .thenReturn(Optional.of(invitation()));
        assertEquals("Приглашение уже отправлено",
                error(() -> service.inviteFriend(inviter.getId(), invitee.getEmail()),
                        "INVITATION_ALREADY_SENT").getMessage());
        verify(friends, never()).save(any());
    }

    @Test
    void inviteRejectsRelationshipInReverseDirection() {
        stubInviteUsers();
        Friend incoming = Friend.builder().id(UUID.randomUUID())
                .userId(invitee.getId()).friendId(inviter.getId())
                .status(FriendStatus.PENDING).invitedBy(invitee.getId()).build();
        doReturn(Optional.empty()).when(friends)
                .findByUserIdAndFriendId(inviter.getId(), invitee.getId());
        doReturn(Optional.of(incoming)).when(friends)
                .findByUserIdAndFriendId(invitee.getId(), inviter.getId());
        error(() -> service.inviteFriend(inviter.getId(), invitee.getEmail()),
                "INVITATION_ALREADY_RECEIVED");
        verify(friends, never()).save(any());
    }

    @Test
    void inviteDistinguishesAcceptedFriendshipFromBlock() {
        stubInviteUsers();
        Friend existing = invitation();
        when(friends.findByUserIdAndFriendId(inviter.getId(), invitee.getId()))
                .thenReturn(Optional.of(existing));
        existing.setStatus(FriendStatus.ACCEPTED);
        error(() -> service.inviteFriend(inviter.getId(), invitee.getEmail()), "ALREADY_FRIENDS");
        existing.setStatus(FriendStatus.BLOCKED);
        error(() -> service.inviteFriend(inviter.getId(), invitee.getEmail()), "FRIEND_BLOCKED");
    }

    @Test
    void rejectDeletesOnlyIncomingPendingInvitation() {
        when(friends.deletePendingInvitation(inviter.getId(), invitee.getId())).thenReturn(1);
        service.rejectInvitation(invitee.getId(), inviter.getId());
        verify(friends).deletePendingInvitation(inviter.getId(), invitee.getId());
        verify(friends, never()).save(any());
    }

    @Test
    void rejectReportsNotFoundWhenNoIncomingPendingInvitationWasDeleted() {
        error(() -> service.rejectInvitation(invitee.getId(), inviter.getId()), "INVITATION_NOT_FOUND");
    }

    @Test
    void inviteRejectsSelfAndGuest() {
        when(users.findById(inviter.getId())).thenReturn(Optional.of(inviter));
        when(users.findByEmail(inviter.getEmail())).thenReturn(Optional.of(inviter));
        error(() -> service.inviteFriend(inviter.getId(), inviter.getEmail()), "CANNOT_INVITE_SELF");
        invitee.setGuest(true);
        when(users.findByEmail(invitee.getEmail())).thenReturn(Optional.of(invitee));
        error(() -> service.inviteFriend(inviter.getId(), invitee.getEmail()), "CANNOT_INVITE_GUEST");
    }

    @Test
    void onlyInviteeMayAcceptIncomingInvitation() {
        Friend pending = invitation();
        when(friends.findByUserIdAndFriendId(inviter.getId(), invitee.getId()))
                .thenReturn(Optional.of(pending));
        when(friends.save(pending)).thenReturn(pending);
        when(users.findById(inviter.getId())).thenReturn(Optional.of(inviter));
        var response = service.acceptInvitation(invitee.getId(), inviter.getId());
        assertEquals(FriendStatus.ACCEPTED, pending.getStatus());
        assertEquals(inviter.getId(), response.getFriendId());
        assertEquals("ACCEPTED", response.getStatus());
        error(() -> service.acceptInvitation(inviter.getId(), invitee.getId()),
                "INVITATION_NOT_FOUND");
    }

    @Test
    void acceptRejectsNonPendingAndUnknownInvitation() {
        error(() -> service.acceptInvitation(invitee.getId(), inviter.getId()),
                "INVITATION_NOT_FOUND");
        Friend accepted = invitation();
        accepted.setStatus(FriendStatus.ACCEPTED);
        doReturn(Optional.of(accepted)).when(friends)
                .findByUserIdAndFriendId(inviter.getId(), invitee.getId());
        error(() -> service.acceptInvitation(invitee.getId(), inviter.getId()),
                "INVITATION_NOT_FOUND");
    }

    @Test
    void blockingReverseDirectionUpdatesExistingRowRatherThanInserting() {
        when(users.existsById(invitee.getId())).thenReturn(true);
        when(users.existsById(inviter.getId())).thenReturn(true);
        Friend accepted = invitation();
        accepted.setStatus(FriendStatus.ACCEPTED);
        doReturn(Optional.empty()).when(friends)
                .findByUserIdAndFriendId(invitee.getId(), inviter.getId());
        doReturn(Optional.of(accepted)).when(friends)
                .findByUserIdAndFriendId(inviter.getId(), invitee.getId());
        service.blockFriend(invitee.getId(), inviter.getId());
        assertEquals(FriendStatus.BLOCKED, accepted.getStatus());
        verify(friends).save(accepted);
        verify(friends, times(1)).save(any(Friend.class));
    }

    @Test
    void blockingWithoutRelationshipCreatesBlockedRow() {
        when(users.existsById(inviter.getId())).thenReturn(true);
        when(users.existsById(invitee.getId())).thenReturn(true);
        service.blockFriend(inviter.getId(), invitee.getId());
        verify(friends).save(argThat(f -> f.getUserId().equals(inviter.getId())
                && f.getFriendId().equals(invitee.getId())
                && f.getStatus() == FriendStatus.BLOCKED));
    }

    @Test
    void acceptedFriendsContainOtherUserInBothDirections() {
        Friend direct = invitation();
        direct.setStatus(FriendStatus.ACCEPTED);
        User third = user("third@example.com");
        Friend reverse = Friend.builder().id(UUID.randomUUID()).userId(third.getId())
                .friendId(inviter.getId()).status(FriendStatus.ACCEPTED).build();
        when(friends.findByUserIdAndStatus(inviter.getId(), FriendStatus.ACCEPTED))
                .thenReturn(List.of(direct));
        when(friends.findByFriendIdAndStatus(inviter.getId(), FriendStatus.ACCEPTED))
                .thenReturn(List.of(reverse));
        when(users.findAllById(any())).thenReturn(List.of(invitee, third));
        var result = service.getAcceptedFriends(inviter.getId());
        assertEquals(2, result.size());
        assertEquals(List.of(invitee.getId(), third.getId()),
                result.stream().map(f -> f.getFriendId()).toList());
        assertTrue(result.stream().noneMatch(f -> f.getFriendId().equals(inviter.getId())));
    }

    @Test
    void pendingInvitationsDisplayInviterInsteadOfRecipient() {
        when(friends.findByFriendIdAndStatus(invitee.getId(), FriendStatus.PENDING))
                .thenReturn(List.of(invitation()));
        when(users.findAllById(any())).thenReturn(List.of(inviter));
        var pending = service.getPendingInvitations(invitee.getId());
        assertEquals(1, pending.size());
        assertEquals(inviter.getId(), pending.get(0).getFriendId());
        assertEquals(inviter.getDisplayName(), pending.get(0).getDisplayName());
    }
}
