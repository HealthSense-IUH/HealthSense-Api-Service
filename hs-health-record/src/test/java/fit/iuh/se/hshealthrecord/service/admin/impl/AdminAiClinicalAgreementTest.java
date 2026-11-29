package fit.iuh.se.hshealthrecord.service.admin.impl;

import fit.iuh.se.hshealthrecord.dto.response.AiClinicalAgreementResponse;
import fit.iuh.se.hshealthrecord.dto.response.HealthRecordResponse;
import fit.iuh.se.hshealthrecord.entity.HealthRecord;
import fit.iuh.se.hshealthrecord.entity.enums.PredictionLabel;
import fit.iuh.se.hshealthrecord.entity.enums.RecordStatus;
import fit.iuh.se.hshealthrecord.mapper.HealthRecordMapper;
import fit.iuh.se.hshealthrecord.repository.DailyHealthStatisticRepository;
import fit.iuh.se.hshealthrecord.repository.HealthRecordRepository;
import fit.iuh.se.hsoperations.event.OperationalEventPublisher;
import fit.iuh.se.hsuser.repository.UserAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminAiClinicalAgreementTest {

    @Mock
    HealthRecordRepository repository;
    @Mock
    HealthRecordMapper mapper;
    @Mock
    UserAccountRepository userAccountRepository;
    @Mock
    DailyHealthStatisticRepository dailyHealthStatisticRepository;
    @Mock
    OperationalEventPublisher operationalEventPublisher;

    AdminHealthRecordServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AdminHealthRecordServiceImpl(
                repository,
                mapper,
                userAccountRepository,
                dailyHealthStatisticRepository,
                operationalEventPublisher
        );
    }

    @Test
    void computesAgreementRateByModelConfusionMatrixAndExportsSafeCsv() {
        HealthRecord r1 = HealthRecord.builder()
                .id(1L).userId(10L).status(RecordStatus.COMPLETED)
                .modelVersion("v6.0.0").predictionLabel(PredictionLabel.AFIB).confidence(0.92)
                .doctorVerifiedLabel(PredictionLabel.AFIB).doctorVerifiedBy(99L)
                .doctorVerifiedAt(Instant.parse("2026-11-29T05:00:00Z"))
                .s3FileKey("records/1.csv").doctorVerificationNote("Confirmed AFib on ECG")
                .build();
        HealthRecord r2 = HealthRecord.builder()
                .id(2L).userId(11L).status(RecordStatus.COMPLETED)
                .modelVersion("v6.0.0").predictionLabel(PredictionLabel.AFIB_SUSPECTED).confidence(0.68)
                .doctorVerifiedLabel(PredictionLabel.NORMAL).doctorVerifiedBy(99L)
                .doctorVerifiedAt(Instant.parse("2026-11-29T06:00:00Z"))
                .s3FileKey("records/2.csv").doctorVerificationNote("=PAC artifact, benign")
                .build();
        HealthRecord r3 = HealthRecord.builder()
                .id(3L).userId(12L).status(RecordStatus.COMPLETED)
                .modelVersion("v6.0.0").predictionLabel(PredictionLabel.NORMAL).confidence(0.08)
                .doctorVerifiedLabel(PredictionLabel.NORMAL).doctorVerifiedBy(99L)
                .doctorVerifiedAt(Instant.parse("2026-11-29T07:00:00Z"))
                .s3FileKey("records/3.csv")
                .build();

        when(repository.countByStatus(RecordStatus.COMPLETED)).thenReturn(20L);
        when(repository.findByDoctorVerifiedLabelIsNotNullOrderByDoctorVerifiedAtDesc())
                .thenReturn(List.of(r3, r2, r1));
        when(mapper.toListResponse(any(HealthRecord.class))).thenAnswer(inv -> {
            HealthRecord h = inv.getArgument(0);
            return HealthRecordResponse.builder()
                    .id(h.getId())
                    .predictionLabel(h.getPredictionLabel())
                    .doctorVerifiedLabel(h.getDoctorVerifiedLabel())
                    .aiAgreed(h.getPredictionLabel() == h.getDoctorVerifiedLabel())
                    .build();
        });

        AiClinicalAgreementResponse res = service.getAiClinicalAgreement();
        assertEquals(20L, res.getTotalCompleted());
        assertEquals(3L, res.getTotalVerified());
        assertEquals(2L, res.getAgreedCount());
        assertEquals(1L, res.getDisagreedCount());
        assertEquals(66.7, res.getAgreementRate());
        assertEquals(1, res.getByModelVersion().size());
        assertEquals("v6.0.0", res.getByModelVersion().get(0).getModelVersion());
        assertEquals(1, res.getRecentDisagreements().size());
        assertEquals(2L, res.getRecentDisagreements().get(0).getId());
        assertEquals(3, res.getConfusionMatrix().size());

        String csv = service.exportActiveLearningCsv();
        assertTrue(csv.startsWith("record_id,user_id,model_version,"));
        // Verify CSV formula injection guard prepends apostrophe for leading '='
        assertTrue(csv.contains("\"'=PAC artifact, benign\""));
        assertTrue(csv.contains("records/1.csv"));
    }
}
