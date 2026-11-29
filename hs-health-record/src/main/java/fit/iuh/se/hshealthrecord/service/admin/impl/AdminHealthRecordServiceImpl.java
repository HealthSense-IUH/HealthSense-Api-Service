package fit.iuh.se.hshealthrecord.service.admin.impl;

import fit.iuh.se.hshealthrecord.dto.request.AdminCreateHealthRecordRequest;
import fit.iuh.se.hshealthrecord.dto.response.AiClinicalAgreementResponse;
import fit.iuh.se.hshealthrecord.dto.response.HealthRecordResponse;
import fit.iuh.se.hshealthrecord.entity.HealthRecord;
import fit.iuh.se.hshealthrecord.entity.enums.PredictionLabel;
import fit.iuh.se.hshealthrecord.entity.enums.RecordStatus;
import fit.iuh.se.hshealthrecord.mapper.HealthRecordMapper;
import fit.iuh.se.hshealthrecord.repository.DailyHealthStatisticRepository;
import fit.iuh.se.hshealthrecord.repository.HealthRecordRepository;
import fit.iuh.se.hshealthrecord.service.admin.AdminHealthRecordService;
import fit.iuh.se.hsoperations.dto.command.OperationalEventCommand;
import fit.iuh.se.hsoperations.entity.enums.BusinessActorType;
import fit.iuh.se.hsoperations.entity.enums.BusinessDomainType;
import fit.iuh.se.hsoperations.entity.enums.BusinessEventType;
import fit.iuh.se.hsoperations.event.OperationalEventPublisher;
import fit.iuh.se.hsshared.advice.entity.AppException;
import fit.iuh.se.hsshared.advice.entity.enums.ErrorCode;
import fit.iuh.se.hsshared.dto.response.PageResponse;
import fit.iuh.se.hsuser.entity.UserAccount;
import fit.iuh.se.hsuser.entity.enums.UserRole;
import fit.iuh.se.hsuser.repository.UserAccountRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class AdminHealthRecordServiceImpl implements AdminHealthRecordService {

    private static final String DEFAULT_HRV_FEATURES_JSON = "{\"HR_mean\":47.46528898934453,\"Mean_NN\":1264.0816326530612,\"SDNN\":440.4302743120779,\"RMSSD\":556.5874444625331,\"pNN50\":66.66666666666666,\"NN50\":32.0,\"CV\":34.84191708313177,\"LF\":0.029800441994053888,\"HF\":0.3003213839764191,\"LF_HF_Ratio\":0.09922850514165779,\"LF_norm\":9.027104435293932,\"HF_norm\":90.97289556470606,\"Total_Power\":0.330121825970473}";

    HealthRecordRepository repository;
    HealthRecordMapper mapper;
    UserAccountRepository userAccountRepository;
    DailyHealthStatisticRepository dailyHealthStatisticRepository;
    OperationalEventPublisher OperationalEventPublisher;

    @Override
    @Transactional
    public HealthRecordResponse createRecordForMember(Long adminId, AdminCreateHealthRecordRequest request) {
        if (adminId == null)
            throw AppException.of(ErrorCode.INVALID_ARGUMENT, "detail.admin-id-required");
        if (request == null)
            throw AppException.of(ErrorCode.INVALID_ARGUMENT, "detail.health-record-create-request-required");

        UserAccount member = userAccountRepository.findById(request.getMemberId())
                .orElseThrow(() -> new AppException(ErrorCode.MEMBER_NOT_FOUND));
        if (member.getRole() != UserRole.MEMBER)
            throw new AppException(ErrorCode.MEMBER_NOT_FOUND);

        String fileName = defaultIfBlank(request.getFileName(), "sample-hrv-consultation.csv");
        HealthRecord record = HealthRecord.builder()
                .userId(request.getMemberId())
                .fileName(fileName)
                .s3FileKey(defaultIfBlank(
                        request.getS3FileKey(),
                        "seed/health-records/" + request.getMemberId() + "/" + fileName
                ))
                .fileSize(request.getFileSize() == null ? 2048L : request.getFileSize())
                .status(request.getStatus() == null ? RecordStatus.COMPLETED : request.getStatus())
                .predictionLabel(request.getPredictionLabel() == null ? PredictionLabel.UNCERTAIN : request.getPredictionLabel())
                .confidence(request.getConfidence() == null ? 0.78 : request.getConfidence())
                .hrvFeaturesJson(defaultIfBlank(
                        request.getHrvFeaturesJson(),
                        DEFAULT_HRV_FEATURES_JSON
                ))
                .build();

        return mapper.toResponse(repository.save(record));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<HealthRecordResponse> getRecords(
            Long memberId,
            RecordStatus status,
            PredictionLabel predictionLabel,
            String keyword,
            Instant fromDate,
            Instant toDate,
            Pageable pageable) {
        if (pageable == null)
            throw AppException.of(ErrorCode.INVALID_ARGUMENT, "detail.pageable-required");
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate))
            throw AppException.of(ErrorCode.INVALID_ARGUMENT, "detail.from-date-before-to-date");

        Page<HealthRecordResponse> page = repository.findAll(
                buildFilter(memberId, status, predictionLabel, trimToNull(keyword), fromDate, toDate),
                pageable
        ).map(mapper::toResponse);
        return new PageResponse<>(page);
    }

    @Override
    @Transactional
    public HealthRecordResponse getRecord(Long adminId, UserRole actorRole, Long id) {
        HealthRecord record = findRecord(id);
        Instant now = Instant.now();
        OperationalEventPublisher.record(OperationalEventCommand.builder()
                .domainType(BusinessDomainType.HEALTH_RECORD).domainId(record.getId())
                .eventType(BusinessEventType.ADMIN_CLINICAL_RECORD_ACCESSED).actorType(BusinessActorType.USER)
                .actorUserId(adminId).actorRole(actorRole.name()).healthRecordId(record.getId())
                .memberId(record.getUserId()).metadata(java.util.Map.of("accessContext", "ADMIN_CLINICAL_ACCESS"))
                .occurredAt(now).idempotencyKey("admin-health-record-access:" + adminId + ":" + id + ":"
                        + now.truncatedTo(ChronoUnit.HOURS)).build());
        return mapper.toResponse(record);
    }

    private HealthRecord findRecord(Long id) {
        if (id == null)
            throw AppException.of(ErrorCode.INVALID_ARGUMENT, "detail.health-record-id-required");
        return repository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.HEALTH_RECORD_NOT_FOUND));
    }

    private Specification<HealthRecord> buildFilter(
            Long memberId,
            RecordStatus status,
            PredictionLabel predictionLabel,
            String keyword,
            Instant fromDate,
            Instant toDate) {
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (memberId != null)
                predicates.add(criteriaBuilder.equal(root.get("userId"), memberId));
            if (status != null)
                predicates.add(criteriaBuilder.equal(root.get("status"), status));
            if (predictionLabel != null)
                predicates.add(criteriaBuilder.equal(root.get("predictionLabel"), predictionLabel));
            if (fromDate != null)
                predicates.add(criteriaBuilder.greaterThanOrEqualTo(root.get("createdAt"), fromDate));
            if (toDate != null)
                predicates.add(criteriaBuilder.lessThanOrEqualTo(root.get("createdAt"), toDate));
            if (keyword != null) {
                String pattern = "%" + keyword.toLowerCase() + "%";
                predicates.add(criteriaBuilder.or(
                        criteriaBuilder.like(criteriaBuilder.lower(root.get("fileName")), pattern),
                        criteriaBuilder.like(criteriaBuilder.lower(root.get("s3FileKey")), pattern)
                ));
            }
            return criteriaBuilder.and(predicates.toArray(Predicate[]::new));
        };
    }

    private String defaultIfBlank(String value, String defaultValue) {
        String normalized = trimToNull(value);
        return normalized == null ? defaultValue : normalized;
    }

    private String requireText(String value, String message) {
        String normalized = trimToNull(value);
        if (normalized == null)
            throw new AppException(ErrorCode.INVALID_ARGUMENT, message);
        return normalized;
    }

    private String trimToNull(String value) {
        if (value == null)
            return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Override
    public Object getSystemStatistics(Instant fromDate, Instant toDate) {
        return dailyHealthStatisticRepository.getSystemWideStats(fromDate, toDate);
    }

    @Override
    @Transactional(readOnly = true)
    public AiClinicalAgreementResponse getAiClinicalAgreement() {
        long totalCompleted = repository.countByStatus(RecordStatus.COMPLETED);
        List<HealthRecord> verified = repository.findByDoctorVerifiedLabelIsNotNullOrderByDoctorVerifiedAtDesc();

        long agreedCount = 0;
        long disagreedCount = 0;
        Map<String, long[]> modelCounts = new LinkedHashMap<>();
        Map<String, Long> confusionCounts = new LinkedHashMap<>();
        List<HealthRecordResponse> recentDisagreements = new ArrayList<>();

        for (HealthRecord rec : verified) {
            PredictionLabel aiLabel = rec.getPredictionLabel();
            PredictionLabel docLabel = rec.getDoctorVerifiedLabel();
            boolean agreed = aiLabel != null && aiLabel == docLabel;
            if (agreed) {
                agreedCount++;
            } else {
                disagreedCount++;
                if (recentDisagreements.size() < 10) {
                    recentDisagreements.add(mapper.toListResponse(rec));
                }
            }

            String modelVer = defaultIfBlank(rec.getModelVersion(), "unknown");
            long[] mc = modelCounts.computeIfAbsent(modelVer, k -> new long[2]);
            if (agreed) {
                mc[0]++;
            } else {
                mc[1]++;
            }

            if (aiLabel != null && docLabel != null) {
                String pairKey = aiLabel.name() + "->" + docLabel.name();
                confusionCounts.merge(pairKey, 1L, Long::sum);
            }
        }

        long totalVerified = verified.size();
        Double overallRate = totalVerified > 0
                ? Math.round((agreedCount * 1000.0) / totalVerified) / 10.0
                : null;

        List<AiClinicalAgreementResponse.ModelAgreementRow> byModel = modelCounts.entrySet().stream()
                .map(entry -> {
                    long ag = entry.getValue()[0];
                    long dis = entry.getValue()[1];
                    long tot = ag + dis;
                    return AiClinicalAgreementResponse.ModelAgreementRow.builder()
                            .modelVersion(entry.getKey())
                            .verifiedCount(tot)
                            .agreedCount(ag)
                            .disagreedCount(dis)
                            .agreementRate(tot > 0 ? Math.round((ag * 1000.0) / tot) / 10.0 : null)
                            .build();
                })
                .sorted(Comparator.comparingLong(AiClinicalAgreementResponse.ModelAgreementRow::getVerifiedCount).reversed())
                .toList();

        List<AiClinicalAgreementResponse.ConfusionPairRow> confusionMatrix = confusionCounts.entrySet().stream()
                .map(entry -> {
                    String[] parts = entry.getKey().split("->");
                    return AiClinicalAgreementResponse.ConfusionPairRow.builder()
                            .aiLabel(PredictionLabel.valueOf(parts[0]))
                            .doctorLabel(PredictionLabel.valueOf(parts[1]))
                            .count(entry.getValue())
                            .build();
                })
                .sorted(Comparator.comparingLong(AiClinicalAgreementResponse.ConfusionPairRow::getCount).reversed())
                .toList();

        return AiClinicalAgreementResponse.builder()
                .totalCompleted(totalCompleted)
                .totalVerified(totalVerified)
                .agreedCount(agreedCount)
                .disagreedCount(disagreedCount)
                .agreementRate(overallRate)
                .byModelVersion(byModel)
                .confusionMatrix(confusionMatrix)
                .recentDisagreements(recentDisagreements)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public String exportActiveLearningCsv() {
        List<HealthRecord> verified = repository.findByDoctorVerifiedLabelIsNotNullOrderByDoctorVerifiedAtDesc();
        StringBuilder sb = new StringBuilder();
        sb.append("record_id,user_id,model_version,ai_label,ai_confidence,doctor_verified_label,ai_agreed,doctor_verified_by,doctor_verified_at,s3_file_key,doctor_note\n");
        for (HealthRecord rec : verified) {
            PredictionLabel aiLabel = rec.getPredictionLabel();
            PredictionLabel docLabel = rec.getDoctorVerifiedLabel();
            boolean agreed = aiLabel != null && aiLabel == docLabel;
            sb.append(csvCell(rec.getId())).append(',')
                    .append(csvCell(rec.getUserId())).append(',')
                    .append(csvCell(defaultIfBlank(rec.getModelVersion(), "unknown"))).append(',')
                    .append(csvCell(aiLabel == null ? "" : aiLabel.name())).append(',')
                    .append(csvCell(rec.getConfidence())).append(',')
                    .append(csvCell(docLabel == null ? "" : docLabel.name())).append(',')
                    .append(agreed).append(',')
                    .append(csvCell(rec.getDoctorVerifiedBy())).append(',')
                    .append(csvCell(rec.getDoctorVerifiedAt())).append(',')
                    .append(csvCell(rec.getS3FileKey())).append(',')
                    .append(csvCell(rec.getDoctorVerificationNote()))
                    .append('\n');
        }
        return sb.toString();
    }

    private String csvCell(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value).replace("\r", " ").replace("\n", " ");
        // Chống CSV formula injection khi mở bằng Excel
        if (!text.isEmpty() && ("=+-@".indexOf(text.charAt(0)) >= 0)) {
            text = "'" + text;
        }
        if (text.contains(",") || text.contains("\"")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }
}
