package com.medirag.health.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.medirag.health.dto.*;
import com.medirag.health.entity.*;
import com.medirag.health.repository.*;
import com.medirag.health.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class HealthService {

    private final HealthProfileRepository profileRepository;
    private final SleepLogRepository sleepLogRepository;
    private final MealPlanRepository mealPlanRepository;
    private final JwtUtil jwtUtil;
    private final OpenAIService openAIService;
    private final ObjectMapper objectMapper;

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final org.springframework.transaction.support.TransactionTemplate transaction;
    private static final java.time.Duration GENERATION_LEASE = java.time.Duration.ofMinutes(2);

    // ── Health Profile ──────────────────────────────────────────────────────

    @Transactional
    public HealthProfileResponse saveProfile(HealthProfileRequest request, String authHeader) {
        Long userId = extractUserId(authHeader);

        lockOwner(userId);
        // Upsert — serialize creation and edits for the owner.
        HealthProfile profile = profileRepository.findByUserId(userId)
                .orElse(HealthProfile.builder().userId(userId).build());

        profile.setHeightCm(request.getHeightCm());
        profile.setWeightKg(request.getWeightKg());
        profile.setBloodType(request.getBloodType());
        profile.setAllergies(request.getAllergies());
        profile.setConditions(request.getConditions());
        // BMI is auto-computed by @PrePersist / @PreUpdate

        // A changed profile invalidates a claimed generation. Its stale completion cannot be persisted.
        profile.setGenerationInvalidated(profile.getGenerationToken() != null);
        HealthProfile saved = profileRepository.saveAndFlush(profile);

        return toProfileResponse(saved);
    }

    public HealthProfileResponse getProfile(String authHeader) {
        Long userId = extractUserId(authHeader);
        HealthProfile profile = profileRepository.findByUserId(userId)
                .orElseThrow(() -> new RuntimeException("Health profile not found. Please create one first."));
        return toProfileResponse(profile);
    }

    // ── Sleep Logs ──────────────────────────────────────────────────────────

    @Transactional
    public SleepLogResponse logSleep(SleepLogRequest request, String authHeader) {
        Long userId = extractUserId(authHeader);

        lockOwner(userId);
        SleepLog log = SleepLog.builder()
                .userId(userId)
                .date(request.getDate())
                .bedTime(request.getBedTime())
                .wakeTime(request.getWakeTime())
                .quality(request.getQuality() != null
                        ? SleepLog.Quality.valueOf(request.getQuality().toUpperCase())
                        : SleepLog.Quality.FAIR)
                .build();
        // durationHours auto-computed by @PrePersist

        return toSleepResponse(sleepLogRepository.save(log));
    }

    public List<SleepLogResponse> getSleepLogs(String authHeader, LocalDate from, LocalDate to, int page, int size) {
        Long userId = extractUserId(authHeader);
        var paging = pageRequest(page,size);
        if ((from == null) != (to == null) || (from != null && from.isAfter(to)))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"Invalid date range");
        List<SleepLog> logs = from == null
                ? sleepLogRepository.findByUserIdOrderByDateDescIdDesc(userId,paging)
                : sleepLogRepository.findByUserIdAndDateBetweenOrderByDateAscIdAsc(userId,from,to,paging);
        return logs.stream().map(this::toSleepResponse).toList();
    }

    public List<MealPlanResponse> getMealPlans(String authHeader, int page, int size) {
        // Private health data is served from its authoritative indexed table. No stale Redis copy.
        return mealPlanRepository.findByUserIdOrderByDateDescIdDesc(extractUserId(authHeader),pageRequest(page,size))
                .stream().map(this::toMealPlanResponse).toList();
    }

    public MealPlanResponse generateMealPlan(String authHeader) {
        Long owner = extractUserId(authHeader);
        String token = java.util.UUID.randomUUID().toString();
        HealthProfile snapshot = transaction.execute(status -> {
            lockOwner(owner);
            HealthProfile profile = profileRepository.findByUserId(owner).orElseThrow(() ->
                    new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND,"Create a health profile first"));
            var now = java.time.LocalDateTime.now();
            if (profile.getGenerationToken() != null && profile.getGenerationStartedAt() != null
                    && profile.getGenerationStartedAt().isAfter(now.minus(GENERATION_LEASE))) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"Meal plan generation already in progress");
            }
            profile.setGenerationToken(token);
            profile.setGenerationStartedAt(now);
            profile.setGenerationInvalidated(false);
            return profile;
        });
        boolean committed = false;
        try {
            AiMealResult aiResponse = openAIService.generateMealPlan(snapshot);
            MealPlan result = parseMealPlanFromAI(aiResponse.getMealsJson(),owner,aiResponse.isAiGenerated());
            MealPlanResponse response = transaction.execute(status -> {
                lockOwner(owner);
                HealthProfile profile = profileRepository.findByUserId(owner)
                        .filter(p -> token.equals(p.getGenerationToken()) && !Boolean.TRUE.equals(p.getGenerationInvalidated())).orElseThrow(() ->
                                new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"Health profile changed during generation"));
                MealPlan saved = mealPlanRepository.save(result);
                profile.setGenerationToken(null);
                profile.setGenerationStartedAt(null);
                profile.setGenerationInvalidated(false);
                return toMealPlanResponse(saved);
            });
            committed = true;
            return response;
        } finally {
            if (!committed) {
                try {
                    transaction.executeWithoutResult(status -> {
                        lockOwner(owner);
                        profileRepository.findByUserId(owner).filter(p -> token.equals(p.getGenerationToken())).ifPresent(p -> {
                            p.setGenerationToken(null);
                            p.setGenerationStartedAt(null);
                            p.setGenerationInvalidated(false);
                        });
                    });
                } catch (RuntimeException ex) { log.warn("Meal generation claim cleanup failed; lease provides recovery"); }
            }
        }
    }

    @Transactional
    public void deleteMyData(String authHeader) {
        Long userId = extractUserId(authHeader);
        lockOwner(userId);
        mealPlanRepository.deleteByUserId(userId);
        sleepLogRepository.deleteByUserId(userId);
        profileRepository.deleteByUserId(userId);
    }

    private void lockOwner(Long owner) {
        jdbc.query("select pg_advisory_xact_lock(hashtextextended('medirag-health:' || cast(? as text), 0))",rs -> null,owner);
    }

    private org.springframework.data.domain.PageRequest pageRequest(int page,int size) {
        if (page < 0 || page > 10000 || size < 1 || size > 100)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST);
        return org.springframework.data.domain.PageRequest.of(page,size);
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private Long extractUserId(String authHeader) {
        String token = authHeader.replace("Bearer ", "");
        return jwtUtil.extractUserId(token);
    }

    private MealPlan parseMealPlanFromAI(String aiJson, Long userId, Boolean isAiGenerated) {
        try {
            String clean = aiJson
                .replaceAll("(?s)```json\\s*", "")
                .replaceAll("(?s)```\\s*", "")
                .trim();
            Map<String, Object> parsed = objectMapper.readValue(clean, Map.class);
            if (!(parsed.get("meals") instanceof Map<?, ?> meals)
                    || !meals.keySet().containsAll(java.util.Set.of("breakfast", "lunch", "dinner", "snacks"))) {
                throw new IllegalArgumentException("Invalid meal structure");
            }
            
            return MealPlan.builder()
                    .userId(userId)
                    .date(LocalDate.now())
                    .totalCalories(toInt(parsed.get("totalCalories")))
                    .proteinG(toDouble(parsed.get("proteinG")))
                    .carbsG(toDouble(parsed.get("carbsG")))
                    .fatG(toDouble(parsed.get("fatG")))
                    .mealsJson(objectMapper.writeValueAsString(parsed.get("meals")))
                    .aiGenerated(isAiGenerated)
                    .build();
        } catch (Exception e) {
            log.error("Invalid meal generation response");
            throw new IllegalStateException("Invalid meal generation response");
        }
    }

    private Integer toInt(Object val) {
        if (val instanceof Integer) return (Integer) val;
        if (val instanceof Number) return ((Number) val).intValue();
        return null;
    }

    private Double toDouble(Object val) {
        if (val instanceof Double) return (Double) val;
        if (val instanceof Number) return ((Number) val).doubleValue();
        return null;
    }

    private String getBmiCategory(Double bmi) {
        if (bmi == null) return null;
        if (bmi < 18.5) return "Underweight";
        if (bmi < 25.0) return "Normal";
        if (bmi < 30.0) return "Overweight";
        return "Obese";
    }

    // ── Mappers ─────────────────────────────────────────────────────────────

    private HealthProfileResponse toProfileResponse(HealthProfile p) {
        return HealthProfileResponse.builder()
                .id(p.getId())
                .userId(p.getUserId())
                .heightCm(p.getHeightCm())
                .weightKg(p.getWeightKg())
                .bloodType(p.getBloodType())
                .allergies(p.getAllergies())
                .conditions(p.getConditions())
                .bmi(p.getBmi())
                .bmiCategory(getBmiCategory(p.getBmi()))
                .build();
    }

    private SleepLogResponse toSleepResponse(SleepLog s) {
        return SleepLogResponse.builder()
                .id(s.getId())
                .date(s.getDate())
                .bedTime(s.getBedTime())
                .wakeTime(s.getWakeTime())
                .durationHours(s.getDurationHours())
                .quality(s.getQuality() != null ? s.getQuality().name() : null)
                .build();
    }

    private MealPlanResponse toMealPlanResponse(MealPlan m) {
        return MealPlanResponse.builder()
                .id(m.getId())
                .date(m.getDate())
                .totalCalories(m.getTotalCalories())
                .proteinG(m.getProteinG())
                .carbsG(m.getCarbsG())
                .fatG(m.getFatG())
                .mealsJson(m.getMealsJson())
                .aiGenerated(m.getAiGenerated())
                .build();
    }
}