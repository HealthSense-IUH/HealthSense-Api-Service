package fit.iuh.se.hshealthrecord.dto.response;

import fit.iuh.se.hshealthrecord.entity.enums.PredictionLabel;
import lombok.*;
import lombok.experimental.FieldDefaults;

import java.util.List;

/**
 * Thống kê đối soát lâm sàng (Human-in-the-Loop) giữa nhãn dự đoán của AI
 * và nhãn xác nhận của bác sĩ, hỗ trợ theo dõi chất lượng model và xuất tập Active Learning.
 */
@NoArgsConstructor
@AllArgsConstructor
@Getter
@Setter
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class AiClinicalAgreementResponse {
    long totalCompleted;
    long totalVerified;
    long agreedCount;
    long disagreedCount;
    Double agreementRate;
    List<ModelAgreementRow> byModelVersion;
    List<ConfusionPairRow> confusionMatrix;
    List<HealthRecordResponse> recentDisagreements;

    @NoArgsConstructor
    @AllArgsConstructor
    @Getter
    @Setter
    @Builder
    @FieldDefaults(level = AccessLevel.PRIVATE)
    public static class ModelAgreementRow {
        String modelVersion;
        long verifiedCount;
        long agreedCount;
        long disagreedCount;
        Double agreementRate;
    }

    @NoArgsConstructor
    @AllArgsConstructor
    @Getter
    @Setter
    @Builder
    @FieldDefaults(level = AccessLevel.PRIVATE)
    public static class ConfusionPairRow {
        PredictionLabel aiLabel;
        PredictionLabel doctorLabel;
        long count;
    }
}
