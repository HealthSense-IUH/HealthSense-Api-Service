package fit.iuh.se.hsapplication.controller.health;

import fit.iuh.se.hsapplication.dto.auth.UserAuthentication;
import fit.iuh.se.hshealthrecord.dto.workout.*;
import fit.iuh.se.hshealthrecord.service.workout.WorkoutService;
import fit.iuh.se.hsshared.dto.response.ApiResponse;
import fit.iuh.se.hsshared.dto.response.PageResponse;
import jakarta.validation.Valid;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;

@Validated
@RestController
@RequestMapping("/api/workouts")
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class WorkoutController {

    WorkoutService workoutService;

    @PostMapping("/sessions")
    public ApiResponse<WorkoutSessionResponse> saveSession(
            @AuthenticationPrincipal UserAuthentication currentUser,
            @Valid @RequestBody CreateWorkoutSessionRequest request) {
        return new ApiResponse<>(workoutService.saveWorkoutSession(currentUser.getUserId(), request));
    }

    @GetMapping("/sessions")
    public ApiResponse<PageResponse<WorkoutSessionResponse>> getSessions(
            @AuthenticationPrincipal UserAuthentication currentUser,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by("startedAt").descending());
        return new ApiResponse<>(workoutService.getWorkoutSessions(currentUser.getUserId(), from, to, pageable));
    }

    @PostMapping("/steps/sync")
    public ApiResponse<DailyStepDetailResponse> syncStepData(
            @AuthenticationPrincipal UserAuthentication currentUser,
            @Valid @RequestBody SyncStepDataRequest request) {
        return new ApiResponse<>(workoutService.syncStepData(currentUser.getUserId(), request));
    }

    @GetMapping("/steps/daily")
    public ApiResponse<DailyStepDetailResponse> getDailyStepDetail(
            @AuthenticationPrincipal UserAuthentication currentUser,
            @RequestParam(value = "date", required = false) String date,
            @RequestParam(value = "timezone", required = false) String timezone) {
        return new ApiResponse<>(workoutService.getDailyStepDetail(currentUser.getUserId(), date, timezone));
    }

    @GetMapping("/steps/history")
    public ApiResponse<StepHistoryResponse> getStepHistory(
            @AuthenticationPrincipal UserAuthentication currentUser,
            @RequestParam(value = "offset", defaultValue = "0") Integer dayOffset,
            @RequestParam(value = "timezone", required = false) String timezone) {
        return new ApiResponse<>(workoutService.getStepHistory(currentUser.getUserId(), dayOffset, timezone));
    }

    @PutMapping("/steps/goal")
    public ApiResponse<Void> updateStepGoal(
            @AuthenticationPrincipal UserAuthentication currentUser,
            @Valid @RequestBody UpdateStepGoalRequest request) {
        workoutService.updateStepGoal(currentUser.getUserId(), request.getTargetSteps());
        return new ApiResponse<>();
    }
}
