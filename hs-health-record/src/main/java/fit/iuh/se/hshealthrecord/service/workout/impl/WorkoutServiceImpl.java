package fit.iuh.se.hshealthrecord.service.workout.impl;

import fit.iuh.se.hshealthrecord.dto.workout.*;
import fit.iuh.se.hshealthrecord.entity.workout.*;
import fit.iuh.se.hshealthrecord.repository.workout.*;
import fit.iuh.se.hshealthrecord.service.workout.WorkoutService;
import fit.iuh.se.hsshared.dto.response.PageResponse;
import fit.iuh.se.hsshared.advice.entity.AppException;
import fit.iuh.se.hsshared.advice.entity.enums.ErrorCode;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class WorkoutServiceImpl implements WorkoutService {

    WorkoutSessionRepository sessionRepository;
    UserDailyStepRepository dailyStepRepository;
    tools.jackson.databind.ObjectMapper objectMapper;

    @Override
    @Transactional
    public WorkoutSessionResponse saveWorkoutSession(Long userId, CreateWorkoutSessionRequest request) {
        // Idempotency: Prevent duplicate workout records within 5 seconds window
        Instant startedAt = request.getStartedAt();
        if (startedAt != null) {
            Instant minStart = startedAt.minusSeconds(5);
            Instant maxStart = startedAt.plusSeconds(5);
            List<WorkoutSession> duplicates = sessionRepository.findPotentialDuplicates(
                    userId, request.getExerciseCode(), minStart, maxStart
            );
            if (!duplicates.isEmpty()) {
                WorkoutSession existing = duplicates.getFirst();
                if (request.getNote() != null && !request.getNote().isBlank()) {
                    existing.setNote(request.getNote());
                    sessionRepository.save(existing);
                }
                return mapToSessionResponse(existing);
            }
        }

        WorkoutSession session = WorkoutSession.builder()
                .userId(userId)
                .exerciseCode(request.getExerciseCode())
                .exerciseName(request.getExerciseName())
                .category(request.getCategory())
                .trackingType(request.getTrackingType())
                .iconName(request.getIconName())
                .startedAt(request.getStartedAt())
                .endedAt(request.getEndedAt())
                .durationSeconds(request.getDurationSeconds())
                .caloriesBurned(request.getCaloriesBurned())
                .totalCalories(request.getTotalCalories() != null ? request.getTotalCalories() : request.getCaloriesBurned())
                .distanceMeters(request.getDistanceMeters())
                .avgSpeedKmh(request.getAvgSpeedKmh())
                .totalSteps(request.getTotalSteps())
                .completedSets(request.getCompletedSets())
                .targetType(request.getTargetType())
                .targetValue(request.getTargetValue())
                .gpxTrackJson(request.getGpxTrackJson())
                .encodedPolyline(request.getEncodedPolyline())
                .gpxTrackUrl(request.getGpxTrackUrl())
                .telemetryJsonUrl(request.getTelemetryJsonUrl())
                .isHeartRateMonitored(Boolean.TRUE.equals(request.getIsHeartRateMonitored()))
                .avgHeartRate(request.getAvgHeartRate())
                .maxHeartRate(request.getMaxHeartRate())
                .note(request.getNote())
                .build();

        WorkoutSession saved = sessionRepository.save(session);
        return mapToSessionResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<WorkoutSessionResponse> getWorkoutSessions(Long userId, Pageable pageable) {
        return getWorkoutSessions(userId, null, null, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<WorkoutSessionResponse> getWorkoutSessions(Long userId, Instant from, Instant to, Pageable pageable) {
        Page<WorkoutSession> page;
        if (from != null && to != null) {
            page = sessionRepository.findByUserIdAndStartedAtBetweenOrderByStartedAtDesc(userId, from, to, pageable);
        } else if (from != null) {
            page = sessionRepository.findByUserIdAndStartedAtGreaterThanEqualOrderByStartedAtDesc(userId, from, pageable);
        } else if (to != null) {
            page = sessionRepository.findByUserIdAndStartedAtLessThanEqualOrderByStartedAtDesc(userId, to, pageable);
        } else {
            page = sessionRepository.findByUserIdOrderByStartedAtDesc(userId, pageable);
        }
        return new PageResponse<>(page.map(this::mapToSessionResponse));
    }

    @Override
    @Transactional(readOnly = true)
    public WeeklyWorkoutStatsResponse getWeeklyStats(Long userId, String referenceDate, String timezone) {
        ZoneId zone = (timezone != null && !timezone.isBlank()) ? ZoneId.of(timezone) : ZoneId.of("Asia/Ho_Chi_Minh");
        LocalDate refLocalDate = (referenceDate != null && !referenceDate.isBlank())
                ? LocalDate.parse(referenceDate, DateTimeFormatter.ISO_LOCAL_DATE)
                : LocalDate.now(zone);

        LocalDate monday = refLocalDate.with(DayOfWeek.MONDAY);
        LocalDate sunday = refLocalDate.with(DayOfWeek.SUNDAY);

        Instant startInstant = monday.atStartOfDay(zone).toInstant();
        Instant endInstant = sunday.atTime(LocalTime.MAX).atZone(zone).toInstant();

        List<WorkoutSession> weekSessions = sessionRepository.findByUserIdAndDateRange(userId, startInstant, endInstant);

        int totalDuration = weekSessions.stream().mapToInt(WorkoutSession::getDurationSeconds).sum();
        int totalCalories = weekSessions.stream().mapToInt(WorkoutSession::getCaloriesBurned).sum();

        List<WeeklyWorkoutStatsResponse.DailyDistributionItem> distribution = new ArrayList<>();

        for (int i = 0; i < 7; i++) {
            LocalDate d = monday.plusDays(i);
            Instant dStart = d.atStartOfDay(zone).toInstant();
            Instant dEnd = d.atTime(LocalTime.MAX).atZone(zone).toInstant();

            List<WorkoutSession> daySessions = weekSessions.stream()
                    .filter(s -> !s.getStartedAt().isBefore(dStart) && !s.getStartedAt().isAfter(dEnd))
                    .toList();

            int dDur = daySessions.stream().mapToInt(WorkoutSession::getDurationSeconds).sum();
            int dCal = daySessions.stream().mapToInt(WorkoutSession::getCaloriesBurned).sum();

            distribution.add(WeeklyWorkoutStatsResponse.DailyDistributionItem.builder()
                    .dayNumber(i + 2)
                    .dayLabel(WorkoutText.dayLabel(i))
                    .dateStr(d.toString())
                    .durationSeconds(dDur)
                    .calories(dCal)
                    .hasWorkout(!daySessions.isEmpty())
                    .build());
        }

        String label = WorkoutText.weekRange(monday, sunday);

        return WeeklyWorkoutStatsResponse.builder()
                .weekRangeLabel(label)
                .totalDurationSeconds(totalDuration)
                .totalCalories(totalCalories)
                .totalSessions(weekSessions.size())
                .dailyDistribution(distribution)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public DailyActivityResponse getDailyActivity(Long userId, String date, String timezone) {
        ZoneId zone = (timezone != null && !timezone.isBlank()) ? ZoneId.of(timezone) : ZoneId.of("Asia/Ho_Chi_Minh");
        LocalDate targetDate = (date != null && !date.isBlank())
                ? LocalDate.parse(date, DateTimeFormatter.ISO_LOCAL_DATE)
                : LocalDate.now(zone);

        Instant startInstant = targetDate.atStartOfDay(zone).toInstant();
        Instant endInstant = targetDate.atTime(LocalTime.MAX).atZone(zone).toInstant();

        List<WorkoutSession> daySessions = sessionRepository.findByUserIdAndDateRange(userId, startInstant, endInstant);

        int activeMinutes = daySessions.stream().mapToInt(WorkoutSession::getDurationSeconds).sum() / 60;
        int caloriesBurned = daySessions.stream().mapToInt(WorkoutSession::getCaloriesBurned).sum();
        int steps = daySessions.stream().mapToInt(s -> s.getTotalSteps() != null ? s.getTotalSteps() : 0).sum();

        // Baseline cardio load calculation
        WeeklyWorkoutStatsResponse weekStats = getWeeklyStats(userId, targetDate.toString(), timezone);
        int weeklyMinutes = weekStats.getTotalDurationSeconds() / 60;

        int cardioLoadScore = (weeklyMinutes < 45) ? 35 : (weeklyMinutes <= 150 ? 78 : 92);
        String cardioLoadStatus = (weeklyMinutes < 45) ? "RECOVERY" : (weeklyMinutes <= 150 ? "OPTIMAL" : "OVERTRAINING");

        Optional<UserDailyStep> dailyStepOpt = dailyStepRepository.findByUserIdAndStepDate(userId, targetDate);
        int finalSteps = dailyStepOpt.map(UserDailyStep::getTotalSteps).orElse(steps);
        int finalTargetSteps = dailyStepOpt.map(UserDailyStep::getTargetSteps).filter(tg -> tg > 0).orElse(6000);
        int finalCalories = Math.max(caloriesBurned, dailyStepOpt.map(UserDailyStep::getCaloriesBurned).orElse(0));
        int finalActiveMinutes = Math.max(activeMinutes, dailyStepOpt.map(UserDailyStep::getActiveMinutes).orElse(0));

        return DailyActivityResponse.builder()
                .date(targetDate.toString())
                .totalSteps(finalSteps)
                .targetSteps(finalTargetSteps)
                .activeMinutes(finalActiveMinutes)
                .targetActiveMinutes(30)
                .caloriesBurned(finalCalories)
                .targetCalories(300)
                .cardioLoadScore(cardioLoadScore)
                .cardioLoadStatus(cardioLoadStatus)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] generateGpxFile(Long userId, Long sessionId) {
        WorkoutSession session = sessionRepository.findByIdAndUserId(sessionId, userId)
                .orElseThrow(() -> AppException.of(ErrorCode.INVALID_ARGUMENT, "detail.workout-session-not-found", sessionId));

        String rawName = session.getExerciseName() != null ? session.getExerciseName() : "HealthSense Workout Session";
        String name = escapeXml(rawName);
        String startTimeIso = session.getStartedAt() != null ? session.getStartedAt().toString() : Instant.now().toString();

        StringBuilder gpx = new StringBuilder();
        gpx.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        gpx.append("<gpx version=\"1.1\" creator=\"HealthSense Watch Platform\"\n");
        gpx.append("  xmlns=\"https://www.topografix.com/GPX/1/1\"\n");
        gpx.append("  xmlns:gpxtpx=\"https://www.garmin.com/xmlschemas/TrackPointExtension/v1\">\n");
        gpx.append("  <metadata>\n");
        gpx.append("    <name>").append(name).append("</name>\n");
        gpx.append("    <time>").append(startTimeIso).append("</time>\n");
        gpx.append("  </metadata>\n");
        gpx.append("  <trk>\n");
        gpx.append("    <name>").append(name).append("</name>\n");
        gpx.append("    <trkseg>\n");

        if (session.getGpxTrackJson() != null && !session.getGpxTrackJson().isBlank()) {
            try {
                List<Map<String, Object>> points = objectMapper.readValue(
                        session.getGpxTrackJson(),
                        new tools.jackson.core.type.TypeReference<List<Map<String, Object>>>() {}
                );
                for (Map<String, Object> pt : points) {
                    Object latObj = pt.get("latitude");
                    Object lonObj = pt.get("longitude");
                    if (!(latObj instanceof Number latNum) || !(lonObj instanceof Number lonNum)) continue;
                    double lat = latNum.doubleValue();
                    double lon = lonNum.doubleValue();
                    if (!Double.isFinite(lat) || !Double.isFinite(lon)) continue;
                    gpx.append(String.format(Locale.US, "      <trkpt lat=\"%.6f\" lon=\"%.6f\">\n", lat, lon));
                    if (pt.get("altitude") instanceof Number altNum && Double.isFinite(altNum.doubleValue())) {
                        gpx.append(String.format(Locale.US, "        <ele>%.2f</ele>\n", altNum.doubleValue()));
                    }
                    String ptTime = startTimeIso;
                    if (pt.get("timestamp") instanceof Number tsNum) {
                        ptTime = Instant.ofEpochMilli(tsNum.longValue()).toString();
                    }
                    gpx.append("        <time>").append(ptTime).append("</time>\n");
                    if (session.getAvgHeartRate() != null) {
                        gpx.append("        <extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>")
                                .append(session.getAvgHeartRate())
                                .append("</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions>\n");
                    }
                    gpx.append("      </trkpt>\n");
                }
            } catch (Exception e) {
                log.warn("Failed to parse gpxTrackJson for session {}: {}", sessionId, e.getMessage());
            }
        }

        gpx.append("    </trkseg>\n");
        gpx.append("  </trk>\n");
        gpx.append("</gpx>");

        return gpx.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String escapeXml(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private WorkoutSessionResponse mapToSessionResponse(WorkoutSession s) {
        return WorkoutSessionResponse.builder()
                .id(s.getId())
                .exerciseCode(s.getExerciseCode())
                .exerciseName(WorkoutText.sessionExerciseName(s.getExerciseCode(), s.getExerciseName()))
                .category(s.getCategory())
                .trackingType(s.getTrackingType())
                .iconName(s.getIconName())
                .startedAt(s.getStartedAt())
                .endedAt(s.getEndedAt())
                .durationSeconds(s.getDurationSeconds())
                .caloriesBurned(s.getCaloriesBurned())
                .totalCalories(s.getTotalCalories() != null ? s.getTotalCalories() : s.getCaloriesBurned())
                .distanceMeters(s.getDistanceMeters())
                .avgSpeedKmh(s.getAvgSpeedKmh())
                .totalSteps(s.getTotalSteps())
                .completedSets(s.getCompletedSets())
                .targetType(s.getTargetType())
                .targetValue(s.getTargetValue())
                .gpxTrackJson(s.getGpxTrackJson())
                .encodedPolyline(s.getEncodedPolyline())
                .gpxTrackUrl(s.getGpxTrackUrl())
                .telemetryJsonUrl(s.getTelemetryJsonUrl())
                .isHeartRateMonitored(s.getIsHeartRateMonitored())
                .avgHeartRate(s.getAvgHeartRate())
                .maxHeartRate(s.getMaxHeartRate())
                .note(s.getNote())
                .createdAt(s.getCreatedAt())
                .build();
    }

    @Override
    @Transactional
    public DailyStepDetailResponse syncStepData(Long userId, SyncStepDataRequest request) {
        LocalDate stepDate = LocalDate.parse(request.getDate(), DateTimeFormatter.ISO_LOCAL_DATE);
        Optional<UserDailyStep> existingOpt = dailyStepRepository.findByUserIdAndStepDate(userId, stepDate);

        String hourlyJson = null;
        if (request.getHourlySteps() != null && !request.getHourlySteps().isEmpty()) {
            try {
                hourlyJson = objectMapper.writeValueAsString(request.getHourlySteps());
            } catch (Exception e) {
                log.warn("Failed to serialize hourly steps for user {}: {}", userId, e.getMessage());
            }
        }

        UserDailyStep record;
        if (existingOpt.isPresent()) {
            record = existingOpt.get();
            record.setTotalSteps(Math.max(record.getTotalSteps(), request.getTotalSteps()));
            if (request.getDistanceMeters() != null) record.setDistanceMeters(request.getDistanceMeters());
            if (request.getCaloriesBurned() != null) record.setCaloriesBurned(request.getCaloriesBurned());
            if (request.getActiveMinutes() != null) record.setActiveMinutes(request.getActiveMinutes());
            if (request.getTargetSteps() != null && request.getTargetSteps() > 0) record.setTargetSteps(request.getTargetSteps());
            if (hourlyJson != null) record.setHourlyBreakdownJson(hourlyJson);
            if (request.getDeviceSource() != null) record.setDeviceSource(request.getDeviceSource());
            record.setSyncedAt(Instant.now());
        } else {
            record = UserDailyStep.builder()
                    .userId(userId)
                    .stepDate(stepDate)
                    .totalSteps(request.getTotalSteps())
                    .distanceMeters(request.getDistanceMeters() != null ? request.getDistanceMeters() : request.getTotalSteps() * 0.76)
                    .caloriesBurned(request.getCaloriesBurned() != null ? request.getCaloriesBurned() : (int) Math.round(request.getTotalSteps() * 0.033))
                    .activeMinutes(request.getActiveMinutes() != null ? request.getActiveMinutes() : 0)
                    .targetSteps(request.getTargetSteps() != null && request.getTargetSteps() > 0 ? request.getTargetSteps() : 6000)
                    .hourlyBreakdownJson(hourlyJson)
                    .deviceSource(request.getDeviceSource() != null ? request.getDeviceSource() : "MOBILE")
                    .syncedAt(Instant.now())
                    .build();
        }

        UserDailyStep saved = dailyStepRepository.save(record);
        return mapToDailyStepDetailResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public DailyStepDetailResponse getDailyStepDetail(Long userId, String date, String timezone) {
        ZoneId zone = (timezone != null && !timezone.isBlank()) ? ZoneId.of(timezone) : ZoneId.of("Asia/Ho_Chi_Minh");
        LocalDate targetDate = (date != null && !date.isBlank())
                ? LocalDate.parse(date, DateTimeFormatter.ISO_LOCAL_DATE)
                : LocalDate.now(zone);

        Optional<UserDailyStep> opt = dailyStepRepository.findByUserIdAndStepDate(userId, targetDate);
        if (opt.isPresent()) {
            return mapToDailyStepDetailResponse(opt.get());
        }

        List<HourlyStepDto> emptyHourly = new ArrayList<>();
        for (int h = 0; h < 24; h++) {
            emptyHourly.add(new HourlyStepDto(h, 0));
        }

        return DailyStepDetailResponse.builder()
                .date(targetDate.toString())
                .totalSteps(0)
                .distanceKm(0.0)
                .caloriesBurned(0)
                .targetSteps(6000)
                .activePeriodStr("")
                .hourlyData(emptyHourly)
                .deviceSource("MOBILE")
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public StepHistoryResponse getStepHistory(Long userId, Integer dayOffset, String timezone) {
        ZoneId zone = (timezone != null && !timezone.isBlank()) ? ZoneId.of(timezone) : ZoneId.of("Asia/Ho_Chi_Minh");
        LocalDate anchorDate = LocalDate.now(zone).plusDays(dayOffset != null ? dayOffset : 0);
        LocalDate startDate = anchorDate.minusDays(6);

        List<UserDailyStep> stepsList = dailyStepRepository.findByUserIdAndStepDateBetweenOrderByStepDateAsc(
                userId, startDate, anchorDate
        );
        Map<LocalDate, UserDailyStep> map = stepsList.stream()
                .collect(Collectors.toMap(UserDailyStep::getStepDate, s -> s, (a, b) -> a));

        List<DayStepItemDto> items = new ArrayList<>();
        int totalSum = 0;

        for (int i = 0; i < 7; i++) {
            LocalDate d = startDate.plusDays(i);
            UserDailyStep record = map.get(d);
            int stepCount = (record != null) ? record.getTotalSteps() : 0;
            totalSum += stepCount;

            items.add(DayStepItemDto.builder()
                    .date(d.toString())
                    .dayNum(d.getDayOfMonth())
                    .isSunday(d.getDayOfWeek() == DayOfWeek.SUNDAY)
                    .steps(stepCount)
                    .isCurrent(d.equals(LocalDate.now(zone)))
                    .build());
        }

        int avgSteps = Math.round((float) totalSum / 7);

        Double commAvg = dailyStepRepository.getCommunityAverageSteps(startDate);
        int comparisonPercentile = 0;
        int activeWeeklyTrendPercent = 0;
        if (avgSteps > 0) {
            if (commAvg != null && commAvg > 0) {
                double ratio = (double) avgSteps / commAvg;
                comparisonPercentile = (int) Math.min(99, Math.max(1, Math.round(ratio * 50.0)));
                activeWeeklyTrendPercent = (int) Math.round((ratio - 1.0) * 100.0);
            } else {
                comparisonPercentile = Math.min(99, Math.max(1, (int) Math.round((avgSteps / 6000.0) * 70.0)));
            }
        }

        return StepHistoryResponse.builder()
                .items(items)
                .avgSteps(avgSteps)
                .comparisonPercentile(comparisonPercentile)
                .activeWeeklyTrendPercent(activeWeeklyTrendPercent)
                .build();
    }

    @Override
    @Transactional
    public void updateStepGoal(Long userId, Integer targetSteps) {
        if (targetSteps == null || targetSteps < 500) return;
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        Optional<UserDailyStep> todayStepOpt = dailyStepRepository.findByUserIdAndStepDate(userId, today);
        if (todayStepOpt.isPresent()) {
            UserDailyStep step = todayStepOpt.get();
            step.setTargetSteps(targetSteps);
            dailyStepRepository.save(step);
        } else {
            UserDailyStep step = UserDailyStep.builder()
                    .userId(userId)
                    .stepDate(today)
                    .totalSteps(0)
                    .targetSteps(targetSteps)
                    .deviceSource("MOBILE")
                    .syncedAt(Instant.now())
                    .build();
            dailyStepRepository.save(step);
        }
    }

    private DailyStepDetailResponse mapToDailyStepDetailResponse(UserDailyStep step) {
        List<HourlyStepDto> hourly = new ArrayList<>();
        if (step.getHourlyBreakdownJson() != null && !step.getHourlyBreakdownJson().isBlank()) {
            try {
                hourly = objectMapper.readValue(
                        step.getHourlyBreakdownJson(),
                        new tools.jackson.core.type.TypeReference<List<HourlyStepDto>>() {}
                );
            } catch (Exception e) {
                log.warn("Failed to parse hourly steps json: {}", e.getMessage());
            }
        }

        int peakHour = -1;
        int maxSteps = 0;
        for (HourlyStepDto h : hourly) {
            if (h.getSteps() > maxSteps) {
                maxSteps = h.getSteps();
                peakHour = h.getHour();
            }
        }
        String activePeriodStr = (maxSteps == 0 || peakHour == -1)
                ? ""
                : WorkoutText.activePeriod(peakHour);

        double distKm = step.getDistanceMeters() != null
                ? Double.parseDouble(String.format(Locale.US, "%.2f", step.getDistanceMeters() / 1000.0))
                : Double.parseDouble(String.format(Locale.US, "%.2f", step.getTotalSteps() * 0.00076));

        int cal = step.getCaloriesBurned() != null && step.getCaloriesBurned() > 0
                ? step.getCaloriesBurned()
                : (int) Math.round(step.getTotalSteps() * 0.033);

        return DailyStepDetailResponse.builder()
                .date(step.getStepDate().toString())
                .totalSteps(step.getTotalSteps())
                .distanceKm(distKm)
                .caloriesBurned(cal)
                .targetSteps(step.getTargetSteps())
                .activePeriodStr(activePeriodStr)
                .hourlyData(hourly)
                .deviceSource(step.getDeviceSource())
                .build();
    }
}
