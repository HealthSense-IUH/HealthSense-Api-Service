package fit.iuh.se.hschat.dto.request;

import fit.iuh.se.hshealthrecord.entity.enums.PredictionLabel;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.*;
import lombok.experimental.FieldDefaults;

@NoArgsConstructor
@AllArgsConstructor
@Getter
@Setter
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class DoctorClinicalVerificationRequest {
    @NotNull(message = "Nhãn xác nhận lâm sàng không được để trống")
    PredictionLabel verifiedLabel;

    @Size(max = 1000, message = "Ghi chú lâm sàng tối đa 1000 ký tự")
    String note;
}
