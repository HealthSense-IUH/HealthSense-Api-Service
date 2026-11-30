package fit.iuh.se.hschat.service.session.impl;

import fit.iuh.se.hschat.dto.request.CloseConsultationRequest;
import fit.iuh.se.hschat.entity.ConsultationSession;
import fit.iuh.se.hschat.entity.DoctorCareProfile;
import fit.iuh.se.hschat.entity.enums.*;
import fit.iuh.se.hschat.mapper.ConsultationMapper;
import fit.iuh.se.hschat.repository.*;
import fit.iuh.se.hschat.service.authorization.EpisodeHealthRecordAuthorizationService;
import fit.iuh.se.hschat.service.doctor.SupportScheduleValidator;
import fit.iuh.se.hschat.service.finalsummary.FinalSummaryClosureService;
import fit.iuh.se.hschat.service.renewal.ConsultationRenewalService;
import fit.iuh.se.hschat.service.reservation.DoctorReservationService;
import fit.iuh.se.hshealthrecord.repository.HealthRecordRepository;
import fit.iuh.se.hsuser.entity.UserAccount;
import fit.iuh.se.hsuser.entity.UserProfile;
import fit.iuh.se.hsuser.entity.enums.AccountStatus;
import fit.iuh.se.hsuser.entity.enums.UserRole;
import fit.iuh.se.hsuser.repository.UserAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConsultationSessionServiceImplTest {

    @Mock
    ConsultationSessionRepository sessionRepository;
    @Mock
    ConsultationParticipantRepository participantRepository;
    @Mock
    ConsultationMessageRepository messageRepository;
    @Mock
    HealthRecordRepository healthRecordRepository;
    @Mock
    UserAccountRepository userAccountRepository;
    @Mock
    ConsultationRequestRepository requestRepository;
    @Mock
    CareServicePackageRepository packageRepository;
    @Mock
    DoctorCareProfileRepository doctorCareProfileRepository;
    @Mock
    SupportScheduleValidator scheduleValidator;
    @Mock
    DoctorReservationService reservationService;
    @Mock
    EpisodeHealthRecordAuthorizationService authorizationService;
    @Mock
    FinalSummaryClosureService finalSummaryClosureService;
    @Mock
    ConsultationRenewalService renewalService;
    @Mock
    ConsultationMapper mapper;
    @Mock
    fit.iuh.se.hsoperations.event.OperationalEventPublisher OperationalEventPublisher;

    ConsultationSessionServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ConsultationSessionServiceImpl(
                sessionRepository,
                participantRepository,
                messageRepository,
                userAccountRepository,
                authorizationService,
                finalSummaryClosureService,
                renewalService,
                mapper,
                OperationalEventPublisher
        );
    }

    @Test
    void expireOverdueSessionsCompletesActiveSessions() {
        ConsultationSession overdue = ConsultationSession.builder()
                .id(1L)
                .status(ConsultationStatus.ACTIVE)
                .endsAt(Instant.now().minusSeconds(60))
                .build();
        when(sessionRepository.findByFlowTypeAndStatusAndEndsAtBefore(
                eq(ConsultationFlowType.LEGACY_V3), eq(ConsultationStatus.ACTIVE), any(Instant.class)))
                .thenReturn(List.of(overdue));
        when(sessionRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(overdue));

        service.expireOverdueSessions(UserRole.ADMIN);
        service.expireOverdueSessions(UserRole.ADMIN);

        ArgumentCaptor<ConsultationSession> captor = ArgumentCaptor.forClass(ConsultationSession.class);
        verify(sessionRepository).save(captor.capture());
        ConsultationSession saved = captor.getValue();
        assertEquals(ConsultationStatus.COMPLETED, saved.getStatus());
        assertEquals(ConsultationCompletionReason.PERIOD_ENDED, saved.getCompletionReason());
        assertNotNull(saved.getCompletedAt());
        verify(finalSummaryClosureService).onSessionCompleted(eq(overdue), any(Instant.class));
        verify(finalSummaryClosureService, times(2)).refreshOpenClosures(any(Instant.class));
        verify(OperationalEventPublisher, times(1)).record(argThat(command ->
                command.eventType() == fit.iuh.se.hsoperations.entity.enums.BusinessEventType.SESSION_COMPLETED
                        && command.notifications().stream().anyMatch(notification ->
                        notification.type() == fit.iuh.se.hsoperations.entity.enums.NotificationType.CARE_COMPLETED)));
    }

    @Test
    void successfulRenewalDefersCompletionAndFinalSummaryUntilFinalEffectiveEnd() {
        ConsultationSession staleCandidate = ConsultationSession.builder().id(1L)
                .status(ConsultationStatus.ACTIVE).endsAt(Instant.now().minusSeconds(60)).build();
        ConsultationSession renewedLockedSession = ConsultationSession.builder().id(1L)
                .status(ConsultationStatus.ACTIVE).endsAt(Instant.now().plusSeconds(86400)).build();
        when(sessionRepository.findByFlowTypeAndStatusAndEndsAtBefore(
                eq(ConsultationFlowType.LEGACY_V3), eq(ConsultationStatus.ACTIVE), any()))
                .thenReturn(List.of(staleCandidate));
        when(sessionRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(renewedLockedSession));

        service.expireOverdueSessions(UserRole.ADMIN);

        assertEquals(ConsultationStatus.ACTIVE, renewedLockedSession.getStatus());
        verify(sessionRepository, never()).save(any());
        verify(finalSummaryClosureService, never()).onSessionCompleted(any(), any());
        verify(finalSummaryClosureService).refreshOpenClosures(any());
    }

    @Test
    void activateScheduledSessionsMovesDueSessionsToActive() {
        ConsultationSession scheduled = ConsultationSession.builder()
                .id(1L)
                .status(ConsultationStatus.SCHEDULED)
                .startedAt(Instant.now().minusSeconds(60))
                .build();
        when(sessionRepository.findByStatusAndStartedAtBefore(eq(ConsultationStatus.SCHEDULED), any(Instant.class)))
                .thenReturn(List.of(scheduled));

        service.activateScheduledSessions(UserRole.ADMIN);

        ArgumentCaptor<ConsultationSession> captor = ArgumentCaptor.forClass(ConsultationSession.class);
        verify(sessionRepository).save(captor.capture());
        assertEquals(ConsultationStatus.ACTIVE, captor.getValue().getStatus());
        assertNotNull(captor.getValue().getActivatedAt());
    }

    @Test
    void scheduledDoctorSessionResponseDoesNotRevealHealthRecordReferenceBeforeActivation() {
        ConsultationSession scheduled = ConsultationSession.builder()
                .id(1L)
                .memberId(1L)
                .doctorId(2L)
                .status(ConsultationStatus.SCHEDULED)
                .healthRecordId(500L)
                .build();
        var response = fit.iuh.se.hschat.dto.response.ConsultationSessionResponse.builder()
                .healthRecordId(500L)
                .build();
        when(participantRepository.existsBySessionIdAndUserIdAndActiveTrue(1L, 2L)).thenReturn(true);
        when(sessionRepository.findById(1L)).thenReturn(Optional.of(scheduled));
        when(mapper.toSessionResponse(scheduled)).thenReturn(response);
        when(participantRepository.findBySessionIdAndUserId(1L, 2L)).thenReturn(Optional.empty());

        assertNull(service.getSessionById(2L, 1L).getHealthRecordId());
    }

    @Test
    void sessionResponseIncludesParticipantDisplayNames() {
        ConsultationSession session = ConsultationSession.builder()
                .id(1L)
                .memberId(10L)
                .doctorId(20L)
                .status(ConsultationStatus.ACTIVE)
                .build();
        var response = fit.iuh.se.hschat.dto.response.ConsultationSessionResponse.builder()
                .id(1L)
                .memberId(10L)
                .doctorId(20L)
                .build();
        when(participantRepository.existsBySessionIdAndUserIdAndActiveTrue(1L, 10L)).thenReturn(true);
        when(sessionRepository.findById(1L)).thenReturn(Optional.of(session));
        when(mapper.toSessionResponse(session)).thenReturn(response);
        when(participantRepository.findBySessionIdAndUserId(1L, 10L)).thenReturn(Optional.empty());
        when(userAccountRepository.findByIdIn(anyCollection())).thenReturn(List.of(
                userWithDisplayName(10L, UserRole.MEMBER, "Nguyen Van A"),
                userWithDisplayName(20L, UserRole.DOCTOR, "BS. Le Van B")
        ));

        fit.iuh.se.hschat.dto.response.ConsultationSessionResponse actual = service.getSessionById(10L, 1L);

        assertEquals("Nguyen Van A", actual.getMemberDisplayName());
        assertEquals("BS. Le Van B", actual.getDoctorDisplayName());
    }

    @Test
    void endingSoonSessionsEmitStableMemberAndDoctorNotificationIntents() {
        ConsultationSession ending = ConsultationSession.builder().id(1L).memberId(10L).doctorId(20L)
                .status(ConsultationStatus.ACTIVE).endsAt(Instant.now().plusSeconds(3600)).build();
        when(sessionRepository.findByFlowTypeAndStatusAndEndsAtBetween(
                eq(ConsultationFlowType.LEGACY_V3), eq(ConsultationStatus.ACTIVE), any(), any()))
                .thenReturn(List.of(ending));

        service.expireOverdueSessions(UserRole.ADMIN);
        service.expireOverdueSessions(UserRole.ADMIN);

        ArgumentCaptor<fit.iuh.se.hsoperations.dto.command.OperationalEventCommand> events =
                ArgumentCaptor.forClass(fit.iuh.se.hsoperations.dto.command.OperationalEventCommand.class);
        verify(OperationalEventPublisher, times(2)).record(events.capture());
        assertTrue(events.getAllValues().stream().allMatch(command ->
                command.eventType() == fit.iuh.se.hsoperations.entity.enums.BusinessEventType.SESSION_ENDING_SOON
                        && command.idempotencyKey().equals("session:1:SESSION_ENDING_SOON:ACTIVE")
                        && command.notifications().size() == 2
                        && command.notifications().stream().allMatch(notification ->
                        notification.type() == fit.iuh.se.hsoperations.entity.enums.NotificationType.CARE_ENDING)));
    }

    @Test
    void activeTerminationPreservesEpisodeAndCreatesSummaryClosureObligation() {
        ConsultationSession session = ConsultationSession.builder().id(1L).memberId(1L).doctorId(2L)
                .status(ConsultationStatus.ACTIVE).activatedAt(Instant.now().minusSeconds(3600))
                .endsAt(Instant.now().plusSeconds(3600)).build();
        when(sessionRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(session));
        when(sessionRepository.save(session)).thenReturn(session);
        when(mapper.toSessionResponse(session)).thenReturn(fit.iuh.se.hschat.dto.response.ConsultationSessionResponse.builder().build());
        CloseConsultationRequest request = new CloseConsultationRequest();
        request.setCloseReason("Member requested early closure");
        request.setTerminationReason(CareTerminationReason.MEMBER_REQUESTED);
        request.setMeaningfulCareOccurred(true);

        service.closeSession(9L, UserRole.ADMIN, 1L, request);

        assertEquals(ConsultationStatus.CANCELLED, session.getStatus());
        assertTrue(session.getMeaningfulCareOccurred());
        assertEquals(9L, session.getTerminationDecidedBy());
        verify(finalSummaryClosureService).onSessionCompleted(eq(session), any());
        verify(renewalService).cancelUnresolvedForClosedSession(eq(1L), anyString(), any());
        verify(participantRepository, never()).delete(any());
    }

    @Test
    void disabledDoctorFlagsOperationalReviewWithoutCancellingOrReassigning() {
        ConsultationSession session = ConsultationSession.builder().id(1L).memberId(1L).doctorId(2L)
                .status(ConsultationStatus.ACTIVE).activatedAt(Instant.now()).endsAt(Instant.now().plusSeconds(3600)).build();
        when(sessionRepository.findByStatusOrderByCreatedAtDesc(eq(ConsultationStatus.ACTIVE), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(session)));
        when(sessionRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(session));
        when(userAccountRepository.findById(2L)).thenReturn(Optional.of(
                UserAccount.builder().id(2L).role(UserRole.DOCTOR).status(AccountStatus.INACTIVE).build()));

        service.flagDisabledActiveParticipantsForReview(UserRole.SUPER_ADMIN);

        assertEquals(ConsultationStatus.ACTIVE, session.getStatus());
        assertEquals(2L, session.getDoctorId());
        assertEquals(CareOperationalReviewReason.DOCTOR_ACCOUNT_DISABLED,
                session.getOperationalReviewReason());
    }

    @Test
    void disabledMemberPreservesActiveEpisodeAndFlagsOperationalReview() {
        ConsultationSession session = ConsultationSession.builder().id(1L).memberId(1L).doctorId(2L)
                .status(ConsultationStatus.ACTIVE).activatedAt(Instant.now()).endsAt(Instant.now().plusSeconds(3600)).build();
        when(sessionRepository.findByStatusOrderByCreatedAtDesc(eq(ConsultationStatus.ACTIVE), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(session)));
        when(sessionRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(session));
        when(userAccountRepository.findById(2L)).thenReturn(Optional.of(
                UserAccount.builder().id(2L).role(UserRole.DOCTOR).status(AccountStatus.ACTIVE).build()));
        when(userAccountRepository.findById(1L)).thenReturn(Optional.of(
                UserAccount.builder().id(1L).role(UserRole.MEMBER).status(AccountStatus.INACTIVE).build()));

        service.flagDisabledActiveParticipantsForReview(UserRole.ADMIN);

        assertEquals(ConsultationStatus.ACTIVE, session.getStatus());
        assertEquals(1L, session.getMemberId());
        assertEquals(CareOperationalReviewReason.MEMBER_ACCOUNT_DISABLED,
                session.getOperationalReviewReason());
        verify(participantRepository, never()).delete(any());
    }

    @Test
    void doctorNoLongerAcceptingOneOnOneCareDoesNotCancelExistingActiveSession() {
        ConsultationSession session = ConsultationSession.builder().id(1L).memberId(1L).doctorId(2L)
                .status(ConsultationStatus.ACTIVE).activatedAt(Instant.now()).endsAt(Instant.now().plusSeconds(3600)).build();
        when(sessionRepository.findByStatusOrderByCreatedAtDesc(eq(ConsultationStatus.ACTIVE), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(session)));
        when(sessionRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(session));
        when(userAccountRepository.findById(2L)).thenReturn(Optional.of(user(2L, UserRole.DOCTOR)));
        when(userAccountRepository.findById(1L)).thenReturn(Optional.of(user(1L, UserRole.MEMBER)));

        service.flagDisabledActiveParticipantsForReview(UserRole.ADMIN);

        assertEquals(ConsultationStatus.ACTIVE, session.getStatus());
        assertFalse(Boolean.TRUE.equals(session.getOperationalReviewRequired()));
        verify(doctorCareProfileRepository, never()).findByDoctorId(anyLong());
        verify(sessionRepository, never()).save(any());
    }

    private UserAccount user(Long id, UserRole role) {
        return UserAccount.builder()
                .id(id)
                .email(id + "@example.com")
                .passwordHash("hash")
                .role(role)
                .status(AccountStatus.ACTIVE)
                .build();
    }

    private UserAccount userWithDisplayName(Long id, UserRole role, String displayName) {
        UserAccount user = user(id, role);
        user.setProfile(UserProfile.builder()
                .displayName(displayName)
                .build());
        return user;
    }

    private DoctorCareProfile doctorProfile() {
        return DoctorCareProfile.builder()
                .doctorId(2L)
                .specialty(DoctorSpecialty.CARDIOLOGY)
                .acceptsOneOnOneCare(true)
                .maxActiveConsultations(5)
                .availabilityJson("{\"weekly\":[{\"dayOfWeek\":\"MONDAY\",\"start\":\"07:00\",\"end\":\"11:00\"}]}")
                .timezone("Asia/Ho_Chi_Minh")
                .build();
    }
}
